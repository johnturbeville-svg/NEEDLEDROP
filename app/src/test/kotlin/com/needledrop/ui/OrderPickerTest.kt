package com.needledrop.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.needledrop.domain.PlayOrder
import com.needledrop.domain.Track
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OrderPickerTest {
    @get:Rule val rule = createComposeRule()

    private val tracks = listOf(
        Track(1, "u", "A", "Chicago", "VII", 1976, null, 0, 0, true),
        Track(2, "u", "B", "Dua Lipa", "FN", 2020, null, 0, 0, true),
        Track(3, "u", "C", "Dave Matthews Band", "CTD", null, null, 0, 0, true),
    )

    @Test
    fun newestChipsAre10_20_50_100() {
        var picked: PlayOrder? = null
        rule.setContent { OrderPicker(tracks, emptyList(), onPick = { picked = it }) }
        for (n in listOf(10, 20, 50, 100)) rule.onNodeWithText("Newest $n").assertIsDisplayed()
        rule.onNodeWithText("Newest 50").performClick()
        assertEquals(PlayOrder.ShuffleNewest(50), picked)
    }

    @Test
    fun yearListExcludesNullAndShowsCount() {
        var picked: PlayOrder? = null
        rule.setContent { OrderPicker(tracks, emptyList(), onPick = { picked = it }) }
        rule.onNodeWithText("Shuffle a year…").performScrollTo().performClick()
        rule.onNodeWithText("1976 (1)").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("No year tag (1 song)").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("2020 (1)").performScrollTo().performClick()
        assertEquals(PlayOrder.ShuffleYear(2020), picked)
    }
}
