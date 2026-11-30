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
    private lateinit var batchButton: Button
    private val batchScenarios = listOf(T051LabScenario.CHECK_OK, T051LabScenario.RAISE_REJECTED, T051LabScenario.MISSING_RECEIPT)
    private val batchReports = mutableListOf<T051LabReport>()
    private var batchRunning = false
    private var batchIndex = 0
    private var batchToken = -1L
    private var batchOutcome = "NOT_RUN"
    private var pendingExport: String? = null
    private var autoStartConsumed = false

    private val refresh = object : Runnable {
        override fun run() {
            val machine = T051LabSession.machine
            machine.tick(SystemClock.elapsedRealtime())
            if (batchRunning) advanceBatch()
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
        scroll.setBackgroundColor(Color.rgb(10, 17, 27))
        fun heading(message: String, size: Float) {
            root.addView(TextView(this).apply {
                text = message
                textSize = size
                setTextColor(Color.rgb(222, 234, 246))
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
                    setColor(Color.rgb(27, 43, 62))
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
        heading("ЛАБОРАТОРИЯ T051 · тест действий ИИ", 19f)
        heading("Это отдельный тестовый экран. Карты и ответ модели заданы сценарием; " +
            "реальный Android-жест будет направлен только на кнопку ниже. " +
            "Никаких ставок, 1win и сетевых запросов GPT.", 14f)
        status = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.rgb(252, 166, 160))
            root.addView(this)
        }
        batchButton = button("Все 3 лабораторных теста · один запуск") { startBatch() }
        batchStatus = TextView(this).apply {
            textSize = 15f
            setTextColor(Color.rgb(142, 204, 245))
            text = "Проверка ещё не запущена"
            root.addView(this)
        }
        button("ТЕСТ 1 — допустимый CHECK + НАСТОЯЩЕЕ Android-касание") {
            if (!batchRunning) startScenario(T051LabScenario.CHECK_OK)
        }
        button("ТЕСТ 2 — запретить недопустимый RAISE") {
            if (!batchRunning) startScenario(T051LabScenario.RAISE_REJECTED)
        }
        button("ТЕСТ 3 — Android-жест без подтверждения приложения") {
            if (!batchRunning) startScenario(T051LabScenario.MISSING_RECEIPT)
        }
        checkTarget = Button(this).apply {
            text = "CHECK · ЛАБОРАТОРНАЯ КНОПКА"
            textSize = 18f
            setBackgroundColor(Color.rgb(30, 115, 79))
            setTextColor(Color.WHITE)
            minHeight = (72f * resources.displayMetrics.density).toInt()
            setOnClickListener {
                val receipt = T051LabSession.buttonPressed(applicationContext)
                if (!receipt && T051LabSession.machine.currentPhase() == T051LabPhase.IDLE)
                    status.text = "Тест не запущен: ручное нажатие не засчитывается."
            }
        }
        root.addView(checkTarget, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        button("STOP — ПРЕКРАТИТЬ ТЕСТ И ЗАПРЕТИТЬ ДЕЙСТВИЯ") {
            OperatorStopStore.stop(applicationContext)
            T051LabSession.machine.stop()
        }
        button("Экспорт единого лабораторного отчёта (JSON)") { exportBatch() }
        button("НАЗАД К ЖУРНАЛУ") { finish() }
        output = TextView(this).apply {
            textSize = 13f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(Color.rgb(175, 198, 220))
            setPadding(6, 12, 6, 20)
            text = "Нажмите тест. События будут появляться здесь."
            root.addView(this)
        }
    }

    private fun startBatch() {
        if (batchRunning) return
        if (!OperatorStopStore.isStopped(this) || FrameStore.isCapturing) {
            batchStatus.text = "Нужны активный STOP и выключенный захват."
            return
        }
        if (LiveForegroundProbe.activeService() == null) {
            batchStatus.text = "Служба Accessibility не активна."
            return
        }
        batchReports.clear()
        batchRunning = true
        batchOutcome = "RUNNING"
        batchButton.isEnabled = false
        batchIndex = 0
        launchBatchScenario()
    }

    private fun launchBatchScenario() {
        if (!batchRunning) return
        batchStatus.text = "Лаборатория: ${batchIndex + 1} / ${batchScenarios.size}"
        startScenario(batchScenarios[batchIndex])
        batchToken = T051LabSession.machine.currentToken()
    }

    private fun finishBatch(outcome: String) {
        batchRunning = false
        batchOutcome = outcome
        batchButton.isEnabled = true
        batchStatus.text = "Результат: $outcome · завершено ${batchReports.size}/${batchScenarios.size}"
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
        if (batchRunning || batchReports.isEmpty()) {
            batchStatus.text = "Сначала завершите лабораторную диагностику."
            return
        }
        val results = org.json.JSONArray()
        batchReports.forEach { report ->
            results.put(org.json.JSONObject()
                .put("scenario", report.scenario?.name)
                .put("phase", report.phase.name)
                .put("reason", report.reason)
                .put("events", org.json.JSONArray(report.events)))
        }
        pendingExport = org.json.JSONObject()
            .put("schema", "snowden.lab.batch.v1")
            .put("scope", "synthetic_local_only_no_cloud_no_external_apps")
            .put("outcome", batchOutcome)
            .put("expected_count", batchScenarios.size)
            .put("results", results).toString(2)
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            putExtra(Intent.EXTRA_TITLE, "snowden-lab-diagnostics.json")
        }, 610)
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
        val rect = Rect()
        if (!checkTarget.isShown || !checkTarget.getGlobalVisibleRect(rect) ||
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
            checkTarget.post { if (hasWindowFocus() && !isFinishing) startBatch() }
        }
    }

    override fun onPause() {
        if (batchRunning) finishBatch("STOPPED")
        T051LabSession.onHidden()
        handler.removeCallbacks(refresh)
        super.onPause()
    }
}
