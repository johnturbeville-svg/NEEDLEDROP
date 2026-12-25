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
    fun fastAnalysisFromNativeArray() {
        val a = FastAnalysis.fromArray(doubleArrayOf(-9.5, -0.3, 200.0, 1.5, 195.0, 180.0, 0.0))
        assertEquals(-9.5, a.integratedLufs)
        assertEquals(-0.3, a.truePeakDbtp)
        assertEquals(Edges(200.0, 1.5, 195.0, 180.0, coldEnding = false), a.edges)
    }
}
