package com.needledrop.ui

import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.needledrop.domain.VolumeSettings
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SettingsScreenTest {
    @get:Rule val rule = createComposeRule()

    @Test
    fun showsHowManySongsCouldNotBeRead() {
        rule.setContent {
            SettingsScreen(false, VolumeSettings.DEFAULT, emptyList(), 1800 to 1800, 0 to 1800, false, emptyList(),
                {}, {}, {}, {}, {}, {}, {}, {}, {}, unreadable = 1795)
        }
        rule.onNodeWithText("Fast pass 1800/1800 (1795 couldn't be read) · Beats & key 0/1800").performScrollTo()
    }

    @Test
    fun shortSongChipsSelectValue() {
        var picked: Int? = null
        rule.setContent {
            SettingsScreen(false, VolumeSettings.DEFAULT, emptyList(), 0 to 0, 0 to 0, false, emptyList(),
                {}, {}, {}, {}, {}, {}, {}, {}, {}, minSongSec = 45, onMinSongSec = { picked = it })
        }
        rule.onNodeWithText("Skip songs shorter than").performScrollTo()
        rule.onAllNodesWithText("Off")[0].performScrollTo()  // the volume cap row has its own "Off" further down
        for (label in listOf("30 s", "60 s", "90 s")) rule.onNodeWithText(label).performScrollTo()
        rule.onNodeWithText("45 s").performScrollTo().assertIsSelected()
        rule.onNodeWithText("60 s").performScrollTo().performClick()
        assertEquals(60, picked)
    }

    @Test
    fun transitionsChoiceReachesCallback() {
        var beatmix: Boolean? = null
        rule.setContent {
            SettingsScreen(false, VolumeSettings.DEFAULT, emptyList(), 0 to 0, 0 to 0, false, emptyList(),
                {}, {}, {}, {}, {}, {}, {}, {}, {}, beatmix = true, onBeatmix = { beatmix = it })
        }
        rule.onNodeWithText("Smart (beatmix when possible)").performScrollTo().assertIsSelected()
        rule.onNodeWithText("Fades only").performScrollTo().performClick()
        assertEquals(false, beatmix)
    }
}
