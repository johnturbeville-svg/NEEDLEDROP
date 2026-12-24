package com.needledrop.ui

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.needledrop.domain.Track
import com.needledrop.domain.engine.DeckStatus
import com.needledrop.library.MusicAnalysisEntity
import com.needledrop.playback.DeckUi
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class FixSheetTest {
    @get:Rule val rule = createComposeRule()
    private val c = FakeDjControls()

    private fun deck(playing: Boolean) = DeckUi(Track(2, "u2", "Song", "A", "Al", 1980, "Rock", 200_000, 2, true),
        DeckStatus(2, 10.0, 1.0, 1.0, playing, false, false, true, 0),
        MusicAnalysisEntity(2, failed = false, bpm = 128.0, firstBeatSec = 0.1, keyTonic = 9, keyMinor = true), null, 0.0)

    @Test
    fun showsEveryFix() {
        rule.setContent { FixSheet(deck(true), 1, c) { 0L } }
        for (t in listOf("128 BPM", "½", "×2", "Tap", "This is the 1", "Set cue here", "Reset to analysis")) {
            rule.onNodeWithText(t).performScrollTo().assertExists()
        }
        for (n in 1..12) for (l in "AB") rule.onNodeWithText("$n$l").performScrollTo().assertExists()
    }

    @Test
    fun lineUpFixesNeedThePlayingDeck() {
        rule.setContent { FixSheet(deck(false), 1, c) { 0L } }
        rule.onNodeWithText("This is the 1").performScrollTo().assertIsNotEnabled()
        rule.onNodeWithText("Set cue here").performScrollTo().assertIsNotEnabled()
        rule.onNodeWithText("×2").performScrollTo().assertIsEnabled()
    }

    @Test
    fun fourTapsSetTheTempo() {
        var now = 0L
        rule.setContent { FixSheet(deck(true), 1, c) { now } }
        for (i in 0..3) {
            now = i * 500L
            rule.onNodeWithText("Tap").performScrollTo().performClick()
            if (i < 3) assertEquals(emptyList<String>(), c.fixes)
        }
        assertEquals(listOf("bpm 1 120.0"), c.fixes)
    }

    @Test
    fun camelotButtonSetsTheKey() {
        rule.setContent { FixSheet(deck(true), 1, c) { 0L } }
        rule.onNodeWithText("8A").performScrollTo().performClick()
        assertEquals(listOf("key 1 9 true"), c.fixes)
    }

    @Test
    fun buttonsCallTheirFixes() {
        rule.setContent { FixSheet(deck(true), 0, c) { 0L } }
        for (t in listOf("½", "×2", "This is the 1", "Set cue here", "Reset to analysis")) rule.onNodeWithText(t).performScrollTo().performClick()
        assertEquals(listOf("halve 0", "double 0", "one 0", "cue 0", "reset 0"), c.fixes)
    }
}
