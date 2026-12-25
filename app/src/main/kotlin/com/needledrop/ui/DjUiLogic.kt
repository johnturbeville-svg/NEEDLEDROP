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

    /** Both decks' controls side by side: wide enough, and tall enough that the mixer fits without scrolling. */
    fun wide(widthDp: Int, heightDp: Int): Boolean = widthDp >= 600 && heightDp >= 480

    /**
     * Source seconds of a deck's song shown around the heard position. The window is [WINDOW_SEC] of listening
     * time, so a pitched deck shows more or less of its song and both decks' beats line up as they are heard.
     */
    fun sourceWindow(heardSec: Double, speed: Double): Pair<Double, Double> {
        val half = WINDOW_SEC / 2 * speed.coerceAtLeast(MIN_SPEED)
        return heardSec - half to heardSec + half
    }

    /** Where a moment of a deck's song sits across the waveform (0 = left edge, 0.5 = playhead), in listening time. */
    fun windowFraction(sec: Double, heardSec: Double, speed: Double): Double =
        0.5 + (sec - heardSec) / speed.coerceAtLeast(MIN_SPEED) / WINDOW_SEC

    private const val MIN_SPEED = 0.01

    /** Elapsed recording time, m:ss (h:mm:ss past an hour). */
    fun clock(sec: Int): String = if (sec >= 3600) String.format(Locale.US, "%d:%02d:%02d", sec / 3600, sec / 60 % 60, sec % 60)
        else String.format(Locale.US, "%d:%02d", sec / 60, sec % 60)

    const val WINDOW_SEC = 8.0
}
