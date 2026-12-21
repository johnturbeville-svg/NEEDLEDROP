package com.needledrop.ui

import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WaveformTest {
    @get:Rule val rule = createComposeRule()

    @Test
    fun playedPartReachesProgress() {
        rule.setContent { Waveform(FloatArray(400) { (it % 10) / 10f }, progress = 0.5f) }
        rule.onNodeWithTag(Waveform.TAG).assert(
            SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo(0.5f, 0f..1f)),
        )
    }

    @Test
    fun progressIsClamped() {
        rule.setContent { Waveform(FloatArray(400), progress = 1.7f) }
        rule.onNodeWithTag(Waveform.TAG).assert(
            SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo(1f, 0f..1f)),
        )
    }
}
