package com.example.airemote

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.os.Bundle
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
    private lateinit var core: SnowdenCoreView
    private val timeout = Runnable { finishTurn("Время ожидания истекло. Учебное действие отменено.") }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(18))
            setBackgroundColor(0xff0a111b.toInt())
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
            setOnClickListener { onClick() }
            parent.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        button("STOP  ·  Прекратить все действия", root) {
            OperatorStopStore.stop(applicationContext)
            finishTurn("STOP активен. Учебная сессия остановлена.")
        }.apply {
            backgroundTintList = null
            setBackgroundResource(R.drawable.snowden_stop)
            setTextColor(Color.WHITE)
        }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        label("Учебный стол", 25f)
        core = SnowdenCoreView(this)
        content.addView(core, LinearLayout.LayoutParams(-1, dp(200)))
        statistics = label("", 15f)
        cards = label("Холдем · ривер · один соперник", 18f)
        status = label("Для раздачи нужны разрешение на запросы ChatGPT, включённый STOP и выключенный захват.", 15f)
        deal = button("Раздать и запросить ход ChatGPT") { startTurn() }
        button("Вернуться на главную") { finish() }
        refreshStatistics()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    private val progress by lazy { getSharedPreferences("snowden_training", Context.MODE_PRIVATE) }

    private fun refreshStatistics() {
        statistics.text = "Раздач: ${progress.getLong("hands", 0)} · " +
            "Результат: ${progress.getLong("chips", 0)} фишек"
    }

    private fun startTurn() {
        if (current != null) return
        if (!OperatorStopStore.isStopped(this) || FrameStore.isCapturing) {
            status.text = "Включите STOP и завершите захват перед учебной раздачей."
            return
        }
        val hand = SnowdenTrainingHand(Random.nextInt())
        val started = SystemClock.elapsedRealtime()
        val id = SnowdenTrainingRun.start()
        current = id
        deal.isEnabled = false
        cards.text = "Ваши карты  ${hand.hero.joinToString("  ")}\n" +
            "Стол  ${hand.board.joinToString("  ")}\nБанк ${hand.pot} · Колл ${hand.call}"
        status.text = "ChatGPT выбирает ход…"
        core.state = SnowdenCoreView.State.WORKING
        handler.postDelayed(timeout, 45_000L)
        ChatGptCloudBridge.askTrainingDecision(applicationContext, hand.prompt(id),
            { SnowdenTrainingRun.isActive(id) }) { reply, error ->
            runOnUiThread {
                if (current != id || isFinishing || isDestroyed) return@runOnUiThread
                val elapsed = SystemClock.elapsedRealtime() - started
                val action = SnowdenTrainingRun.consume(id, reply, elapsed)
                if (action == null || !OperatorStopStore.isStopped(this) || FrameStore.isCapturing) {
                    finishTurn(error ?: "Ход отклонён. Сессия остановлена или ответ не прошёл проверку.")
                    return@runOnUiThread
                }
                val change = hand.resolve(action)
                val saved = progress.edit().putLong("hands", progress.getLong("hands", 0) + 1)
                    .putLong("chips", progress.getLong("chips", 0) + change).commit()
                if (saved) {
                    if (action == LiveAction.CALL) cards.append("\nСоперник  ${hand.opponent.joinToString("  ")}")
                    refreshStatistics()
                    finishTurn("ChatGPT: ${action.name} · ${elapsed} мс · фишки: ${"%+d".format(change)}")
                } else finishTurn("Ошибка сохранения учебной раздачи.")
            }
        }
    }

    private fun finishTurn(message: String) {
        current?.let { SnowdenTrainingRun.cancel(it) }
        current = null
        handler.removeCallbacks(timeout)
        status.text = message
        core.state = SnowdenCoreView.State.STOPPED
        deal.isEnabled = true
    }

    override fun onPause() {
        if (current != null) finishTurn("Учебная раздача остановлена.")
        super.onPause()
    }
}
