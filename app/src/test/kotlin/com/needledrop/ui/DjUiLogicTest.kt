package com.needledrop.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DjUiLogicTest {
    @Test
    fun beatTicksInWindow() {
        val t = DjUiLogic.beatTicks(firstBeatSec = 0.25, bpm = 120.0, downbeatPhase = 1, fromSec = 1.0, toSec = 3.0)
        assertEquals(listOf(1.25, 1.75, 2.25, 2.75), t.map { it.sec })
        // beat index 2, 3, 4, 5 → bar where (index - 1) % 4 == 0 → index 5
        assertEquals(listOf(false, false, false, true), t.map { it.bar })
    }

    @Test
    fun noBarsWithoutConfidentDownbeat() =
        assertTrue(DjUiLogic.beatTicks(0.25, 120.0, -1, 1.0, 3.0).none { it.bar })

    @Test
    fun pitchRatioFollowsRange() {
        assertEquals(1.04, DjUiLogic.pitchRatio(0.5f, 8), 1e-9)
        assertEquals(0.84, DjUiLogic.pitchRatio(-1f, 16), 1e-9)
    }

    @Test
    fun effectiveBpmOneDecimal() {
        assertEquals("126.0", DjUiLogic.effectiveBpm(124.0, 1.016))
        assertEquals("—", DjUiLogic.effectiveBpm(0.0, 1.0))
    }

    @Test
    fun clockShowsMinutesThenHours() {
        assertEquals("0:07", DjUiLogic.clock(7))
        assertEquals("12:34", DjUiLogic.clock(754))
        assertEquals("1:02:03", DjUiLogic.clock(3723))
    }

    @Test
    fun wideFrom600dp() {
        assertFalse(DjUiLogic.wide(599, 700))
        assertTrue(DjUiLogic.wide(600, 700))
    }

    @Test
    fun landscapePhoneIsNotWide() {
        assertFalse(DjUiLogic.wide(800, 360))  // a phone on its side: the mixer wouldn't fit without scrolling
        assertTrue(DjUiLogic.wide(600, 480))
    }

    @Test
    fun matchedDecksTicksLineUpAcrossTheWindow() {
        // A: 120 BPM at speed 1. B: 100 BPM pitched to 1.2 (heard at 120). Both on a beat at the playhead.
        val a = DjUiLogic.windowFraction(10.0 + 3 * 0.5, heardSec = 10.0, speed = 1.0)
        val b = DjUiLogic.windowFraction(20.0 + 3 * 0.6, heardSec = 20.0, speed = 1.2)
        assertEquals(a, b, 1e-9)  // three beats later they still line up on screen, as they do by ear
        val (from, to) = DjUiLogic.sourceWindow(20.0, 1.2)
        assertEquals(DjUiLogic.WINDOW_SEC * 1.2, to - from, 1e-9)
    }
}
