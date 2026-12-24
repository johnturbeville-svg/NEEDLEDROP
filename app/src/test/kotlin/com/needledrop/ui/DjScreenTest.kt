package com.needledrop.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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

@RunWith(RobolectricTestRunner::class)
class DjScreenTest {
    @get:Rule val rule = createComposeRule()

    private class FakeControls : DjControls {
        var pauseToggles = 0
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
        override fun toggleRecording() {}
    }

    private val state = DjUiState(mode = DjStatus.DJ,
        decks = List(2) { DeckUi(null, DeckStatus(-1, 0.0, 1.0, 0.0, false, false, false, true, 0), null, null, 0.0) })

    @Test
    fun lastCallLocksLoadAndPlay() {
        rule.setContent { DjScreen(state.copy(lastCall = true), 0, FakeControls(), onLoad = {}, onAuto = {}) }
        rule.onNodeWithContentDescription("Load a song on deck A").performScrollTo().assertIsNotEnabled()
        rule.onNodeWithContentDescription("Last call, deck A").assertIsNotEnabled()
    }

    @Test
    fun pausedPartyOffersResume() {
        val c = FakeControls()
        rule.setContent { DjScreen(state, 0, c, onLoad = {}, onAuto = {}, playing = false) }
        rule.onNodeWithText("Paused", substring = true).performClick()
        assertEquals(1, c.pauseToggles)
    }
}
