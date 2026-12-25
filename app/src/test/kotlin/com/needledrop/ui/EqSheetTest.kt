package com.needledrop.ui

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.needledrop.domain.SpeakerEqLibrary
import com.needledrop.playback.EqControls
import com.needledrop.playback.EqUiState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class EqSheetTest {
    @get:Rule val rule = createComposeRule()

    private class Rec : EqControls {
        val calls = mutableListOf<String>()
        override fun eqSelect(id: String) { calls += "select:$id" }
        override fun eqGain(band: Int, db: Float) { calls += "gain:$band" }
        override fun eqMono(on: Boolean) { calls += "mono:$on" }
        override fun eqNew() { calls += "new" }
        override fun eqRename(id: String, name: String) = true.also { calls += "rename:$id:$name" }
        override fun eqDelete(id: String) { calls += "delete:$id" }
    }

    private val lib = SpeakerEqLibrary.EMPTY.create("flat", "a").rename("a", "Beach")!!
    private val bands = listOf("60 Hz", "230 Hz", "910 Hz", "3.6 kHz", "14 kHz")

    @Test
    fun flatIsLockedAndOffersNewPreset() {
        val rec = Rec()
        rule.setContent { EqSheet(EqUiState(lib.presets, "flat"), rec, manage = true) }
        bands.forEach { rule.onNodeWithContentDescription(it).performScrollTo().assertIsNotEnabled() }
        rule.onNodeWithContentDescription("Mono").performScrollTo().assertIsNotEnabled()
        rule.onNodeWithText("New preset").performScrollTo().performClick()
        assertEquals(listOf("new"), rec.calls)
        rule.onNodeWithText("Rename").assertDoesNotExist()
        rule.onNodeWithText("Delete").assertDoesNotExist()
    }

    @Test
    fun tappingAPresetSelectsIt() {
        val rec = Rec()
        rule.setContent { EqSheet(EqUiState(lib.presets, "flat"), rec, manage = false) }
        rule.onNodeWithText("Beach").performScrollTo().performClick()
        assertEquals(listOf("select:a"), rec.calls)
    }

    @Test
    fun customPresetIsEditableAndManageAddsRenameDelete() {
        val rec = Rec()
        rule.setContent { EqSheet(EqUiState(lib.presets, "a"), rec, manage = true) }
        bands.forEach { rule.onNodeWithContentDescription(it).performScrollTo().assertIsEnabled() }
        rule.onNodeWithContentDescription("Mono").performScrollTo().assertIsEnabled().performClick()
        rule.onNodeWithText("Delete").performScrollTo().performClick()
        assertEquals(listOf("mono:true", "delete:a"), rec.calls)
        rule.onNodeWithText("Rename").performScrollTo()
    }

    @Test
    fun withoutManageNoRenameOrDelete() {
        rule.setContent { EqSheet(EqUiState(lib.presets, "a"), Rec(), manage = false) }
        rule.onNodeWithText("Rename").assertDoesNotExist()
        rule.onNodeWithText("Delete").assertDoesNotExist()
    }
}
