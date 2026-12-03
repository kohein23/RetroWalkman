package com.example.retroWalkman

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.AudioManager
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Orange thumbwheel for media volume: drag up/right to raise, down/left to lower. */
class VolumeDial(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
    private var startPoint = 0f
    private var startVolume = 0
    var onStep: (() -> Unit)? = null

    private val volume get() = audio.getStreamVolume(AudioManager.STREAM_MUSIC)

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = min(cx, cy) - 2
        paint.color = Color.parseColor("#8E9299")
        canvas.drawCircle(cx, cy, r, paint)
        paint.color = Color.parseColor("#FF5722")
        canvas.drawCircle(cx, cy, r * 0.84f, paint)
        val a = Math.toRadians(135.0 + 270.0 * volume / max)
        paint.color = Color.WHITE
        canvas.drawCircle(cx + (cos(a) * r * 0.62f).toFloat(), cy + (sin(a) * r * 0.62f).toFloat(), r * 0.11f, paint)
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = r * 0.3f
        paint.isFakeBoldText = true
        canvas.drawText("VOL", cx, cy + r * 0.1f, paint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val point = event.rawX - event.rawY
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent.requestDisallowInterceptTouchEvent(true)
                startPoint = point
                startVolume = volume
                onStep?.invoke()
            }
            MotionEvent.ACTION_MOVE -> {
                val stepPx = 160 * resources.displayMetrics.density / max
                set(startVolume + ((point - startPoint) / stepPx).roundToInt())
            }
        }
        return true
    }

    private fun set(value: Int) {
        val target = value.coerceIn(0, max)
        if (target == volume) return
        runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0) }
        onStep?.invoke()
        invalidate()
    }
}
