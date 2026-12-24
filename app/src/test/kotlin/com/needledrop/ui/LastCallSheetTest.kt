package com.needledrop.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.needledrop.domain.LastCall
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.ZoneId
import java.time.ZonedDateTime

@RunWith(RobolectricTestRunner::class)
class LastCallSheetTest {
    @get:Rule val rule = createComposeRule()
    private val zone = ZoneId.systemDefault()
    private val now = ZonedDateTime.of(2026, 12, 24, 21, 10, 0, 0, zone).toInstant().toEpochMilli()

    @Test
    fun lengthsSetTheEndFromNow() {
        var set: Long? = null
        rule.setContent { LastCallSheet(null, { now }, onSet = { set = it }, onCancel = {}) }
        listOf("30 min", "2 h", "3 h", "Pick a time").forEach { rule.onNodeWithText(it).performScrollTo() }
        rule.onNodeWithText("1 h").performScrollTo().performClick()
        assertEquals(now + 3_600_000, set)
    }

    @Test
    fun pickATimeUsesTheNextOccurrence() {
        var set: Long? = null
        rule.setContent { LastCallSheet(null, { now }, onSet = { set = it }, onCancel = {}) }
        rule.onNodeWithText("Pick a time").performScrollTo().performClick()
        rule.onNodeWithText("Set").performScrollTo().performClick()  // picker starts an hour ahead, on the hour
        assertEquals(LastCall.endAt(ZonedDateTime.of(2026, 12, 24, 21, 10, 0, 0, zone), 22, 0).toInstant().toEpochMilli(), set)
    }

    @Test
    fun armedShowsCountdownAndCancel() {
        var cancelled = 0
        rule.setContent {
            LastCallChip(now + 3_600_000, now, onClick = {})
            LastCallSheet(now + 3_600_000, { now }, onSet = {}, onCancel = { cancelled++ })
        }
        rule.onNodeWithText("Last call 1:00:00").assertExists()
        rule.onNodeWithText("Cancel last call").performScrollTo().performClick()
        assertEquals(1, cancelled)
    }

    @Test
    fun unarmedChipSaysLastCall() {
        rule.setContent { LastCallChip(null, now, onClick = {}) }
        rule.onNodeWithText("Last call").assertExists()
    }
}
