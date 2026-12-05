package com.example.airemote

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import java.io.ByteArrayOutputStream

enum class OneWinPreSeatPhase {
    OFF, SEARCHING, VACANCIES_CONFIRMED, SEAT_TAP_PENDING,
    WAITING_BUYIN_AFTER_TAP, WAITING_BUYIN,
    BUYIN_RECHECK, BUYIN_VERIFIED, MIN_TAP_PENDING, WAITING_MIN_RECHECK,
    OK_TAP_PENDING, WAITING_SEATED_AFTER_OK, VERIFYING_SEATED, SEATED,
    CANCELLED, BLOCKED
}
data class OneWinPreSeatDiagnostic(
    val phase: OneWinPreSeatPhase,
    val description: String,
    val vacancies: List<OneWinVacantSeatMarker> = emptyList(),
    val buyIn: OneWinBuyInDialogReading? = null,
    val withinConfiguredLimits: Boolean = false,
    val selectedSlot: OneWinPreSeatSlot? = null,
    val gesture: OneWinSeatEntryGestureOutcome =
        OneWinSeatEntryGestureOutcome.NEVER_DISPATCHED
)

/**
 * Observes seating and supports a one-shot, explicitly armed seat and minimum buy-in.
 * Screens of other applications, STOP and an invalid capture reset evidence.
 */
object OnDeviceOneWinPreSeatScanner {
    private const val INTERVAL_MS = 1_500L
    private var session = 0L
    private var observedPackage = ""
    private var epoch = -1L
    private var inFlight = false
    private var lastRun = -INTERVAL_MS
    private val arrowAgreement = OneWinFreeSeatAgreement()
    private val buyInAgreement = OneWinBuyInAgreement()
    private var knownVacancies = emptyList<OneWinVacantSeatMarker>()
    private var armSeatEntry = false
    private var autoConfirmMinimum = false
    private var selectedTable: OneWinCashLobbyTable? = null
    private var minimumTapAttempted = false
    private var minimumTapCompletedAtMs = -1L
    private var okTapAttempted = false
    private var okTapCompletedAtMs: Long? = null
    private var pendingBuyInTap: OneWinBuyInTapTicket? = null
    private var lastBuyInTouchMs = -1L
    private var seatTapAttempted = false
    private var requestCounter = 0L
    private var pendingSeatTap: OneWinVacantSeatTapTicket? = null
    private var lastSeatTapObservationAtMs = 0L
    private var seatTapCompletedAtMs: Long? = null
    private var lastBuyInDialogFrameAtMs: Long? = null
    private var buyInNoTextFrames = 0
    private var buyInVerifiedOnce = false
    private var lastVerifiedBuyIn: OneWinBuyInDialogReading? = null
    private var confirmedSeatedWindow: Long? = null
    private var manuallySeated = false
    private val postBuyInHero = OneWinBottomHeroAfterBuyInAgreement()
    private var blindWaitCheckPending = false
    private var blindWaitClickSent = false
    private var blindWaitOff = false
    private var blindWaitFirstCheckAtMs: Long? = null
    @Volatile private var status = OneWinPreSeatDiagnostic(
        OneWinPreSeatPhase.OFF, "Диагностика посадки выключена")

    @Synchronized fun current(): OneWinPreSeatDiagnostic = status

    /** Only a fully completed seating proof can open post-seat profile study. */
    @Synchronized fun verifiedSeatedIn(origin: WindowOriginAssessment): Boolean =
        status.phase == OneWinPreSeatPhase.SEATED &&
            origin.safeForLocalDiagnostics &&
            origin.observedPackage == observedPackage &&
            origin.captureEpoch == epoch &&
            origin.windowGeneration == confirmedSeatedWindow &&
            FrameStore.captureEpoch == epoch &&
            FrameStore.isCapturing
    @Synchronized internal fun verifiedManualSeatedIn(origin: WindowOriginAssessment): Boolean =
        manuallySeated && verifiedSeatedIn(origin)

    /** Existing session only: do not start a seat or buy-in gesture here. */
    @Synchronized internal fun acceptManualSeat(
        context: Context, origin: WindowOriginAssessment, obs: AutonomousObservation,
        panel: OneWinRecordedUiSnapshot?, stack: Long?, now: Long
    ): Boolean {
        if (status.phase != OneWinPreSeatPhase.OFF || inFlight ||
            pendingSeatTap != null || pendingBuyInTap != null ||
            OperatorStopStore.isStopped(context) || CaptureObservationMode.isSpectator() ||
            !FrameStore.isCapturing || FrameStore.captureEpoch != obs.view.captureEpoch ||
            !LiveGamePermissionGate.permitsVirtualChipActions(obs.foregroundPackage,obs.view.captureEpoch) ||
            OnDeviceLiveActionControl.guard.hasUnconfirmedAction() ||
            !origin.safeForLocalDiagnostics ||
            origin.observedPackage != obs.foregroundPackage ||
            origin.captureEpoch != obs.view.captureEpoch ||
            origin.windowGeneration != obs.windowGeneration ||
            !ManualSeatedProof.matches(obs,panel,stack,now)) return false
        stop("Ручная посадка: новый подтверждённый контекст")
        observedPackage = obs.foregroundPackage
        epoch = obs.view.captureEpoch
        confirmedSeatedWindow = obs.windowGeneration
        manuallySeated = true
        status = OneWinPreSeatDiagnostic(OneWinPreSeatPhase.SEATED,
            "Ручная посадка подтверждена: карты HERO, стек и две согласованные панели хода")
        return true
    }

    @Synchronized fun verifiedSeatingSerial(origin: WindowOriginAssessment): Long? =
        session.takeIf { verifiedSeatedIn(origin) }
    @Synchronized fun active(): Boolean =
        status.phase !in setOf(OneWinPreSeatPhase.OFF, OneWinPreSeatPhase.CANCELLED,
            OneWinPreSeatPhase.BLOCKED, OneWinPreSeatPhase.SEATED)

    @Synchronized fun stop(reason: String = "Диагностика остановлена") {
        session++
        observedPackage = ""
        epoch = -1L
        inFlight = false
        lastRun = -INTERVAL_MS
        knownVacancies = emptyList()
        armSeatEntry = false
        autoConfirmMinimum = false
        selectedTable = null
        minimumTapAttempted = false
        minimumTapCompletedAtMs = -1L
        okTapAttempted = false
        okTapCompletedAtMs = null
        pendingBuyInTap = null
        pendingBuyInContext = null
        lastBuyInTouchMs = -1L
        seatTapAttempted = false
        pendingSeatTap = null
        lastSeatTapObservationAtMs = 0L
        seatTapCompletedAtMs = null
        lastBuyInDialogFrameAtMs = null
        buyInNoTextFrames = 0
        buyInVerifiedOnce = false
        lastVerifiedBuyIn = null
        confirmedSeatedWindow = null
        manuallySeated = false
        postBuyInHero.reset()
        blindWaitCheckPending = false
        blindWaitClickSent = false
        blindWaitOff = false
        blindWaitFirstCheckAtMs = null
        requestCounter++
        arrowAgreement.reset()
        buyInAgreement.reset()
        status = OneWinPreSeatDiagnostic(OneWinPreSeatPhase.OFF, reason)
    }

    @Synchronized fun start(context: Context, chooseSeat: Boolean = false,
                            expectedTable: OneWinCashLobbyTable? = null): Boolean {
        if (OperatorStopStore.isStopped(context) || !FrameStore.isCapturing ||
            CaptureObservationMode.isSpectator() ||
            !LiveGamePermissionGate.permitted() ||
            OnDeviceOneWinTableAutoExit.active() ||
            LocalPlayerCheckPilot.isActive() ||
            OnDeviceLiveActionControl.guard.hasUnconfirmedAction() ||
            OnDeviceAutonomousRuntime.status().state == AutoLoopState.WAITING_FOR_RESULT ||
            LiveGamePermissionGate.packageName().isNullOrBlank()) return false
        stop("Новый просмотр посадки")
        observedPackage = requireNotNull(LiveGamePermissionGate.packageName())
        epoch = FrameStore.captureEpoch
        armSeatEntry = chooseSeat
        autoConfirmMinimum = chooseSeat
        selectedTable = expectedTable
        status = OneWinPreSeatDiagnostic(OneWinPreSeatPhase.SEARCHING,
            "Ищем стрелки свободных мест по изображению и окно «Бай-Ин» по OCR")
        return true
    }

    /** OCR failures keep observing; a missing Android gesture callback does NOT. */
    @Synchronized fun onCaptureTick(context: Context, nowMs: Long) {
        if (!active()) return
        if (!FrameStore.isCapturing || OperatorStopStore.isStopped(context) ||
            !LiveGamePermissionGate.permitted() ||
            FrameStore.captureEpoch != epoch ||
            LiveGamePermissionGate.packageName() != observedPackage) {
            stop("Захват/разрешение изменены; посадка сброшена")
            return
        }
        if (pendingBuyInTap != null && nowMs >= lastBuyInTouchMs &&
            nowMs - lastBuyInTouchMs > 12_000L) {
            pendingBuyInTap = null
            status = status.copy(phase = OneWinPreSeatPhase.BLOCKED,
                description = "Не получено подтверждение жеста бай-ина от Android; " +
                    "касание больше не повторяем")
        }
        if (pendingSeatTap != null &&
            nowMs >= lastSeatTapObservationAtMs &&
            nowMs - lastSeatTapObservationAtMs > 12_000L) {
            pendingSeatTap = null
            status = status.copy(phase = OneWinPreSeatPhase.BLOCKED,
                description = "Android не подтвердил касание за 12 секунд; " +
                    "повторного нажатия не выполняем",
                gesture = OneWinSeatEntryGestureOutcome.REJECTED_BY_ANDROID)
        }
        val seatCompleted = seatTapCompletedAtMs
        if (status.phase == OneWinPreSeatPhase.WAITING_BUYIN_AFTER_TAP &&
            seatCompleted != null && nowMs - seatCompleted >= 25_000L) {
            status = status.copy(phase = OneWinPreSeatPhase.BLOCKED,
                description = "После касания места окно «Бай-Ин» не появилось за 25 секунд. " +
                    "Касание не повторено.")
        }
    }

    /**
     * Operator explicitly arms ONE non-money seat-arrow tap. It can also be
     * armed when the user starts the existing automatic lobby-table search.
     */
    @Synchronized fun armSeatNavigation(context: Context): Boolean {
        if (status.phase == OneWinPreSeatPhase.SEATED) return false
        if (!active()) return start(context, chooseSeat = true)
        if (seatTapAttempted || pendingSeatTap != null ||
            status.phase !in setOf(OneWinPreSeatPhase.SEARCHING,
                OneWinPreSeatPhase.VACANCIES_CONFIRMED) ||
            OperatorStopStore.isStopped(context) ||
            !FrameStore.isCapturing || CaptureObservationMode.isSpectator() ||
            !LiveGamePermissionGate.permitted()) return false
        armSeatEntry = true
        autoConfirmMinimum = true
        status = status.copy(description =
            "Однократный выбор стрелки включён; ожидаем два новых совпадающих кадра")
        arrowAgreement.reset()
        knownVacancies = emptyList()
        return true
    }

    /**
     * One-step legacy-safe opt-in for a manually opened dialog; no seat
     * gesture required. Only the current active session and previously
     * unconfirmed buy-in qualify; no repeat OK after a submitted click.
     */
    @Synchronized fun armMinimumBuyIn(context: Context): Boolean {
        if (!active() || okTapAttempted || pendingBuyInTap != null ||
            OperatorStopStore.isStopped(context) || !FrameStore.isCapturing ||
            CaptureObservationMode.isSpectator() ||
            !LiveGamePermissionGate.permitted() ||
            status.phase !in setOf(OneWinPreSeatPhase.WAITING_BUYIN,
                OneWinPreSeatPhase.BUYIN_RECHECK,
                OneWinPreSeatPhase.BUYIN_VERIFIED,
                OneWinPreSeatPhase.WAITING_MIN_RECHECK)) return false
        autoConfirmMinimum = true
        buyInAgreement.reset()
        status = status.copy(description = "Авто-минимум включён; " +
            "ждём два новых совпадающих чтения суммы перед кнопкой «ОК»")
        return true
    }

    @Synchronized fun buyInTicketMatches(ticket: OneWinBuyInTapTicket,
                                          nowMs: Long): Boolean {
        if (pendingBuyInTap != ticket ||
            ticket.sourcePackage != observedPackage ||
            ticket.captureEpoch != epoch ||
            ticket.captureEpoch != FrameStore.captureEpoch ||
            ticket.windowGeneration != FrameStore.windowOrigin?.windowGeneration ||
            !FrameStore.isCapturing ||
            nowMs < ticket.observedAtMs ||
            nowMs - ticket.observedAtMs > 1_100L ||
            ticket.observedAtMs < ticket.capturedAtMs ||
            ticket.observedAtMs - ticket.capturedAtMs > 4_000L) return false
        val limits = OneWinCashLobbyLimitsStore.read(
            pendingBuyInContext ?: return false)
        val decision = OneWinMinimumBuyInPolicy.evaluate(ticket.expected, limits,
            ticket.purpose == OneWinBuyInTapPurpose.CONFIRM_OK &&
                minimumTapAttempted, selectedTable)
        return when (ticket.purpose) {
            OneWinBuyInTapPurpose.CHOOSE_MIN ->
                status.phase == OneWinPreSeatPhase.MIN_TAP_PENDING &&
                    minimumTapAttempted &&
                    ticket.expected.minimumCents == ticket.minimumCents &&
                    ticket.target == ticket.expected.minButtonBox &&
                    decision.step == OneWinMinBuyInStep.PRESS_MIN
            OneWinBuyInTapPurpose.CONFIRM_OK ->
                status.phase == OneWinPreSeatPhase.OK_TAP_PENDING &&
                    LiveGamePermissionGate.permitsVirtualChipActions(ticket.sourcePackage, ticket.captureEpoch) &&
                    okTapAttempted &&
                    ticket.target == ticket.expected.okBox &&
                    ticket.expected.inputCents == ticket.minimumCents &&
                    ticket.expected.debitCents == ticket.minimumCents &&
                    decision.step == OneWinMinBuyInStep.PRESS_OK
        }
    }

    private var pendingBuyInContext: Context? = null

    private fun submitBuyInTap(context: Context, ticket: OneWinBuyInTapTicket) {
        val service = LiveForegroundProbe.activeService()
        if (service == null) {
            pendingBuyInTap = null
            status = status.copy(phase = OneWinPreSeatPhase.BLOCKED,
                description = "Accessibility не подключён; бай-ин не подтверждён")
            return
        }
        pendingBuyInContext = context.applicationContext
        service.offerOneWinBuyInNavigation(ticket) { completed ->
            synchronized(this) {
                if (pendingBuyInTap != ticket) return@synchronized
                pendingBuyInTap = null
                if (!completed) {
                    status = status.copy(
                        phase = OneWinPreSeatPhase.BLOCKED,
                        description = "Жест бай-ина отменён Android; нет повтора")
                    return@synchronized
                }
                if (ticket.purpose == OneWinBuyInTapPurpose.CHOOSE_MIN) {
                    minimumTapCompletedAtMs = android.os.SystemClock.elapsedRealtime()
                    buyInAgreement.reset()
                    if (status.phase == OneWinPreSeatPhase.MIN_TAP_PENDING)
                        status = status.copy(phase = OneWinPreSeatPhase.WAITING_MIN_RECHECK,
                            description = "Нажали «Мин»; проверяем новое значение и списание")
                } else {
                    okTapCompletedAtMs = SystemClock.elapsedRealtime()
                    if (status.phase == OneWinPreSeatPhase.OK_TAP_PENDING)
                        status = status.copy(phase = OneWinPreSeatPhase.WAITING_SEATED_AFTER_OK,
                            description = "Android завершил нажатие «ОК»; " +
                                "ожидаем две проверки посадки HERO")
                }
            }
        }
    }

    private fun dispatchMinimumBuyInDecision(
        context: Context, nowMs: Long,
        ticket: OcrFrameTicket, frameWidth: Int, frameHeight: Int,
        approved: OneWinBuyInDialogReading, decision: OneWinMinBuyInDecision
    ) {
        val target = decision.target ?: return
        val amount = decision.amountCents ?: return
        if (!autoConfirmMinimum || pendingBuyInTap != null || okTapAttempted ||
            status.phase == OneWinPreSeatPhase.BLOCKED) return
        if (decision.step == OneWinMinBuyInStep.PRESS_MIN && minimumTapAttempted)
            return
        if (decision.step !in setOf(OneWinMinBuyInStep.PRESS_MIN,
                OneWinMinBuyInStep.PRESS_OK)) return
        requestCounter++
        val purpose = if (decision.step == OneWinMinBuyInStep.PRESS_MIN)
            OneWinBuyInTapPurpose.CHOOSE_MIN else OneWinBuyInTapPurpose.CONFIRM_OK
        val click = OneWinBuyInTapTicket(requestCounter, purpose,
            ticket.sourcePackage, ticket.captureEpoch, ticket.windowGeneration,
            ticket.frameSequence, nowMs, ticket.capturedAtMs, frameWidth,
            frameHeight, amount, target, approved)
        pendingBuyInTap = click
        lastBuyInTouchMs = nowMs
        if (purpose == OneWinBuyInTapPurpose.CHOOSE_MIN) {
            minimumTapAttempted = true
            status = status.copy(phase = OneWinPreSeatPhase.MIN_TAP_PENDING,
                description = "Выбираем минимальный бай-ин " + (amount / 100.0))
        } else {
            okTapAttempted = true
            status = status.copy(phase = OneWinPreSeatPhase.OK_TAP_PENDING,
                description = "Однократно подтверждаем минимальный бай-ин " +
                    (amount / 100.0))
        }
        submitBuyInTap(context, click)
    }

    @Synchronized fun seatTicketMatches(ticket: OneWinVacantSeatTapTicket,
                                        nowMs: Long): Boolean =
        pendingSeatTap == ticket && seatTapAttempted &&
            status.phase == OneWinPreSeatPhase.SEAT_TAP_PENDING &&
            ticket.sourcePackage == observedPackage &&
            ticket.captureEpoch == epoch && ticket.captureEpoch == FrameStore.captureEpoch &&
            ticket.windowGeneration == FrameStore.windowOrigin?.windowGeneration &&
            ticket.selected.slot == OneWinVacantSeatGeometry.slotFor(ticket.selected.marker) &&
            nowMs >= ticket.observedAtMs &&
            nowMs - ticket.observedAtMs <= 1_100L

    private fun sendSeatTap(context: Context, ticket: OneWinVacantSeatTapTicket) {
        val service = LiveForegroundProbe.activeService()
        if (service == null) {
            pendingSeatTap = null
            status = status.copy(phase = OneWinPreSeatPhase.BLOCKED,
                description = "Нет службы Android Accessibility, касаний не было",
                gesture = OneWinSeatEntryGestureOutcome.REJECTED_BY_ANDROID)
            return
        }
        service.offerOneWinVacantSeatEntry(ticket) { submitted ->
            synchronized(this) {
                if (pendingSeatTap != ticket) return@synchronized
                pendingSeatTap = null
                if (submitted) {
                    seatTapCompletedAtMs = SystemClock.elapsedRealtime()
                    status = status.copy(
                        phase = OneWinPreSeatPhase.WAITING_BUYIN_AFTER_TAP,
                        description = "Касание свободного места выполнено; " +
                            "ищем «Бай-Ин» на новых кадрах",
                        gesture = OneWinSeatEntryGestureOutcome.ACCEPTED_BY_ANDROID)
                } else status = status.copy(
                    phase = OneWinPreSeatPhase.BLOCKED,
                    description = "Android отклонил касание; " +
                        "повторная отправка запрещена",
                    gesture = OneWinSeatEntryGestureOutcome.REJECTED_BY_ANDROID)
            }
        }
    }

    /**
     * The game's post-seat checkbox can be visible while waiting for cards.
     * Inspect it after the verified buy-in closes so waiting for BB cannot
     * deadlock the transition that needs two reads of the player's cards.
     */
    private fun checkWaitBigBlind(ticket: OcrFrameTicket, now: Long): Boolean {
        val okAt = okTapCompletedAtMs ?: return false
        if (blindWaitOff || ticket.capturedAtMs <= okAt ||
            !LiveGamePermissionGate.permitsVirtualChipActions(ticket.sourcePackage, ticket.captureEpoch))
            return false
        val first = blindWaitFirstCheckAtMs ?: now.also { blindWaitFirstCheckAtMs = it }
        if (now - first >= 8_000L) return false
        if (!blindWaitCheckPending) {
            val service = LiveForegroundProbe.activeService() ?: return false
            val generation = session
            blindWaitCheckPending = true
            service.checkOneWinWaitBigBlind(ticket, allowClick = !blindWaitClickSent) { result ->
                synchronized(this) {
                    if (session != generation) return@synchronized
                    blindWaitCheckPending = false
                    when (result) {
                        OneWinWaitBigBlindResult.CLICK_SENT -> blindWaitClickSent = true
                        OneWinWaitBigBlindResult.ALREADY_OFF -> blindWaitOff = true
                        else -> Unit
                    }
                }
            }
        }
        return true
    }

    @Synchronized internal fun mayDisableWaitBigBlind(ticket: OcrFrameTicket): Boolean =
        active() && blindWaitCheckPending && !blindWaitClickSent &&
            pendingBuyInTap == null && buyInVerifiedOnce &&
            ticket.capturedAtMs > (okTapCompletedAtMs ?: Long.MAX_VALUE) &&
            ticket.capturedAtMs > (lastBuyInDialogFrameAtMs ?: Long.MAX_VALUE) &&
            ticket.sourcePackage == observedPackage && ticket.captureEpoch == epoch

    fun offer(context: Context, frame: Bitmap, origin: WindowOriginAssessment,
              capturedAt: Long, tableLike: Boolean,
              rootStillSame: () -> Boolean) {
        val ticket: OcrFrameTicket
        val generation: Long
        synchronized(this) {
            if (!active() || inFlight || capturedAt - lastRun < INTERVAL_MS ||
                OperatorStopStore.isStopped(context) ||
                !origin.safeForLocalDiagnostics ||
                origin.observedPackage != observedPackage ||
                origin.captureEpoch != epoch ||
                origin.windowGeneration == null) return
            generation = session
            inFlight = true
            lastRun = capturedAt
            ticket = OcrFrameTicket(epoch, origin.localFrameSequence,
                capturedAt, observedPackage, origin.windowGeneration)
        }
        val originalFrameWidth = frame.width
        val originalFrameHeight = frame.height
        // Tie lower-hole-card proof to THIS captured frame before the
        // asynchronous Cyrillic OCR worker starts. Reading FrameStore
        // inside a delayed OCR callback would mix different frames.
        val cardAtCapture = FrameStore.confirmedCards?.takeIf {
            it.captureEpoch == ticket.captureEpoch &&
                ticket.capturedAtMs >= it.capturedAtMs &&
                ticket.capturedAtMs - it.capturedAtMs <= 1_500L
        }
        // The pixels are copied on the capture worker before its Bitmap is recycled.
        var scaled: Bitmap? = null
        val evidence = runCatching {
            val targetH = (frame.height.toLong() * 354 / frame.width).toInt()
            scaled = Bitmap.createScaledBitmap(frame, 354, targetH, true)
            val pixels = IntArray(354 * targetH)
            requireNotNull(scaled).getPixels(pixels, 0, 354, 0, 0, 354, targetH)
            val candidates = if (tableLike)
                OneWinFreeSeatArrowDetector.detect(pixels, 354, targetH)
                    .filter { OneWinVacantSeatGeometry.slotFor(it) != null }
                else emptyList()
            val jpeg = ByteArrayOutputStream().use { out ->
                check(frame.compress(Bitmap.CompressFormat.JPEG, 86, out))
                out.toByteArray()
            }
            candidates to jpeg
        }.getOrNull()
        if (scaled != null && scaled !== frame) scaled?.recycle()
        if (evidence == null) {
            synchronized(this) {
                if (generation == session) {
                    inFlight = false
                    status = status.copy(description =
                        "Ошибка чтения кадра, проверим снова без касаний")
                }
            }
            return
        }

        // Only a verified table-like surface can contribute a seat vote.
        // Two distinct frames must agree; no BUY-IN modal or lobby counts.
        synchronized(this) {
            if (generation == session && !OperatorStopStore.isStopped(context) &&
                status.phase in setOf(OneWinPreSeatPhase.SEARCHING,
                    OneWinPreSeatPhase.VACANCIES_CONFIRMED)) {
                val stable = arrowAgreement.observe(ticket, evidence.first)
                val choice = OneWinVacantSeatGeometry.choose(stable)
                val table = selectedTable
                val limits = OneWinCashLobbyLimitsStore.read(context)
                val vacancies = stable.mapNotNull { OneWinVacantSeatGeometry.slotFor(it) }
                    .distinct().size
                val tooFewPlayers = table != null && limits != null &&
                    OneWinCashLobbySelector.tooFewPlayers(table.totalSeats, vacancies, limits)
                if (choice != null && tooFewPlayers) {
                    knownVacancies = stable
                    status = OneWinPreSeatDiagnostic(OneWinPreSeatPhase.SEARCHING,
                        "В открытом столе слишком мало игроков. Ждём заполнения, место не нажимаем",
                        stable)
                } else if (choice != null) {
                    knownVacancies = stable
                    status = OneWinPreSeatDiagnostic(
                        OneWinPreSeatPhase.VACANCIES_CONFIRMED,
                        "Подтверждено свободных мест: " + stable.size +
                            if (armSeatEntry) "; выбрано место " + choice.slot
                                else "; ожидаем выбор оператора",
                        stable, selectedSlot = choice.slot)
                    if (armSeatEntry && !seatTapAttempted &&
                        !OnDeviceLiveActionControl.guard.hasUnconfirmedAction() &&
                        !LocalPlayerCheckPilot.isActive() &&
                        OnDeviceAutonomousRuntime.status().state !=
                            AutoLoopState.WAITING_FOR_RESULT) {
                        requestCounter++
                        val click = OneWinVacantSeatTapTicket(
                            requestCounter, observedPackage, epoch,
                            requireNotNull(origin.windowGeneration),
                            ticket.frameSequence, ticket.capturedAtMs,
                            frame.width, frame.height, choice)
                        seatTapAttempted = true
                        pendingSeatTap = click
                        lastSeatTapObservationAtMs = capturedAt
                        status = status.copy(
                            phase = OneWinPreSeatPhase.SEAT_TAP_PENDING,
                            description = "Выбрана проверенная стрелка " +
                                choice.slot + "; касание однократное",
                            gesture = OneWinSeatEntryGestureOutcome.REQUESTED)
                        sendSeatTap(context, click)
                    }
                } else {
                    knownVacancies = emptyList()
                    if (status.phase != OneWinPreSeatPhase.VACANCIES_CONFIRMED ||
                        evidence.first.isEmpty()) {
                        status = OneWinPreSeatDiagnostic(OneWinPreSeatPhase.SEARCHING,
                            "Стрелки не подтверждены двумя кадрами; продолжаем чтение")
                    }
                }
            }
        }
        OnDeviceCashLobbyTextRecognition.inspectStructured(context,
            evidence.second) { outcome ->
            val now = SystemClock.elapsedRealtime()
            synchronized(this) {
                if (generation != session) return@inspectStructured
                inFlight = false
                // A delayed OCR callback must not revive a STOP, BLOCKED
                // or already-confirmed SEATED session.
                if (!active()) return@inspectStructured
                if (OperatorStopStore.isStopped(context) || !FrameStore.isCapturing ||
                    !rootStillSame() || now - capturedAt !in 0L..6_000L) {
                    knownVacancies = emptyList()
                    arrowAgreement.reset()
                    buyInAgreement.reset()
                    postBuyInHero.reset()
                    status = status.copy(description =
                        "Окно / захват не подтверждены; требуется новый кадр")
                    return@inspectStructured
                }
                val seatCompleted = seatTapCompletedAtMs
                if (pendingSeatTap != null ||
                    (seatCompleted != null && ticket.capturedAtMs <= seatCompleted)) {
                    return@inspectStructured
                }
                val lines = outcome.getOrNull()?.lines
                if (lines == null) {
                    // A missing OCR result is not proof that the buy-in
                    // dialog closed, nor evidence of a seated hero.
                    postBuyInHero.reset()
                    status = status.copy(description =
                        "OCR не распознал окно, повторно проверяем экран без нажатий")
                    return@inspectStructured
                }
                // Do not let OCR of a transition frame overwrite the
                // action-specific PENDING phase while Android is still
                // deciding whether the gesture was delivered.
                if (pendingBuyInTap != null) {
                    status = status.copy(description =
                        "Ожидаем подтверждение касания Android; новые жесты запрещены")
                    return@inspectStructured
                }
                val reading = OneWinBuyInDialogParser.read(lines)
                if (reading.status == OneWinBuyInReadingStatus.NOT_DIALOG) {
                    buyInAgreement.reset()
                    if (buyInVerifiedOnce &&
                        (!autoConfirmMinimum || (okTapAttempted && okTapCompletedAtMs != null))) {
                        // A completed minimum buy-in must now be followed
                        // by current, independently recognized bottom cards.
                        // Closing with X will never satisfy this requirement.
                        val cards = cardAtCapture
                        val evidence = cards?.let {
                            OneWinHeroAfterBuyInFrame(
                                ticket.sourcePackage, ticket.captureEpoch,
                                ticket.windowGeneration, ticket.frameSequence,
                                ticket.capturedAtMs, it.captureEpoch,
                                it.capturedAtMs, it.hole)
                        }
                        val seated = postBuyInHero.observe(evidence, now,
                            buyInPreviouslyVerified = true,
                            dialogStillVisible = false,
                            afterBuyInCompletedAtMs = listOfNotNull(
                                okTapCompletedAtMs, lastBuyInDialogFrameAtMs).maxOrNull())
                        val checkingBlindWait = tableLike && checkWaitBigBlind(ticket, now)
                        val seatingComplete = seated && !checkingBlindWait
                        if (seatingComplete) confirmedSeatedWindow = ticket.windowGeneration
                        status = status.copy(
                            phase = if (seatingComplete) OneWinPreSeatPhase.SEATED
                                else OneWinPreSeatPhase.VERIFYING_SEATED,
                            description = when {
                                seatingComplete && blindWaitOff ->
                                    "Посадка подтверждена. «Дождаться ББ» выключено."
                                seatingComplete && blindWaitFirstCheckAtMs != null ->
                                    "Посадка подтверждена. Состояние «Дождаться ББ» не подтверждено."
                                seatingComplete -> "Посадка подтверждена по свежим картам."
                                checkingBlindWait -> "Проверяем «Дождаться ББ» и свежие карты."
                                else -> "Окно бай-ина закрыто; ожидаем подтверждение своих карт."
                            },
                            vacancies = emptyList(),
                            buyIn = lastVerifiedBuyIn)
                    } else if (status.phase in setOf(
                            OneWinPreSeatPhase.WAITING_BUYIN_AFTER_TAP,
                            OneWinPreSeatPhase.WAITING_BUYIN,
                            OneWinPreSeatPhase.BUYIN_RECHECK)) {
                        buyInNoTextFrames++
                        status = status.copy(
                            description = "Бай-ин ещё не виден; повторно читаем экран, " +
                                "проверка №" + buyInNoTextFrames +
                                "; место повторно не нажимаем")
                    }
                    return@inspectStructured
                }
                lastBuyInDialogFrameAtMs = ticket.capturedAtMs
                if (reading.status == OneWinBuyInReadingStatus.INCOMPLETE) {
                    buyInAgreement.reset()
                    postBuyInHero.reset()
                    if (okTapAttempted) {
                        // The dialog can animate/vanish after OS OK.
                        // A partially visible transition is NOT a new
                        // unapproved buy-in or permission to tap again.
                        status = status.copy(description =
                            "После «ОК» окно распознаётся частично; " +
                                "ожидаем подтверждение посадки")
                        return@inspectStructured
                    }
                    val verified = lastVerifiedBuyIn
                    if (!autoConfirmMinimum && buyInVerifiedOnce && verified != null &&
                        reading.compatibleWithVerifiedAmounts(verified)) {
                        status = status.copy(description =
                            "Окно бай-ина распознано частично. Проверяем закрытие окна и свежие карты.")
                        return@inspectStructured
                    }
                    buyInVerifiedOnce = false
                    lastVerifiedBuyIn = null
                    status = status.copy(
                        phase = OneWinPreSeatPhase.BUYIN_RECHECK,
                        description = reading.reason + "; повторно читаем окно",
                        buyIn = reading, withinConfiguredLimits = false)
                    return@inspectStructured
                }
                if (okTapAttempted) {
                    // Even if 'OK' did not dismiss the dialog, NEVER send
                    // another confirmation. Wait for fresh post-seat evidence
                    // or operator STOP/inspection.
                    status = status.copy(
                        description = "Минимальный бай-ин уже подтверждали. " +
                            "Повторного «ОК» нет; ждём закрытия окна и HERO.")
                    return@inspectStructured
                }
                // An OCR worker may return a frame acquired before the
                // Min tap completed. Those pixels are never eligible to
                // authorize the next OK tap, even if text accidentally agrees.
                if (minimumTapCompletedAtMs >= 0L &&
                    ticket.capturedAtMs <= minimumTapCompletedAtMs) {
                    buyInAgreement.reset()
                    status = status.copy(
                        phase = OneWinPreSeatPhase.WAITING_MIN_RECHECK,
                        description = "Проверяем «Мин» только на новых кадрах")
                    return@inspectStructured
                }
                // Never dispatch a second gesture from a still-pending one.
                if (pendingBuyInTap != null) {
                    status = status.copy(description =
                        "Ожидается подтверждение жеста Android; не нажимаем повторно")
                    return@inspectStructured
                }
                val agreed = buyInAgreement.observe(ticket, reading)
                val limits = OneWinCashLobbyLimitsStore.read(context)
                if (agreed != null) {
                    buyInVerifiedOnce = agreed.withinLimits(limits)
                    lastVerifiedBuyIn = if (buyInVerifiedOnce) agreed else null
                    postBuyInHero.reset()
                }
                val previous = status
                status = if (agreed != null)
                    OneWinPreSeatDiagnostic(OneWinPreSeatPhase.BUYIN_VERIFIED,
                        if (agreed.withinLimits(limits))
                            "Бай-ин распознан и укладывается в сохранённые лимиты. " +
                                if (autoConfirmMinimum) "Проверяем автоматическое подтверждение"
                                else "Ожидается подтверждение бай-ина оператором"
                        else "Бай-ин распознан, но не подтверждён лимитами. ОК запрещён",
                        knownVacancies, agreed, agreed.withinLimits(limits),
                        previous.selectedSlot, previous.gesture)
                else OneWinPreSeatDiagnostic(
                    if (minimumTapAttempted) OneWinPreSeatPhase.WAITING_MIN_RECHECK
                        else OneWinPreSeatPhase.WAITING_BUYIN,
                    "Первое чтение бай-ина, ожидаем второй независимый кадр",
                    knownVacancies, reading, false,
                    previous.selectedSlot, previous.gesture)

                // Minimal buy-in, NEVER "max" or an automatic rebuy.
                // Two identical OCR frames are required before each touch.
                if (agreed != null && autoConfirmMinimum && !okTapAttempted &&
                    !OperatorStopStore.isStopped(context) &&
                    !CaptureObservationMode.isSpectator() &&
                    LiveGamePermissionGate.permitted() &&
                    FrameStore.captureEpoch == ticket.captureEpoch &&
                    OnDeviceAutonomousRuntime.status().state !=
                        AutoLoopState.WAITING_FOR_RESULT &&
                    !OnDeviceLiveActionControl.guard.hasUnconfirmedAction() &&
                    !LocalPlayerCheckPilot.isActive()) {
                    val decision = OneWinMinimumBuyInPolicy.evaluate(
                        agreed, limits, minimumTapAttempted, selectedTable)
                    OnDeviceAnalysisReport.event(context,"buyin",decision.explanation)
                    when (decision.step) {
                        OneWinMinBuyInStep.PRESS_OK -> {
                            if (LiveGamePermissionGate.permitsVirtualChipActions(
                                    ticket.sourcePackage, ticket.captureEpoch)) {
                                dispatchMinimumBuyInDecision(context, now, ticket,
                                    originalFrameWidth, originalFrameHeight, agreed, decision)
                            } else {
                                autoConfirmMinimum = false
                                status = status.copy(description =
                                    "Минимум проверен; разрешение виртуальной сессии не связано с текущим захватом.")
                            }
                        }
                        OneWinMinBuyInStep.PRESS_MIN ->
                            dispatchMinimumBuyInDecision(context, now, ticket,
                                originalFrameWidth, originalFrameHeight,
                                agreed, decision)
                        OneWinMinBuyInStep.RECHECK_OCR ->
                            status = status.copy(description =
                                "Не подтверждён минимальный бай-ин: " +
                                    decision.explanation + "; повторно читаем окно")
                    }
                }
            }
        }
    }
}
