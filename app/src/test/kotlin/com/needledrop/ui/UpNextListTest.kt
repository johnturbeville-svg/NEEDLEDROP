package com.needledrop.ui

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.needledrop.domain.Track
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w400dp-h850dp")
class UpNextListTest {
    @get:Rule val rule = createComposeRule()
    private fun t(i: Long) = Track(i, "u$i", "T$i", "Artist", "Al", 2000, null, 200_000, i, true)
    private val eight = (0L..7L).map(::t)  // T0 is the next song (on the right turntable)
    private val moves = mutableListOf<Pair<Long, Int>>()
    private val removes = mutableListOf<Long>()
    private val replaced = mutableListOf<Track>()
    private val saved = mutableListOf<String>()
    private var adds = 0

    private fun show(upNext: List<Track> = eight, locked: Boolean = false, collapsible: Boolean = true) = rule.setContent {
        UpNextList(upNext, locked, onAdd = { adds++ }, onMove = { t, step -> moves += t.id to step }, onRemove = { removes += it.id },
            onReplace = { replaced += it }, onSave = { saved += it }, collapsible = collapsible)
    }

    @Test
    fun showsFiveAfterTheNextThenAll() {
        show()
        rule.onNodeWithText("T0").assertDoesNotExist()
        (1..5).forEach { rule.onNodeWithText("T$it").assertExists() }
        rule.onNodeWithText("T6").assertDoesNotExist()
        rule.onNodeWithText("Show all (7)").performClick()
        rule.onNodeWithText("T6").assertExists()
        rule.onNodeWithText("T7").assertExists()
    }

    @Test
    fun rowButtonsNameTheSong() {
        show()
        rule.onNodeWithContentDescription("Move T2 up").performClick()
        rule.onNodeWithContentDescription("Move T2 down").performClick()
        rule.onNodeWithContentDescription("Replace T2").performClick()
        rule.onNodeWithContentDescription("Remove T2").performClick()
        assertEquals(listOf(2L to -1, 2L to 1), moves)
        assertEquals(listOf(2L), replaced.map { it.id })
        assertEquals(listOf(2L), removes)
    }

    @Test
    fun topRowCannotBecomeNextWhenLocked() {
        show(locked = true)
        rule.onNodeWithContentDescription("Move T1 up").assertIsNotEnabled()
        rule.onNodeWithContentDescription("Move T2 up").assertIsEnabled()
    }

    @Test
    fun lastRowCannotMoveDown() {
        show(eight.take(3))
        rule.onNodeWithContentDescription("Move T2 down").assertIsNotEnabled()
    }

    @Test
    fun addOpensThePicker() {
        show()
        rule.onNodeWithText("+ Add").performClick()
        assertEquals(1, adds)
    }

    @Test
    fun sidePaneShowsEverythingAndSave() {
        show(collapsible = false)
        rule.onNodeWithText("T7").assertExists()
        rule.onNodeWithText("Show all (7)").assertDoesNotExist()
        rule.onNodeWithText("Save up next as playlist").performTextInput("Beach")
        rule.onNodeWithText("Save").performClick()
        assertEquals(listOf("Beach"), saved)
    }

    @Test
    fun emptyListSaysTheyKeepGoing() {
        show(eight.take(1))
        rule.onNodeWithText("Nothing else queued: the party keeps going with similar songs.").assertExists()
    }

    @Test
    fun shortListCanStillBeSaved() {  // no Show all with five or fewer, so Save shows anyway
        show(eight.take(4))
        rule.onNodeWithText("Save").assertExists()
    }
}
