package com.needledrop.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class M3uTest {
    @Test
    fun parsesRelativeAndAbsolute() {
        val text = "#EXTM3U\n#EXTINF:215,Chicago - Saturday in the Park\nRock/saturday.mp3\n/storage/music/levitating.flac\n"
        assertEquals(listOf("/music/party/Rock/saturday.mp3", "/storage/music/levitating.flac"), M3u.parse(text, "/music/party"))
    }

    @Test
    fun stripsBomHandlesCrlfAndSkipsBlanks() {
        val text = "\uFEFF#EXTM3U\r\n\r\na.mp3\r\n   \r\n# comment\r\nb.ogg\r\n"
        assertEquals(listOf("/d/a.mp3", "/d/b.ogg"), M3u.parse(text, "/d/"))
    }

    @Test
    fun resolvesDotDot() = assertEquals(listOf("/music/other/x.mp3"), M3u.parse("../other/x.mp3", "/music/party"))

    @Test
    fun backslashesNormalized() = assertEquals(listOf("/d/Rock/a.mp3"), M3u.parse("Rock\\a.mp3", "/d"))

    @Test
    fun roundTrip() {
        val paths = listOf("/a/b.mp3", "/c/d e.flac")
        val written = M3u.write(paths)
        assertTrue(written.startsWith("#EXTM3U"))
        assertEquals(paths, M3u.parse(written, "/"))
    }
}
