package com.needledrop.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class LatencyCalibratorTest {
    private val ms = 1_000_000L
    private val clicks = (0 until 16).map { 1_000 * ms + it * 1000 * ms }  // LatencyCalibrator.CLICK_BPM

    @Test
    fun exactTaps() {
        val taps = clicks.drop(4).take(12).map { it + 180 * ms }
        assertEquals(180, LatencyCalibrator.estimateMs(clicks, taps))
    }

    @Test
    fun wildOutliersAreRejected() {
        val offsets = listOf(170, 175, 180, 185, 190, 178, 182, 176, 184, 180, 30, 420)
        val taps = offsets.mapIndexed { i, o -> clicks[i + 2] + o * ms }
        // median of the 10 kept: 170 175 176 178 180 180 182 184 185 190 -> 180
        assertEquals(180, LatencyCalibrator.estimateMs(clicks, taps))
    }

    @Test
    fun bluetoothSizedDelayIsNotFoldedOntoTheNextClick() {
        val taps = clicks.drop(2).take(10).map { it + 620 * ms }
        assertEquals(620, LatencyCalibrator.estimateMs(clicks, taps))
    }

    @Test
    fun tooFewTaps() {
        assertNull(LatencyCalibrator.estimateMs(clicks, clicks.take(5).map { it + 180 * ms }))
    }

    @Test
    fun tooFewAfterRejection() {
        val offsets = listOf(180, 181, 182, 183, 184, 185, 186, 30, 420, 20, 440, 10)  // 7 near the median
        val taps = offsets.mapIndexed { i, o -> clicks[i + 2] + o * ms }
        assertNull(LatencyCalibrator.estimateMs(clicks, taps))
    }

    @Test
    fun negativeMedianIsNull() {
        assertNull(LatencyCalibrator.estimateMs(clicks, clicks.drop(4).take(12).map { it - 40 * ms }))
    }

    @Test
    fun noClicksIsNull() {
        assertNull(LatencyCalibrator.estimateMs(emptyList(), clicks.map { it + 180 * ms }))
    }

    @Test
    fun displayPositionLagsByLatency() {
        assertEquals(9.82, LatencyCalibrator.displayPositionSec(10.0, 180), 1e-9)
        assertEquals(0.0, LatencyCalibrator.displayPositionSec(0.1, 180), 0.0)
    }
}
