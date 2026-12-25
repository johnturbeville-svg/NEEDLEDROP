package com.needledrop.domain

import com.needledrop.domain.SongFix.Grid
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SongFixTest {
    private fun assertGrid(want: Grid, got: Grid) {
        assertEquals(want.bpm, got.bpm, 1e-9)
        assertEquals(want.firstBeatSec, got.firstBeatSec, 1e-9)
        assertEquals(want.downbeatPhase, got.downbeatPhase)
    }

    @Test
    fun doubleKeepsEveryDownbeat() = assertGrid(Grid(120.0, 0.0, 3), SongFix.double(Grid(60.0, 0.5, 1)))

    @Test
    fun halveKeepsTheEarliestDownbeat() = assertGrid(Grid(30.0, 1.5, 0), SongFix.halve(Grid(60.0, 0.5, 1)))

    @Test
    fun unknownDownbeatStaysUnknown() {
        assertGrid(Grid(200.0, 0.2, -1), SongFix.double(Grid(100.0, 0.2, -1)))
        assertGrid(Grid(50.0, 0.2, -1), SongFix.halve(Grid(100.0, 0.2, -1)))
    }

    @Test
    fun thisIsTheOne() {
        assertGrid(Grid(120.0, 0.3, 0), SongFix.thisIsTheOne(120.0, 10.3))
        assertGrid(Grid(120.0, 0.3, 1), SongFix.thisIsTheOne(120.0, 10.8))
    }

    @Test
    fun tapTempo() {
        assertEquals(120.0, SongFix.tapBpm(listOf(0, 500, 1000, 1500))!!, 1e-9)
        assertNull(SongFix.tapBpm(listOf(0, 500, 1000)))
        assertEquals(120.0, SongFix.tapBpm(listOf(0, 500, 1000, 3500, 4000, 4500, 5000))!!, 1e-9)
        val taps = (0..4).map { it * 600L } + (1..8).map { 2400L + it * 500 }
        assertEquals(13, taps.size)
        assertEquals(120.0, SongFix.tapBpm(taps)!!, 1e-9)
    }

    @Test
    fun cueSnapsToTheNearestBeat() {
        assertEquals(10.3, SongFix.snapCue(10.26, Grid(120.0, 0.3, 0)), 1e-9)
        assertEquals(10.26, SongFix.snapCue(10.26, null), 1e-9)
        assertEquals(0.3, SongFix.snapCue(0.05, Grid(120.0, 0.3, 0)), 1e-9)
    }
}
