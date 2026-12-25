package com.needledrop.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CalibrationScreenTest {
    @get:Rule val rule = createComposeRule()

    @Test
    fun leavingMidCalibrationStopsTheClicks() {
        var cancels = 0
        var shown by mutableStateOf(true)
        rule.setContent {
            if (shown) CalibrationScreen("JBL", onStart = {}, onFinish = { null }, onSave = {}, onCancel = { cancels++ })
        }
        rule.onNodeWithText("Start").performClick()
        rule.runOnIdle { shown = false }  // e.g. the activity goes away while the service keeps running
        rule.runOnIdle { assertEquals(1, cancels) }
    }

    @Test
    fun leavingBeforeStartingDoesNothing() {
        var cancels = 0
        var shown by mutableStateOf(true)
        rule.setContent {
            if (shown) CalibrationScreen("JBL", onStart = {}, onFinish = { null }, onSave = {}, onCancel = { cancels++ })
        }
        rule.runOnIdle { shown = false }
        rule.runOnIdle { assertEquals(0, cancels) }
    }
}
