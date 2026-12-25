package com.needledrop.ui

import com.needledrop.domain.Track
import com.needledrop.domain.VolumeSettings
import com.needledrop.domain.engine.Chord
import com.needledrop.playback.NowPlayingMusic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PartyUiLogicTest {
    private fun t(id: Long, year: Int?, title: String = "S$id") = Track(id, "u", title, "A", "Al", year, null, 0, 0, true)

    @Test fun speakerDelayLabel() {
        assertEquals("Speaker delay: 180 ms (JBL Flip 6)", PartyUiLogic.speakerDelayLabel(180, true, "JBL Flip 6"))
        assertEquals("Speaker delay: ~40 ms (estimated, not calibrated)", PartyUiLogic.speakerDelayLabel(40, false, "Pixel"))
        assertEquals("Speaker delay: not measured yet", PartyUiLogic.speakerDelayLabel(0, false, null))
    }

    @Test fun nextLabelNamesBeatmix() {
        assertEquals("Beatmix into Levitating in 0:32", PartyUiLogic.nextLabel(t(1, 2020, "Levitating"), 32.0, kind = 2))
        assertEquals("Next: Levitating in 0:32", PartyUiLogic.nextLabel(t(1, 2020, "Levitating"), 32.0, kind = 1))
        assertEquals("Beatmix into Levitating", PartyUiLogic.nextLabel(t(1, 2020, "Levitating"), null, kind = 2))
    }

    @Test fun chordAtBoundaries() {
        val chords = listOf(Chord(1.0, 9, true), Chord(3.0, 5, false), Chord(5.0, -1, false))
        assertNull(PartyUiLogic.chordAt(chords, 0.99))
        assertEquals(chords[0], PartyUiLogic.chordAt(chords, 1.0))
        assertEquals(chords[0], PartyUiLogic.chordAt(chords, 2.99))
        assertEquals(chords[1], PartyUiLogic.chordAt(chords, 3.0))
        assertEquals(chords[2], PartyUiLogic.chordAt(chords, 99.0))
        assertNull(PartyUiLogic.chordAt(emptyList(), 2.0))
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

    @Test fun musicInfoBeforeFullAnalysis() = assertEquals("Key —   BPM —   Beat —   Chord ≈ —", PartyUiLogic.musicInfo(null, 10.0))

    @Test fun musicInfoFollowsPosition() {
        val m = NowPlayingMusic(1, 124.3, 9, true, listOf(Chord(0.0, 9, true), Chord(4.0, 5, false)), FloatArray(0))
        assertEquals("Key A minor / 8A   BPM 124   Beat —   Chord ≈ Am", PartyUiLogic.musicInfo(m, 1.0))
        assertEquals("Key A minor / 8A   BPM 124   Beat —   Chord ≈ F", PartyUiLogic.musicInfo(m, 4.5))
    }

    @Test fun beatInBar() {
        assertEquals(1, PartyUiLogic.beatInBar(120.0, 0.25, 1, 0.75))
        assertEquals(2, PartyUiLogic.beatInBar(120.0, 0.25, 1, 1.25))
        assertEquals(4, PartyUiLogic.beatInBar(120.0, 0.25, 1, 0.25))
        assertNull(PartyUiLogic.beatInBar(120.0, 0.25, 1, 0.1))
        assertNull(PartyUiLogic.beatInBar(120.0, 0.25, -1, 1.0))
        assertNull(PartyUiLogic.beatInBar(120.0, 0.25, null, 1.0))
        assertNull(PartyUiLogic.beatInBar(null, 0.25, 1, 1.0))
    }

    @Test fun musicInfoShowsBeat() {
        val m = NowPlayingMusic(1, 120.0, 9, true, listOf(Chord(0.0, 9, true)), FloatArray(0), firstBeatSec = 0.25, downbeatPhase = 1)
        assertEquals("Key A minor / 8A   BPM 120   Beat 3/4   Chord ≈ Am", PartyUiLogic.musicInfo(m, 1.8))
    }
}
