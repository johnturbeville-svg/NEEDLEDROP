package com.needledrop.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

class QueueBuilderTest {
    private val lib150 = library(150)
    private fun build(order: PlayOrder, lib: List<Track> = lib150, pl: Map<Long, List<Long>> = emptyMap(), seed: Int = 1) =
        QueueBuilder.build(order, lib, pl, Random(seed))

    @Test
    fun automaticOrdersSkipShortSongsAndRecordings() {
        val lib = library(30) + track(100, artist = "Artist 1", album = "Album 0", year = 1971, durationMs = 20_000) +
            track(101, artist = "Artist 1", album = "Album 0", year = 1971, isRecording = true)
        val orders = listOf(PlayOrder.ShuffleLibrary, PlayOrder.ShuffleNewest(50), PlayOrder.ByDateAdded(newestFirst = true),
            PlayOrder.ByReleaseYear(newestFirst = false), PlayOrder.ShuffleArtist("Artist 1"),
            PlayOrder.ShuffleAlbum("Artist 1", "Album 0"), PlayOrder.ShuffleYear(1971))
        for (o in orders) {
            val ids = QueueBuilder.build(o, lib, emptyMap(), Random(1), minSongMs = 45_000).map { it.id }
            assertTrue(100L !in ids && 101L !in ids, "$o")
            assertTrue(ids.isNotEmpty(), "$o")
        }
    }

    @Test
    fun playlistKeepsShortSongs() {
        val lib = library(5) + track(100, durationMs = 20_000)
        val ids = QueueBuilder.build(PlayOrder.ShufflePlaylist(7), lib, mapOf(7L to listOf(1L, 100L)), Random(1), minSongMs = 45_000)
            .map { it.id }
        assertEquals(setOf(1L, 100L), ids.toSet())
    }

    @Test
    fun shuffleNewestTakesMostRecentN() {
        for (n in listOf(10, 20, 50, 100)) {
            val ids = build(PlayOrder.ShuffleNewest(n)).map { it.id }.toSet()
            assertEquals((151L - n..150L).toSet(), ids, "n=$n")
        }
    }

    @Test
    fun byDateAddedNewestFirst() =
        assertEquals((150L downTo 1L).toList(), build(PlayOrder.ByDateAdded(newestFirst = true)).map { it.id })

    @Test
    fun byDateAddedOldestFirst() =
        assertEquals((1L..150L).toList(), build(PlayOrder.ByDateAdded(newestFirst = false)).map { it.id })

    @Test
    fun byReleaseYearOldestFirst() {
        val years = build(PlayOrder.ByReleaseYear(newestFirst = false)).map { it.year!! }
        assertEquals(years.sorted(), years)
    }

    @Test
    fun byReleaseYearTiesBrokenByArtistAlbumTitle() {
        val lib = listOf(
            track(1, artist = "B", album = "X", year = 1980, title = "a"),
            track(2, artist = "A", album = "Y", year = 1980, title = "b"),
            track(3, artist = "A", album = "X", year = 1980, title = "c"),
            track(4, artist = "A", album = "X", year = 1980, title = "a"),
        )
        assertEquals(listOf(4L, 3L, 2L, 1L), build(PlayOrder.ByReleaseYear(false), lib).map { it.id })
    }

    @Test
    fun yearModesExcludeNullYear() {
        val lib = lib150 + track(999, year = null) + track(998, year = 1976)
        assertTrue(build(PlayOrder.ByReleaseYear(true), lib).none { it.year == null })
        assertEquals(listOf(998L).toSet() + lib150.filter { it.year == 1976 }.map { it.id },
            build(PlayOrder.ShuffleYear(1976), lib).map { it.id }.toSet())
    }

    @Test
    fun shuffleArtistOnlyThatArtist() {
        val q = build(PlayOrder.ShuffleArtist("Artist 1"))
        assertEquals(50, q.size)
        assertTrue(q.all { it.artist == "Artist 1" })
    }

    @Test
    fun shuffleAlbumOnlyThatAlbum() {
        val q = build(PlayOrder.ShuffleAlbum("Artist 1", "Album 1"))
        assertTrue(q.isNotEmpty())
        assertTrue(q.all { it.artist == "Artist 1" && it.album == "Album 1" })
    }

    @Test
    fun playlistUsesPlaylistIds() {
        val q = build(PlayOrder.ShufflePlaylist(7), pl = mapOf(7L to listOf(5L, 9L, 12L, 9999L)))
        assertEquals(setOf(5L, 9L, 12L), q.map { it.id }.toSet())
    }

    @Test
    fun shuffleLibraryContainsEverythingOnce() {
        val q = build(PlayOrder.ShuffleLibrary)
        assertEquals(150, q.size)
        assertEquals(150, q.map { it.id }.toSet().size)
        assertTrue(q.map { it.id } != (1L..150L).toList())
    }

    @Test
    fun unavailableExcluded() {
        val lib = lib150.map { if (it.id % 2 == 0L) it.copy(available = false) else it }
        for (o in listOf(PlayOrder.ShuffleLibrary, PlayOrder.ByDateAdded(true), PlayOrder.ShuffleNewest(10))) {
            assertTrue(build(o, lib).all { it.available }, "$o")
        }
    }

    @Test
    fun spreadArtistsNoAdjacentDuplicates() {
        val lib = (1..30L).map { track(it, artist = "A${it % 3}") }
        repeat(100) { seed ->
            val q = QueueBuilder.spreadArtists(lib.shuffled(Random(seed)), Random(seed))
            assertEquals(30, q.size)
            q.zipWithNext().forEach { (a, b) -> assertTrue(a.artist != b.artist, "seed $seed: ${q.map { it.artist }}") }
        }
    }

    @Test
    fun spreadArtistsImpossibleCaseStillReturnsAll() {
        val lib = (1..5L).map { track(it, artist = "Solo") }
        assertEquals(lib.toSet(), QueueBuilder.spreadArtists(lib, Random(1)).toSet())
    }

    @Test
    fun spreadArtistsMostlyOneArtist() {
        val lib = (1..8L).map { track(it, artist = "Big") } + (9..10L).map { track(it, artist = "Small$it") }
        val q = QueueBuilder.spreadArtists(lib, Random(3))
        assertEquals(10, q.size)
        assertEquals(10, q.map { it.id }.toSet().size)
    }
}
