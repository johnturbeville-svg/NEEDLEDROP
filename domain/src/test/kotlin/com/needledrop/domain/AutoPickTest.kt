package com.needledrop.domain

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AutoPickTest {
    @Test
    fun shortSongsAreNotEligible() {
        assertFalse(AutoPick.eligible(track(1, durationMs = 44_000), 45_000))
        assertTrue(AutoPick.eligible(track(1, durationMs = 45_000), 45_000))
    }

    @Test
    fun unknownDurationCountsAsLong() = assertTrue(AutoPick.eligible(track(1, durationMs = 0), 45_000))

    @Test
    fun offAllowsAnyLength() = assertTrue(AutoPick.eligible(track(1, durationMs = 5_000), 0))

    @Test
    fun recordingsAreNeverEligible() =
        assertFalse(AutoPick.eligible(track(1, durationMs = 3 * 3_600_000L, isRecording = true), 45_000))

    @Test
    fun recognisesSetRecordings() {
        assertTrue(AutoPick.isRecording("Needledrop/Recordings/Needledrop 2026-12-24 21.30.m4a"))
        assertTrue(AutoPick.isRecording("Music/Needledrop/Recordings/x.m4a"))
        assertTrue(AutoPick.isRecording("Needledrop 2026-12-24 21.30.m4a"))
        assertFalse(AutoPick.isRecording("Needledrop/song.m4a"))
        assertFalse(AutoPick.isRecording("Recordings/x.mp3"))
    }
}
