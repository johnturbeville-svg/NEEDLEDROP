package com.needledrop.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import com.needledrop.domain.Track
import com.needledrop.domain.engine.DeckStatus
import com.needledrop.domain.engine.DjStatus
import com.needledrop.playback.DeckUi
import com.needledrop.playback.DjControls
import com.needledrop.playback.DjUiState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Records what the DJ screen and Fix sheet ask for. */
internal class FakeDjControls : DjControls {
    var pauseToggles = 0
    val fixes = mutableListOf<String>()
    override fun togglePause() { pauseToggles++ }
    override fun djPlay(deck: Int, on: Boolean) {}
    override fun djBackToStart(deck: Int) {}
    override fun djSync(deck: Int) {}
    override fun djPitch(deck: Int, ratio: Double) {}
    override fun djPitchRange(deck: Int, percent: Int) {}
    override fun djBend(deck: Int, dir: Int) {}
    override fun djKeyLock(deck: Int, on: Boolean) {}
    override fun djLoop(deck: Int, beats: Int) {}
    override fun djEq(deck: Int, band: Int, value: Float) {}
    override fun djFader(deck: Int, level: Float) {}
    override fun djCrossfader(x: Float) {}
    override fun djFixHalve(deck: Int) { fixes += "halve $deck" }
    override fun djFixDouble(deck: Int) { fixes += "double $deck" }
    override fun djFixBpm(deck: Int, bpm: Double) { fixes += "bpm $deck $bpm" }
    override fun djFixOne(deck: Int) { fixes += "one $deck" }
    override fun djFixKey(deck: Int, tonic: Int, minor: Boolean) { fixes += "key $deck $tonic $minor" }
    override fun djFixCue(deck: Int) { fixes += "cue $deck" }
    override fun djFixReset(deck: Int) { fixes += "reset $deck" }
    override fun toggleRecording() {}
}

@RunWith(RobolectricTestRunner::class)
class DjScreenTest {
    @get:Rule val rule = createComposeRule()


    private val state = DjUiState(mode = DjStatus.DJ,
        decks = List(2) { DeckUi(null, DeckStatus(-1, 0.0, 1.0, 0.0, false, false, false, true, 0), null, null, 0.0) })

    @Test
    fun lastCallLocksLoadAndPlay() {
        rule.setContent { DjScreen(state.copy(lastCall = true), 0, FakeDjControls(), onLoad = {}, onAuto = {}) }
        rule.onNodeWithContentDescription("Load a song on deck A").performScrollTo().assertIsNotEnabled()
        rule.onNodeWithContentDescription("Last call, deck A").assertIsNotEnabled()
    }

    @Test
    fun fixButtonOpensTheSheet() {
        val loaded = state.copy(decks = listOf(state.decks[0].copy(track = Track(1, "u1", "Song", "A", "Al", 1980, "Rock", 200_000, 1, true),
            status = DeckStatus(1, 10.0, 1.0, 1.0, false, true, true, true, 0)), state.decks[1]))  // stopped: a moving playhead never idles
        rule.setContent { DjScreen(loaded, 0, FakeDjControls(), onLoad = {}, onAuto = {}) }
        // the deck pager scrolls sideways, so the outer column can't scroll the button into reach of a touch
        rule.onNodeWithContentDescription("Fix the song on deck A").performSemanticsAction(SemanticsActions.OnClick)
        rule.onNodeWithText("This is the 1").assertExists()
    }

    @Test
    fun fixNeedsASong() {
        rule.setContent { DjScreen(state, 0, FakeDjControls(), onLoad = {}, onAuto = {}) }
        rule.onNodeWithContentDescription("Fix the song on deck A").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun pausedPartyOffersResume() {
        val c = FakeDjControls()
        rule.setContent { DjScreen(state, 0, c, onLoad = {}, onAuto = {}, playing = false) }
        rule.onNodeWithText("Paused", substring = true).performClick()
        assertEquals(1, c.pauseToggles)
    }
}
