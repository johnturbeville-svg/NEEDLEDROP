package com.needledrop.ui

import com.needledrop.domain.Track
import com.needledrop.domain.VolumeSettings
import org.junit.Assert.assertEquals
import org.junit.Test

class PartyUiLogicTest {
    private fun t(id: Long, year: Int?, title: String = "S$id") = Track(id, "u", title, "A", "Al", year, null, 0, 0, true)

    @Test fun speakerDelayLabel() {
        assertEquals("Speaker delay: 180 ms (JBL Flip 6)", PartyUiLogic.speakerDelayLabel(180, true, "JBL Flip 6"))
        assertEquals("Speaker delay: ~40 ms (estimated, not calibrated)", PartyUiLogic.speakerDelayLabel(40, false, "Pixel"))
        assertEquals("Speaker delay: not measured yet", PartyUiLogic.speakerDelayLabel(0, false, null))
    }

    @Test fun nextLabelFormatsTime() {
        assertEquals("Next: Levitating in 1:05", PartyUiLogic.nextLabel(t(1, 2020, "Levitating"), 65.4))
        assertEquals("Next: Levitating in 0:09", PartyUiLogic.nextLabel(t(1, 2020, "Levitating"), 9.0))
        assertEquals("Next: Levitating", PartyUiLogic.nextLabel(t(1, 2020, "Levitating"), null))
        assertEquals("", PartyUiLogic.nextLabel(null, 10.0))
    }

    @Test fun volumeLabelShowsZeroToHundredForBothStepModes() {
        assertEquals("52", PartyUiLogic.volumeLabel(VolumeSettings(25, 13, null)))
        assertEquals("52", PartyUiLogic.volumeLabel(VolumeSettings(100, 52, null)))
        assertEquals("80 (cap)", PartyUiLogic.volumeLabel(VolumeSettings(100, 80, 80)))
    }

    @Test fun yearRowsExcludeNullAndCountMissing() {
        val (rows, missing) = PartyUiLogic.yearRows(listOf(t(1, 1976), t(2, 1976), t(3, 2020), t(4, null), t(5, null)))
        assertEquals(listOf(YearRow(2020, 1), YearRow(1976, 2)), rows)
        assertEquals(2, missing)
    }

    @Test fun dndWithoutAccessOpensSettings() {
        assertEquals(DndAction.OpenSettings, PartyUiLogic.dndAction(hasAccess = false, currentlyOn = false))
        assertEquals(DndAction.Toggle, PartyUiLogic.dndAction(hasAccess = true, currentlyOn = false))
        assertEquals(DndAction.Toggle, PartyUiLogic.dndAction(hasAccess = false, currentlyOn = true))
    }

    @Test fun keyBpmChordPlaceholders() = assertEquals("Key —   BPM —   Chord —", PartyUiLogic.musicInfoPlaceholder())
}
