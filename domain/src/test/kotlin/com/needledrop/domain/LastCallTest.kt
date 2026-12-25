package com.needledrop.domain

import com.needledrop.domain.LastCallTimer.Action
import com.needledrop.domain.LastCallTimer.Phase
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class LastCallTest {
    private val zone = ZoneId.of("America/Chicago")
    private fun at(day: Int, h: Int, m: Int = 0) = ZonedDateTime.of(2026, 12, day, h, m, 0, 0, zone)

    @Test
    fun endAtIsTheNextOccurrence() {
        assertEquals(at(25, 2), LastCall.endAt(at(24, 21), 2, 0))
        assertEquals(at(24, 2), LastCall.endAt(at(24, 1), 2, 0))
        assertEquals(at(25, 2), LastCall.endAt(at(24, 2), 2, 0))
        assertEquals(at(24, 23, 30), LastCall.endAt(at(24, 21), 23, 30))
    }

    private val end = 1_000_000L
    private fun armed() = LastCallTimer().also { it.set(end) }

    @Test
    fun nothingHappensBeforeTheEnd() {
        val t = armed()
        assertEquals(Action.NONE, t.tick(end - 1, paused = false, remainingSec = 90.0))
        assertEquals(Phase.ARMED, t.phase)
        assertEquals(end, t.endAtMs)
    }

    @Test
    fun shortSongPlaysOutThenEnds() {
        val t = armed()
        assertEquals(Action.PLAY_OUT, t.tick(end, false, 90.0))
        assertEquals(Phase.PLAYING_OUT, t.phase)
        assertEquals(Action.NONE, t.tick(end + 1000, false, 89.0))
        assertEquals(Action.NONE, t.tick(end + 2000, false, 0.5))
        assertEquals(Action.END, t.tick(end + 3000, false, 0.0))
        assertEquals(Phase.OFF, t.phase)
        assertEquals(Action.NONE, t.tick(end + 4000, false, 0.0))
    }

    @Test
    fun songEndingCountsAsDone() {
        val t = armed()
        t.tick(end, false, 120.0)  // exactly 120 s: play out
        assertEquals(Phase.PLAYING_OUT, t.phase)
        assertEquals(Action.END, t.tick(end + 1000, false, null))
    }

    @Test
    fun longSongFadesForThirtySeconds() {
        val t = armed()
        assertEquals(Action.FADE, t.tick(end + 500, false, 200.0))
        assertEquals(Phase.FADING, t.phase)
        assertEquals(Action.NONE, t.tick(end + 500 + 29_999, false, 170.0))
        assertEquals(Action.END, t.tick(end + 500 + 30_000, false, 170.0))
        assertEquals(Phase.OFF, t.phase)
    }

    @Test
    fun pausedOrSilentAtTheEndEndsNow() {
        assertEquals(Action.END, armed().tick(end, paused = true, remainingSec = 90.0))
        assertEquals(Action.END, armed().tick(end, paused = false, remainingSec = null))
    }

    @Test
    fun cancelDuringFadeTurnsItOff() {
        val t = armed()
        t.tick(end, false, 200.0)
        t.cancel()
        assertEquals(Phase.OFF, t.phase)
        assertEquals(null, t.endAtMs)
        assertEquals(Action.NONE, t.tick(end + 40_000, false, 160.0))
    }

    @Test
    fun offTimerDoesNothing() = assertEquals(Action.NONE, LastCallTimer().tick(end, true, null))
}
