package com.needledrop.playback

import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class DndControllerTest {
    private val nm = ApplicationProvider.getApplicationContext<android.content.Context>().getSystemService(NotificationManager::class.java)
    private val dnd = DndController(nm)

    @Test
    fun noAccessEnableIsNoOp() {
        shadowOf(nm).setNotificationPolicyAccessGranted(false)
        assertFalse(dnd.enable())
        assertFalse(dnd.enabled.value)
    }

    @Test
    fun enableSetsAlarmsOnlyAndDisableRestores() {
        shadowOf(nm).setNotificationPolicyAccessGranted(true)
        nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
        assertTrue(dnd.enable())
        assertEquals(NotificationManager.INTERRUPTION_FILTER_ALARMS, nm.currentInterruptionFilter)
        assertTrue(dnd.enabled.value)
        dnd.disable()
        assertEquals(NotificationManager.INTERRUPTION_FILTER_PRIORITY, nm.currentInterruptionFilter)
        assertFalse(dnd.enabled.value)
    }

    @Test
    fun disableWhenNotEnabledLeavesFilterAlone() {
        shadowOf(nm).setNotificationPolicyAccessGranted(true)
        nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_NONE)
        dnd.disable()
        assertEquals(NotificationManager.INTERRUPTION_FILTER_NONE, nm.currentInterruptionFilter)
    }
}
