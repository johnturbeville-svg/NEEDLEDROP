package com.needledrop.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class VolumeSettingsTest {
    @Test fun upAndDownBounded() {
        assertEquals(100, VolumeSettings(100, 100, null).up().level)
        assertEquals(0, VolumeSettings(100, 0, null).down().level)
        assertEquals(51, VolumeSettings(100, 50, null).up().level)
        assertEquals(12, VolumeSettings(25, 13, null).down().level)
    }

    @Test fun withStepsKeepsPercentage() {
        assertEquals(VolumeSettings(25, 13, null), VolumeSettings(100, 52, null).withSteps(25))
        assertEquals(VolumeSettings(100, 52, null), VolumeSettings(25, 13, null).withSteps(100))
    }

    @Test fun percent() {
        assertEquals(52, VolumeSettings(25, 13, null).percent)
        assertEquals(52, VolumeSettings(100, 52, null).percent)
    }

    @Test fun capBlocksUp() {
        val v = VolumeSettings(100, 80, capPercent = 80)
        assertEquals(80, v.up().level)
        assertEquals(80, v.capStep)
        assertEquals(20, VolumeSettings(25, 20, capPercent = 80).up().level)
        assertEquals(20, VolumeSettings(25, 0, capPercent = 80).capStep)
    }

    @Test fun noCapMeansFull() = assertEquals(25, VolumeSettings(25, 3, null).capStep)

    @Test fun onlyTwentyFiveOrHundredSteps() {
        assertThrows<IllegalArgumentException> { VolumeSettings(10, 5, null) }
    }

    @Test fun levelAboveCapIsClamped() = assertEquals(80, VolumeSettings(100, 95, 80).withCap(80).level)
}
