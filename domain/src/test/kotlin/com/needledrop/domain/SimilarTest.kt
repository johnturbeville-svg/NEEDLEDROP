package com.needledrop.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

class SimilarTest {
    private val last = track(1, artist = "Chicago", genre = "Rock", year = 1976)

    @Test
    fun keepGoingSkipsShortSongsAndRecordings() {
        val lib = listOf(last, track(2, artist = "X", genre = "Rock", year = 1976, durationMs = 20_000),
            track(3, artist = "Y", genre = "Rock", year = 1976, isRecording = true),
            track(4, artist = "Z", genre = "Pop", year = 2020))
        repeat(20) { assertEquals(4L, Similar.pick(last, lib, setOf(1L), Random(it), minSongMs = 45_000)?.id) }
    }

    @Test
    fun prefersSameGenreAndCloseYear() {
        val lib = listOf(last,
            track(2, artist = "X", genre = "Rock", year = 1978),
            track(3, artist = "Y", genre = "Rock", year = 2020),
            track(4, artist = "Z", genre = "Pop", year = 1977))
        repeat(20) { assertEquals(2L, Similar.pick(last, lib, setOf(1L), Random(it))?.id) }
    }

    @Test
    fun thenSameGenre() {
        val lib = listOf(last, track(3, artist = "Y", genre = "Rock", year = 2020), track(4, artist = "Z", genre = "Pop", year = 2021))
        assertEquals(3L, Similar.pick(last, lib, setOf(1L), Random(0))?.id)
    }

    @Test
    fun thenCloseYear() {
        val lib = listOf(last, track(4, artist = "Z", genre = "Pop", year = 1977), track(5, artist = "W", genre = "Jazz", year = 2001))
        assertEquals(4L, Similar.pick(last, lib, setOf(1L), Random(0))?.id)
    }

    @Test
    fun thenAnyUnplayed() {
        val lib = listOf(last, track(5, artist = "W", genre = "Jazz", year = null))
        assertEquals(5L, Similar.pick(last, lib, setOf(1L), Random(0))?.id)
    }

    @Test
    fun neverReturnsPlayed() {
        val lib = listOf(last, track(2, artist = "X", genre = "Rock", year = 1978))
        assertNull(Similar.pick(last, lib, setOf(1L, 2L), Random(0)))
    }

    @Test
    fun avoidsSameArtistWhenPossible() {
        val lib = listOf(last, track(2, artist = "Chicago", genre = "Rock", year = 1977), track(3, artist = "Other", genre = "Jazz", year = 2010))
        repeat(20) { assertEquals(3L, Similar.pick(last, lib, setOf(1L), Random(it))?.id) }
    }

    @Test
    fun sameArtistIfOnlyOption() {
        val lib = listOf(last, track(2, artist = "Chicago", genre = "Rock", year = 1977))
        assertEquals(2L, Similar.pick(last, lib, setOf(1L), Random(0))?.id)
    }

    @Test
    fun skipsUnavailable() {
        val lib = listOf(last, track(2, artist = "X", available = false), track(3, artist = "Y", genre = "Jazz", year = 1990))
        assertTrue(Similar.pick(last, lib, setOf(1L), Random(0))?.id == 3L)
    }

    @Test
    fun prefersMixableTempo() {
        val from = track(1, artist = "Chicago", genre = "Rock", year = 1976, bpm = 124.0)
        val lib = listOf(from,
            track(2, artist = "X", genre = "Rock", year = 1977, bpm = 140.0),
            track(3, artist = "Y", genre = "Rock", year = 1978, bpm = 63.0),  // half-time of 126: mixable
            track(4, artist = "Z", genre = "Rock", year = 1975, bpm = null))
        repeat(20) { assertEquals(3L, Similar.pick(from, lib, setOf(1L), Random(it))?.id) }
    }

    @Test
    fun tempoNeverOverridesTiers() {
        val from = track(1, artist = "Chicago", genre = "Rock", year = 1976, bpm = 124.0)
        val lib = listOf(from,
            track(2, artist = "X", genre = "Rock", year = 1977, bpm = 90.0),
            track(3, artist = "Y", genre = "Pop", year = 2020, bpm = 124.0))
        assertEquals(2L, Similar.pick(from, lib, setOf(1L), Random(0))?.id)
    }

    @Test
    fun keyCompatibleBreaksTies() {
        // A minor = 8A. Neighbours: 7A (D minor), 9A (E minor), 8B (C major). F# major = 2B is not.
        val from = track(1, artist = "Chicago", genre = "Rock", year = 1976, bpm = 124.0, keyTonic = 9, keyMinor = true)
        fun t(id: Long, tonic: Int, minor: Boolean) =
            track(id, artist = "A$id", genre = "Rock", year = 1976, bpm = 125.0, keyTonic = tonic, keyMinor = minor)
        for ((tonic, minor) in listOf(2 to true, 4 to true, 0 to false)) {
            val lib = listOf(from, t(2, 6, false), t(3, tonic, minor), t(4, 1, false))
            repeat(10) { assertEquals(3L, Similar.pick(from, lib, setOf(1L), Random(it))?.id, "tonic $tonic") }
        }
    }
}
