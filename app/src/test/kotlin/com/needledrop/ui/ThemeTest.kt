package com.needledrop.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ThemeTest {
    @get:Rule val rule = createComposeRule()

    @Test
    fun contrastRatioMatchesWcag() {
        assertEquals(21.0, contrastRatio(Color.Black, Color.White), 0.01)
        assertEquals(1.0, contrastRatio(Color.White, Color.White), 0.001)
        assertEquals(contrastRatio(Color.Red, Color.White), contrastRatio(Color.White, Color.Red), 1e-9)
    }

    @Test
    fun daylightIsHighContrastAndLarger() {
        var checked = false
        rule.setContent {
            NdTheme(daylight = true) {
                val c = MaterialTheme.colorScheme
                assertTrue(contrastRatio(c.onBackground, c.background) >= 7.0)
                assertTrue(contrastRatio(c.onSurface, c.surface) >= 7.0)
                assertTrue(contrastRatio(c.primary, c.background) >= 7.0)
                assertEquals(Typography().bodyLarge.fontSize.value * DAYLIGHT_TEXT_SCALE, MaterialTheme.typography.bodyLarge.fontSize.value, 0.01f)
                assertTrue(LocalDaylight.current)
                checked = true
            }
        }
        rule.waitForIdle()
        assertTrue(checked)
    }

    @Test
    fun nightIsTheDarkScheme() {
        var checked = false
        rule.setContent {
            NdTheme(daylight = false) {
                assertEquals(darkColorScheme().background, MaterialTheme.colorScheme.background)
                assertEquals(Typography().bodyLarge.fontSize, MaterialTheme.typography.bodyLarge.fontSize)
                assertEquals(false, LocalDaylight.current)
                checked = true
            }
        }
        rule.waitForIdle()
        assertTrue(checked)
    }

    @Test
    fun waveColoursReadOnWhite() {  // DJ waves: live = primary, other deck = secondary; Party waveform ahead = outlineVariant
        var checked = false
        rule.setContent {
            NdTheme(daylight = true) {
                val c = MaterialTheme.colorScheme
                assertEquals(Color.White, c.background)
                listOf(c.primary, c.secondary, c.outlineVariant, c.error).forEach { assertTrue(contrastRatio(it, Color.White) >= 4.5) }
                checked = true
            }
        }
        rule.waitForIdle()
        assertTrue(checked)
    }

    @Test
    fun sunButtonToggles() {
        var toggles = 0
        rule.setContent { SunButton(daylight = false, onToggle = { toggles++ }) }
        rule.onNodeWithContentDescription("Daylight mode").performClick()
        assertEquals(1, toggles)
    }
}
