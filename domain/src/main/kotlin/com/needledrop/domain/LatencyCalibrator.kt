package com.needledrop.domain

/**
 * Tap-along output latency: the user taps with clicks they hear; the delay between when a click left the
 * engine and the tap is the speaker delay (Bluetooth included). Times are CLOCK_MONOTONIC nanoseconds.
 */
object LatencyCalibrator {
    /** One click a second: a tap is matched to the latest click no later than tap + 100 ms, so -100..900 ms is unambiguous. */
    const val CLICK_BPM = 60.0
    const val DURATION_SEC = 16
    private const val EARLY_MS = 100
    private const val OUTLIER_MS = 100
    private const val MIN_TAPS = 8

    fun estimateMs(clickNs: List<Long>, tapNs: List<Long>): Int? {
        if (clickNs.isEmpty()) return null
        val sorted = clickNs.sorted()
        val offsets = tapNs.mapNotNull { tap ->
            val click = sorted.lastOrNull { it <= tap + EARLY_MS * 1_000_000L } ?: return@mapNotNull null
            (tap - click) / 1_000_000.0
        }
        if (offsets.isEmpty()) return null
        val m = median(offsets)
        val kept = offsets.filter { kotlin.math.abs(it - m) <= OUTLIER_MS }
        if (kept.size < MIN_TAPS) return null
        val result = median(kept)
        return if (result in 0.0..1000.0) Math.round(result).toInt() else null
    }

    /** Where the listener is in the song: the engine is ahead of the speaker by the output delay. */
    fun displayPositionSec(enginePositionSec: Double, latencyMs: Int): Double =
        (enginePositionSec - latencyMs / 1000.0).coerceAtLeast(0.0)

    private fun median(v: List<Double>): Double {
        val s = v.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }
}
