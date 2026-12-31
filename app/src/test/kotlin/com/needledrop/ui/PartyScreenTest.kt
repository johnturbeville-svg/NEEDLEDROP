package com.needledrop.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import com.needledrop.domain.Track
import com.needledrop.playback.PartyUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w400dp-h850dp")  // about the folded phone; the default 320x470 pushes the transport off screen
class PartyScreenTest {
    @get:Rule val rule = createComposeRule()
    private fun t(id: Long) = Track(id, "u$id", "Song $id", "Artist $id", "Al", 2000, null, 200_000, id, true)
    private val playing = PartyUiState(current = t(1), next = t(2), upNext = listOf(t(2), t(3)), playing = true, active = true,
        durationSec = 200.0, seekable = true, secondsToNext = 70.0, nextKind = 2)
    private val nudges = mutableListOf<Double>()
    private var stops = 0
    private var replaces = 0

    private fun show(s: PartyUiState) = rule.setContent {
        PartyScreen(s, onStart = {}, onPlayPause = {}, onSkip = {}, onVolumeDown = {}, onVolumeUp = {}, onDnd = {}, onOrder = {},
            onSettings = {}, onNudge = { nudges += it }, onStop = { stops++ }, onReplaceNext = { replaces++ })
    }

    @Test
    fun turntablesShowNowAndNext() {
        show(playing)
        rule.onNodeWithText("NOW PLAYING").assertExists()
        rule.onNodeWithText("Song 1").assertExists()
        rule.onNodeWithText("UP NEXT").assertExists()
        rule.onNodeWithText("Song 2").assertExists()
        rule.onNodeWithText("Beatmix in 1:10").assertExists()
    }

    @Test
    fun replaceIsLockedNearTheMix() {
        show(playing.copy(nextLocked = true))
        rule.onNodeWithText("Locked in").assertIsNotEnabled()  // the Replace button, locked
    }

    @Test
    fun replaceOpensThePicker() {
        show(playing)
        rule.onNodeWithText("Replace").performClick()
        assertEquals(1, replaces)
    }

    @Test
    fun stopAsksFirst() {
        show(playing)
        rule.onNodeWithContentDescription("Stop the party").performClick()
        assertEquals(0, stops)
        rule.onNodeWithText("End the party?").assertExists()
        rule.onNodeWithText("End party").performClick()
        assertEquals(1, stops)
    }

    @Test
    fun tapJumpsTenSeconds() {
        show(playing)
        rule.onNodeWithContentDescription("Back 10 seconds").performClick()
        rule.onNodeWithContentDescription("Forward 10 seconds").performClick()
        assertEquals(listOf(-10.0, 10.0), nudges)
    }

    @Test
    fun holdKeepsJumping() {  // 500 ms, then every 400 ms; letting go adds no extra jump
        show(playing)
        rule.mainClock.autoAdvance = false
        rule.onNodeWithContentDescription("Forward 10 seconds").performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(1000)
        assertEquals(listOf(10.0, 10.0), nudges)
        rule.onNodeWithContentDescription("Forward 10 seconds").performTouchInput { up() }
        rule.mainClock.advanceTimeBy(100)
        assertEquals(listOf(10.0, 10.0), nudges)
    }

    @Test
    fun aScreenReaderTapAfterAHoldStillJumps() {  // TalkBack's double tap clicks with no touch
        show(playing)
        rule.mainClock.autoAdvance = false
        val fwd = rule.onNodeWithContentDescription("Forward 10 seconds")
        fwd.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(600)
        fwd.performTouchInput { up() }
        rule.mainClock.advanceTimeBy(100)
        fwd.performSemanticsAction(SemanticsActions.OnClick)
        rule.mainClock.advanceTimeBy(100)
        assertEquals(listOf(10.0, 10.0), nudges)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)  // real text metrics
    fun headerFitsInDaylight() {  // daylight's bigger type stood Settings one letter per line
        rule.setContent {
            NdTheme(daylight = true) {
                PartyScreen(playing, onStart = {}, onPlayPause = {}, onSkip = {}, onVolumeDown = {}, onVolumeUp = {}, onDnd = {},
                    onOrder = {}, onSettings = {}, eqName = "JBL Flip", onLastCall = {}, daylight = true, onDaylight = {})
            }
        }
        val line = rule.onNodeWithText("Mute alerts", useUnmergedTree = true).fetchSemanticsNode().size.height
        val settings = rule.onNodeWithText("Settings", useUnmergedTree = true).fetchSemanticsNode().size.height
        assertTrue("Settings is $settings px tall, one line is $line", settings < line * 1.5)
    }

    @Test
    fun jumpsOffWhenNotSeekable() {
        show(playing.copy(seekable = false))
        rule.onNodeWithContentDescription("Back 10 seconds").assertIsNotEnabled()
        rule.onNodeWithContentDescription("Forward 10 seconds").assertIsNotEnabled()
    }

    @Test
    fun lastCallShowsNoNextSong() {
        show(playing.copy(lastCall = true, nextLocked = true))
        rule.onNodeWithText("Last song: the party ends after this one").assertExists()
        rule.onNodeWithText("Song 2").assertDoesNotExist()
    }

    @Test
    fun transportFitsANarrowPane() {  // a tablet's two-pane layout leaves the party ~260 dp
        rule.setContent { Box(Modifier.width(260.dp)) { Transport(playing, {}, {}, {}, {}) } }
        rule.onNodeWithContentDescription("Stop the party").assertWidthIsAtLeast(40.dp)
        rule.onNodeWithContentDescription("Skip to the next song").assertWidthIsAtLeast(40.dp)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)  // real text metrics
    fun fiveUpNextRowsShowOnTheFoldedPhone() {
        val q = (2L..9L).map(::t)
        rule.setContent {
            PartyScreen(playing.copy(next = t(2), upNext = q), onStart = {}, onPlayPause = {}, onSkip = {}, onVolumeDown = {},
                onVolumeUp = {}, onDnd = {}, onOrder = {}, onSettings = {}, eqName = "JBL Flip", onLastCall = {},
                queue = { m -> UpNextList(q, false, {}, { _, _ -> }, {}, {}, {}, m) })
        }
        for (i in 3..7) {  // rows 1-5 after the next song, each fully on screen
            val n = rule.onNodeWithText("Song $i").fetchSemanticsNode()
            assertEquals("Song $i clipped", n.size.height.toFloat(), n.boundsInRoot.height, 1f)
        }
    }
}
