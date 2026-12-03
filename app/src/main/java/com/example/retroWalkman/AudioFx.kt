package com.example.retroWalkman

import android.content.Context
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import kotlin.math.abs
import kotlin.math.ln

/** Five on-screen bands, mapped onto however many bands the device equalizer has. */
class AudioFx(context: Context, sessionId: Int) {
    companion object {
        val FREQUENCIES = intArrayOf(60, 230, 910, 3600, 14000)
        const val RANGE_MB = 1500
    }

    private val prefs = context.getSharedPreferences("fx", Context.MODE_PRIVATE)
    private val equalizer = runCatching { Equalizer(0, sessionId) }.getOrNull()
    private val bassBoost = runCatching { BassBoost(0, sessionId) }.getOrNull()

    val levels = IntArray(FREQUENCIES.size) { prefs.getInt("band$it", 0) }
    var bass = prefs.getInt("bass", 0)
        private set
    var megaBass = prefs.getBoolean("mega", false)
        private set
    val available get() = equalizer != null || bassBoost != null

    init { apply() }

    fun setBand(index: Int, millibels: Int) {
        levels[index] = millibels
        prefs.edit().putInt("band$index", millibels).apply()
        apply()
    }

    fun setBass(strength: Int) {
        bass = strength
        prefs.edit().putInt("bass", strength).apply()
        apply()
    }

    fun setMegaBass(on: Boolean) {
        megaBass = on
        prefs.edit().putBoolean("mega", on).apply()
        apply()
    }

    private fun apply() {
        runCatching {
            equalizer?.let { eq ->
                val range = eq.bandLevelRange
                for (b in 0 until eq.numberOfBands) {
                    val hz = eq.getCenterFreq(b.toShort()) / 1000
                    var level = interpolate(hz.coerceAtLeast(1))
                    if (megaBass && hz < 300) level += 400
                    eq.setBandLevel(b.toShort(), level.coerceIn(range[0].toInt(), range[1].toInt()).toShort())
                }
                eq.enabled = true
            }
        }
        runCatching {
            bassBoost?.let {
                val strength = if (megaBass) 1000 else bass
                if (it.strengthSupported) it.setStrength(strength.toShort())
                it.enabled = strength > 0
            }
        }
    }

    /** Linear interpolation of the five sliders on a logarithmic frequency axis. */
    private fun interpolate(hz: Int): Int {
        if (hz <= FREQUENCIES.first()) return levels.first()
        if (hz >= FREQUENCIES.last()) return levels.last()
        val i = FREQUENCIES.indexOfLast { it <= hz }
        if (abs(FREQUENCIES[i] - hz) == 0) return levels[i]
        val t = ln(hz.toDouble() / FREQUENCIES[i]) / ln(FREQUENCIES[i + 1].toDouble() / FREQUENCIES[i])
        return (levels[i] + (levels[i + 1] - levels[i]) * t).toInt()
    }

    fun release() {
        equalizer?.release()
        bassBoost?.release()
    }
}
