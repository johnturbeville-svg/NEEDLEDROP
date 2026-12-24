package com.needledrop.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class OverridesTest {
    private val m = MusicAnalysisEntity(1, failed = false, bpm = 64.0, firstBeatSec = 0.2, steadiness = 0.3, keyTonic = 9,
        keyMinor = true, downbeatPhase = 2)

    @Test
    fun noOverrideKeepsTheRow() {
        assertEquals(m, Overrides.merge(1, m, null))
        assertNull(Overrides.merge(1, null, null))
    }

    @Test
    fun bpmOverrideWinsAndKeepsTheRest() {
        val r = Overrides.merge(1, m, TrackOverrideEntity(1, bpm = 128.0))!!
        assertEquals(m.copy(bpm = 128.0), r)
    }

    @Test
    fun aFixedGridIsTrusted() = assertEquals(1.0, Overrides.merge(1, m, TrackOverrideEntity(1, bpm = 128.0, gridFixed = true))!!.steadiness, 0.0)

    @Test
    fun aFixedGridOverAFailedAnalysis() {
        val r = Overrides.merge(1, MusicAnalysisEntity(1, failed = true),
            TrackOverrideEntity(1, bpm = 120.0, firstBeatSec = 0.5, downbeatPhase = 1, gridFixed = true))!!
        assertFalse(r.failed)
        assertEquals(120.0, r.bpm, 0.0)
        assertEquals(0.5, r.firstBeatSec, 0.0)
        assertEquals(1, r.downbeatPhase)
        assertEquals(1.0, r.steadiness, 0.0)
    }

    @Test
    fun aKeyWithoutAnalysisMakesARow() {
        val r = Overrides.merge(1, null, TrackOverrideEntity(1, keyTonic = 4, keyMinor = false))!!
        assertEquals(MusicAnalysisEntity(1, failed = false, keyTonic = 4, keyMinor = false, waveform = r.waveform), r)  // arrays compare by reference
        assertEquals(0, r.waveform.size)
    }

    @Test
    fun aKeyOnlyFixKeepsSteadiness() {
        val r = Overrides.merge(1, m, TrackOverrideEntity(1, keyTonic = 4, keyMinor = false))!!
        assertEquals(m.copy(keyTonic = 4, keyMinor = false), r)
    }

    @Test
    fun aCueOnlyFixIsNotMusic() = assertNull(Overrides.merge(1, null, TrackOverrideEntity(1, cueSec = 12.0)))
}
