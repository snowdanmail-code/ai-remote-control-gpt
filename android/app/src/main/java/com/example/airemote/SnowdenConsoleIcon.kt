package com.example.airemote

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable

/** Line artwork shared by the console tabs, settings and action controls. */
internal class SnowdenConsoleIcon(kind: Kind, color: Int) : Drawable() {
    enum class Kind { HOME, LOG, SETTINGS, MODEL, CAPTURE, MEMORY, SHIELD, APPEARANCE, STOP, PLAY, EXPORT }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeWidth = 1.65f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val path = Path().apply {
        fun line(vararg points: Float) {
            moveTo(points[0], points[1])
            for (i in 2 until points.size step 2) lineTo(points[i], points[i + 1])
        }
        when (kind) {
            Kind.HOME -> {
                line(3f, 11f, 12f, 3f, 21f, 11f, 19f, 11f, 19f, 20f, 5f, 20f, 5f, 11f, 3f, 11f)
                line(10f, 20f, 10f, 14f, 14f, 14f, 14f, 20f)
            }
            Kind.LOG -> {
                line(5f, 4f, 19f, 4f, 19f, 20f, 5f, 20f, 5f, 4f)
                line(8f, 15f, 11f, 11f, 14f, 14f, 17f, 8f)
            }
            Kind.SETTINGS -> {
                line(4f, 6f, 20f, 6f)
                line(4f, 12f, 20f, 12f)
                line(4f, 18f, 20f, 18f)
                line(8f, 4f, 8f, 8f)
                line(15f, 10f, 15f, 14f)
                line(10f, 16f, 10f, 20f)
            }
            Kind.MODEL -> {
                line(12f, 3f, 20f, 7f, 20f, 17f, 12f, 21f, 4f, 17f, 4f, 7f, 12f, 3f)
                line(15f, 8f, 9f, 8f, 9f, 12f, 15f, 12f, 15f, 16f, 9f, 16f)
            }
            Kind.CAPTURE -> {
                line(4f, 9f, 4f, 4f, 9f, 4f)
                line(15f, 4f, 20f, 4f, 20f, 9f)
                line(20f, 15f, 20f, 20f, 15f, 20f)
                line(9f, 20f, 4f, 20f, 4f, 15f)
                line(8f, 12f, 16f, 12f)
            }
            Kind.MEMORY -> {
                addOval(4f, 4f, 20f, 10f, Path.Direction.CW)
                moveTo(4f, 7f)
                lineTo(4f, 17f)
                arcTo(4f, 14f, 20f, 20f, 180f, -180f, false)
                lineTo(20f, 7f)
                arcTo(4f, 9f, 20f, 15f, 0f, 180f, true)
            }
            Kind.SHIELD -> {
                line(12f, 3f, 20f, 6f, 19f, 15f, 12f, 21f, 5f, 15f, 4f, 6f, 12f, 3f)
                line(8f, 12f, 11f, 15f, 16f, 9f)
            }
            Kind.APPEARANCE -> {
                line(12f, 3f, 15f, 9f, 21f, 12f, 15f, 15f, 12f, 21f, 9f, 15f,
                    3f, 12f, 9f, 9f, 12f, 3f)
            }
            Kind.STOP -> {
                line(8f, 3f, 16f, 3f, 21f, 8f, 21f, 16f, 16f, 21f, 8f, 21f, 3f, 16f,
                    3f, 8f, 8f, 3f)
                addRect(9f, 9f, 15f, 15f, Path.Direction.CW)
            }
            Kind.PLAY -> line(7f, 4f, 20f, 12f, 7f, 20f, 7f, 4f)
            Kind.EXPORT -> {
                line(12f, 3f, 12f, 15f)
                line(8f, 11f, 12f, 15f, 16f, 11f)
                line(4f, 14f, 4f, 20f, 20f, 20f, 20f, 14f)
            }
        }
    }

    override fun draw(canvas: Canvas) {
        canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(bounds.width() / 24f, bounds.height() / 24f)
        canvas.drawPath(path, paint)
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }
    @Deprecated("Required by Drawable")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
