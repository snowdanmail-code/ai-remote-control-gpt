package com.example.airemote

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.random.Random

class SnowdenTrainingActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private var current: String? = null
    private lateinit var deal: Button
    private lateinit var status: TextView
    private lateinit var cards: TextView
    private lateinit var statistics: TextView
    private lateinit var chart: SnowdenTrainingChart
    private lateinit var moves: TextView
    private lateinit var core: SnowdenCoreView
    private var requestStarted = 0L
    private val watchRequest = object : Runnable {
        override fun run() {
            val id = current ?: return
            when {
                !SnowdenTrainingRun.isActive(id) || !OperatorStopStore.isStopped(this@SnowdenTrainingActivity) ||
                    FrameStore.isCapturing -> finishTurn("Учебная раздача остановлена.")
                SystemClock.elapsedRealtime() - requestStarted >= SnowdenTrainingRun.MAX_REPLY_MS ->
                    finishTurn("Время ожидания истекло. Учебное действие отменено.")
                else -> handler.postDelayed(this, 200L)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(18))
            setBackgroundColor(getColor(R.color.snowden_night))
        }
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(content) }
        setContentView(root)
        root.setOnApplyWindowInsetsListener { view, insets ->
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(dp(18) + bars.left, dp(8) + bars.top, dp(18) + bars.right, dp(12) + bars.bottom)
            } else {
                @Suppress("DEPRECATION")
                view.setPadding(dp(18), dp(8) + insets.systemWindowInsetTop, dp(18), dp(12) + insets.systemWindowInsetBottom)
            }
            insets
        }
        fun label(value: String, size: Float) = TextView(this).apply {
            text = value
            textSize = size
            setTextColor(Color.WHITE)
            setPadding(0, dp(8), 0, dp(8))
            content.addView(this)
        }
        fun button(value: String, parent: LinearLayout = content, onClick: () -> Unit) = Button(this).apply {
            text = value
            isAllCaps = false
            minHeight = dp(48)
            setTextColor(getColor(R.color.snowden_night))
            backgroundTintList = null
            setBackgroundResource(R.drawable.snowden_training_button)
            setOnClickListener { onClick() }
            parent.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
        button("STOP  ·  Прекратить все действия", root) {
            OperatorStopStore.stop(applicationContext)
            finishTurn("STOP активен. Учебная сессия остановлена.")
        }.apply {
            backgroundTintList = null
            setBackgroundResource(R.drawable.snowden_stop)
            setTextColor(Color.WHITE)
            val stopIcon = SnowdenConsoleIcon(SnowdenConsoleIcon.Kind.STOP, Color.WHITE)
                .apply { setBounds(0, 0, dp(19), dp(19)) }
            setCompoundDrawablesRelative(stopIcon, null, null, null)
            compoundDrawablePadding = dp(8)
            setPadding(dp(18), paddingTop, dp(18), paddingBottom)
        }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        label("Учебный стол", 25f).setTypeface(null, Typeface.BOLD)
        label("Виртуальные фишки · один соперник по сценарию · до 4 запросов за раздачу", 14f)
            .setTextColor(getColor(R.color.snowden_muted))
        core = SnowdenCoreView(this).apply {
            motionEnabled = getSharedPreferences("snowden_appearance", MODE_PRIVATE)
                .getBoolean("motion", true)
        }
        content.addView(core, LinearLayout.LayoutParams(-1, dp(200)))
        statistics = label("", 15f)
        cards = label("Холдем · префлоп, флоп, тёрн и ривер", 18f)
        moves = label("", 14f)
        status = label("Для раздачи нужны разрешение на запросы ChatGPT, включённый STOP и выключенный захват.", 15f)
        status.background = android.graphics.drawable.GradientDrawable().apply {
            setColor(getColor(R.color.snowden_surface))
            setStroke(dp(1), getColor(R.color.snowden_border))
            cornerRadius = dp(14).toFloat()
        }
        status.setPadding(dp(14), dp(12), dp(14), dp(12))
        deal = button("Раздать и запросить ходы ChatGPT") { startHand() }
        chart = SnowdenTrainingChart(this)
        content.addView(chart, LinearLayout.LayoutParams(-1, dp(155)).apply { topMargin = dp(16) })
        button("Вернуться на главную") { finish() }
        refreshStatistics()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    private val progress by lazy { getSharedPreferences("snowden_training", Context.MODE_PRIVATE) }

    private fun refreshStatistics() {
        statistics.text = "Раздач: ${progress.getLong("hands", 0)} · " +
            "Результат: ${progress.getLong("chips", 0)} фишек"
        chart.balances = snowdenRecentBalances(progress)
    }

    private fun saveResult(change: Int): Boolean {
        val total = progress.getLong("chips", 0) + change
        return progress.edit()
            .putLong("hands", progress.getLong("hands", 0) + 1)
            .putLong("chips", total)
            .putString("recent_balances", (snowdenRecentBalances(progress) + total).takeLast(20).joinToString(","))
            .commit()
    }

    private fun startHand() {
        if (current != null) return
        if (!OperatorStopStore.isStopped(this) || FrameStore.isCapturing) {
            status.text = "Включите STOP и завершите захват перед учебной раздачей."
            return
        }
        moves.text = ""
        requestTurn(SnowdenTrainingHand(Random.nextInt()))
    }

    private fun requestTurn(hand: SnowdenTrainingHand) {
        if (!OperatorStopStore.isStopped(this) || FrameStore.isCapturing) {
            finishTurn("Учебная раздача остановлена.")
            return
        }
        val started = SystemClock.elapsedRealtime()
        val id = SnowdenTrainingRun.start()
        current = id
        requestStarted = started
        deal.isEnabled = false
        cards.text = "${hand.street.title} · Банк ${hand.pot} · Колл ${hand.call}\n" +
            "Ваши карты  ${hand.hero.joinToString("  ")}\n" +
            "Стол  ${hand.board.joinToString("  ").ifEmpty { "карты ещё не открыты" }}"
        status.text = "ChatGPT выбирает ход…"
        core.state = SnowdenCoreView.State.WORKING
        handler.postDelayed(watchRequest, 200L)
        ChatGptCloudBridge.askTrainingDecision(applicationContext, hand.prompt(id),
            { SnowdenTrainingRun.isActive(id) }) { reply, error ->
            runOnUiThread {
                if (current != id || isFinishing || isDestroyed) return@runOnUiThread
                val elapsed = SystemClock.elapsedRealtime() - started
                val action = SnowdenTrainingRun.consume(id, reply, elapsed, hand.actions)
                if (action == null || !OperatorStopStore.isStopped(this) || FrameStore.isCapturing) {
                    finishTurn(error ?: "Ход отклонён. Сессия остановлена или ответ не прошёл проверку.")
                    return@runOnUiThread
                }
                val step = checkNotNull(hand.apply(action))
                moves.append("${step.street.title} · ${step.action.name} · ${elapsed} мс\n")
                handler.removeCallbacks(watchRequest)
                val result = hand.result
                if (result == null) {
                    requestTurn(hand)
                } else if (saveResult(result.change)) {
                    if (result.showdown) cards.append("\nСоперник  ${hand.opponent.joinToString("  ")}")
                    refreshStatistics()
                    finishTurn("Раздача завершена · ${"%+d".format(result.change)} фишек")
                } else finishTurn("Ошибка сохранения учебной раздачи.")
            }
        }
    }

    private fun finishTurn(message: String) {
        current?.let { SnowdenTrainingRun.cancel(it) }
        current = null
        handler.removeCallbacks(watchRequest)
        status.text = message
        core.state = SnowdenCoreView.State.STOPPED
        deal.isEnabled = true
    }

    override fun onPause() {
        if (current != null) finishTurn("Учебная раздача остановлена.")
        super.onPause()
    }
}
