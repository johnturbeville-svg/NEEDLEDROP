package com.needledrop.domain

import com.needledrop.domain.SafetyNet.Action
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SafetyNetTest {
    private val net = SafetyNet()

    @Test
    fun countsDownThenHandsBack() {
        assertEquals(Action.None, net.update(0, 45.0, otherAudible = false))
        assertEquals(Action.Countdown(15), net.update(0, 35.0, otherAudible = false))
        assertEquals(Action.Auto, net.update(0, 20.0, otherAudible = false))
    }

    @Test
    fun mixingHoldsItUntilTheLastResort() {
        assertEquals(Action.None, net.update(0, 30.0, otherAudible = true))
        assertEquals(Action.None, net.update(0, 10.5, otherAudible = true))
    }

    @Test
    fun aTouchCancelsForThirtySeconds() {
        net.touched(0)
        assertEquals(Action.None, net.update(0, 30.0, otherAudible = false))
        assertEquals(Action.None, net.update(29_000, 30.0, otherAudible = false))
        assertEquals(Action.Countdown(10), net.update(30_000, 30.0, otherAudible = false))
        assertEquals(Action.Auto, net.update(30_000, 20.0, otherAudible = false))
    }

    @Test
    fun lastResortIgnoresTouches() {
        net.touched(9_000)
        assertEquals(Action.Auto, net.update(10_000, 9.5, otherAudible = false))
    }

    @Test
    fun loopingLiveDeckHoldsTheSafetyNet() {
        assertEquals(Action.None, net.update(0, null, otherAudible = false))
        assertEquals(Action.Countdown(10), net.update(0, 30.0, otherAudible = false))
    }
}
