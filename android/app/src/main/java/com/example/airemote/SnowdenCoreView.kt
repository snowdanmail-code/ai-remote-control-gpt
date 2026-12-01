package com.example.airemote

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View

/** Brand artwork is drawn in logical units so it stays sharp at every density. */
internal class SnowdenCoreView(context: Context) : View(context) {
    enum class State(val label: String, val color: Int) {
        OFFLINE("ОЖИДАНИЕ ПОДКЛЮЧЕНИЯ", 0xffa7bcd2.toInt()),
        READY("CHATGPT ПОДКЛЮЧЁН", 0xff58e6be.toInt()),
        WORKING("CHATGPT ОБРАБАТЫВАЕТ ЗАПРОС", 0xff7caeff.toInt()),
        STOPPED("STOP АКТИВЕН", 0xffff8998.toInt())
    }

    var state = State.OFFLINE
        set(value) {
            if (field == value) return
            field = value
            contentDescription = "Визуальное ядро. ${value.label}"
            invalidate()
        }

    var motionEnabled = true
        set(value) {
            field = value
            invalidate()
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val panel = RectF(0f, 0f, 360f, 235f)
    private val ring = RectF()
    private val mark = Path().apply {
        moveTo(180f, 64f)
        lineTo(211f, 80f)
        lineTo(211f, 111f)
        lineTo(180f, 130f)
        lineTo(149f, 111f)
        lineTo(149f, 80f)
        close()
        moveTo(193f, 83f)
        lineTo(174f, 83f)
        lineTo(165f, 92f)
        lineTo(186f, 98f)
        lineTo(193f, 108f)
        lineTo(184f, 116f)
        lineTo(167f, 116f)
    }
    private val panelShader = LinearGradient(0f, 0f, 300f, 235f,
        intArrayOf(0xff142a42.toInt(), 0xff0b1426.toInt()), null, Shader.TileMode.CLAMP)
    private val glow = RadialGradient(180f, 96f, 100f,
        intArrayOf(0x5652a9ff, 0x0052a9ff), null, Shader.TileMode.CLAMP)
    private val regular = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val title = Typeface.create("sans-serif-medium", Typeface.BOLD)

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = "Визуальное ядро. ${state.label}"
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val scale = minOf(width / panel.width(), height / panel.height())
        canvas.save()
        canvas.translate((width - panel.width() * scale) / 2f, (height - panel.height() * scale) / 2f)
        canvas.scale(scale, scale)
        paint.style = Paint.Style.FILL
        paint.shader = panelShader
        canvas.drawRoundRect(panel, 20f, 20f, paint)
        paint.shader = glow
        canvas.drawCircle(180f, 96f, 100f, paint)
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1f
        paint.color = 0x574482a7
        ring.set(108f, 24f, 252f, 168f)
        canvas.drawOval(ring, paint)
        for (i in 0 until 48) {
            val angle = i * Math.PI / 24.0
            val x = kotlin.math.cos(angle).toFloat()
            val y = kotlin.math.sin(angle).toFloat()
            canvas.drawLine(180f + 66f * x, 96f + 66f * y,
                180f + 61f * x, 96f + 61f * y, paint)
        }
        paint.strokeWidth = 2.5f
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = state.color
        val running = motionEnabled && (state == State.WORKING || state == State.READY) && android.animation.ValueAnimator.areAnimatorsEnabled()
        val angle = if (running) if (state == State.WORKING) (SystemClock.uptimeMillis() % 4000L) * 0.09f
            else (SystemClock.uptimeMillis() % 14000L) * (360f / 14000f) else 35f
        canvas.drawArc(ring, angle, 52f, false, paint)
        canvas.drawArc(ring, angle + 180f, 52f, false, paint)
        canvas.drawPath(mark, paint)
        paint.style = Paint.Style.FILL
        paint.textAlign = Paint.Align.CENTER
        paint.typeface = title
        paint.color = Color.WHITE
        paint.textSize = 23f
        canvas.drawText("SNOWDEN AI", 180f, 196f, paint)
        paint.typeface = regular
        paint.color = state.color
        paint.textSize = 10f
        canvas.drawText(state.label, 180f, 218f, paint)
        canvas.restore()
        if (running && isShown && windowVisibility == VISIBLE) postInvalidateDelayed(33)
    }
}
