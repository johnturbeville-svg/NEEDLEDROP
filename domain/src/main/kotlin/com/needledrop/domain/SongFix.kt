package com.needledrop.domain

import kotlin.math.floor
import kotlin.math.roundToLong

/** The DJ's hand fixes to a song's beat grid and cue (Fix sheet). Pure math; times in seconds of the song. */
object SongFix {
    /** [downbeatPhase]: beat index (mod 4) of the bar's "one" counting from [firstBeatSec]; -1 = unknown. */
    data class Grid(val bpm: Double, val firstBeatSec: Double, val downbeatPhase: Int)

    private const val EPS = 1e-9
    private const val TAP_RESET_MS = 2000
    private const val TAP_MIN = 4
    private const val TAP_WINDOW = 8

    /** Earliest time >= 0 on the beat lattice through [t] with [period]. */
    private fun earliest(t: Double, period: Double) = t - floor(t / period + EPS) * period

    private fun phaseOf(downbeat: Double, first: Double, period: Double) =
        Math.floorMod(((downbeat - first) / period).roundToLong(), 4L).toInt()

    /** The first downbeat at or after firstBeatSec, or null when unknown. */
    private fun downbeat(g: Grid): Double? =
        if (g.downbeatPhase in 0..3) g.firstBeatSec + g.downbeatPhase * 60.0 / g.bpm else null

    /** Every old downbeat stays a downbeat; firstBeat = earliest new beat >= 0. */
    fun double(g: Grid): Grid {
        val p = 30.0 / g.bpm
        val first = earliest(g.firstBeatSec, p)
        return Grid(g.bpm * 2, first, downbeat(g)?.let { phaseOf(it, first, p) } ?: -1)
    }

    /** The earliest old downbeat (and every 2nd after) stays a downbeat; phase -1 keeps firstBeat. */
    fun halve(g: Grid): Grid {
        val p = 120.0 / g.bpm
        val d = downbeat(g) ?: return Grid(g.bpm / 2, g.firstBeatSec, -1)
        val first = earliest(d, p)
        return Grid(g.bpm / 2, first, phaseOf(d, first, p))
    }

    /** A beat at [heardSec], which is the bar's "one". */
    fun thisIsTheOne(bpm: Double, heardSec: Double): Grid {
        val p = 60.0 / bpm
        val first = earliest(heardSec, p)
        return Grid(bpm, first, phaseOf(heardSec, first, p))
    }

    /** Taps after the last >2 s gap; at least 4 needed; mean of the last 8 intervals. */
    fun tapBpm(tapsMs: List<Long>): Double? {
        val start = tapsMs.indices.lastOrNull { it > 0 && tapsMs[it] - tapsMs[it - 1] > TAP_RESET_MS } ?: 0
        val taps = tapsMs.subList(start, tapsMs.size).takeLast(TAP_WINDOW + 1)
        if (tapsMs.size - start < TAP_MIN) return null
        val meanMs = (taps.last() - taps.first()).toDouble() / (taps.size - 1)
        return if (meanMs > 0) 60_000.0 / meanMs else null
    }

    /** Nearest grid beat (>= 0); exact without a grid. */
    fun snapCue(sec: Double, g: Grid?): Double {
        if (g == null || g.bpm <= 0) return sec.coerceAtLeast(0.0)
        val p = 60.0 / g.bpm
        var k = ((sec - g.firstBeatSec) / p).roundToLong()
        while (g.firstBeatSec + k * p < -EPS) k++
        return (g.firstBeatSec + k * p).coerceAtLeast(0.0)
    }
}
