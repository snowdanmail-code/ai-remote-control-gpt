package com.example.airemote

import android.content.Context
import android.os.SystemClock

/**
 * Guarded 1win lobby-row navigation in an operator-armed capture session.
 *
 * It selects a visible NL Hold'em row using two agreeing OCR observations.
 * Persisted limits govern the later buy-in decision.
 *
 * It only presses the labelled table-entry control. It NEVER confirms a
 * buy-in, transfers a balance, chooses the actual stake or places a bet.
 * Every application-level action goes through the Accessibility service's
 * independent root, geometry and STOP checks.
 */
data class OneWinCashLobbyEntryTicket(
    val key: String,
    val sourcePackage: String,
    val captureEpoch: Long,
    val windowGeneration: Long,
    val capturedAtMs: Long,
    val anchor: NormalizedTextBox,
    val tableName: String,
    val permittedBuyInCapCents: Long
)

enum class CashLobbySelectionPhase {
    OFF, WAITING_LOBBY, RECOMMENDED, ENTRY_SUBMITTED, REJECTED, EXPIRED, STOPPED,
    NAVIGATION_PENDING, WAITING_SORT_MENU, WAITING_SORTED_LOBBY,
    WAITING_SCROLLED_LOBBY, SCAN_EXHAUSTED
}

enum class OneWinCashLobbyNavAction { OPEN_SORT, CHOOSE_STAKES_ASC, SWIPE_UP, SWIPE_DOWN }
internal enum class CashLobbyEntrySubmission { BLOCKED, NOT_DISPATCHED, SUBMITTED }

data class OneWinCashLobbyNavTicket(
    val action: OneWinCashLobbyNavAction,
    val sourcePackage: String,
    val captureEpoch: Long,
    val windowGeneration: Long,
    val observedAtMs: Long,
    val sequence: Long,
    val optionBox: NormalizedTextBox? = null
)
data class CashLobbySelectionStatus(
    val phase: CashLobbySelectionPhase,
    val message: String,
    val recommended: OneWinLobbyTableChoice? = null
)

object OneWinCashLobbyLimitsStore {
    private const val PREFS = "t043_onewin_cash_lobby_limits_v1"
    private const val MAX_BLIND = "max_blind_cents"
    private const val MAX_BUYIN = "max_buyin_cents"

    /** Never infer spending limits from balance or the current screenshot. */
    fun read(context: Context): OneWinCashTableLimits? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.contains(MAX_BLIND) || !prefs.contains(MAX_BUYIN)) return null
        val result = OneWinCashTableLimits(prefs.getLong(MAX_BLIND, 0L),
            prefs.getLong(MAX_BUYIN, 0L))
        return result.takeIf { it.valid() }
    }

    fun save(context: Context, maxBigBlindCents: Long,
             maxBuyInCents: Long): Boolean {
        val limits = OneWinCashTableLimits(maxBigBlindCents, maxBuyInCents)
        if (!limits.valid()) return false
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(MAX_BLIND, maxBigBlindCents)
            .putLong(MAX_BUYIN, maxBuyInCents).commit()
    }

    fun parseChipLimit(raw: String): Long? =
        VirtualChipDisplayParser.parseHundredths(raw)
}

object OnDeviceCashLobbySelection {
    private var armed = false
    private var dispatched = false
    private var pendingAutoContinuation = false
    private var pending: OneWinCashLobbyEntryTicket? = null
    private val undispatchedTableNames = mutableSetOf<String>()
    private var nextEntryAfterMs = -1L
    private var pendingNavigation: OneWinCashLobbyNavTicket? = null
    private var navSequence = 0L
    private var sorted = false
    private var sortAttempted = false
    private var lastNavigationAtMs = 0L
    private var awaitingRowSinceMs: Long? = null
    private var pageBeforeSwipe = ""
    private const val DEFAULT_MAX_PAGES = 2
    private const val SEARCH_TIMEOUT_MS = 25_000L
    private var searchStartedAtMs = 0L
    private var pageTracker = OneWinCashLobbyBrowseTracker(DEFAULT_MAX_PAGES - 1)
    @Volatile private var current = CashLobbySelectionStatus(
        CashLobbySelectionPhase.OFF, "Автоматический выбор стола выключен")

    @Volatile private var lastTableScores = ""
    fun tableScoreDiagnostics(): String = lastTableScores
    @Synchronized fun status() = current
    @Synchronized fun scanning(): Boolean = armed && !dispatched &&
        current.phase !in setOf(CashLobbySelectionPhase.OFF,
            CashLobbySelectionPhase.ENTRY_SUBMITTED, CashLobbySelectionPhase.STOPPED,
            CashLobbySelectionPhase.REJECTED, CashLobbySelectionPhase.EXPIRED,
            CashLobbySelectionPhase.SCAN_EXHAUSTED)

    /** Manual seating is never allowed to retire an ambiguous entry gesture. */
    @Synchronized internal fun retireForManualSeat(): Boolean {
        if (pending != null || pendingNavigation != null || pendingAutoContinuation ||
            current.phase == CashLobbySelectionPhase.ENTRY_SUBMITTED ||
            current.phase == CashLobbySelectionPhase.REJECTED) return false
        reset("Оператор уже находится за подтверждённым столом")
        return true
    }

    /** One continuation for a lobby selection that actually opened a seat search. */
    @Synchronized fun consumeAutoContinuation(proof: ExternalTurnAttestation): Boolean {
        val origin = FrameStore.windowOrigin ?: return false
        if (!pendingAutoContinuation || current.phase != CashLobbySelectionPhase.ENTRY_SUBMITTED ||
            proof.packageName != origin.observedPackage || proof.epoch != origin.captureEpoch ||
            proof.windowGeneration != origin.windowGeneration ||
            !OnDeviceOneWinPreSeatScanner.verifiedSeatedIn(origin)) return false
        pendingAutoContinuation = false
        return true
    }

    @Synchronized internal fun canContinueScreenAuto(): Boolean =
        pendingAutoContinuation && current.phase == CashLobbySelectionPhase.ENTRY_SUBMITTED

    @Synchronized internal fun markScreenAutoStarted() {
        pendingAutoContinuation = false
    }

    @Synchronized fun onCaptureTick(nowMs: Long) {
        if (!scanning()) return
        if (nowMs - searchStartedAtMs >= SEARCH_TIMEOUT_MS) {
            // Invalidate navigation tickets, never retry an ambiguous gesture.
            reset("Поиск завершён: за 25 секунд не подтверждён вход в стол")
            current = CashLobbySelectionStatus(CashLobbySelectionPhase.SCAN_EXHAUSTED,
                "Поиск завершён: таймаут подтверждения лобби или входа")
            return
        }
        val phase = current.phase
        val message = when (phase) {
            CashLobbySelectionPhase.WAITING_SORT_MENU -> "OCR не подтвердил меню сортировки: " +
                OnDeviceOneWinCashLobby.diagnosticStatus()
            CashLobbySelectionPhase.WAITING_SORTED_LOBBY -> "OCR не подтвердил список после сортировки"
            CashLobbySelectionPhase.WAITING_SCROLLED_LOBBY -> "Новый участок списка после свайпа не подтверждён"
            else -> return
        }
        if (lastNavigationAtMs > 0L && nowMs - lastNavigationAtMs >= 21_000L) {
            armed = false
            current = CashLobbySelectionStatus(CashLobbySelectionPhase.SCAN_EXHAUSTED, message)
        }
    }

    @Synchronized fun reset(reason: String = "STOP") {
        armed = false
        dispatched = false
        pendingAutoContinuation = false
        pending = null
        undispatchedTableNames.clear()
        nextEntryAfterMs = -1L
        pendingNavigation = null
        navSequence++
        searchStartedAtMs = 0L
        sorted = false
        sortAttempted = false
        pageBeforeSwipe = ""
        lastNavigationAtMs = 0L
        awaitingRowSinceMs = null
        pageTracker.reset()
        current = CashLobbySelectionStatus(CashLobbySelectionPhase.STOPPED, reason)
    }

    /** Explicitly start a single table-navigation session; no repeated joins. */
    @Synchronized fun start(context: Context): Boolean {
        if (armed || OnDeviceCashLobbyReadOnlyProbe.enabled() ||
            OperatorStopStore.isStopped(context) ||
            !FrameStore.isCapturing || CaptureObservationMode.isSpectator() ||
            !LiveGamePermissionGate.permitted() ||
            OneWinCashLobbyLimitsStore.read(context) == null ||
            LocalPlayerCheckPilot.isActive() ||
            OnDeviceOneWinTableAutoExit.active() ||
            OnDeviceOneWinPreSeatScanner.active() ||
            OnDeviceLiveActionControl.guard.hasUnconfirmedAction()) return false
        pending = null
        undispatchedTableNames.clear()
        nextEntryAfterMs = -1L
        pendingNavigation = null
        dispatched = false
        pendingAutoContinuation = false
        armed = true
        searchStartedAtMs = SystemClock.elapsedRealtime()
        val pages = context.getSharedPreferences("t043_onewin_cash_lobby_limits_v1", Context.MODE_PRIVATE)
            .getInt("max_scan_pages", DEFAULT_MAX_PAGES).coerceIn(1, 2)
        // Inspect up to two additional views after the initial view.
        pageTracker = OneWinCashLobbyBrowseTracker(pages)
        // Do not open the dropdown just because the first page is inconclusive.
        // A menu already visible at startup may still be closed by the existing verified path.
        sortAttempted = true
        sorted = false
        pageBeforeSwipe = ""
        lastNavigationAtMs = 0L
        awaitingRowSinceMs = null
        pageTracker.reset()
        current = CashLobbySelectionStatus(CashLobbySelectionPhase.WAITING_LOBBY,
            "Ожидается подтверждённый экран кэш-игр 1win")
        return true
    }

    /**
     * A navigation gesture is an observation transition, never a cash
     * transaction. The receiving Accessibility service rechecks exact
     * package/window/epoch, fresh OCR proof, STOP and screen geometry.
     */
    @Synchronized fun latestNavigationTicketMatches(
        ticket: OneWinCashLobbyNavTicket, nowMs: Long
    ): Boolean {
        if (!armed || dispatched || pendingNavigation != ticket ||
            current.phase != CashLobbySelectionPhase.NAVIGATION_PENDING ||
            nowMs < ticket.observedAtMs || nowMs - ticket.observedAtMs > 1_100L)
            return false
        return when (ticket.action) {
            OneWinCashLobbyNavAction.OPEN_SORT, OneWinCashLobbyNavAction.SWIPE_UP, OneWinCashLobbyNavAction.SWIPE_DOWN -> {
                val screen = OnDeviceOneWinCashLobby.latest()
                screen != null && screen.sourcePackage == ticket.sourcePackage &&
                    screen.captureEpoch == ticket.captureEpoch &&
                    screen.windowGeneration == ticket.windowGeneration &&
                    screen.confirmedAtMs >= ticket.observedAtMs
            }
            OneWinCashLobbyNavAction.CHOOSE_STAKES_ASC -> {
                val menu = OnDeviceOneWinCashLobby.latestSortMenu()
                menu != null && menu.sourcePackage == ticket.sourcePackage &&
                    menu.captureEpoch == ticket.captureEpoch &&
                    menu.windowGeneration == ticket.windowGeneration &&
                    menu.confirmedAtMs >= ticket.observedAtMs &&
                    menu.options.getValue(OneWinLobbySort.STAKES_ASC) == ticket.optionBox
            }
        }
    }

    private fun submitNavigation(
        context: Context, action: OneWinCashLobbyNavAction,
        sourcePackage: String, epoch: Long, window: Long, evidenceAt: Long,
        option: NormalizedTextBox? = null
    ) {
        if (pendingNavigation != null) return
        navSequence++
        val ticket = OneWinCashLobbyNavTicket(action, sourcePackage, epoch, window,
            evidenceAt, navSequence, option)
        pendingNavigation = ticket
        current = CashLobbySelectionStatus(CashLobbySelectionPhase.NAVIGATION_PENDING,
            "Навигация 1win: ${action.name}; ожидание результата жеста")
        val service = LiveForegroundProbe.activeService()
        if (service == null) {
            armed = false
            pendingNavigation = null
            current = CashLobbySelectionStatus(CashLobbySelectionPhase.REJECTED,
                "Accessibility недоступна для прокрутки/сортировки")
            return
        }
        service.offerOneWinCashLobbyNavigation(ticket) { completed ->
            synchronized(this) {
                if (pendingNavigation != ticket || !armed) return@synchronized
                pendingNavigation = null
                if (!completed) {
                    armed = false
                    current = CashLobbySelectionStatus(CashLobbySelectionPhase.REJECTED,
                        "Android не подтвердил жест ${ticket.action}; повтор запрещён")
                    return@synchronized
                }
                lastNavigationAtMs = SystemClock.elapsedRealtime()
                awaitingRowSinceMs = null
                when (ticket.action) {
                    OneWinCashLobbyNavAction.OPEN_SORT ->
                        current = CashLobbySelectionStatus(
                            CashLobbySelectionPhase.WAITING_SORT_MENU,
                            "Меню сортировки нажато; ждём 2 совпадающих OCR-кадра")
                    OneWinCashLobbyNavAction.CHOOSE_STAKES_ASC -> {
                        current = CashLobbySelectionStatus(
                            CashLobbySelectionPhase.WAITING_SORTED_LOBBY,
                            "Выбраны ставки по возрастанию; ждём обновления списка")
                    }
                    OneWinCashLobbyNavAction.SWIPE_UP, OneWinCashLobbyNavAction.SWIPE_DOWN -> {
                        pageTracker.markSwipeSubmitted()
                        current = CashLobbySelectionStatus(
                            CashLobbySelectionPhase.WAITING_SCROLLED_LOBBY,
                            "Свайп вверх завершён; ждём следующую страницу")
                    }
                }
            }
        }
    }

    @Synchronized fun onSortMenuConfirmed(
        context: Context, menu: OneWinCashLobbySortMenuSnapshot
    ) {
        if (!armed || dispatched || pendingNavigation != null ||
            current.phase !in setOf(CashLobbySelectionPhase.WAITING_LOBBY,
                CashLobbySelectionPhase.WAITING_SORT_MENU)) return
        if (!menu.options.containsKey(OneWinLobbySort.STAKES_ASC) ||
            menu.sourcePackage != LiveGamePermissionGate.packageName() ||
            menu.captureEpoch != FrameStore.captureEpoch) return
        sortAttempted = true
        submitNavigation(context, OneWinCashLobbyNavAction.CHOOSE_STAKES_ASC,
            menu.sourcePackage, menu.captureEpoch, menu.windowGeneration,
            menu.confirmedAtMs, menu.options.getValue(OneWinLobbySort.STAKES_ASC))
    }

    @Synchronized fun latestTicketMatches(ticket: OneWinCashLobbyEntryTicket,
                                           nowMs: Long): Boolean {
        val lobby = OnDeviceOneWinCashLobby.latest() ?: return false
        return armed && !dispatched && pending == ticket &&
            current.phase == CashLobbySelectionPhase.RECOMMENDED &&
            lobby.sourcePackage == ticket.sourcePackage &&
            lobby.captureEpoch == ticket.captureEpoch &&
            lobby.windowGeneration == ticket.windowGeneration &&
            lobby.confirmedAtMs >= ticket.capturedAtMs &&
            nowMs >= lobby.confirmedAtMs && nowMs - lobby.confirmedAtMs <= 1_000L &&
            lobby.tables.any {
                it.stableKey() == ticket.key && it.buyInOcrBox == ticket.anchor
            }
    }

    @Synchronized fun onConfirmed(context: Context, lobby: OneWinCashLobbySnapshot) {
        val limits = OneWinCashLobbyLimitsStore.read(context)
        if (OperatorStopStore.isStopped(context) || limits == null) {
            reset("Нет установленных лимитов фишек или активен STOP")
            return
        }
        // Independent read-only scores do not grant entry or override existing limits.
        lastTableScores = lobby.visibleRows.joinToString("\n") { row ->
            val score = OneWinCashLobbySelector.navigationScore(row)
            val payment = listOfNotNull(
                "BB>${limits.maxBigBlindCents}".takeIf { row.bigBlindCents > limits.maxBigBlindCents },
                "MIN>${limits.maxBuyInCents}".takeIf { row.minBuyInCents > limits.maxBuyInCents }
            ).joinToString(",").ifBlank { "OK" }
            "${row.label}: SB/BB=${row.smallBlindCents}/${row.bigBlindCents} " +
                "MIN/MAX=${row.minBuyInCents}/${row.maxBuyInCents} " +
                "бай-ин:$payment; " +
                (score.score?.let { "score=$it" } ?: "REJECTED ${score.reasons.firstOrNull()}") +
                (if (row in lobby.tables) "" else "; OCR 2 кадра не подтверждены")
        }.take(8192)
        val eligible = lobby.tables.filterNot { it.label.trim().lowercase() in undispatchedTableNames }
        val choice = OneWinCashLobbySelector.chooseRanked(eligible, limits)
        if (!armed || dispatched || pending != null) {
            if (!armed && choice != null)
                current = CashLobbySelectionStatus(CashLobbySelectionPhase.RECOMMENDED,
                    "Рекомендуемый из видимых столов: ${choice.table.label}; " +
                        "блайнды ${choice.table.smallBlindCents}/${choice.table.bigBlindCents} центов",
                    choice)
            return
        }
        if (pendingNavigation != null ||
            current.phase == CashLobbySelectionPhase.WAITING_SORT_MENU) return
        if (lobby.capturedAtMs <= nextEntryAfterMs) return
        if (current.phase == CashLobbySelectionPhase.WAITING_SORTED_LOBBY) {
            if (lobby.capturedAtMs <= lastNavigationAtMs) return
            sorted = true
            current = CashLobbySelectionStatus(CashLobbySelectionPhase.WAITING_LOBBY,
                "Меню закрыто, начинаем сканирование по возрастанию ставок")
        }
        if (current.phase == CashLobbySelectionPhase.WAITING_SCROLLED_LOBBY) {
            if (lobby.capturedAtMs <= lastNavigationAtMs) return
            if (choice == null && pageTracker.pageSignature(lobby.visibleRows) == pageBeforeSwipe) return
            current = CashLobbySelectionStatus(CashLobbySelectionPhase.WAITING_LOBBY,
                "Получен новый участок списка после свайпа")
        }
        if (current.phase != CashLobbySelectionPhase.WAITING_LOBBY) return
        val visibleCandidates = lobby.visibleRows.filterNot { it.label.trim().lowercase() in undispatchedTableNames }
        if (choice == null && OneWinCashLobbySelector.chooseRanked(visibleCandidates, limits) != null) {
            val since = awaitingRowSinceMs ?: lobby.confirmedAtMs.also { awaitingRowSinceMs = it }
            if (lobby.confirmedAtMs - since < 2_500L) {
                current = CashLobbySelectionStatus(CashLobbySelectionPhase.WAITING_LOBBY,
                    "Подходящий стол виден. Подтверждаем число игроков и положение кнопки")
                return
            }
        } else {
            awaitingRowSinceMs = null
        }
        pageTracker.recordConfirmedPage(lobby.visibleRows)
        if (choice == null) {
            if (!pageTracker.canSwipe() && !sorted && sortAttempted) {
                // One bounded sort retry, without resetting the swipe budget.
                sorted = true
                submitNavigation(context, OneWinCashLobbyNavAction.OPEN_SORT,
                    lobby.sourcePackage,lobby.captureEpoch,lobby.windowGeneration,lobby.confirmedAtMs)
                return
            }
            if (!pageTracker.canSwipe()) {
                armed = false
                current = CashLobbySelectionStatus(CashLobbySelectionPhase.SCAN_EXHAUSTED,
                    "Поиск завершён: ${pageTracker.distinctTablesSeen()} разных столов, " +
                        "${pageTracker.swipesSent} свайпов, нет подтверждённых доступных строк; открой Кэш-Игры и проверь OCR")
                return
            }
            pageBeforeSwipe = pageTracker.pageSignature(lobby.visibleRows)
            submitNavigation(context, OneWinCashLobbyNavAction.SWIPE_UP,
                lobby.sourcePackage, lobby.captureEpoch, lobby.windowGeneration,
                lobby.confirmedAtMs)
            return
        }
        if (CaptureObservationMode.isSpectator() ||
            OnDeviceLiveActionControl.guard.hasUnconfirmedAction() ||
            LocalPlayerCheckPilot.isActive() ||
            LiveGamePermissionGate.packageName() != lobby.sourcePackage ||
            FrameStore.captureEpoch != lobby.captureEpoch) return

        val ticket = OneWinCashLobbyEntryTicket(
            choice.table.stableKey(), lobby.sourcePackage, lobby.captureEpoch,
            lobby.windowGeneration, lobby.confirmedAtMs,
            choice.table.buyInOcrBox, choice.table.label,
            choice.permittedBuyInCapCents)
        pending = ticket
        current = CashLobbySelectionStatus(CashLobbySelectionPhase.RECOMMENDED,
            "Выбран стол ${choice.table.label}; рейтинг и допустимость проверены; вход один раз",
            choice)
        val service = LiveForegroundProbe.activeService()
        if (service == null) {
            pending = null
            current = CashLobbySelectionStatus(CashLobbySelectionPhase.REJECTED,
                "Служба Accessibility не подключена", choice)
            return
        }
        service.offerOneWinCashLobbyEntry(ticket) { submission ->
            synchronized(this) {
                if (pending != ticket || !armed) return@synchronized
                pending = null
                if (submission == CashLobbyEntrySubmission.NOT_DISPATCHED) {
                    undispatchedTableNames.add(ticket.tableName.trim().lowercase())
                    nextEntryAfterMs = SystemClock.elapsedRealtime()
                    awaitingRowSinceMs = null
                    val reason = "Android не отправил жест входа в ${choice.table.label}; нужен свежий кадр лобби"
                    OnDeviceAnalysisReport.event(context, "lobby", reason)
                    current = CashLobbySelectionStatus(CashLobbySelectionPhase.WAITING_LOBBY, reason)
                    return@synchronized
                }
                dispatched = true
                armed = false
                val accepted = submission == CashLobbyEntrySubmission.SUBMITTED
                val seatingStarted = accepted && OnDeviceOneWinPreSeatScanner.start(
                    context, chooseSeat = true, expectedTable = choice.table)
                pendingAutoContinuation = seatingStarted
                current = CashLobbySelectionStatus(
                    if (seatingStarted) CashLobbySelectionPhase.ENTRY_SUBMITTED
                    else CashLobbySelectionPhase.REJECTED,
                    when {
                        seatingStarted -> "Открываем ${choice.table.label}; ищем свободное место"
                        accepted -> "Стол открыт, но проверку посадки запустить не удалось"
                        else -> "Android отклонил вход в стол; повторного касания нет"
                    },
                    choice)
            }
        }
    }
}
