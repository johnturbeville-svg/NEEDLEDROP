package com.needledrop.domain.engine

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class EngineTypesTest {
    @Test
    fun fromNativeMapsEachType() {
        assertEquals(EngineEvent.TrackStarted(5), EngineEvent.fromNative(0, 5))
        assertEquals(EngineEvent.NeedNext(6), EngineEvent.fromNative(1, 6))
        assertEquals(EngineEvent.TrackFailed(7), EngineEvent.fromNative(2, 7))
        assertEquals(EngineEvent.QueueEmpty(8), EngineEvent.fromNative(3, 8))
    }

    @Test
    fun fromNativeUnknownTypeIsNull() = assertNull(EngineEvent.fromNative(99, 1))

    @Test
    fun edgesRejectNegativeValues() {
        assertThrows<IllegalArgumentException> { Edges(-1.0, 0.0, 0.0, 0.0, true) }
        assertThrows<IllegalArgumentException> { Edges(10.0, -0.1, 5.0, 5.0, true) }
        assertThrows<IllegalArgumentException> { Edges(10.0, 0.0, 5.0, Double.NaN, true) }
    }

    @Test
    fun edgesRoundTripThroughDoubleArray() {
        val e = Edges(200.0, 1.5, 195.0, 180.0, coldEnding = false)
        assertEquals(e, Edges.fromArray(e.toArray()))
    }

    @Test
    fun edgesCarryDownbeat() {
        val a = Edges(200.0, 1.5, 195.0, 180.0, coldEnding = false, bpm = 124.0, hasGrid = true, downbeatPhase = 2).toArray()
        assertEquals(10, a.size)
        assertEquals(2.0, a[9], 0.0)
        assertEquals(-1.0, Edges(200.0, 1.5, 195.0, 180.0, coldEnding = false).toArray()[9], 0.0)
    }

    @Test
    fun fastAnalysisFromNativeArray() {
        val a = FastAnalysis.fromArray(doubleArrayOf(-9.5, -0.3, 200.0, 1.5, 195.0, 180.0, 0.0))
        assertEquals(-9.5, a.integratedLufs)
        assertEquals(-0.3, a.truePeakDbtp)
        assertEquals(Edges(200.0, 1.5, 195.0, 180.0, coldEnding = false), a.edges)
    }

    @Test
    fun fullAnalysisRoundTrip() {
        val wave = DoubleArray(400) { it / 400.0 }
        val a = doubleArrayOf(124.0, 0.25, 0.9, 2.0, 0.4, 9.0, 1.0, 0.8, 2.0, 0.0, 9.0, 1.0, 2.0, 5.0, 0.0) + wave
        val f = FullAnalysis.fromArray(a)!!
        assertEquals(124.0, f.bpm, 0.0)
        assertEquals(0.25, f.firstBeatSec, 0.0)
        assertEquals(0.9, f.steadiness, 0.0)
        assertEquals(2, f.downbeatPhase)
        assertEquals(0.4, f.downbeatConfidence, 0.0)
        assertEquals(9, f.keyTonic)
        assertEquals(true, f.keyMinor)
        assertEquals(listOf(Chord(0.0, 9, true), Chord(2.0, 5, false)), f.chords)
        assertEquals(400, f.waveform.size)
        assertEquals(0.5f, f.waveform[200], 1e-6f)
    }

    @Test
    fun truncatedFullAnalysisIsNull() {
        val a = doubleArrayOf(124.0, 0.25, 0.9, -1.0, 0.0, 9.0, 1.0, 0.8, 2.0, 0.0, 9.0, 1.0)
        assertNull(FullAnalysis.fromArray(a))
        assertNull(FullAnalysis.fromArray(DoubleArray(3)))
    }
}
