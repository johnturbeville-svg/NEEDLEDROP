package com.needledrop.playback

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class SetRecorderTest {
    @Test
    fun fileNameHasDateAndTime() =
        assertEquals("Needledrop 2026-12-24 22.15.m4a", SetRecorder.fileName(LocalDateTime.of(2026, 12, 24, 22, 15)))

    @Test
    fun keepsWhatWasRecordedAfterAnError() {
        // an encoder error mid-set: the file was finalised with what came before it
        assertTrue(SetRecorder.keepFile(trackStarted = true, finalized = true))
        assertFalse(SetRecorder.keepFile(trackStarted = false, finalized = false))  // nothing recorded
    }

    @Test
    fun pcm16ClampsToFullScale() {
        val dst = ShortArray(6)
        SetRecorder.toPcm16(floatArrayOf(0f, 1f, -1f, 1.5f, -2f, Float.NaN), dst)
        assertArrayEquals(shortArrayOf(0, 32767, -32767, 32767, -32767, 0), dst)
    }
}
