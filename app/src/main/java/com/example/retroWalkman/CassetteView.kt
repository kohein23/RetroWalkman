package com.example.retroWalkman

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.min

/** Tinted deck window with a cassette whose spoked reels turn while [spinning]. */
class CassetteView(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private var angle = 0f
    private var lastFrame = 0L

    var spinning = false
        set(value) {
            if (field == value) return
            field = value
            lastFrame = 0L
            invalidate()
        }
    /** 0..1 through the track; moves tape from the left reel to the right. */
    var progress = 0f
        set(value) { field = value.coerceIn(0f, 1f); invalidate() }
    var label = ""
        set(value) { field = value; invalidate() }

    private fun box(c: Canvas, l: Float, t: Float, r: Float, b: Float, radius: Float, color: Int) {
        paint.style = Paint.Style.FILL
        paint.color = color
        rect.set(l, t, r, b)
        c.drawRoundRect(rect, radius, radius, paint)
    }

    private fun circle(c: Canvas, x: Float, y: Float, r: Float, color: Int) {
        paint.style = Paint.Style.FILL
        paint.color = color
        c.drawCircle(x, y, r, paint)
    }

    override fun onDraw(canvas: Canvas) {
        if (spinning) {
            val now = SystemClock.uptimeMillis()
            if (lastFrame != 0L) angle = (angle + (now - lastFrame) * 0.18f) % 360f
            lastFrame = now
        }
        val w = width.toFloat()
        val h = height.toFloat()
        val u = h / 100f
        box(canvas, 0f, 0f, w, h, 8 * u, Color.parseColor("#8E9299"))
        box(canvas, 3 * u, 3 * u, w - 3 * u, h - 3 * u, 6 * u, Color.parseColor("#15171B"))

        val cw = min(w - 16 * u, 160 * u)
        val left = (w - cw) / 2
        box(canvas, left, 9 * u, left + cw, 91 * u, 5 * u, Color.parseColor("#3A3D44"))
        box(canvas, left + 6 * u, 14 * u, left + cw - 6 * u, 74 * u, 3 * u, Color.parseColor("#E9E2CF"))
        box(canvas, left + 6 * u, 30 * u, left + cw - 6 * u, 35 * u, 0f, Color.parseColor("#FF5722"))
        box(canvas, left + 6 * u, 35 * u, left + cw - 6 * u, 38 * u, 0f, Color.parseColor("#1D4E89"))

        paint.color = Color.parseColor("#1B241B")
        paint.typeface = Typeface.MONOSPACE
        paint.textSize = 8 * u
        paint.textAlign = Paint.Align.CENTER
        val shown = paint.breakText(label, true, cw - 20 * u, null)
        canvas.drawText(label, 0, shown, w / 2, 25 * u, paint)

        box(canvas, left + 20 * u, 40 * u, left + cw - 20 * u, 71 * u, 15 * u, Color.parseColor("#22252B"))
        val y = 55.5f * u
        val lx = left + 38 * u
        val rx = left + cw - 38 * u
        reel(canvas, lx, y, u, 14 * u + 8 * u * (1 - progress))
        reel(canvas, rx, y, u, 14 * u + 8 * u * progress)

        box(canvas, left + 30 * u, 78 * u, left + cw - 30 * u, 91 * u, 2 * u, Color.parseColor("#2B2E34"))
        for (i in -2..2) if (i != 0) circle(canvas, w / 2 + i * 14 * u, 84.5f * u, 2.5f * u, Color.BLACK)
        // glass tint and glare
        box(canvas, 3 * u, 3 * u, w - 3 * u, h - 3 * u, 6 * u, Color.argb(30, 20, 30, 45))
        box(canvas, 8 * u, 6 * u, w - 8 * u, 18 * u, 6 * u, Color.argb(22, 255, 255, 255))

        if (spinning) postInvalidateOnAnimation()
    }

    private fun reel(c: Canvas, x: Float, y: Float, u: Float, tape: Float) {
        circle(c, x, y, tape, Color.parseColor("#5A3A28"))
        circle(c, x, y, 13 * u, Color.parseColor("#F4F4F0"))
        circle(c, x, y, 9.5f * u, Color.parseColor("#22252B"))
        c.save()
        c.rotate(angle, x, y)
        repeat(6) {
            box(c, x - 1.5f * u, y - 10 * u, x + 1.5f * u, y - 3 * u, u, Color.parseColor("#F4F4F0"))
            c.rotate(60f, x, y)
        }
        c.restore()
        circle(c, x, y, 3.5f * u, Color.parseColor("#8E9299"))
    }
}
