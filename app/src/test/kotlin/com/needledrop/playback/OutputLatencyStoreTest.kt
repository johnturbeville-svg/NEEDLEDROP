package com.needledrop.playback

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OutputLatencyStoreTest {
    private val store = OutputLatencyStore(ApplicationProvider.getApplicationContext())

    @Test
    fun savedPerDevice() {
        assertNull(store.get("8:JBL Flip 6"))
        store.set("8:JBL Flip 6", 180)
        store.set("2:Pixel speaker", 12)
        assertEquals(180, store.get("8:JBL Flip 6"))
        assertEquals(12, store.get("2:Pixel speaker"))
        assertEquals(180, OutputLatencyStore(ApplicationProvider.getApplicationContext()).get("8:JBL Flip 6"))
    }

    @Test
    fun deviceKeyIsTypeAndName() {
        assertEquals("8:JBL Flip 6", OutputLatencyStore.deviceKey(8, "JBL Flip 6"))
    }
}
