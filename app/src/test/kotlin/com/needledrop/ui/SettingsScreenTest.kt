package com.needledrop.ui

import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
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
