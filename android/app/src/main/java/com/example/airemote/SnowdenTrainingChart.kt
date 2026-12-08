package com.example.airemote

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View

internal fun snowdenRecentBalances(progress: android.content.SharedPreferences): List<Long> =
    progress.getString("recent_balances", null).orEmpty()
        .split(',').mapNotNull(String::toLongOrNull).takeLast(20)

internal class SnowdenTrainingChart(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Path()
    private val surface = context.getColor(R.color.snowden_surface)
    private val ink = context.getColor(R.color.snowden_ink)
    private val muted = context.getColor(R.color.snowden_muted)
    private val accent = context.getColor(R.color.snowden_accent)
    private val border = context.getColor(R.color.snowden_border)
    private val density = resources.displayMetrics.density
    private var selected = 0

    var balances: List<Long> = emptyList()
        set(value) {
            field = value
            selected = (value.size - 1).coerceAtLeast(0)
            updateDescription()
            invalidate()
        }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        setOnClickListener {
            if (balances.isNotEmpty()) {
                selected = (selected + balances.size - 1) % balances.size
                updateDescription()
                invalidate()
            }
        }
        updateDescription()
    }

    private fun updateDescription() {
        contentDescription = balances.getOrNull(selected)?.let {
            "История баланса. Точка ${selected + 1} из ${balances.size}: $it фишек. Нажмите для предыдущей точки."
        } ?: "История баланса появится после завершения учебной раздачи."
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val margin = 16f * density
        paint.style = Paint.Style.FILL
        paint.color = surface
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), margin, margin, paint)
        paint.color = ink
        paint.textSize = 14f * density
        val current = balances.getOrNull(selected)
        canvas.drawText(current?.let { "Баланс · $it фишек" } ?: "История учебного баланса",
            margin, 25f * density, paint)
        if (current == null) {
            paint.color = muted
            paint.textSize = 12f * density
            canvas.drawText("Появится после первой раздачи", margin, 51f * density, paint)
            return
        }

        val min = balances.min().toDouble()
        val max = balances.max().toDouble()
        val range = (max - min).coerceAtLeast(1.0)
        val left = margin
        val right = width - margin
        val top = 43f * density
        val bottom = height - margin
        fun x(index: Int): Float =
            left + (right - left) * index / (balances.size - 1).coerceAtLeast(1)
        fun y(value: Long): Float = bottom - (bottom - top) * ((value - min) / range).toFloat()
        paint.color = border
        paint.strokeWidth = density
        for (row in 0..2) {
            val guide = top + (bottom - top) * row / 2
            canvas.drawLine(left, guide, right, guide, paint)
        }
        line.rewind()
        line.moveTo(x(0), y(balances.first()))
        balances.forEachIndexed { index, value -> line.lineTo(x(index), y(value)) }
        paint.style = Paint.Style.STROKE
        paint.color = accent
        paint.strokeWidth = 2f * density
        canvas.drawPath(line, paint)
        paint.style = Paint.Style.FILL
        canvas.drawCircle(x(selected), y(current), 4f * density, paint)
    }
}
