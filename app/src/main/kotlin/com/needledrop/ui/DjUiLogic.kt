package com.needledrop.ui

import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor

object DjUiLogic {
    data class Tick(val sec: Double, val bar: Boolean)

    /** Beat ticks in [fromSec, toSec]; bar = the bar's "one" (none when the downbeat isn't confident, phase -1). */
    fun beatTicks(firstBeatSec: Double, bpm: Double, downbeatPhase: Int, fromSec: Double, toSec: Double): List<Tick> {
        if (bpm <= 0 || toSec < fromSec) return emptyList()
        val beat = 60.0 / bpm
        val k0 = ceil((fromSec - firstBeatSec) / beat - 1e-9).toInt().coerceAtLeast(0)
        val k1 = floor((toSec - firstBeatSec) / beat + 1e-9).toInt()
        return (k0..k1).map { k -> Tick(firstBeatSec + k * beat, downbeatPhase in 0..3 && Math.floorMod(k - downbeatPhase, 4) == 0) }
    }

    fun pitchRatio(fader: Float, rangePercent: Int): Double = 1 + fader * rangePercent / 100.0

    /** Where the pitch fader sits for a deck's current speed. */
    fun pitchFader(speed: Double, rangePercent: Int): Float = ((speed - 1) * 100 / rangePercent).toFloat().coerceIn(-1f, 1f)

    fun effectiveBpm(bpm: Double, speed: Double): String = if (bpm <= 0) "—" else String.format(Locale.US, "%.1f", bpm * speed)

    fun wide(widthDp: Int): Boolean = widthDp >= 600

    /** Elapsed recording time, m:ss (h:mm:ss past an hour). */
    fun clock(sec: Int): String = if (sec >= 3600) String.format(Locale.US, "%d:%02d:%02d", sec / 3600, sec / 60 % 60, sec % 60)
        else String.format(Locale.US, "%d:%02d", sec / 60, sec % 60)

    const val WINDOW_SEC = 8.0
}
