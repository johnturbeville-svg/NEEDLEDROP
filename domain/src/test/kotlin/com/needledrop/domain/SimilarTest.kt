package com.needledrop.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

class SimilarTest {
    private val last = track(1, artist = "Chicago", genre = "Rock", year = 1976)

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
}
