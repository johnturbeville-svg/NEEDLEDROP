package com.needledrop.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class LibraryBrowseTest {
    private fun t(id: Long, title: String, artist: String = "A", album: String = "Al", bpm: Double? = null,
                  key: Int? = null, minor: Boolean = false, available: Boolean = true) =
        track(id).copy(title = title, artist = artist, album = album, bpm = bpm, keyTonic = key, keyMinor = minor,
            available = available)

    private val songs = listOf(
        t(1, "One More Time", "Daft Punk", "Discovery", bpm = 123.0, key = 4),        // E major = 12B
        t(2, "around the world", "Daft Punk", "Homework", bpm = 121.0, key = 9, minor = true),  // A minor = 8A
        t(3, "Blue Monday", "New Order", "Power", bpm = null, key = 0),               // C major = 8B
        t(4, "Gone", "Daft Punk", "Discovery", available = false),
        t(5, "Strings", "X", "Y", bpm = 90.0),
    )

    private fun ids(q: String, s: LibrarySort) = LibraryBrowse.filter(songs, q, s).map { it.id }

    @Test
    fun onlyAvailableSongs() = assertEquals(listOf(2L, 3L, 1L, 5L), ids("", LibrarySort.TITLE))

    @Test
    fun everyQueryWordMustMatchTitleArtistOrAlbum() {
        assertEquals(listOf(1L), ids("daft one", LibrarySort.TITLE))
        assertEquals(listOf(2L, 1L), ids("  DAFT  ", LibrarySort.TITLE))
        assertEquals(listOf(1L), ids("discovery punk", LibrarySort.TITLE))
        assertEquals(emptyList<Long>(), ids("daft monday", LibrarySort.TITLE))
    }

    @Test
    fun bpmAscendingNoBpmLast() = assertEquals(listOf(5L, 2L, 1L, 3L), ids("", LibrarySort.BPM))

    @Test
    fun keyByCamelotNumberAThenBNoKeyLast() = assertEquals(listOf(2L, 3L, 1L, 5L), ids("", LibrarySort.KEY))
}
