package com.example.airemote

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.ViewGroup
import android.view.Gravity
import android.view.WindowInsets
import android.widget.*

/** Phone-only operator console: read-only screen signal, local OCR and persistent STOP. */
class MainActivity : Activity() {
    private val projectionRequest = 501
    private val guidedProjectionRequest = 509
    private val guidedAccessibilityRequest = 510
    private data class LaunchTarget(val label: String, val pkg: String, val intent: Intent)
    private enum class LaunchStep { ACCESSIBILITY, STOPPING_CAPTURE, CONSENT, STARTING_CAPTURE }
    private data class GuidedLaunch(val target: LaunchTarget, val step: LaunchStep,
                                    val deadline: Long = 0, val stopRevision: Long = 0)
    private var guidedLaunch: GuidedLaunch? = null
    private var recoveryTarget: LaunchTarget? = null
    private var recoveryDialog: AlertDialog? = null
    private val ocrConsensus = OcrDiagnosticConsensus()
    private val identityGuard = TableHandIdentityGuard()
    private val notificationRequest = 502
    private val diagnosticsExportRequest = 508
    private val layoutImportRequest = 504
    private val spectatorExportRequest = 505
    private val engineeringExportRequest = 506
    private val playerEngineeringExportRequest = 507
    private lateinit var cloudStatus: TextView
    private lateinit var snowdenCore: SnowdenCoreView
    private val cloudControls = mutableListOf<Button>()
    private val cloudHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var wasAuthorizing = false
    private val cloudUiTick = object : Runnable {
        override fun run() {
            advanceGuidedLaunch()
            OnDeviceAnalysisReport.sample(this@MainActivity)
            if (recoveryDialog == null && guidedLaunch == null && !FrameStore.isCapturing &&
                OnDeviceCaptureLifecycle.gate.mayRequestNewCapture() &&
                !OperatorStopStore.isStopped(this@MainActivity)) {
                CaptureEndNotice.pendingRecovery(this@MainActivity)?.let { reason ->
                    val stopRevision = OperatorStopStore.revision()
                    val target = recoveryTarget
                    recoveryDialog = AlertDialog.Builder(this@MainActivity)
                        .setTitle("Захват прерван")
                        .setMessage(if (target == null)
                            "$reason. Подтверди новый захват Android."
                        else "$reason. Подтверди новый захват Android для ${target.label}.")
                        .setNegativeButton("Не сейчас") { _, _ -> CaptureEndNotice.acknowledgeRecovery(this@MainActivity) }
                        .setPositiveButton("Восстановить") { _, _ ->
                            if (guidedLaunch != null || FrameStore.isCapturing ||
                                OperatorStopStore.isStopped(this@MainActivity) ||
                                stopRevision != OperatorStopStore.revision()) return@setPositiveButton
                            CaptureEndNotice.acknowledgeRecovery(this@MainActivity)
                            if (target != null && LiveForegroundProbe.connected()) prepareGuidedCapture(target)
                            else if (target != null) chooseLaunchTarget()
                            else {
                                LiveGamePermissionGate.revoke()
                                requestCapture()
                            }
                        }
                        .setOnCancelListener { CaptureEndNotice.acknowledgeRecovery(this@MainActivity) }
                        .create().also { dialog ->
                            dialog.setOnDismissListener { recoveryDialog = null }
                            dialog.show()
                        }
                }
            }
            val authorizing = ChatGptCloudBridge.isAuthorizing()
            cloudControls.forEach { it.isEnabled = !ChatGptCloudBridge.isBusy() }
            if (::cloudStatus.isInitialized && (authorizing || wasAuthorizing))
                cloudStatus.text = ChatGptCloudBridge.statusDetail(this@MainActivity)
            if (::status.isInitialized && status.text.toString().startsWith("Захват запускается")) {
                status.text = if (FrameStore.isCapturing)
                    "Захват активен. Изображений: ${FrameStore.receivedImages}. ${FrameStore.captureError}"
                else if (FrameStore.captureError.isNotBlank())
                    "Захват не запущен: ${FrameStore.captureError}"
                else status.text
            }
            if (::preview.isInitialized && OperatorStopStore.isStopped(this@MainActivity))
                preview.setImageDrawable(null)
            if (::operatorLiveText.isInitialized && operatorLiveText.isShown) {
                val live = OnDeviceOperatorLiveTrace.snapshot(this@MainActivity, 8)
                val currentCards = FrameStore.cardConsensus.current(SystemClock.elapsedRealtime())
                    ?.takeIf { FrameStore.isCapturing && it.captureEpoch == FrameStore.captureEpoch &&
                        !CaptureObservationMode.isSpectator() &&
                        !OperatorStopStore.isStopped(this@MainActivity) }
                val cardsLine = if (currentCards == null) "Карты: ждём подтверждения"
                    else "Карты: " + currentCards.hole.joinToString(" ", transform = VisibleCardOverlayText::readable) +
                        " · Стол: " + (currentCards.community.takeIf { it.isNotEmpty() }
                            ?.joinToString(" ", transform = VisibleCardOverlayText::readable) ?: "—")
                val overview = live.overview + "\n" + cardsLine
                if (operatorOverview.text != overview) operatorOverview.text = overview
                val message = live.recent.joinToString("\n\n")
                    .ifBlank { "События ещё не записаны." }
                if (operatorLiveText.text.toString() != message)
                    operatorLiveText.text = message
            }
            if (::snowdenCore.isInitialized && snowdenCore.isShown) {
                val stopped = OperatorStopStore.isStopped(this@MainActivity)
                val modelReady = cloudStatus.text.contains("облачный ИИ разрешён")
                val ready = when {
                    FrameStore.isCapturing -> "Захват активен"
                    !stopped -> "STOP выключен · захват выключен"
                    modelReady -> "Можно начать учебную сессию"
                    else -> "Для учебной сессии подключите ChatGPT"
                }
                val details = ready + "\n" + OnDeviceSessionPermissionText.current(this@MainActivity) +
                    "\n" + CurrentGameStateText.seatingStatus()
                if (readiness.text != details) readiness.text = details
                snowdenCore.state = when {
                    OperatorStopStore.isStopped(this@MainActivity) -> SnowdenCoreView.State.STOPPED
                    ChatGptCloudBridge.isBusy() -> SnowdenCoreView.State.WORKING
                    cloudStatus.text.toString().contains("облачный ИИ разрешён") ->
                        SnowdenCoreView.State.READY
                    else -> SnowdenCoreView.State.OFFLINE
                }
            }
            wasAuthorizing = authorizing
            cloudHandler.postDelayed(this, 400)
        }
    }
    private lateinit var status: TextView
    private lateinit var operatorLiveText: TextView
    private lateinit var operatorOverview: TextView
    private lateinit var readiness: TextView
    private lateinit var journalStatistics: TextView
    private lateinit var journalChart: SnowdenTrainingChart
    private lateinit var result: TextView
    private lateinit var preview: ImageView
    private lateinit var qualitySpinner: Spinner
    private lateinit var arm: Button
    private lateinit var handStateText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        recoveryTarget = savedInstanceState?.getString("capture_recovery_package")
            ?.let { pkg -> captureLaunchTargets().singleOrNull { it.pkg == pkg } }
        AppVisibilityGate.onActivityVisible()
        // Persistent per-hand learning is local and available without Windows or cloud.
        OnDevicePostHandLearning.initialize(applicationContext)
        OnDeviceAutonomousRuntime.ensureGptOnlyStrategy()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // Android 15+/target 35 draw edge-to-edge: keep emergency STOP below status icons.
        root.setOnApplyWindowInsetsListener { view, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(bars.left + 12, bars.top + 8, bars.right + 12, bars.bottom + 8)
            } else {
                @Suppress("DEPRECATION")
                view.setPadding(12, insets.systemWindowInsetTop + 8, 12, insets.systemWindowInsetBottom + 8)
            }
            insets
        }
        // Permanent laboratory attribution at the top, immediately below system insets.
        // Keep it compact so the emergency STOP remains visible without scrolling.
        val laboratoryCaption = TextView(this).apply {
            text = "Разработано в лаборатории Сноудена"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(64, 73, 88))
            setPadding(0, 0, 0, 4)
        }
        root.addView(laboratoryCaption, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val stop = Button(this).apply {
            text = "СТОП — ПРЕКРАТИТЬ ВСЕ ДЕЙСТВИЯ"
            textSize = 18f
            setBackgroundColor(Color.rgb(160, 25, 25))
            setTextColor(Color.WHITE)
            setOnClickListener { emergencyStop() }
        }
        root.addView(stop, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        arm = Button(this).apply {
            text = "РАЗРЕШИТЬ НОВУЮ СЕССИЮ"
            setOnClickListener {
                if (OperatorStopStore.armFromOperator(this@MainActivity)) {
                    status.text = "Сессия разрешена. Для наблюдения нажмите «Начать захват»."
                    updateArmStatus()
                } else status.text = "Не удалось сохранить разрешение: STOP остаётся включён"
            }
        }
        // ARM is a recovery function. Keep it in Advanced settings, not on the main screen.
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12, 8, 12, 22)
        }
        val scroll = ScrollView(this).apply { addView(content) }
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        root.requestApplyInsets()
        // Only essential actions appear on the main screen; advanced tools are retained
        // without creating a forest of diagnostic buttons for the operator.
        val advanced = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = android.view.View.GONE
        }
        fun label(text: String) {
            val target = if (text.startsWith("AI Remote Control v")) content else advanced
            target.addView(TextView(this).apply { this.text = text; textSize = 16f })
        }
        fun button(text: String, action: () -> Unit) {
            val control = Button(this).apply { this.text = text; setOnClickListener { action() } }
            if (text == "ВОЙТИ ЧЕРЕЗ CHATGPT") cloudControls.add(control)
            advanced.addView(control)
        }
        advanced.addView(arm, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        label("AI Remote Control v${packageManager.getPackageInfo(packageName, 0).versionName} — Android + ChatGPT")
        label("ОБЛАЧНЫЙ ИИ / CHATGPT")
        label("Вход на официальном сайте OpenAI во вкладке приложения: пароль и 2FA не передаются приложению. " +
            "Разрешение ChatGPT на работу модели запрашивается отдельно. " +
            "Авторизация не даёт доступа к истории переписок и не разрешает игровых касаний.")
        cloudStatus = TextView(this).apply {
            textSize = 16f
            text = ChatGptCloudBridge.connectionLabel(this@MainActivity)
            content.addView(this)
        }
        button("ВОЙТИ ЧЕРЕЗ CHATGPT") {
            cloudStatus.text = "Запускается официальный вход в ChatGPT…"
            ChatGptCloudBridge.startSignIn(this@MainActivity) { message ->
                cloudStatus.text = message
            }
        }
        button("ВЫЙТИ ИЗ CHATGPT") {
            cloudStatus.text = "Отзываю сеанс…"
            ChatGptCloudBridge.signOut(this@MainActivity) { message ->
                runOnUiThread { cloudStatus.text = message }
            }
        }
        label("Локальный отчёт GPT включён постоянно: только структурированные данные, без токенов.")
        label("Облачный ИИ подключается для испытаний и рекомендаций. " +
            "Реальные касания в 1win не разрешаются результатом тестового запроса.")
        status = TextView(this).apply { textSize = 16f; text = "Захват выключен"; content.addView(this) }
        content.addView(Button(this).apply {
            text = if (OnDeviceOperatorLiveTrace.overlayEnabled(this@MainActivity))
                "ВЫКЛЮЧИТЬ МИНИ-ЖУРНАЛ ФАКТОВ"
            else "ПОКАЗЫВАТЬ МИНИ-ЖУРНАЛ ФАКТОВ"
            setOnClickListener {
                val enabled = !OnDeviceOperatorLiveTrace.overlayEnabled(this@MainActivity)
                OnDeviceOperatorLiveTrace.setOverlayEnabled(this@MainActivity, enabled)
                text = if (enabled) "ВЫКЛЮЧИТЬ МИНИ-ЖУРНАЛ ФАКТОВ"
                    else "ПОКАЗЫВАТЬ МИНИ-ЖУРНАЛ ФАКТОВ"
            }
        })
        content.addView(Button(this).apply {
            text = "Лабораторная диагностика · 3 теста"
            setOnClickListener {
                startActivity(Intent(this@MainActivity, T051ActionLabActivity::class.java)
                    .putExtra("AUTO_LAB_BATCH", true)
                    .putExtra("EXTENDED_DIAGNOSTICS", true))
            }
        })
        operatorLiveText = TextView(this).apply {
            textSize = 12f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(Color.rgb(42, 50, 62))
            setPadding(8, 8, 8, 12)
            text = "Ожидание событий. События и причины блокировок появятся здесь."
            content.addView(this)
        }
        label("Режим по умолчанию — ИГРОК. Наблюдатель считывает только общие " +
            "карты и никогда не включает автоматические игровые касания.")
        button("ВЫБРАТЬ РЕЖИМ НАБЛЮДАТЕЛЯ (БЕЗ КАСАНИЙ)") {
            selectCaptureRole(CaptureRole.SPECTATOR)
        }
        button("ВЕРНУТЬ РЕЖИМ ИГРОКА (БЕЗ ИЗМЕНЕНИЯ СТРАТЕГИИ)") {
            selectCaptureRole(CaptureRole.PLAYER)
        }
        handStateText = TextView(this).apply { textSize = 15f; advanced.addView(this) }
        refreshHandState()
        label("Фоновое OCR обрабатывает кадры захвата локально. Данные диагностики не подтверждают стол/раздачу и не разрешают касаний.")
        label("Калибровка: только из вручную размеченного кадра оригинального приложения. " +
            "Никакие координаты по умолчанию не устанавливаются.")
        button("ЗАГРУЗИТЬ КАЛИБРОВКУ РЕАЛЬНОГО КАДРА (JSON)") {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/json"
            }
            @Suppress("DEPRECATION")
            startActivityForResult(intent, layoutImportRequest)
        }
        button("ОЧИСТИТЬ КАЛИБРОВКУ") {
            OnDeviceRealFrameRegions.clear()
            status.text = "Калибровка удалена, распознавание мест сброшено"
        }
        // Table selection is a separate pre-game step. Max blind/buy-in
        // remain explicitly configured by the operator, never guessed from
        // a bankroll screenshot or substituted by GPT.
        label("1WIN — КЭШ-ИГРЫ: ВЫБОР СТОЛА ПО ЗАДАННЫМ ЛИМИТАМ")
        val savedTableLimits = OneWinCashLobbyLimitsStore.read(this)
        fun displayChipAmount(cents: Long): String =
            "${cents / 100}.${(cents % 100).toString().padStart(2, '0')}"
        val maxBigBlindEntry = EditText(this).apply {
            hint = "Максимальный большой блайнд, фишки"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or
                android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            savedTableLimits?.let { setText(displayChipAmount(it.maxBigBlindCents)) }
        }
        advanced.addView(maxBigBlindEntry)
        val maxBuyinEntry = EditText(this).apply {
            hint = "Максимальный бай-ин, фишки"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or
                android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            savedTableLimits?.let { setText(displayChipAmount(it.maxBuyInCents)) }
        }
        advanced.addView(maxBuyinEntry)
        button("1WIN — СОХРАНИТЬ ЛИМИТЫ СТОЛОВ") {
            if (OnDeviceCashLobbySelection.scanning() ||
                OnDeviceOneWinPreSeatScanner.active()) {
                status.text = "Во время поиска стола или бай-ина лимиты нельзя изменять"
                return@button
            }
            val big = OneWinCashLobbyLimitsStore.parseChipLimit(maxBigBlindEntry.text.toString())
            val buyin = OneWinCashLobbyLimitsStore.parseChipLimit(maxBuyinEntry.text.toString())
            status.text = if (big != null && buyin != null &&
                OneWinCashLobbyLimitsStore.save(this, big, buyin))
                "Лимиты выбора столов сохранены. Большой блайнд не выше " +
                    displayChipAmount(big) + " фиш., бай-ин не выше " + displayChipAmount(buyin) +
                    " $. Выбор минимальной суммы доступен после включения посадки."
            else "Неверные суммы. Укажите положительные суммы с точностью до сотых фишки."
        }
        button("1WIN — АВТОВЫБОР СТОЛА ПО ЛИМИТАМ") {
            val started = OnDeviceCashLobbySelection.start(this@MainActivity)
            status.text = if (started)
                "Автовыбор включён. Откройте «Кэш-Игры» в 1win: " +
                    "ИИ распознает русское меню, установит «Ставки по возрастанию», " +
                    "при необходимости пролистает таблицу (до 18 свайпов) и откроет " +
                    "подходящий стол в заданных лимитах. После посадки выбирает " +
                        "минимальную сумму. Для автоматического подтверждения нужен " +
                        "проверенный режим виртуальных фишек."
            else "Не удалось запустить выбор стола: нужны сохранённые лимиты, " +
                "активный захват, ARM, разрешение касаний и отсутствие другого игрового действия."
        }
        // T052: passive diagnostic with no auto-selection or touch actions.
        button("1WIN — ТОЛЬКО OCR СТОЛОВ (БЕЗ НАЖАТИЙ)") {
            val started = OnDeviceCashLobbyReadOnlyProbe.start(this@MainActivity)
            status.text = if (started)
                "Только OCR включён. Перейдите в 1win на экран Кэш-Игры, " +
                    "после чтения вернитесь и нажмите РЕЗУЛЬТАТ OCR."
            else OnDeviceCashLobbyReadOnlyProbe.summary()
        }
        button("1WIN — РЕЗУЛЬТАТ OCR СТОЛОВ") {
            status.text = OnDeviceCashLobbyReadOnlyProbe.summary()
        }
        button("1WIN — ОСТАНОВИТЬ OCR СТОЛОВ") {
            OnDeviceCashLobbyReadOnlyProbe.stop()
            status.text = OnDeviceCashLobbyReadOnlyProbe.summary()
        }
        button("1WIN — СТАТУС И РЕКОМЕНДАЦИЯ СТОЛА") {
            val state = OnDeviceCashLobbySelection.status()
            val lobby = OnDeviceOneWinCashLobby.latest()
            status.text = "Автовыбор: ${state.phase}. ${state.message}. " +
                "Распознано видимых столов: ${lobby?.tables?.size ?: 0}. " +
                "Русский OCR: ${OnDeviceCashLobbyTextRecognition.lastStatus}. " +
                "Пассивный OCR: ${OnDeviceCashLobbyReadOnlyProbe.summary()}. " +
                (state.recommended?.let {
                    "Выбор: ${it.table.label}, занято ${it.table.occupiedSeats}/${it.table.totalSeats}; " +
                    "блайнды ${displayChipAmount(it.table.smallBlindCents)} / ${displayChipAmount(it.table.bigBlindCents)} фиш., " +
                    "вход ${displayChipAmount(it.table.minBuyInCents)}–${displayChipAmount(it.table.maxBuyInCents)} фиш., " +
                    "разрешённый потолок бай-ина ${displayChipAmount(it.permittedBuyInCapCents)} фиш."
                } ?: "Подтверждённой рекомендации пока нет")
        }
        label("ТЗ №044 — ПОСАДКА ЗА СТОЛ. До посадки ищем ВСЕ " +
            "стрелки свободных мест. После выбора места отдельно распознаём " +
            "окно «Бай-Ин», минимальную/максимальную сумму, баланс и «Ок». " +
            "Нижняя позиция пока не считается подтверждённым игроком. " +
            "После автоматического перехода из лобби ИИ выбирает стрелку. " +
            "Для условных фишек проверяет минимум, при необходимости нажимает " +
            "«Мин» и заново проверяет сумму. Автоматическое подтверждение " +
            "доступно только после проверки режима виртуальных фишек. " +
            "Авто-ребай не включает.")
        button("1WIN — ПРОВЕРИТЬ СВОБОДНЫЕ МЕСТА И БАЙ-ИН") {
            val started = OnDeviceOneWinPreSeatScanner.start(this@MainActivity)
            status.text = if (started)
                "Диагностика посадки активна. Откройте стол 1win: распознаём " +
                    "одну или несколько стрелок, затем окно бай-ина. " +
                    "Касания и подтверждение суммы пока отключены."
            else "Диагностика не запущена: нужен активный захват, " +
                "разрешённое окно приложения и выключенный STOP."
        }
        button("1WIN — ОДНОКРАТНО ВЫБРАТЬ СВОБОДНОЕ МЕСТО") {
            val armed = OnDeviceOneWinPreSeatScanner.armSeatNavigation(this@MainActivity)
            status.text = if (armed)
                "Выбор места включён: после двух совпадающих кадров " +
                    "нажмём одну стрелку свободного места. После двух проверок " +
                    "проверим минимальный бай-ин. Автоподтверждение заблокировано " +
                    "до проверки режима виртуальных фишек."
            else "Выбор места не включён: проверьте STOP, разрешения, " +
                "захват и то, что первое касание ещё не было отправлено."
        }
        button("1WIN — ВЫБРАТЬ МИНИМУМ В ОКНЕ БАЙ-ИНА") {
            val enabled = OnDeviceOneWinPreSeatScanner.armMinimumBuyIn(this@MainActivity)
            status.text = if (enabled)
                "Выбор минимальной суммы включён для этого окна: " +
                    "если текущая сумма больше минимума — нажмём «Мин», " +
                    "заново проверим сумму. Автоподтверждение заблокировано " +
                    "до проверки режима виртуальных фишек."
            else "Автоминимум не включён: сначала запустите диагностику " +
                "и откройте «Бай-Ин»; проверьте STOP и разрешения."
        }
        button("1WIN — СТАТУС ПОСАДКИ И БАЙ-ИНА") {
            val step = OnDeviceOneWinPreSeatScanner.current()
            val buy = step.buyIn
            status.text = "Посадка: " + step.phase + ". " + step.description +
                "; стрелок: " + step.vacancies.size +
                "; выбранное место: " + (step.selectedSlot?.name ?: "пока нет") +
                "; навигация: " + step.gesture.name +
                (buy?.let {
                    "; окно: " + it.status +
                        "; блайнды: " + (it.smallBlindCents?.let(::displayChipAmount) ?: "?") +
                        "/" + (it.bigBlindCents?.let(::displayChipAmount) ?: "?") + " фиш." +
                        "; списание: " + (it.debitCents?.let(::displayChipAmount) ?: "?") + " фиш." +
                        "; доступно: " + (it.availableCents?.let(::displayChipAmount) ?: "?") + " фиш." +
                        "; мин: " + (it.minimumCents?.let(::displayChipAmount) ?: "?") + " фиш." +
                        "; макс: " + (it.maximumCents?.let(::displayChipAmount) ?: "?") + " фиш." +
                        "; в лимитах: " + step.withinConfiguredLimits
                } ?: "")
        }
        button("1WIN — ОСТАНОВИТЬ ДИАГНОСТИКУ ПОСАДКИ") {
            OnDeviceOneWinPreSeatScanner.stop("Остановлено оператором")
            status.text = "Наблюдение и автоматический бай-ин остановлены. " +
                "Новые касания не выполняются."
        }
        label("1WIN — ВЫХОД, КОГДА ЗА СТОЛОМ ОСТАЛОСЬ 3 ИЛИ МЕНЬШЕ ИГРОКОВ " +
            "(ВКЛЮЧАЯ ВАШЕ МЕСТО). Выход возможен только между раздачами, " +
            "после подтверждения каждого занятого/свободного места. " +
            "Нужны SEAT_ACTION + SEAT_STACK для всех мест в JSON-калибровке " +
            "и независимое подтверждение завершения раздачи.")
        val heroSeatEntry = EditText(this).apply {
            hint = "Свое место: авто (нижнее); при необходимости индекс 0–9"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        advanced.addView(heroSeatEntry)
        button("1WIN — ВКЛЮЧИТЬ АВТОВЫХОД ПРИ 3 ИГРОКАХ") {
            val bottom = OneWinPortraitHeroSeat.inferBottomSeat(
                OnDeviceRealFrameRegions.activeProfile())
            val userOverride = heroSeatEntry.text.toString().trim()
            // Video evidence: HERO always sits at screen bottom; real seat
            // number rotates. A manual override may not contradict the
            // independently measured bottom slot.
            val hero = if (userOverride.isBlank()) bottom
                else userOverride.toIntOrNull()?.takeIf { it == bottom }
            val enabled = hero != null &&
                OnDeviceOneWinTableAutoExit.arm(this@MainActivity, hero)
            status.text = if (enabled)
                "Автовыход включён. Учитываем вашего игрока и только явно " +
                    "распознанные свободные места. При 3 или менее игроках " +
                    "после подтверждённой раздачи: меню → Покинуть игру → " +
                    "вопрос о закрытии стола → Да → подтверждение лобби."
            else "Автовыход не включён: нужны захват, ARM, доступ к касаниям, " +
                "полная калибровка мест, нижняя позиция героя и правильная привязка экрана."
        }
        button("1WIN — ОСТАНОВИТЬ АВТОВЫХОД") {
            OnDeviceOneWinTableAutoExit.stop("Выключено оператором")
            status.text = "Автовыход выключен. Новые переходы не выполняются."
        }
        button("1WIN — ПРОВЕРИТЬ СОСТОЯНИЕ АВТОВЫХОДА") {
            val exit = OnDeviceOneWinTableAutoExit.status()
            val hand = OnDeviceHandState.snapshot(SystemClock.elapsedRealtime())
            status.text = "Автовыход: " + exit.phase + "; " + exit.message +
                "; занято: " + (exit.occupied?.toString() ?: "не подтверждено") +
                "; раздача: " + hand.stage +
                "; проверена: " + hand.trustworthyNow
        }
        label("ТЗ №045 — ПОСЛЕ ПОСАДКИ. После подтверждённого HERO внизу " +
            "приложение само начинает безопасный обход остальных аватаров. " +
            "Статистика окна запоминается для текущего стола и передаётся " +
            "ChatGPT как непроверенный OCR-контекст, без никнеймов. " +
            "Долговременные VPIP/PFR обновляются только из проверенных раздач.")
        button("1WIN — ПРОВЕРИТЬ ИЗУЧЕНИЕ СОПЕРНИКОВ И ПАМЯТЬ") {
            val study = OnDeviceOneWinPostSeatStudy.status()
            val sweep = OnDeviceOpponentProfileSweep.status()
            val memory = OnDeviceOneWinPostSeatStudy.localSeatMemory()
            // Nicknames are displayed only on this phone, never sent
            // to the ChatGPT plan context or treated as stable identities.
            val stats = memory.joinToString("\n") { opponent ->
                "Место " + opponent.seat + " / " +
                    opponent.sessionAlias + " / " +
                    (opponent.nickname ?: "личность неизвестна") +
                    " / " + opponent.participation +
                    (if (opponent.ambiguousIdentity) " (имя неоднозначно)" else "") +
                    ": " + opponent.popupStatistics.joinToString {
                        it.metric.label + "=" + it.amount
                    }
            }
            val verifiedEvents = memory.count {
                it.participation in setOf(
                    T046HandParticipation.ACTIVE_CONFIRMED,
                    T046HandParticipation.FOLDED_CONFIRMED,
                    T046HandParticipation.LEFT_TABLE_CONFIRMED)
            }
            val ocrCues = FrameStore.lastSeatVisual?.stableCues
                ?.joinToString { "seat_" + it.seatIndex + ":" + it.action.name }
                ?.ifBlank { "нет" } ?: "ещё нет"
            status.text = "Изучение после посадки: " + study.phase +
                ". " + study.description +
                "\nПрофили текущего стола: " + study.observedProfiles +
                ", HERO: " + (study.identifiedHeroSeat ?: "не определён") +
                "; обход: " + sweep.phase +
                "\n" + stats.ifBlank { "Память текущего стола пока пуста." } +
                "\nПодтверждённых статусов участия: " + verifiedEvents +
                "; OCR-подсказки у мест: " + ocrCues +
                " (не доказательство фолда/выхода)" +
                "\nДля T047 требуется отдельно проверенное место игрока " +
                "и подтверждённое действие. Без них ChatGPT видит НЕИЗВЕСТНО."
        }
        button("1WIN — ПРОВЕРИТЬ ПЕРЕДАЧУ СТАТИСТИКИ ЧЕРЕЗ CHATGPT") {
            val study = OnDeviceOneWinPostSeatStudy.status()
            val transferred = OnDeviceOneWinPostSeatStudy.transferToChatGpt(this@MainActivity)
            status.text = if (transferred)
                "Данные числовых показателей соперников отправляются через вход ChatGPT. " +
                    "Используется разрешённый лимит подписки, без отдельного API-ключа. " +
                    "Этот диагностический запрос не совершает игровых действий."
            else "Передача не началась: нужны подтверждённые профили текущего стола, " +
                    "согласие на расход лимита ChatGPT и свободный облачный канал. " +
                    OnDeviceOneWinPostSeatStudy.transferStatus() +
                    " (состояние изучения: " + study.phase + ")"
        }
        button("1WIN — СТАТУС ПЕРЕДАЧИ ДАННЫХ CHATGPT") {
            status.text = OnDeviceOneWinPostSeatStudy.transferStatus() +
                "\n" + OnDeviceVerifiedGptTurnRequests.status() +
                "\n" + ChatGptCloudBridge.connectionLabel(this@MainActivity)
        }
        button("1WIN — АВТОМАТИЧЕСКИ ПРОЧИТАТЬ ПРОФИЛИ СОПЕРНИКОВ") {
            val started = OnDeviceOpponentProfileSweep.start(this@MainActivity)
            val current = OnDeviceOpponentProfileSweep.status()
            status.text = if (started) current.description +
                ". Перейдите к игровому столу; программа обойдёт измеренные аватары " +
                "и закроет панели касанием безопасной зоны стола."
            else "Обход не запущен: требуется активный захват, разрешение касаний, " +
                "калибровка SEAT_AVATAR + PROFILE_DISMISS и отсутствие активного CHECK/хода."
        }
        button("1WIN — ПОКАЗАТЬ ПРОЧИТАННУЮ СТАТИСТИКУ") {
            val scan = OnDeviceOpponentProfileSweep.status()
            val profile = OnDeviceOpponentPopupOcr.latest()
            val observed = scan.results.joinToString("\n") { item ->
                "Место ${item.seatIndex}: ${item.displayedNickname ?: "имя неизвестно"}; " +
                    item.metrics.joinToString { "${it.metric.label}=${it.amount}" }
            }
            val popup = profile?.let {
                "Открытая панель: ${it.displayedNickname ?: "неизвестный игрок"}, " +
                    it.metrics.joinToString { metric -> "${metric.metric.label}=${metric.amount}" }
            } ?: "Нет двух совпадающих кадров окна статистики"
            status.text = "Обход: ${scan.phase} — ${scan.description}. " +
                "Результаты только диагностические, не связаны с постоянным ID.\\n" +
                observed.ifBlank { "Профили пока не собраны" } + "\n" + popup
        }
        button("1WIN — ALL-IN, БАНКИ И ИСТОРИЯ РАЗДАЧ") {
            status.text = OnDeviceRoundReview.summary(this)
        }
        button("1WIN — РЕЖИМ СТОЛА И ПАНЕЛЬ СТАВКИ (ВИДЕО-ДИАГНОСТИКА)") {
            val ui = OnDeviceOneWinRecordedTableUi.current(SystemClock.elapsedRealtime())
            val visible = ui?.reading
            status.text = if (visible == null)
                "Интерфейс стола ещё не подтверждён двумя кадрами. " +
                    OnDeviceOneWinRecordedTableUi.lastStatus
            else "Видео-распознавание: " + visible.panel +
                "; кнопки: " + visible.actions.joinToString { it.action.name +
                    (it.amountCents?.let { amount ->
                        " " + displayChipAmount(amount) + " фиш."
                    } ?: "") } +
                "; предложенная ставка: " +
                (visible.proposedStakeCents?.let { displayChipAmount(it) + " фиш." }
                    ?: "не показана") +
                ". Только чтение экрана; касания не выполняются."
        }
        button("1WIN — БЫСТРЫЕ ПЛАШКИ ПО МЕСТАМ (300 МС)") {
            val pulse = FrameStore.lastTransientSeatBadges
            status.text = "Быстрые плашки: " +
                (pulse.joinToString { "seat_" + it.seat + ":" + it.tone.name }
                    .ifBlank { "сейчас новых нет" }) +
                "\n" + OnDeviceRawSeatBadgeDiagnostics.lastStatus +
                "\nЭто цветовые кандидаты, а НЕ прочитанный текст, " +
                "НЕ доказанный рейз/фолд и НЕ разрешение касания. " +
                "Для действия нужны OCR и независимое подтверждение."
        }
        button("1WIN — ФИШКИ, РУБАШКИ КАРТ И ВРЕМЕННЫЕ ДЕЙСТВИЯ") {
            val report = FrameStore.lastSeatRound
            val profile = OnDeviceRealFrameRegions.activeProfile()
            val backZones = profile?.zones?.count {
                it.role == RealFieldRole.SEAT_CARD_BACK
            } ?: 0
            status.text = if (report == null)
                "Совместное распознавание ещё не готово. Нужна точная " +
                    "калибровка SEAT_ACTION, SEAT_CONTRIBUTION и " +
                    "SEAT_CARD_BACK на исходном кадре текущего разрешения. " +
                    "Зон рубашек карт: " + backZones
            else {
                val contributions = report.seatContributionsMinor.entries
                    .sortedBy { it.key }.joinToString { (seat, cents) ->
                        "seat_" + seat + "=" + cents / 100.0
                    }
                val cards = report.seatCardBacks.entries
                    .sortedBy { it.key }.joinToString { (seat, present) ->
                        "seat_" + seat + "=" +
                            (if (present) "рубашки видны" else "рубашек нет")
                    }
                val labels = report.actionBadges.entries
                    .sortedBy { it.key }.joinToString { (seat, action) ->
                        "seat_" + seat + "=" + action.name
                    }
                val composite = report.combined.joinToString("\n") { event ->
                    event.kind.name + " у seat_" + (event.seat ?: -1) +
                        ": " + (event.amountBeforeMinor ?: "?") +
                        " -> " + (event.amountAfterMinor ?: "?")
                }
                "ТЗ №048: " + report.status +
                    ". Фишки перед игроками: " +
                    contributions.ifBlank { "не прочитаны" } +
                    "; банк по центральной надписи: " +
                    (report.potMinor?.div(100.0) ?: "не прочитан") +
                    "; сумма видимых вкладов у мест: " +
                    (report.visibleSeatWagersTotalMinor?.div(100.0)
                        ?: "неполная/неизвестная") +
                    "; совпадение: " +
                    (report.centralPotEqualsVisibleWagers
                        ?: "недостаточно данных") +
                    "; синие карты: " + cards.ifBlank { "нет калибровки/наблюдений" } +
                    "; надписи: " + labels.ifBlank { "временно отсутствуют" } +
                    "\nСовпадения признаков: " +
                    composite.ifBlank { "пока не обнаружены" } +
                    "\nЭто только наблюдение: не доказательство фолда, " +
                    "не сумма денег для вызова и НЕ разрешение касания. " +
                    "Банк и лежащие возле мест фишки не складываются автоматически."
            }
        }
        button("ДИАГНОСТИКА МЕСТ ИГРОКОВ") {
            status.text = FrameStore.lastSeatVisual?.summary()
                ?: "Нет наблюдений. Для распознавания мест необходима калибровка " +
                   "на размеченных кадрах настоящего интерфейса. Автоматические касания запрещены."
        }
        button("ПОКАЗАТЬ НАБЛЮДЕНИЯ ПО ОБЛАСТЯМ") {
            val report = FrameStore.lastRealFrameRegions
            status.text = report?.let {
                "Области реального кадра: ${it.status}; ${it.reason}. " +
                    "Измерений: ${it.fields.size}. " +
                    "Это НЕ подтверждение действий и НЕ разрешение касаний."
            } ?: "Наблюдений нет; профиль загружен: ${OnDeviceRealFrameRegions.configured()}"
        }
        button("ДИАГНОСТИКА НАЧАЛА И ОКОНЧАНИЯ ХОДА") {
            status.text = FrameStore.lastHeroTurnEpisode?.summary()
                ?: "Нет двух подтверждённых кадров для анализа границ хода."
        }
        button("ПРОВЕРКА РЕАЛЬНЫХ КНОПОК (ДВА КАДРА)") {
            val root = LiveForegroundProbe.snapshot()
            val seen = OnDevicePlayerNativeControls.snapshot()
            val native = if (root != null && seen != null &&
                PlayerNativeControlEvidence.verify(seen, root.packageName,
                    root.windowGeneration, SystemClock.elapsedRealtime(),
                    resources.displayMetrics.widthPixels,
                    resources.displayMetrics.heightPixels))
                "Android видит точные элементы: " +
                    seen.buttons.map { it.action.name }.joinToString(", ") +
                    ". Это независимые UI-кнопки, но ещё НЕ подтверждение раздачи."
            else "Android не дал пригодных подтверждённых кнопок из дерева UI. " +
                "Возможно, интерфейс нарисован Canvas/WebGL."
            status.text = native + "\n" +
                (FrameStore.lastActionStrip?.summary()
                    ?: "Согласованных OCR-кнопок пока нет.") +
                "\\nНикаких касаний без подтверждённого хода."
        }
        button("ПОКАЗАТЬ ФОНОВОЕ OCR") {
            status.text = FrameStore.lastAutomaticOcr?.summary()
                ?: "Сейчас нет актуального OCR (окно оператора сбрасывает игровое изображение). " +
                    "Последняя историческая диагностика, НЕ разрешение на действия: " +
                    OnDeviceAutonomousRuntime.diagnostic()
        }
        button("ИИ-ИГРОК — ПОКАЗАТЬ ГОТОВУЮ КОМБИНАЦИЮ") {
            val now = SystemClock.elapsedRealtime()
            val previewCards = FrameStore.cardConsensus.current(now)
            val evaluation = if (CaptureObservationMode.isSpectator()) null
                else PlayerHandEvaluator.inspect(previewCards)
            status.text = if (evaluation == null) {
                "Нет свежей, дважды согласованной комбинации собственных карт и стола."
            } else {
                "Локальная оценка: ${evaluation.stage}; собственные карты " +
                    "${evaluation.hole.joinToString(" ")}; стол " +
                    "${evaluation.board.joinToString(" ")}; " +
                    "готовая комбинация: ${evaluation.bestMadeHand ?: "до флопа не вычисляется"}. " +
                    "Это НЕ equity и НЕ разрешение на игровые действия."
            }
        }
        button("ИИ-ИГРОК — ЭКСПОРТ ДИАГНОСТИКИ (JSON)") {
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/json"
                putExtra(Intent.EXTRA_TITLE, "T042-player-readiness.json")
            }
            @Suppress("DEPRECATION")
            startActivityForResult(intent, playerEngineeringExportRequest)
        }
        button("НАБЛЮДАТЕЛЬ — СТАТИСТИКА РАСПОЗНАВАНИЯ") {
            if (!CaptureObservationMode.isSpectator()) {
                status.text = "Статистика только для режима наблюдателя. Режим игрока не изменён."
            } else {
                refreshHandState()
                status.text = SpectatorLearningJournal.summary(this@MainActivity) +
                    "\nОблачный лимит: 10% короткого периода и 10% недели. " +
                    "Автооблако выключено, пока нет подтверждённой телеметрии лимитов. " +
                    "Платные кредиты не используются."
            }
        }
        button("ИНЖЕНЕРНЫЙ АНАЛИЗ — КАЧЕСТВО И ПРИЧИНЫ ОШИБОК") {
            status.text = SpectatorEngineeringReport.brief(this@MainActivity)
        }
        button("ЭКСПОРТ ПРОФЕССИОНАЛЬНОГО ОТЧЁТА T042 (JSON)") {
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/json"
                putExtra(Intent.EXTRA_TITLE, "T042-engineering-report.json")
            }
            @Suppress("DEPRECATION")
            startActivityForResult(intent, engineeringExportRequest)
        }
        label("Отчёт содержит метрики распознавания, гипотезы причин ошибок, приоритеты P1/P2, " +
            "план проверок, события и идентификатор версии. Без кадров, OCR-текста и имён игроков. " +
            "Автоматической отправки данных пока нет.")
        button("НАБЛЮДАТЕЛЬ — ПОДТВЕРДИТЬ ИЛИ ИСПРАВИТЬ КАРТЫ") {
            reviewSpectatorExample()
        }
        button("НАБЛЮДАТЕЛЬ — РАЗМЕТИТЬ НЕРАСПОЗНАННЫЕ КАРТЫ") {
            labelUnrecognizedSpectatorBoard()
        }
        button("НАБЛЮДАТЕЛЬ — ЭКСПОРТ ПРИМЕРОВ JSON") {
            if (!CaptureObservationMode.isSpectator()) {
                status.text = "Сначала выберите режим наблюдателя при остановленном захвате."
            } else {
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/json"
                    putExtra(Intent.EXTRA_TITLE, "t042-spectator-observations.json")
                }
                @Suppress("DEPRECATION")
                startActivityForResult(intent, spectatorExportRequest)
            }
        }
        label("AUTO: ChatGPT принимает решение после подтверждения посадки, " +
            "карт, таймера и кнопок на свежих кадрах.")
        button("РАЗРЕШИТЬ КАСАНИЯ ДЛЯ ПОДТВЕРЖДЁННОГО ПРИЛОЖЕНИЯ") {
            requestAutomationAuthorization()
        }
        button("ОТОЗВАТЬ РАЗРЕШЕНИЕ АВТОМАТИЗАЦИИ") {
            OperatorStopStore.stop(this@MainActivity)
            updateArmStatus()
            status.text = "Разрешение отозвано, STOP активирован. Для новой сессии нужен ARM."
        }
        button("ПОКАЗАТЬ РАЗРЕШЕНИЯ И АВТО-РЕЖИМ") {
            val pkg = LiveGamePermissionGate.packageName() ?: "не назначен"
            status.text = "Касания разрешены: ${LiveGamePermissionGate.permitted()}. " +
                "Целевое приложение: $pkg. " +
                "Accessibility: ${LiveForegroundProbe.connected()}. " +
                "Захват: ${FrameStore.isCapturing}. " +
                "AUTO: ${OnDeviceAutonomousRuntime.status().state}. " +
                OnDeviceAutonomousRuntime.status().explanation + " " +
                OnDeviceAutonomousRuntime.readiness(this@MainActivity)
        }
        button("ВКЛЮЧИТЬ АВТОНОМНОГО ИИ-ИГРОКА (ПРОВЕРЕННЫЕ ХОДЫ)") {
            if (CaptureObservationMode.isSpectator()) {
                status.text = "Режим НАБЛЮДАТЕЛЯ: AUTO заблокирован; только чтение карт."
                return@button
            }
            val enabled = OnDeviceAutonomousRuntime.startIfAuthorized(this@MainActivity)
            status.text = if (enabled) {
                OnDeviceAutonomousRuntime.status().explanation + " STOP доступен всегда."
            } else "AUTO заблокирован: ${OnDeviceAutonomousRuntime.readiness(this@MainActivity)}"
        }
        button("НАСТРОИТЬ СЛУЖБУ STOP И УПРАВЛЕНИЯ") {
            startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        button("НАЧАТЬ ЗАХВАТ ЭКРАНА") { requestCapture() }
        button("ОСТАНОВИТЬ ЗАХВАТ И УДАЛИТЬ КАДР") { stopCapture() }
        button("ПОКАЗАТЬ ПОСЛЕДНИЙ КАДР") { refreshFrame() }
        button("ПРОВЕРИТЬ КАЧЕСТВО КАДРА") { inspectFrameOnPhone() }
        button("РАСПОЗНАТЬ ТЕКСТ НА КАДРЕ") { recognizeTextOnPhone() }
        label("Качество изображения:")
        qualitySpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                arrayOf("Баланс · 960px", "Детали · 1280px", "Точное · 1536px"))
            setSelection((if (CaptureObservationMode.isSpectator())
                CaptureOptions.spectatorProfile else CaptureOptions.profile).coerceIn(0, 2))
            onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
                override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: android.view.View?,
                                            position: Int, id: Long) {
                    if (CaptureObservationMode.isSpectator()) CaptureOptions.spectatorProfile = position
                    else CaptureOptions.profile = position
                }
            }
            advanced.addView(this)
        }
        preview = ImageView(this).apply {
            adjustViewBounds = true
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                if (CaptureObservationMode.isSpectator())
                    (resources.displayMetrics.heightPixels * 0.65f).toInt() else 420)
            scaleType = ImageView.ScaleType.FIT_CENTER
            advanced.addView(this)
        }
        result = TextView(this).apply { textSize = 15f; advanced.addView(this) }
        label("Во время наблюдения не открывайте пароли и платёжные данные. " +
            "При блокировке экрана захват может завершиться.")
        content.addView(advanced)
        applyOperatorConsoleTheme(root, stop, laboratoryCaption, content, advanced)
        updateArmStatus()
    }

    // Operator console: single settings hierarchy; no obsolete duplicate controls.
    private fun applyOperatorConsoleTheme(
        root: LinearLayout, stop: Button, caption: TextView, content: LinearLayout,
        advanced: LinearLayout
    ) {
        val ink = getColor(R.color.snowden_ink)
        val muted = getColor(R.color.snowden_muted)
        val surface = getColor(R.color.snowden_surface)
        val accent = getColor(R.color.snowden_accent)
        val background = getColor(R.color.snowden_night)
        val border = getColor(R.color.snowden_border)
        val appearance = getSharedPreferences("snowden_appearance", MODE_PRIVATE)
        fun dp(n: Int) = (n * resources.displayMetrics.density + 0.5f).toInt()
        fun shape(color: Int, radius: Int = 12) = android.graphics.drawable.GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
            if (color == surface) setStroke(dp(1), border)
        }
        fun styleButton(b: Button, color: Int = surface) {
            b.isAllCaps = false
            b.textSize = 14f
            b.setTextColor(android.content.res.ColorStateList(
                arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
                intArrayOf(muted, if (color == accent) background else ink)))
            b.backgroundTintList = null
            b.background = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x33FFFFFF), shape(color), shape(Color.WHITE))
            b.minHeight = dp(52)
            b.minimumHeight = dp(52)
            b.setPadding(dp(14), dp(10), dp(14), dp(10))
            b.gravity = Gravity.CENTER
            val lp = b.layoutParams
            if (lp is LinearLayout.LayoutParams) {
                lp.topMargin = dp(4)
                lp.bottomMargin = dp(4)
                b.layoutParams = lp
            }
        }
        fun styleTree(v: android.view.View) {
            when (v) {
                is Button -> styleButton(v)
                is EditText -> {
                    v.setTextColor(ink)
                    v.setHintTextColor(muted)
                    v.background = shape(surface)
                    v.setPadding(dp(14), dp(12), dp(14), dp(12))
                }
                is TextView -> {
                    v.setTextColor(ink)
                    v.setLineSpacing(dp(3).toFloat(), 1f)
                }
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) styleTree(v.getChildAt(i))
        }
        root.setBackgroundColor(background)
        window.statusBarColor = background
        window.navigationBarColor = background
        if (Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.setSystemBarsAppearance(0,
                android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS)
        }
        content.setPadding(dp(10), dp(12), dp(10), dp(22))
        (content.parent as? ScrollView)?.isVerticalScrollBarEnabled = false
        fun heading(text: String, size: Float = 24f) = TextView(this).apply {
            this.text = text
            textSize = size
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setTextColor(ink)
            setPadding(dp(2), dp(10), dp(2), dp(8))
            isAccessibilityHeading = true
        }
        fun card(text: String = "") = TextView(this).apply {
            this.text = text
            textSize = 14f
            this.background = shape(surface, 16)
            setTextColor(muted)
            setLineSpacing(dp(4).toFloat(), 1f)
            setPadding(dp(15), dp(12), dp(15), dp(12))
        }
        fun icon(button: Button, kind: SnowdenConsoleIcon.Kind, color: Int) {
            val drawable = SnowdenConsoleIcon(kind, color).apply {
                setBounds(0, 0, dp(19), dp(19))
            }
            button.setCompoundDrawablesRelative(drawable, null, null, null)
            button.compoundDrawablePadding = dp(11)
        }
        styleTree(root)
        caption.setTextColor(muted)
        caption.textSize = 11f
        caption.setPadding(dp(8), dp(5), dp(8), dp(5))
        styleButton(stop, Color.rgb(166, 37, 48))
        stop.text = "STOP  ·  Прекратить все действия"
        stop.textSize = 16f
        stop.setBackgroundResource(R.drawable.snowden_stop)
        icon(stop, SnowdenConsoleIcon.Kind.STOP, Color.WHITE)
        cloudStatus.background = shape(surface)
        cloudStatus.setPadding(dp(14), dp(14), dp(14), dp(14))
        operatorLiveText.background = shape(surface)
        operatorLiveText.setTextColor(muted)
        operatorLiveText.setPadding(dp(12), dp(12), dp(12), dp(12))
        // Break the old long settings list into collapsible sections, without
        // recreating any input or altering its state / callback.
        val markers = linkedMapOf(
            "ОБЛАЧНЫЙ ИИ / CHATGPT" to "ChatGPT",
            "Режим по умолчанию" to "Захват и распознавание",
            "1WIN — КЭШ-ИГРЫ:" to "Система и безопасность",
            "ТЗ №044" to "Система и безопасность",
            "1WIN — ВЫХОД," to "Система и безопасность",
            "ТЗ №045" to "Память и данные",
            "ИИ-ИГРОК — ПОКАЗАТЬ ГОТОВУЮ КОМБИНАЦИЮ" to "Память и данные",
            "AUTO: режим" to "Система и безопасность",
            "НАСТРОИТЬ СЛУЖБУ STOP" to "Система и безопасность",
            "НАЧАТЬ ЗАХВАТ ЭКРАНА" to "Захват и распознавание"
        )
        val original = (0 until advanced.childCount).map { advanced.getChildAt(it) }
        advanced.removeAllViews()
        val sectionIcons = linkedMapOf(
            "ChatGPT" to SnowdenConsoleIcon.Kind.MODEL,
            "Захват и распознавание" to SnowdenConsoleIcon.Kind.CAPTURE,
            "Память и данные" to SnowdenConsoleIcon.Kind.MEMORY,
            "Система и безопасность" to SnowdenConsoleIcon.Kind.SHIELD,
            "Внешний вид" to SnowdenConsoleIcon.Kind.APPEARANCE
        )
        val sectionBodies = linkedMapOf<String, LinearLayout>()
        val sectionHeaders = linkedMapOf<String, Button>()
        fun section(name: String): LinearLayout {
            sectionBodies[name]?.let { return it }
            val body = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                visibility = android.view.View.GONE
                setPadding(dp(8), dp(4), dp(8), dp(12))
                this.background = shape(getColor(R.color.snowden_inset))
            }
            val header = Button(this).apply { text = "$name  ▾" }
            advanced.addView(header, LinearLayout.LayoutParams(-1, -2))
            styleButton(header, surface)
            icon(header, sectionIcons.getValue(name), accent)
            header.gravity = Gravity.CENTER_VERTICAL or Gravity.START
            advanced.addView(body, LinearLayout.LayoutParams(-1, -2))
            sectionBodies[name] = body
            sectionHeaders[name] = header
            header.setOnClickListener {
                val show = body.visibility != android.view.View.VISIBLE
                sectionBodies.forEach { (key, other) ->
                    val opened = show && key == name
                    other.visibility = if (opened) android.view.View.VISIBLE else android.view.View.GONE
                    sectionHeaders[key]?.text = if (opened) "$key  ▴" else "$key  ▾"
                }
            }
            return body
        }
        sectionIcons.keys.forEach { section(it) }
        section("Внешний вид").addView(android.widget.Switch(this).apply {
            text = "Анимации интерфейса"
            setTextColor(ink)
            minHeight = dp(48)
            isChecked = appearance.getBoolean("motion", true)
            setOnCheckedChangeListener { _, enabled ->
                appearance.edit().putBoolean("motion", enabled).apply()
                snowdenCore.motionEnabled = enabled
            }
        })
        var target = section("Система и безопасность")
        for (child in original) {
            val label = (child as? TextView)?.text?.toString().orEmpty()
            val heading = markers.entries.firstOrNull { label.startsWith(it.key) }?.value
            if (heading != null) target = section(heading)
            // Shorten visible labels without modifying handlers or permissions.
            if (child is Button && child !== arm) {
                child.text = label.removePrefix("1WIN — ")
                    .removePrefix("ИИ-ИГРОК — ")
                    .removePrefix("НАБЛЮДАТЕЛЬ — ")
                    .lowercase(java.util.Locale.forLanguageTag("ru"))
                    .replaceFirstChar { it.titlecase(java.util.Locale.forLanguageTag("ru")) }
                    .replace("chatgpt", "ChatGPT").replace("ocr", "OCR")
                    .replace("json", "JSON").replace("stop", "STOP")
                child.gravity = Gravity.CENTER_VERTICAL or Gravity.START
            }
            target.addView(child)
        }

        // Three distinct pages with the original controls retained in memory.
        val dashboard = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val journal = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val settings = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(heading("Настройки"))
        }
        val topViews = (0 until content.childCount).map { content.getChildAt(it) }
        content.removeAllViews()
        // Status remains visible on every page; a settings action must not
        // report its result to a hidden TextView on another tab.
        root.addView(status, 2, LinearLayout.LayoutParams(-1, -2))
        status.textSize = 13f
        status.maxLines = 2
        status.ellipsize = android.text.TextUtils.TruncateAt.END
        status.setOnClickListener {
            android.app.AlertDialog.Builder(this)
                .setTitle("Состояние")
                .setMessage(status.text)
                .setPositiveButton("Закрыть", null)
                .show()
        }
        status.setPadding(dp(12), dp(6), dp(12), dp(6))
        status.background = shape(getColor(R.color.snowden_inset))
        status.setTextColor(muted)
        val errorColor = getColor(R.color.snowden_error)
        val errorPrefixes = listOf("Ошибка", "Не удалось", "Запрещено", "Захват не запущен")
        status.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) {
                val message = text ?: ""
                val failure = errorPrefixes.any { message.startsWith(it, ignoreCase = true) }
                status.setTextColor(if (failure) errorColor else muted)
            }
            override fun afterTextChanged(text: android.text.Editable?) = Unit
        })
        val diagnostics = topViews.filterIsInstance<Button>().first {
            it.text.toString().startsWith("Лабораторная диагностика")
        }
        val version = topViews.filterIsInstance<TextView>().first {
            it.text.toString().startsWith("AI Remote Control v")
        }
        val overlay = topViews.filterIsInstance<Button>().first {
            it.text.contains("МИНИ-ЖУРНАЛ")
        }
        settings.addView(advanced)
        version.textSize = 11f
        version.setTextColor(muted)
        version.setPadding(dp(4), dp(12), dp(4), 0)
        settings.addView(version)

        snowdenCore = SnowdenCoreView(this).apply {
            motionEnabled = appearance.getBoolean("motion", true)
        }
        dashboard.addView(snowdenCore, LinearLayout.LayoutParams(-1, dp(210)))
        dashboard.addView(heading("Подключение и готовность", 17f))
        dashboard.addView(cloudStatus)
        cloudStatus.textSize = 13f
        readiness = card("Проверка готовности…")
        dashboard.addView(readiness, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        val launch = Button(this).apply {
            text = "Выбрать приложение и запустить"
            setOnClickListener { chooseLaunchTarget() }
        }
        dashboard.addView(launch, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        styleButton(launch, accent)
        launch.setBackgroundResource(R.drawable.snowden_training_button)
        icon(launch, SnowdenConsoleIcon.Kind.PLAY, background)
        val training = Button(this).apply {
            text = "Начать учебную сессию"
            setOnClickListener {
                startActivity(Intent(this@MainActivity, SnowdenTrainingActivity::class.java))
            }
        }
        dashboard.addView(training, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        styleButton(training, accent)
        training.setBackgroundResource(R.drawable.snowden_training_button)
        icon(training, SnowdenConsoleIcon.Kind.PLAY, background)
        dashboard.addView(diagnostics, LinearLayout.LayoutParams(-1, -2))
        diagnostics.text = "Запустить диагностику"
        styleButton(diagnostics)
        icon(diagnostics, SnowdenConsoleIcon.Kind.CAPTURE, accent)

        journal.addView(heading("Журнал"))
        journal.addView(heading("Состояние системы", 17f))
        operatorOverview = card()
        journal.addView(operatorOverview)
        journal.addView(heading("Учебная статистика", 17f))
        journalStatistics = card()
        journal.addView(journalStatistics)
        journalChart = SnowdenTrainingChart(this)
        journal.addView(journalChart, LinearLayout.LayoutParams(-1, dp(100)).apply { topMargin = dp(6) })
        val export = Button(this).apply {
            text = "Экспорт отчёта (JSON)"
            setOnClickListener { exportDiagnostics() }
        }
        journal.addView(export, LinearLayout.LayoutParams(-1, -2))
        styleButton(export)
        icon(export, SnowdenConsoleIcon.Kind.EXPORT, accent)
        journal.addView(heading("События и причины остановок", 17f))
        operatorLiveText.typeface = android.graphics.Typeface.DEFAULT
        journal.addView(operatorLiveText)
        journal.addView(overlay)
        advanced.visibility = android.view.View.VISIBLE
        val pages = listOf(dashboard, journal, settings)
        pages.forEach { content.addView(it, LinearLayout.LayoutParams(-1, -2)) }
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(6), dp(6), dp(6), dp(4))
            this.background = shape(getColor(R.color.snowden_inset), 18)
        }
        val navIcons = listOf(SnowdenConsoleIcon.Kind.HOME, SnowdenConsoleIcon.Kind.LOG,
            SnowdenConsoleIcon.Kind.SETTINGS)
        val navButtons = listOf("Главная", "Журнал", "Настройки").map { name ->
            Button(this).apply {
                text = name
                nav.addView(this, LinearLayout.LayoutParams(0, -2, 1f).apply {
                    leftMargin = dp(3); rightMargin = dp(3)
                })
            }
        }
        fun showPage(index: Int) {
            pages.forEachIndexed { i, page ->
                page.visibility = if (i == index) android.view.View.VISIBLE else android.view.View.GONE
            }
            navButtons.forEachIndexed { i, b ->
                styleButton(b, if (i == index) accent else surface)
                val navIcon = SnowdenConsoleIcon(navIcons[i], if (i == index) background else accent)
                    .apply { setBounds(0, 0, dp(17), dp(17)) }
                b.setCompoundDrawablesRelative(null, navIcon, null, null)
                b.compoundDrawablePadding = dp(4)
                b.textSize = 12f
                b.setPadding(0, dp(6), 0, dp(6))
                b.isSelected = i == index
            }
            (content.parent as? ScrollView)?.scrollTo(0, 0)
            if (index == 1) {
                val progress = getSharedPreferences("snowden_training", MODE_PRIVATE)
                journalStatistics.text = "Раздачи  ${progress.getLong("hands", 0)}   ·   Баланс  ${progress.getLong("chips", 0)} фишек"
                journalChart.balances = snowdenRecentBalances(progress)
            }
            val selected = pages[index]
            selected.animate().cancel()
            if (selected.isLaidOut && appearance.getBoolean("motion", true) &&
                android.animation.ValueAnimator.areAnimatorsEnabled()) {
                selected.alpha = 0.78f
                selected.animate().alpha(1f).setDuration(150L).start()
            } else selected.alpha = 1f
        }
        navButtons.forEachIndexed { i, b -> b.setOnClickListener { showPage(i) } }
        root.addView(nav, LinearLayout.LayoutParams(-1, -2))
        showPage(0)
    }

    private fun exportDiagnostics() {
        OnDeviceAnalysisReport.export(this) { outcome ->
            runOnUiThread {
                outcome.onSuccess { file ->
                    runCatching {
                        val uri=androidx.core.content.FileProvider.getUriForFile(this,
                            packageName+".analysis-report",file)
                        val send=Intent(Intent.ACTION_SEND).apply {
                            type="application/json"
                            putExtra(Intent.EXTRA_STREAM,uri)
                            clipData=android.content.ClipData.newRawUri("Отчёт диагностики",uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        startActivity(Intent.createChooser(send,"Поделиться отчётом"))
                        status.text="Отчёт сформирован."
                    }.onFailure { status.text="Не удалось открыть меню Поделиться." }
                }.onFailure { status.text="Не удалось создать отчёт." }
            }
        }
    }

    /**
     * One explicit, in-app operator authorization. The app must have seen the
     * intended external package in Accessibility within the last 20 seconds.
     * A virtual-chip label is not itself evidence of platform permission.
     */
    private fun requestAutomationAuthorization() {
        if (CaptureObservationMode.isSpectator()) {
            status.text = "Наблюдатель: запрет игровых касаний. Перейдите в режим игрока только после STOP."
            return
        }
        val seen = LiveForegroundProbe.lastExternalPackage()
        val target = seen?.packageName ?: "не определён"
        val message = "Последнее наблюдаемое приложение: $target.\n\n" +
            "Режим проекта: только виртуальные фишки, без пополнений и вывода.\n" +
            "Разрешайте управление, только если выбран именно 1win и правила " +
            "этой платформы допускают автоматизацию.\n\n" +
            "После запуска захвата начнётся поиск стола по сохранённым лимитам. " +
            "STOP остаётся доступным. Разрешение не заменяет " +
            "проверку карт, хода, размера ставки и точной кнопки. " +
            "Если здесь не 1win, сначала откройте 1win и вернитесь сюда за 20 секунд."
        AlertDialog.Builder(this)
            .setTitle("Разрешить автоматизацию")
            .setMessage(message)
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Разрешаю управление") { _, _ ->
                val recent = LiveForegroundProbe.lastExternalPackage()
                val request = OperatorAutomationAuthRequest(
                    observedPackage = recent?.packageName,
                    observedAtElapsedMs = recent?.atMs,
                    nowElapsedMs = SystemClock.elapsedRealtime(),
                    ownPackage = packageName,
                    accessibilityConnected = LiveForegroundProbe.connected(),
                    stopped = OperatorStopStore.isStopped(this),
                    operatorConfirmedVirtualOnly = true,
                    operatorConfirmedPlatformAllowsAutomation = true
                )
                val result = OperatorAutomationAuthorization.assess(request)
                // Prevent a switch between showing the dialog and approving a new target.
                if (recent == null || result != OperatorAutomationAuthStatus.VALID ||
                    recent?.packageName != seen?.packageName ||
                    recent?.windowGeneration != seen?.windowGeneration) {
                    LiveGamePermissionGate.revoke()
                    status.text = "Разрешение не выдано: $result. Откройте игру и повторите."
                } else {
                    LiveGamePermissionGate.grantForVerifiedEnvironment(
                        requireNotNull(recent.packageName), platformExplicitlyPermits = true,
                        operatorConfirmedVirtualOnly = request.operatorConfirmedVirtualOnly,
                        activeCaptureEpoch = FrameStore.captureEpoch.takeIf { FrameStore.isCapturing })
                    status.text = if (!LiveGamePermissionGate.permitted()) {
                        "Разрешение не удалось включить"
                    } else if (OneWinCashLobbyLimitsStore.read(this) == null) {
                        "Разрешение получено. Для поиска стола сохрани лимиты."
                    } else if (!FrameStore.isCapturing) {
                        "Разрешение получено. Запусти захват и открой лобби 1win."
                    } else if (OnDeviceCashLobbySelection.start(this)) {
                        "Поиск стола включён. Открой лобби 1win."
                    } else {
                        "Разрешение получено. Поиск стола пока недоступен."
                    }
                }
            }.show()
    }

    /** Human feedback is the ONLY source of ground-truth labels. */
    private fun labelUnrecognizedSpectatorBoard() {
        if (!CaptureObservationMode.isSpectator()) {
            status.text = "Ручная разметка доступна только в режиме наблюдателя."
            return
        }
        val now = SystemClock.elapsedRealtime()
        val frame = FrameStore.previewForOperator(now, OperatorStopStore.isStopped(this))
        if (frame == null || now < frame.capturedAtMs ||
            now - frame.capturedAtMs > 60_000L) {
            status.text = "Нет доступного кадра за последнюю минуту. " +
                "Вернитесь к столу, дождитесь общих карт, потом откройте просмотр."
            return
        }
        val entered = EditText(this).apply {
            hint = "Пример: Ah Td 3c"
            setSingleLine(true)
            filters = arrayOf(android.text.InputFilter.LengthFilter(64))
        }
        AlertDialog.Builder(this)
            .setTitle("Разметить общие карты последнего кадра")
            .setMessage("Введите только карты, которые вы действительно видели на столе: " +
                "3, 4 или 5. В формате Ah Td 3c. " +
                "Изображение не сохраняется, стратегия игрока не меняется.")
            .setView(entered)
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Сохранить пример") { _, _ ->
                val labels = SpectatorBoardLabels.parse(entered.text.toString())
                status.text = if (labels == null) {
                    "Неверный формат. Нужны 3–5 разных карт: например, Ah Td 3c."
                } else if (SpectatorLearningJournal.operatorLabelUnrecognized(this, frame, labels)) {
                    "Ручная разметка неопознанного кадра сохранена локально. " +
                        "Распознаватель пока не изменён."
                } else "Не удалось сохранить разметку: проверьте режим и захват."
            }.show()
    }

    private fun reviewSpectatorExample() {
        if (!CaptureObservationMode.isSpectator()) {
            status.text = "Подтверждение открытых карт доступно только наблюдателю."
            return
        }
        val sample = FrameStore.spectatorBoardForPreview
        val now = SystemClock.elapsedRealtime()
        if (sample == null || sample.captureEpoch != FrameStore.captureEpoch ||
            now < sample.capturedAtMs || now - sample.capturedAtMs > 60_000L) {
            status.text = "Нет свежего исторического результата за последнюю минуту. " +
                "Откройте стол и дождитесь флопа, затем вернитесь сюда."
            return
        }
        val observed = sample.cards.joinToString(" ")
        AlertDialog.Builder(this)
            .setTitle("Проверка ОБЩИХ карт наблюдателем")
            .setMessage("Последние предполагаемые карты: $observed. " +
                "Сравните с тем, что действительно было открыто на столе. " +
                "Совпадение двух кадров ещё не доказывает правильность.")
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Да, верно") { _, _ ->
                val ok = SpectatorLearningJournal.operatorFeedback(this, sample, sample.cards)
                status.text = if (ok) "Подтверждение сохранено в локальном журнале." +
                    " Алгоритм игрока не изменён."
                else "Не удалось сохранить подтверждение. Проверьте режим и журнал."
            }
            .setNeutralButton("Исправить") { _, _ ->
                val entered = EditText(this).apply {
                    setSingleLine(true)
                    hint = "Например: Ah Td 3c"
                    setText(observed)
                    filters = arrayOf(android.text.InputFilter.LengthFilter(64))
                }
                AlertDialog.Builder(this)
                    .setTitle("Ввести правильные общие карты")
                    .setMessage("Используйте Ah Td 3c, например. " +
                        "Число карт должно совпадать с исходным результатом: 3, 4 или 5. " +
                        "Исправление хранится локально и не меняет алгоритм.")
                    .setView(entered)
                    .setNegativeButton("Отмена", null)
                    .setPositiveButton("Сохранить исправление") { _, _ ->
                        val corrected = SpectatorBoardLabels.parse(entered.text.toString())
                        status.text = if (corrected == null ||
                            corrected.size != sample.cards.size) {
                            "Не сохранено: формат Ah Td 3c, без повторов, правильное число карт."
                        } else if (SpectatorLearningJournal.operatorFeedback(this, sample, corrected)) {
                            "Исправленный пример сохранён только для последующего анализа."
                        } else "Ошибка сохранения исправленного примера."
                    }.show()
            }.show()
    }

    private fun updateArmStatus() {
        if (::arm.isInitialized) arm.isEnabled = OperatorStopStore.isStopped(this)
    }

    private fun refreshHandState() {
        if (!::handStateText.isInitialized) return
        if (CaptureObservationMode.isSpectator()) {
            val live = FrameStore.spectatorBoard
            val observed = live ?: FrameStore.spectatorBoardForPreview
            handStateText.text = if (observed == null) {
                "РЕЖИМ НАБЛЮДАТЕЛЯ: ждём общие карты флопа, тёрна или ривера. " +
                    "Две карты игрока не требуются. Игровые касания отключены."
            } else {
                "РЕЖИМ НАБЛЮДАТЕЛЯ: " +
                    (if (live == null) "последние исторические карты: " else "общие карты: ") +
                    observed.cards.joinToString(" ") +
                    ". Подтверждено двумя кадрами; не подтверждает раздачу или игру. " +
                    "Никакие игровые касания не разрешены."
            }
            return
        }
        val now = SystemClock.elapsedRealtime()
        val state = OnDeviceHandState.snapshot(now)
        val cards = FrameStore.cardConsensus.current(now)
        val last = cards ?: FrameStore.lastConfirmedForPreview
        val recognized = if (last == null) {
            "Карты: пока нет 2 согласованных результатов"
        } else {
            val note = if (cards == null) "ПОСЛЕДНИЙ, УЖЕ НЕСВЕЖИЙ РЕЗУЛЬТАТ" else "Локально распознано"
            "$note: ${last.hole.joinToString(" ")} | " +
                "стол: ${if (last.community.isEmpty()) "пусто" else last.community.joinToString(" ")}. " +
                "Источник приложения не подтверждён"
        }
        val probable = OnDeviceStageBridge.lastAssessment
        val probableText = if (probable != null && !probable.stageConfirmed) {
            "Локальный признак фазы: ${probable.probableStage} (НЕ ПОДТВЕРЖДЕНО). " +
                probable.reason
        } else "Локальный признак фазы пока не определён"
        val phase = if (state.trustworthyNow) {
            "Фаза раздачи: ${state.stage} · № ${state.handSerial} (подтверждено)"
        } else {
            "Фаза раздачи: НЕ ПОДТВЕРЖДЕНА. Игровые команды отключены"
        }
        val latestTurn = FrameStore.lastTurnVisual
        val stableTurn = FrameStore.turnConsensus.current(now)
        val turnText = if (stableTurn != null) {
            val words = when (stableTurn.state) {
                TurnDisplayState.READY -> "ПРИЗНАК НАШЕГО ХОДА (яркие кнопки)"
                TurnDisplayState.PREACTION -> "ПРЕДВАРИТЕЛЬНЫЙ ВЫБОР (не ход)"
                TurnDisplayState.BET_SIZING -> "ВЫБОР РАЗМЕРА СТАВКИ"
                TurnDisplayState.WAITING -> "НЕТ АКТИВНЫХ КНОПОК"
                TurnDisplayState.UNKNOWN -> "НЕИЗВЕСТНО"
            }
            "Кнопки: $words. Два кадра совпали, но источник и точные действия НЕ подтверждены."
        } else if (latestTurn != null) {
            "Кнопки: ${latestTurn.reading.state} (не подтверждено / устарело)"
        } else "Кнопки: ожидаем распознавание"
        val readiness = GameReadinessStatus.inspect(GameReadinessInput(
            stopped = OperatorStopStore.isStopped(this),
            captureActive = FrameStore.isCapturing,
            appVerified = false, // no trusted foreground app binding yet
            tableVerified = false, // no verified table identity yet
            cardEpoch = cards?.captureEpoch ?: -1L,
            turnEpoch = stableTurn?.captureEpoch ?: -1L,
            currentEpoch = FrameStore.captureEpoch,
            cardObservedAtMs = cards?.capturedAtMs ?: -1L,
            turnObservedAtMs = stableTurn?.capturedAtMs ?: -1L,
            nowMs = now,
            cardsConfirmed = cards != null,
            handStageConfirmed = state.trustworthyNow,
            ourTurnConfirmed = stableTurn?.state == TurnDisplayState.READY &&
                stableTurn.sourceVerified,
            exactActionLabelsConfirmed = false, // color != precise button label
            strategyConnected = OnDeviceAutonomousRuntime.strategyInstalled() // cloud sign-in is independent from gesture permission
        ))
        val lastExternal = LiveForegroundProbe.lastExternalPackage()?.packageName ?: "не установлен"
        val origin = FrameStore.windowOrigin
        val originText = if (origin?.safeForLocalDiagnostics == true)
            "Активное внешнее окно: ${origin.observedPackage} (2 кадра, ТОЛЬКО диагностика; стол не установлен)"
        else "Источник кадра НЕ определён: ${origin?.reason ?: "требуется служба Accessibility"}"
        handStateText.text = "$recognized\n$phase\n$probableText\n$turnText\n" +
            "$originText\nПроверка готовности: $readiness (не разрешение на касание).\n" +
            "Служба жестов: ${if (LiveForegroundProbe.connected()) "включена" else "не включена"}. " +
            "Последний внешний пакет: $lastExternal (не подтверждён). " +
            "Внешние нажатия заблокированы до проверки условий."
    }

    private fun selectCaptureRole(target: CaptureRole) {
        if (FrameStore.isCapturing || !OnDeviceCaptureLifecycle.gate.mayRequestNewCapture()) {
            status.text = "Сначала остановите захват экрана. Режим нельзя менять посреди сеанса."
            return
        }
        // Explicit transition: revoke any existing action permission BEFORE switching.
        // The operator must separately ARM the next read-only capture.
        OperatorStopStore.stop(this)
        OnDeviceAutonomousRuntime.stop("Смена роли захвата: STOP")
        OnDeviceLiveActionControl.stop()
        LiveGamePermissionGate.revoke()
        FrameStore.clear()
        ocrConsensus.reset()
        identityGuard.reset()
        OnDeviceHandState.reset("Смена режима захвата")
        OnDeviceStageBridge.reset("Смена режима захвата")
        val selected = CaptureObservationMode.select(
            target, FrameStore.isCapturing, OperatorStopStore.isStopped(this))
        updateArmStatus()
        refreshHandState()
        qualitySpinner.setSelection((if (CaptureObservationMode.isSpectator())
            CaptureOptions.spectatorProfile else CaptureOptions.profile).coerceIn(0, 2))
        preview.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            if (CaptureObservationMode.isSpectator())
                (resources.displayMetrics.heightPixels * 0.65f).toInt() else 420)
        preview.setImageDrawable(null)
        result.text = ""
        status.text = if (selected) {
            if (target == CaptureRole.SPECTATOR)
                "НАБЛЮДАТЕЛЬ выбран. Только общие карты, без касаний. " +
                    "Для захвата нажмите «Разрешить новую сессию», затем «Начать захват экрана»."
            else "ИГРОК выбран: исходный распознаватель и стратегия сохранены. " +
                "STOP активен, для новой сессии потребуется отдельное разрешение."
        } else "Не удалось сменить режим: STOP или захват активен."
    }

    private fun captureLaunchTargets(): List<LaunchTarget> {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        return packageManager.queryIntentActivities(launcher, 0).mapNotNull { resolved ->
            val activity = resolved.activityInfo ?: return@mapNotNull null
            val pkg = activity.packageName
            val label = resolved.loadLabel(packageManager).toString()
            // The automatic table driver is built for the 1win UI.
            if (pkg == packageName ||
                !label.contains("1win", ignoreCase = true) && !pkg.contains("1win", ignoreCase = true))
                return@mapNotNull null
            LaunchTarget(label, pkg, Intent(launcher).setClassName(pkg, activity.name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.distinctBy { it.pkg }.sortedBy { it.label.lowercase() }
    }

    private fun chooseLaunchTarget() {
        if (guidedLaunch != null) return
        val targets = captureLaunchTargets()
        if (targets.isEmpty()) {
            status.text = "Не найдено установленное приложение 1win."
            return
        }
        AlertDialog.Builder(this).setTitle("Выбери приложение для игры")
            .setItems(targets.map { "${it.label} · ${it.pkg}" }.toTypedArray()) { _, index ->
                confirmGuidedLaunch(targets[index])
            }.setNegativeButton("Отмена", null).show()
    }

    private fun confirmGuidedLaunch(target: LaunchTarget) {
        val limits = OneWinCashLobbyLimitsStore.read(this)
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 0, 24, 0)
        }
        fun limitInput(hintText: String, cents: Long): EditText = EditText(this).apply {
            hint = hintText
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or
                android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText("${cents / 100}.${(cents % 100).toString().padStart(2, '0')}")
            form.addView(this)
        }
        val blind = limitInput("Большой блайнд, максимум", limits?.maxBigBlindCents ?: 2L)
        val buyIn = limitInput("Бай-ин, максимум", limits?.maxBuyInCents ?: 80L)
        val dialog = AlertDialog.Builder(this).setTitle("Запуск · ${target.label}")
            .setMessage("Подтверди, что выбранное приложение открыто для разрешённой автоматизации " +
                "с условными фишками. Поиск стола начнётся в разделе «Кэш-Игры».")
            .setView(form)
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Запустить", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val maximumBlind = OneWinCashLobbyLimitsStore.parseChipLimit(blind.text.toString())
                val maximumBuyIn = OneWinCashLobbyLimitsStore.parseChipLimit(buyIn.text.toString())
                if (maximumBlind == null || maximumBuyIn == null ||
                    !OneWinCashLobbyLimitsStore.save(this, maximumBlind, maximumBuyIn)) {
                    buyIn.error = "Проверь оба лимита. Формат: 0.80"
                    return@setOnClickListener
                }
                dialog.dismiss()
                if (!LiveForegroundProbe.connected()) {
                    guidedLaunch = GuidedLaunch(target, LaunchStep.ACCESSIBILITY)
                    status.text = "Включи службу AI Remote Control в специальных возможностях и вернись назад."
                    @Suppress("DEPRECATION")
                    startActivityForResult(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS),
                        guidedAccessibilityRequest)
                } else prepareGuidedCapture(target)
            }
        }
        dialog.show()
    }

    private fun prepareGuidedCapture(target: LaunchTarget) {
        // Replace the previous capture and revoke its target before arming a new session.
        val stopped = OperatorStopStore.stop(this)
        stopCapture()
        if (!stopped || !CaptureObservationMode.select(CaptureRole.PLAYER,
                FrameStore.isCapturing, OperatorStopStore.isStopped(this))) {
            guidedLaunch = null
            status.text = "Не удалось разрешить новую сессию."
            return
        }
        updateArmStatus()
        guidedLaunch = GuidedLaunch(target, LaunchStep.STOPPING_CAPTURE,
            SystemClock.elapsedRealtime() + 8_000L, OperatorStopStore.revision())
        status.text = "Подготовка новой сессии для ${target.label}"
        advanceGuidedLaunch()
    }

    private fun advanceGuidedLaunch() {
        val launch = guidedLaunch ?: return
        if (launch.step != LaunchStep.STOPPING_CAPTURE && launch.step != LaunchStep.STARTING_CAPTURE) return
        if (launch.stopRevision != OperatorStopStore.revision() || !LiveForegroundProbe.connected() ||
            SystemClock.elapsedRealtime() >= launch.deadline ||
            launch.step == LaunchStep.STARTING_CAPTURE && OperatorStopStore.isStopped(this)) {
            guidedLaunch = null
            stopCapture()
            status.text = "Запуск прерван. Проверь службу управления и запусти сессию снова."
            return
        }
        if (launch.step == LaunchStep.STOPPING_CAPTURE) {
            if (!OnDeviceCaptureLifecycle.gate.mayRequestNewCapture()) return
            if (!OperatorStopStore.armFromOperator(this, launch.stopRevision)) {
                guidedLaunch = null
                status.text = "Сессия остановлена или не разрешена."
                return
            }
            updateArmStatus()
            guidedLaunch = launch.copy(step = LaunchStep.CONSENT)
            showCaptureDialog(guided = true)
            return
        }
        if (!FrameStore.isCapturing) return
        guidedLaunch = null
        if (LiveGamePermissionGate.packageName() != launch.target.pkg) {
            stopCapture()
            status.text = "Разрешение для выбранного приложения истекло."
            return
        }
        try {
            startActivity(launch.target.intent)
            recoveryTarget = launch.target
            status.text = "Открыто ${launch.target.label}. Для поиска стола нужен экран «Кэш-Игры»."
        } catch (_: android.content.ActivityNotFoundException) {
            stopCapture()
            status.text = "Выбранное приложение больше недоступно."
        }
    }

    private fun requestCapture() {
        if (guidedLaunch != null) return
        if (!OnDeviceCaptureLifecycle.gate.mayRequestNewCapture()) {
            status.text = "Новый захват недоступен: завершите предыдущую сессию"
            return
        }
        if (OperatorStopStore.isStopped(this)) { status.text = "СТОП: сначала разрешите новую сессию"; return }
        recoveryTarget = null
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), notificationRequest)
        } else showCaptureDialog()
    }

    private fun showCaptureDialog(guided: Boolean = false) {
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val intent = if (guided && Build.VERSION.SDK_INT >= 34)
            manager.createScreenCaptureIntent(android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay())
        else manager.createScreenCaptureIntent()
        @Suppress("DEPRECATION")
        startActivityForResult(intent, if (guided) guidedProjectionRequest else projectionRequest)
    }

    @Deprecated("Android Activity result used to keep minimum dependencies")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == diagnosticsExportRequest) {
            if (resultCode != RESULT_OK) return
            val uri = data?.data ?: return
            try {
                val saved = SnowdenDiagnosticReport.file(this).readFully().toString(Charsets.UTF_8)
                val report = org.json.JSONObject(saved)
                    .put("incident_log", org.json.JSONObject(OnDeviceIncidentRecorder.exportReport(this)))
                    .toString(2).toByteArray(Charsets.UTF_8)
                val output = contentResolver.openOutputStream(uri) ?: error("Файл недоступен")
                output.use { it.write(report) }
                status.text = "Отчёт диагностики сохранён."
            } catch (_: Exception) {
                status.text = "Ошибка сохранения отчёта. Повторите экспорт."
            }
            return
        }
        if (requestCode == layoutImportRequest) {
            if (resultCode == RESULT_OK && data?.data != null) {
                try {
                    val bytes = contentResolver.openInputStream(requireNotNull(data.data))?.use { stream ->
                        // Bounded streaming: compatible with minSdk 29 and hostile file sizes.
                        val out = java.io.ByteArrayOutputStream()
                        val chunk = ByteArray(4096)
                        while (true) {
                            val n = stream.read(chunk)
                            if (n < 0) break
                            if (out.size() + n > 32 * 1024) error("Слишком большой файл")
                            out.write(chunk, 0, n)
                        }
                        out.toByteArray()
                    } ?: error("Файл недоступен")
                    val profile = OnDeviceLayoutImport.parse(bytes)
                    val applied = OnDeviceRealFrameRegions.configure(profile)
                    status.text = if (applied)
                        "Калибровка загружена: ${profile.layoutKey}, ${profile.frameWidth}×${profile.frameHeight}. " +
                            "Области: ${profile.zones.size}. Кнопки: ${OnDeviceActionStripDiagnostics.configured()}. " +
                            "Калибровка не подтверждает личность, раздачу и не разрешает касаний."
                    else "Калибровка отклонена"
                } catch (_: Exception) {
                    OnDeviceRealFrameRegions.clear()
                    status.text = "Файл калибровки отклонён. Проверьте схему, пакет и координаты."
                }
            }
            return
        }
        if (requestCode == playerEngineeringExportRequest) {
            if (resultCode == RESULT_OK && data?.data != null) {
                try {
                    val payload = PlayerEngineeringReport.export(this)
                        .toByteArray(Charsets.UTF_8)
                    contentResolver.openOutputStream(requireNotNull(data.data), "w")
                        ?.use { it.write(payload) }
                        ?: error("Не удалось открыть файл")
                    status.text = "Отчёт ИИ-игрока сохранён (${payload.size} байт). " +
                        "Он содержит причины блокировки и статистику, но не скриншоты."
                } catch (_: Exception) {
                    status.text = "Ошибка экспорта отчёта ИИ-игрока. Данные приложения не удалены."
                }
            }
            return
        }
        if (requestCode == engineeringExportRequest) {
            if (resultCode == RESULT_OK && data?.data != null) {
                try {
                    val bytes = SpectatorEngineeringReport.export(this)
                        .toByteArray(Charsets.UTF_8)
                    contentResolver.openOutputStream(requireNotNull(data.data), "w")
                        ?.use { it.write(bytes) }
                        ?: error("Документ недоступен")
                    status.text = "Инженерный пакет T042 сохранён (${bytes.size} байт). " +
                        "Можно передать JSON для анализа проблем и задач GitHub."
                } catch (_: Exception) {
                    status.text = "Не удалось экспортировать инженерный отчёт. " +
                        "Журналы на устройстве сохранены."
                }
            }
            return
        }
        if (requestCode == spectatorExportRequest) {
            if (resultCode == RESULT_OK && data?.data != null) {
                try {
                    val payload = SpectatorLearningJournal.exportJson(this)
                        .toByteArray(Charsets.UTF_8)
                    contentResolver.openOutputStream(requireNotNull(data.data), "w")
                        ?.use { it.write(payload) }
                        ?: error("Файл для экспорта не открылся")
                    status.text = "Примеры наблюдателя сохранены (${payload.size} байт). " +
                        "Можно прикрепить JSON в чат для анализа ошибок распознавания."
                } catch (_: Exception) {
                    status.text = "Не удалось экспортировать журнал. Локальные данные сохранены."
                }
            }
            return
        }
        if (requestCode == guidedAccessibilityRequest) {
            val launch = guidedLaunch?.takeIf { it.step == LaunchStep.ACCESSIBILITY } ?: return
            if (LiveForegroundProbe.connected()) prepareGuidedCapture(launch.target)
            else {
                guidedLaunch = null
                status.text = "Служба управления не подключена. Запусти выбор приложения снова."
            }
            return
        }
        val guided = requestCode == guidedProjectionRequest
        if (!guided && requestCode != projectionRequest) return
        val launch = if (guided) guidedLaunch?.takeIf { it.step == LaunchStep.CONSENT } ?: return else null
        if (resultCode != RESULT_OK || data == null ||
            (guided && !LiveForegroundProbe.connected())) {
            guidedLaunch = null
            status.text = "Захват не разрешён или служба управления отключена"
            return
        }
        if (OperatorStopStore.isStopped(this)) {
            guidedLaunch = null
            status.text = "Сессия остановлена"
            return
        }
        // Do NOT stopService() and immediately startForegroundService(): Android can
        // deliver both commands to the SAME service before its old onDestroy().
        if (!OnDeviceCaptureLifecycle.gate.mayRequestNewCapture()) {
            guidedLaunch = null
            status.text = "Предыдущий захват ещё не завершён. Новый не запускается"
            return
        }
        FrameStore.clear()
        ocrConsensus.reset()
        identityGuard.reset()
        OnDeviceHandState.reset("Новый захват: фаза не установлена")
        OnDeviceStageBridge.reset("Новый захват")
        refreshHandState()
        if (launch != null) {
            if (launch.stopRevision != OperatorStopStore.revision()) {
                guidedLaunch = null
                status.text = "Сессия остановлена."
                return
            }
            LiveGamePermissionGate.grantForVerifiedEnvironment(
                launch.target.pkg, platformExplicitlyPermits = true, operatorConfirmedVirtualOnly = true)
            if (!LiveGamePermissionGate.permitted()) {
                guidedLaunch = null
                status.text = "Не удалось разрешить управление выбранным приложением."
                return
            }
            guidedLaunch = launch.copy(step = LaunchStep.STARTING_CAPTURE,
                deadline = SystemClock.elapsedRealtime() + 8_000L)
        }
        val request = Intent(this, CaptureService::class.java).apply {
            action = CaptureService.ACTION_START
            putExtra(CaptureService.EXTRA_RESULT_CODE, resultCode)
            putExtra(CaptureService.EXTRA_DATA, data)
            if (!CaptureObservationMode.isSpectator() && LiveGamePermissionGate.permitted()) {
                putExtra(CaptureService.EXTRA_APPROVED_LOBBY_PACKAGE, LiveGamePermissionGate.packageName())
            }
        }
        try {
            startForegroundService(request)
            status.text = if (launch != null) "Захват запускается. ${launch.target.label} откроется автоматически."
                else "Захват запускается. Перейдите в разрешённую тестовую среду; вернитесь для просмотра кадра."
        } catch (_: IllegalStateException) {
            guidedLaunch = null
            stopCapture()
            status.text = "Android отклонил запуск захвата. Открой приложение и повтори."
        }
    }

    override fun onRequestPermissionsResult(req: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(req, permissions, results)
        if (req == notificationRequest) showCaptureDialog()
    }

    private fun stopCapture() {
        CaptureEndNotice.record(this,CaptureEndCause.OPERATOR_STOP)
        OnDeviceCaptureLifecycle.gate.requestStop()
        OnDeviceAutonomousRuntime.stop("Оператор остановил захват")
        OnDeviceLiveActionControl.stop()
        stopService(Intent(this, CaptureService::class.java))
        FrameStore.clear()
        ocrConsensus.reset()
        identityGuard.reset()
        OnDeviceHandState.reset("Захват остановлен")
        OnDeviceStageBridge.reset("Захват остановлен")
        refreshHandState()
        preview.setImageDrawable(null)
        result.text = ""
        status.text = "Захват остановлен, последний кадр удалён"
    }

    private fun emergencyStop() {
        CaptureEndNotice.record(this,CaptureEndCause.EMERGENCY_STOP)
        guidedLaunch = null
        OperatorStopStore.stop(this)
        OnDeviceRealFrameRegions.clear()
        OnDeviceCaptureLifecycle.gate.requestStop()
        // Persist STOP before stopping the service; no acknowledgement dialog.
        stopService(Intent(this, CaptureService::class.java))
        FrameStore.clear()
        ocrConsensus.reset()
        identityGuard.reset()
        OnDeviceHandState.reset("Аварийный STOP")
        OnDeviceStageBridge.reset("Аварийный STOP")
        refreshHandState()
        preview.setImageDrawable(null)
        result.text = ""
        status.text = "АВАРИЙНЫЙ STOP — захват и локальная обработка выключены"
        updateArmStatus()
    }

    private fun refreshFrame() {
        refreshHandState()
        val now = SystemClock.elapsedRealtime()
        val frame = FrameStore.previewForOperator(now, OperatorStopStore.isStopped(this))
        if (frame == null) {
            preview.setImageDrawable(null)
            val reason = when {
                OperatorStopStore.isStopped(this) -> "STOP включён: просмотр скрыт"
                !FrameStore.isCapturing -> "Служба захвата остановлена"
                FrameStore.receivedImages == 0L ->
                    "MediaProjection пока не передал изображения"
                FrameStore.latest == null ->
                    "Изображения поступают, но текущий JPEG отклонён проверкой окна/поверхности"
                else -> "Последний JPEG недоступен для просмотра или устарел"
            }
            status.text = "Нет снимка. $reason. Захват: ${FrameStore.isCapturing}; " +
                "получено изображений: ${FrameStore.receivedImages}; " +
                "текущий JPEG: ${FrameStore.latest?.seq ?: "нет"}. ${FrameStore.captureError}"
            return
        }
        preview.setImageBitmap(BitmapFactory.decodeByteArray(frame.jpeg, 0, frame.jpeg.size))
        val age = now - frame.capturedAtMs
        status.text = "Последний снимок — ТОЛЬКО ПРОСМОТР, не текущее игровое состояние. " +
            (if (CaptureObservationMode.isSpectator())
                "НАБЛЮДАТЕЛЬ: JPEG просмотра ${frame.width}×${frame.height}; " +
                    "открытые общие карты читаются отдельно из полного экрана. "
            else "ИГРОК: ML Kit OCR получает JPEG ${frame.width}×${frame.height}; " +
                    "карты читаются прежним алгоритмом 540×1170. ") +
            "JPEG ${frame.jpeg.size / 1024} КиБ · возраст ${age} мс"
    }

    private fun inspectFrameOnPhone() {
        val frame = FrameStore.latest
        val health = FrameStore.localFrameHealth
        val age = frame?.let { SystemClock.elapsedRealtime() - it.capturedAtMs }
        if (health == null || age == null) { status.text = "Свежий кадр отсутствует"; return }
        val usable = health.usable && age in 0L..8000L && !OperatorStopStore.isStopped(this)
        status.text = "${if (usable) "Кадр различим" else "Кадр непригоден"}; " +
            "причина: ${if (age > 8000L) "stale_frame" else health.reason}; " +
            "яркость ${health.meanLuma}, контраст ${health.contrast}, " +
            "тёмных ${health.darkPercent}%, возраст ${age} мс"
    }

    private fun recognizeTextOnPhone() {
        if (OperatorStopStore.isStopped(this)) { status.text = "STOP: распознавание выключено"; return }
        val frame = FrameStore.latest
        val health = FrameStore.localFrameHealth
        if (frame == null || health?.usable != true ||
            SystemClock.elapsedRealtime() - frame.capturedAtMs !in 0L..8000L) {
            status.text = "Нужен свежий различимый кадр"
            return
        }
        val epoch = FrameStore.captureEpoch
        val originAtRequest = FrameStore.windowOrigin
        val ticket = OcrFrameProvenance.ticket(frame, originAtRequest)
        if (OcrFrameProvenance.check(ticket, frame, originAtRequest, epoch,
                SystemClock.elapsedRealtime(), OperatorStopStore.isStopped(this)) != OcrFrameCheck.VALID_DIAGNOSTIC) {
            ocrConsensus.reset()
            identityGuard.reset()
            status.text = "OCR отменено: кадр и поколение окна не совпадают"
            return
        }
        status.text = "Локальное OCR на Android…"
        OnDeviceTextRecognition.inspectStructured(frame.jpeg.copyOf()) { response ->
            runOnUiThread {
                // Race-safe final check: a same-package modal changes windowGeneration.
                val check = OcrFrameProvenance.check(ticket, FrameStore.latest,
                    FrameStore.windowOrigin, FrameStore.captureEpoch,
                    SystemClock.elapsedRealtime(), OperatorStopStore.isStopped(this))
                if (check != OcrFrameCheck.VALID_DIAGNOSTIC) {
                    ocrConsensus.reset()
                    identityGuard.reset()
                    result.text = ""
                    status.text = "OCR отменено: STOP, смена окна или устаревший кадр"
                } else result.text = response.fold(
                    onSuccess = {
                        val agreement = ocrConsensus.observe(ticket, FrameTextEvidence.parse(it.lines))
                        // No independently authenticated table+hand producer is wired here.
                        // Never infer a table ID from the observed Android package, cards or OCR.
                        val binding = identityGuard.inspect(null, ticket, agreement,
                            SystemClock.elapsedRealtime(), OperatorStopStore.isStopped(this))
                        it.summary() + "\n\nПроверка двух кадров: ${agreement.reason}" +
                            "\nПривязка к столу/раздаче: ${binding.reason}"
                    },
                    onFailure = {
                        ocrConsensus.reset()
                        identityGuard.reset()
                        "OCR ошибка: ${it.message}"
                    })
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        recoveryTarget?.let { outState.putString("capture_recovery_package", it.pkg) }
    }

    override fun onDestroy() {
        recoveryDialog?.dismiss()
        super.onDestroy()
    }

    override fun onStart() {
        // Called before the Activity becomes visible; block new capture publications.
        AppVisibilityGate.onActivityVisible()
        super.onStart()
    }

    override fun onStop() {
        // A new background generation allows read-only capture in another app.
        // This does NOT establish that the other app is the intended poker table.
        AppVisibilityGate.onActivityHidden()
        OnDeviceAnalysisReport.event(this,"app_closed","Activity.onStop; экран оператора скрыт")
        super.onStop()
    }

    override fun onPause() {
        cloudHandler.removeCallbacks(cloudUiTick)
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        cloudHandler.removeCallbacks(cloudUiTick)
        cloudHandler.post(cloudUiTick)
        if (::cloudStatus.isInitialized) cloudStatus.text = ChatGptCloudBridge.statusDetail(this)
        // Never leave a previously displayed external screenshot in the operator UI.
        if (::preview.isInitialized) preview.setImageDrawable(null)
        updateArmStatus()
    }
}
