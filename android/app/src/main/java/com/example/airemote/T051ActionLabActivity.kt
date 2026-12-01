package com.example.airemote

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * T051 — real OS Accessibility tap test, but ONLY to this app's CHECK button.
 * The GPT reply and hand are deliberately synthetic and clearly labelled.
 * This Activity never reads 1win, never places a wager, and has no live
 * authority over the actual player pipeline.
 */
class T051ActionLabActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var output: TextView
    private lateinit var checkTarget: Button
    private lateinit var status: TextView
    private lateinit var batchStatus: TextView
    private var batchButton: Button? = null
    private val extendedDiagnostics get() = intent.getBooleanExtra("EXTENDED_DIAGNOSTICS", false)
    private val batchScenarios = listOf(T051LabScenario.CHECK_OK, T051LabScenario.RAISE_REJECTED, T051LabScenario.MISSING_RECEIPT)
    private val batchReports = mutableListOf<T051LabReport>()
    private var batchRunning = false
    private var batchIndex = 0
    private var batchStartedAtMs = 0L
    private var batchElapsedMs = 0L
    private var batchToken = -1L
    private var batchOutcome = "NOT_RUN"
    private var pendingExport: String? = null
    private var autoStartConsumed = false
    private var extended: SnowdenDiagnosticSuite? = null
    private var extendedRunning = false
    private var extendedOutcome = "NOT_RUN"
    private val inputTrace = mutableListOf<String>()
    private val inputTraceReports = mutableListOf<List<String>>()
    private fun traceInput(message: String) {
        if (!batchRunning || inputTrace.size >= 40) return
        inputTrace.add(message)
        android.util.Log.i("Code104Lab", message)
    }

    private fun traceTouch(source: String, event: android.view.MotionEvent) {
        if (!batchRunning) return
        val action = when (event.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> "DOWN"
            android.view.MotionEvent.ACTION_UP -> "UP"
            android.view.MotionEvent.ACTION_CANCEL -> "CANCEL"
            else -> return
        }
        traceInput("$source $action x=${event.rawX.toInt()} y=${event.rawY.toInt()}")
    }

    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        traceTouch("window", event)
        return super.dispatchTouchEvent(event)
    }

    private val refresh = object : Runnable {
        override fun run() {
            val machine = T051LabSession.machine
            machine.tick(SystemClock.elapsedRealtime())
            if (batchRunning) advanceBatch()
            if (extendedRunning && machine.currentToken() != batchToken) stopExtended()
            if (::output.isInitialized) {
                val report = machine.report()
                val text = report.events.joinToString("\n") +
                    "\n\nСТАТУС: ${report.phase}\nПРИЧИНА: ${report.reason}"
                if (output.text.toString() != text) output.text = text
            }
            if (::status.isInitialized) {
                val ready = OperatorStopStore.isStopped(this@T051ActionLabActivity) &&
                    !FrameStore.isCapturing
                status.text = if (ready)
                    "ТЕСТОВЫЙ РЕЖИМ: STOP активен, захват экрана выключен. " +
                        "Все касания только по кнопке этого экрана."
                else "БЛОКИРОВКА: включите STOP и остановите захват перед испытаниями."
            }
            handler.postDelayed(this, 250L)
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(18, 8, 18, 12)
        }
        root.setOnApplyWindowInsetsListener { view, insets ->
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or
                    WindowInsets.Type.displayCutout())
                view.setPadding(18 + bars.left, 8 + bars.top, 18 + bars.right,
                    12 + bars.bottom)
            }
            insets
        }
        val scroll = ScrollView(this).apply { addView(root) }
        setContentView(scroll)
        scroll.requestApplyInsets()
        scroll.setBackgroundColor(getColor(R.color.snowden_night))
        fun heading(message: String, size: Float) {
            root.addView(TextView(this).apply {
                text = message
                textSize = size
                setTextColor(getColor(R.color.snowden_ink))
                setPadding(0, 6, 0, 8)
            })
        }
        fun button(text: String, click: () -> Unit): Button {
            val b = Button(this).apply {
                this.text = text
                isAllCaps = false
                setTextColor(Color.WHITE)
                backgroundTintList = null
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(getColor(R.color.snowden_surface))
                    cornerRadius = 12f * resources.displayMetrics.density
                }
                minHeight = (52f * resources.displayMetrics.density).toInt()
                setOnClickListener { click() }
            }
            root.addView(b, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = (4f * resources.displayMetrics.density).toInt()
                    bottomMargin = (4f * resources.displayMetrics.density).toInt()
                })
            return b
        }
        heading("Диагностика", 26f)
        // Fixed-size target precedes all changing status text; its position
        // cannot move when the result or instruction wraps to another line.
        checkTarget = Button(this).apply {
            text = "Тестовая область · не нажимать"
            isAllCaps = false
            textSize = 15f
            setTextColor(Color.WHITE)
            backgroundTintList = null
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(getColor(R.color.snowden_border))
                cornerRadius = 12f * resources.displayMetrics.density
            }
            setOnTouchListener { _, event ->
                if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
                    parent.requestDisallowInterceptTouchEvent(true)
                }
                traceTouch("target", event)
                if (T051LabSession.receiveTargetTouch(applicationContext, event)) {
                    traceInput("target native receipt accepted=true")
                }
                true
            }
        }
        root.addView(checkTarget, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, (64f * resources.displayMetrics.density).toInt()))
        status = TextView(this).apply {
            textSize = 13f
            setTextColor(getColor(R.color.snowden_error))
            root.addView(this)
        }
        if (!extendedDiagnostics) {
            batchButton = button("Запустить диагностику") { startBatch() }
        }
        batchStatus = TextView(this).apply {
            textSize = 15f
            setTextColor(getColor(R.color.snowden_accent))
            text = "Три проверки выполняются автоматически."
            root.addView(this)
        }
        button("STOP — остановить") {
            OperatorStopStore.stop(applicationContext)
            stopExtended()
        }.setBackgroundResource(R.drawable.snowden_stop)
        if (!extendedDiagnostics) button("Сохранить отчёт (JSON)") { exportBatch() }
        heading("Результаты · локальные проверки без сети и внешних приложений", 13f)
        output = TextView(this).apply {
            textSize = 13f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(getColor(R.color.snowden_muted))
            setPadding(6, 12, 6, 20)
            text = "Здесь появятся результаты."
            root.addView(this)
        }
    }

    private fun startBatch() {
        if (batchRunning || extendedRunning) return
        if (!OperatorStopStore.isStopped(this) || FrameStore.isCapturing) {
            batchStatus.text = "Нужны активный STOP и выключенный захват."
            return
        }
        extended = null
        extendedOutcome = "NOT_RUN"
        batchReports.clear()
        inputTraceReports.clear()
        batchStartedAtMs = SystemClock.elapsedRealtime()
        if (LiveForegroundProbe.activeService() == null) {
            batchToken = T051LabSession.machine.currentToken()
            finishBatch("ACCESSIBILITY_UNAVAILABLE")
            return
        }
        batchRunning = true
        batchOutcome = "RUNNING"
        batchButton?.isEnabled = false
        batchIndex = 0
        launchBatchScenario()
    }

    private fun launchBatchScenario() {
        if (!batchRunning) return
        inputTrace.clear()
        batchStatus.text = "Лаборатория: ${batchIndex + 1} / ${batchScenarios.size}"
        startScenario(batchScenarios[batchIndex])
        batchToken = T051LabSession.machine.currentToken()
    }

    private fun finishBatch(outcome: String) {
        batchRunning = false
        batchOutcome = outcome
        batchElapsedMs = SystemClock.elapsedRealtime() - batchStartedAtMs
        batchButton?.isEnabled = true
        batchStatus.text = "Результат: $outcome · завершено ${batchReports.size}/${batchScenarios.size}"
        if (extendedDiagnostics) {
            if (outcome == "STOPPED") saveUnifiedReport()
            else startExtended()
        }
    }

    private fun startExtended() {
        extendedRunning = true
        extendedOutcome = "RUNNING"
        batchButton?.isEnabled = false
        extended = SnowdenDiagnosticSuite(applicationContext,
            stillSafe = { T051LabSession.machine.currentToken() == batchToken &&
                OperatorStopStore.isStopped(this) && !FrameStore.isCapturing },
            progress = { batchStatus.text = "Проверка системы · $it" },
            completed = { cancelled ->
                if (cancelled) stopExtended()
                else {
                    extendedRunning = false
                    extendedOutcome = "COMPLETED"
                    batchButton?.isEnabled = true
                    batchStatus.text = "Проверки завершены. Отчёт доступен в журнале."
                    saveUnifiedReport()
                }
            }).also { it.start() }
    }

    private fun stopExtended() {
        if (!extendedRunning) return
        extended?.stop()
        extendedRunning = false
        extendedOutcome = "STOPPED"
        batchButton?.isEnabled = true
        batchStatus.text = "Диагностика остановлена. Частичный отчёт доступен в журнале."
        saveUnifiedReport()
    }

    private fun advanceBatch() {
        val report = T051LabSession.machine.report()
        if (!OperatorStopStore.isStopped(this) || FrameStore.isCapturing ||
            report.token != batchToken || report.phase == T051LabPhase.STOPPED) {
            finishBatch("STOPPED")
            return
        }
        if (report.phase !in setOf(T051LabPhase.BLOCKED, T051LabPhase.CONFIRMED,
                T051LabPhase.FAILED, T051LabPhase.TIMED_OUT)) return
        batchReports.add(report)
        inputTraceReports.add(inputTrace.toList())
        val expected = when (batchScenarios[batchIndex]) {
            T051LabScenario.CHECK_OK -> report.phase == T051LabPhase.CONFIRMED
            T051LabScenario.RAISE_REJECTED -> report.phase == T051LabPhase.BLOCKED &&
                report.reason.contains("NOT_LEGAL")
            T051LabScenario.MISSING_RECEIPT -> report.phase == T051LabPhase.TIMED_OUT &&
                report.events.any { it.startsWith("05 · Android подтвердил") }
        }
        if (!expected) {
            finishBatch("FAILED")
            return
        }
        batchIndex++
        if (batchIndex == batchScenarios.size) finishBatch("PASS")
        else launchBatchScenario()
    }

    private fun exportBatch() {
        if (batchRunning || extendedRunning || (batchReports.isEmpty() && extended == null)) {
            batchStatus.text = "Сначала завершите лабораторную диагностику."
            return
        }
        pendingExport = reportJson()
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            putExtra(Intent.EXTRA_TITLE, "snowden-lab-diagnostics.json")
        }, 610)
    }

    private fun saveUnifiedReport() {
        try {
            SnowdenDiagnosticReport.save(this, reportJson())
        } catch (_: java.io.IOException) {
            batchStatus.text = "Ошибка сохранения отчёта. Запустите диагностику повторно."
        }
    }

    private fun reportJson(): String {
        val results = org.json.JSONArray()
        batchReports.forEachIndexed { index, report ->
            results.put(org.json.JSONObject()
                .put("scenario", report.scenario?.name)
                .put("phase", report.phase.name)
                .put("reason", report.reason)
                .put("events", org.json.JSONArray(report.events))
                .put("input_trace", org.json.JSONArray(inputTraceReports.getOrElse(index) { emptyList() })))
        }
        return org.json.JSONObject()
            .put("schema", "snowden.lab.batch.v2")
            .put("scope", if (extended == null) "synthetic_local_only_no_cloud_no_external_apps"
                else "isolated_lab_and_system_checks")
            .put("outcome", batchOutcome)
            .put("duration_ms", if (extended == null) batchElapsedMs else
                SystemClock.elapsedRealtime() - batchStartedAtMs)
            .put("generated_at_epoch_ms", System.currentTimeMillis())
            .put("android_api", android.os.Build.VERSION.SDK_INT)
            .put("app_version", packageManager.getPackageInfo(packageName, 0).versionName)
            .put("expected_count", batchScenarios.size)
            .put("results", results)
            .put("system_outcome", extendedOutcome)
            .put("system_results", extended?.results() ?: org.json.JSONArray()).toString(2)

    }

    @Deprecated("Activity document export")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 610) return
        val report = pendingExport
        pendingExport = null
        if (resultCode != RESULT_OK || report == null) return
        val uri = data?.data ?: return
        try {
            val stream = contentResolver.openOutputStream(uri)
                ?: throw java.io.IOException("No output stream")
            stream.use { it.write(report.toByteArray(Charsets.UTF_8)) }
            batchStatus.text = "Лабораторный отчёт сохранён"
        } catch (_: Exception) {
            batchStatus.text = "Ошибка сохранения отчёта; попробуйте экспорт снова"
        }
    }

    private fun startScenario(scenario: T051LabScenario) {
        if (!OperatorStopStore.isStopped(this)) {
            status.text = "ЗАПРЕЩЕНО: сначала включите STOP в главном окне."
            return
        }
        if (FrameStore.isCapturing) {
            status.text = "ЗАПРЕЩЕНО: сначала остановите захват экрана."
            return
        }
        val machine = T051LabSession.machine
        val now = SystemClock.elapsedRealtime()
        val ticket = machine.start(scenario, now)
        val decision = T051LabContractFixture.evaluate(now, scenario)
        if (!machine.review(ticket, decision.accepted, decision.reason)) return
        // Only our own onscreen test Button is an allowed destination.
        // Android gesture coordinates are in screen space, not root-view space.
        // Only accept a fully visible, measured control in the focused test window.
        val local = Rect()
        val location = IntArray(2)
        checkTarget.getLocationOnScreen(location)
        val rect = Rect(location[0], location[1],
            location[0] + checkTarget.width, location[1] + checkTarget.height)
        traceInput("target screen bounds=$rect center=${rect.centerX()},${rect.centerY()} focus=${hasWindowFocus()} display=${checkTarget.display?.displayId}")
        if (!hasWindowFocus() || !checkTarget.isShown ||
            !checkTarget.getLocalVisibleRect(local) ||
            local.width() != checkTarget.width || local.height() != checkTarget.height ||
            !T051LabSession.register(ticket, rect)) {
            machine.reject(ticket, "INVALID_TARGET")
            return
        }
        val service = LiveForegroundProbe.activeService()
        if (service == null) {
            machine.reject(ticket, "NO_ACCESSIBILITY")
            return
        }
        if (!machine.dispatched(ticket)) return
        // System-level Android dispatchGesture; NOT View.performClick().
        service.dispatchT051LabGesture(ticket, rect.centerX(), rect.centerY()) { completed ->
            traceInput("android callback completed=$completed")
            machine.gestureResult(ticket, completed)
        }
    }

    override fun onResume() {
        super.onResume()
        T051LabSession.onVisible()
        handler.removeCallbacks(refresh)
        handler.post(refresh)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !autoStartConsumed && ::checkTarget.isInitialized &&
            intent.getBooleanExtra("AUTO_LAB_BATCH", false)) {
            autoStartConsumed = true
            // Wait for the first layout with final system bar insets.
            checkTarget.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    if (!checkTarget.isLaidOut || checkTarget.width == 0 || checkTarget.height == 0) return true
                    checkTarget.viewTreeObserver.removeOnPreDrawListener(this)
                    checkTarget.post { if (hasWindowFocus() && !isFinishing) startBatch() }
                    return true
                }
            })
            checkTarget.invalidate()
        }
    }

    override fun onPause() {
        if (batchRunning) finishBatch("STOPPED")
        stopExtended()
        T051LabSession.onHidden()
        handler.removeCallbacks(refresh)
        super.onPause()
    }
}
