package com.example.retroWalkman

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/** Haptic pulse plus a synthesized mechanical click, independent of system touch-sound settings. */
class Feedback(context: Context) {
    @Suppress("DEPRECATION")
    private val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
    private val click: AudioTrack? = runCatching { buildClick() }.getOrNull()

    fun press() {
        if (vibrator.hasVibrator()) {
            if (Build.VERSION.SDK_INT >= 26) vibrator.vibrate(VibrationEffect.createOneShot(25, 255))
            else @Suppress("DEPRECATION") vibrator.vibrate(25)
        }
        runCatching {
            click?.run {
                stop()
                reloadStaticData()
                play()
            }
        }
    }

    fun release() = click?.release() ?: Unit

    private fun buildClick(): AudioTrack {
        val rate = 44100
        val random = Random(7)
        val samples = ShortArray(rate * 30 / 1000) { i ->
            val t = i.toDouble() / rate
            val snap = (random.nextDouble() * 2 - 1) * exp(-t * 700)
            val thunk = sin(2 * Math.PI * 180 * t) * exp(-t * 220)
            ((snap * 0.55 + thunk * 0.45) * 0.5 * Short.MAX_VALUE).toInt().toShort()
        }
        @Suppress("DEPRECATION")
        val track = AudioTrack(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build(),
            AudioFormat.Builder()
                .setSampleRate(rate)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build(),
            samples.size * 2, AudioTrack.MODE_STATIC, 0
        )
        track.write(samples, 0, samples.size)
        return track
    }
}
