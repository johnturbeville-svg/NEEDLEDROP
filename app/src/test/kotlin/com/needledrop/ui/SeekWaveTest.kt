package com.needledrop.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SeekWaveTest {
    @get:Rule val rule = createComposeRule()
    private val peaks = FloatArray(50) { 0.5f }

    @Test
    fun showsElapsedAndRemaining() {  // 83 s into a 244 s song
        rule.setContent { SeekWave(peaks, 83.0, 244.0, true, {}) }
        rule.onNodeWithText("1:23").assertExists()
        rule.onNodeWithText("-2:41").assertExists()
    }

    @Test
    fun dragSeeksWhenTheFingerLifts() {
        var to = -1.0
        rule.setContent { SeekWave(peaks, 0.0, 200.0, true, { to = it }) }
        rule.onNodeWithTag(Waveform.TAG).performTouchInput { down(centerLeft); moveTo(center) }
        assertEquals(-1.0, to, 0.0)
        rule.onNodeWithText("1:40").assertExists()  // the left time follows the finger
        rule.onNodeWithTag(Waveform.TAG).performTouchInput { up() }
        assertEquals(100.0, to, 5.0)
    }

    @Test
    fun setProgressSeeks() {  // the accessibility action TalkBack uses
        var to = -1.0
        rule.setContent { SeekWave(peaks, 0.0, 200.0, true, { to = it }) }
        rule.onNodeWithTag(Waveform.TAG).performSemanticsAction(SemanticsActions.SetProgress) { it(0.25f) }
        assertEquals(50.0, to, 0.01)
    }

    @Test
    fun disabledIgnoresTouches() {
        var to = -1.0
        rule.setContent { SeekWave(peaks, 0.0, 200.0, false, { to = it }) }
        rule.onNodeWithTag(Waveform.TAG).performTouchInput { down(centerLeft); moveTo(center); up() }
        assertEquals(-1.0, to, 0.0)
    }

    @Test
    fun seekBarWithoutAWaveformStillSeeks() {
        var to = -1.0
        rule.setContent { SeekWave(FloatArray(0), 0.0, 200.0, true, { to = it }) }
        rule.onNodeWithTag(Waveform.TAG).performSemanticsAction(SemanticsActions.SetProgress) { it(0.5f) }
        assertEquals(100.0, to, 0.01)
    }

    @Test
    fun disablingMidDragLetsGo() {  // a mix starts under the finger: the bar must not freeze at the finger's spot
        var enabled by mutableStateOf(true)
        var to = -1.0
        rule.setContent { SeekWave(peaks, 0.0, 200.0, enabled, { to = it }) }
        rule.onNodeWithTag(Waveform.TAG).performTouchInput { down(centerLeft); moveTo(center) }
        rule.onNodeWithText("1:40").assertExists()
        enabled = false
        rule.waitForIdle()
        rule.onNodeWithText("0:00").assertExists()
        assertEquals(-1.0, to, 0.0)
    }
}
