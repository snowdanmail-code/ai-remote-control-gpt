package com.example.airemote

import android.content.Context
import android.graphics.Canvas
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
        OFFLINE("ОЖИДАНИЕ ПОДКЛЮЧЕНИЯ", 0xffadb9d7.toInt()),
        READY("CHATGPT ПОДКЛЮЧЁН", 0xff9deadd.toInt()),
        WORKING("CHATGPT ОБРАБАТЫВАЕТ ЗАПРОС", 0xffb9b0ff.toInt()),
        STOPPED("STOP АКТИВЕН", 0xffffa4b7.toInt())
    }

    var state = State.OFFLINE
        set(value) {
            if (field == value) return
            field = value
            contentDescription = "Визуальное ядро. ${value.label}"
            mark.setTint(value.color)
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
    private val mark = requireNotNull(context.getDrawable(R.drawable.ic_snowden_notification)).apply {
        setBounds(134, 50, 226, 142)
        setTint(State.OFFLINE.color)
    }
    private val circuit = Path().apply {
        moveTo(0f, 62f)
        lineTo(53f, 62f)
        lineTo(67f, 76f)
        lineTo(95f, 76f)
        moveTo(0f, 125f)
        lineTo(38f, 125f)
        lineTo(64f, 99f)
        lineTo(92f, 99f)
        moveTo(360f, 113f)
        lineTo(322f, 113f)
        lineTo(300f, 91f)
        lineTo(266f, 91f)
        moveTo(360f, 154f)
        lineTo(312f, 154f)
        lineTo(283f, 125f)
        lineTo(262f, 125f)
    }
    private val grid = Path().apply {
        for (x in 12..348 step 12) {
            moveTo(x.toFloat(), 0f)
            lineTo(x.toFloat(), 165f)
        }
        for (y in 12..165 step 12) {
            moveTo(0f, y.toFloat())
            lineTo(360f, y.toFloat())
        }
    }
    private val clip = Path().apply { addRoundRect(panel, 20f, 20f, Path.Direction.CW) }
    private val panelShader = LinearGradient(0f, 0f, 350f, 235f,
        intArrayOf(0xff24264b.toInt(), 0xff0e172b.toInt()), null, Shader.TileMode.CLAMP)
    private val glow = RadialGradient(180f, 96f, 110f,
        intArrayOf(0x598277ff, 0x008277ff), null, Shader.TileMode.CLAMP)
    private val lensShader = LinearGradient(140f, 54f, 225f, 141f,
        intArrayOf(0xff342f64.toInt(), 0xff111d32.toInt()), null, Shader.TileMode.CLAMP)
    private val ticks = Path().apply {
        repeat(48) { i ->
            val angle = i * Math.PI / 24.0
            val x = kotlin.math.cos(angle).toFloat()
            val y = kotlin.math.sin(angle).toFloat()
            moveTo(180f + 66f * x, 96f + 66f * y)
            lineTo(180f + 61f * x, 96f + 61f * y)
        }
    }
    private val ink = context.getColor(R.color.snowden_ink)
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
        canvas.clipPath(clip)
        paint.style = Paint.Style.FILL
        paint.shader = panelShader
        canvas.drawRect(panel, paint)
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 0.65f
        paint.color = 0x294c72ba
        canvas.drawPath(grid, paint)
        paint.strokeWidth = 1.25f
        paint.color = 0x7b7794ed
        canvas.drawPath(circuit, paint)
        paint.style = Paint.Style.FILL
        paint.shader = glow
        canvas.drawCircle(180f, 96f, 110f, paint)
        paint.shader = lensShader
        canvas.drawCircle(180f, 96f, 49f, paint)
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 0.9f
        paint.color = 0x636881c2
        canvas.drawCircle(180f, 96f, 49f, paint)
        canvas.drawCircle(180f, 96f, 78f, paint)
        ring.set(108f, 24f, 252f, 168f)
        canvas.drawOval(ring, paint)
        canvas.drawPath(ticks, paint)
        paint.strokeWidth = 2.5f
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = state.color
        val working = state == State.WORKING
        val running = motionEnabled && (working || state == State.READY) &&
            android.animation.ValueAnimator.areAnimatorsEnabled()
        val period = if (working) 4_000L else 14_000L
        val angle = if (running) (SystemClock.uptimeMillis() % period) * (360f / period) else 35f
        canvas.drawArc(ring, angle, 52f, false, paint)
        canvas.drawArc(ring, angle + 180f, 52f, false, paint)
        mark.draw(canvas)
        paint.style = Paint.Style.STROKE
        paint.color = 0x877187cf.toInt()
        paint.strokeWidth = 1f
        canvas.drawRoundRect(0.5f, 0.5f, 359.5f, 234.5f, 19.5f, 19.5f, paint)
        paint.style = Paint.Style.FILL
        paint.textAlign = Paint.Align.CENTER
        paint.typeface = title
        paint.color = ink
        paint.textSize = 23f
        canvas.drawText("SNOWDEN AI", 180f, 196f, paint)
        paint.typeface = regular
        paint.color = state.color
        paint.textSize = 11.5f
        val labelWidth = paint.measureText(state.label)
        val labelLeft = (360f - labelWidth) / 2f
        canvas.drawCircle(labelLeft - 10f, 213.5f, 2.5f, paint)
        canvas.drawText(state.label, 180f, 218f, paint)
        canvas.restore()
        if (running && isShown && windowVisibility == VISIBLE) postInvalidateDelayed(if (working) 33 else 66)
    }
}
