package com.needledrop.domain.engine

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class DjTypesTest {
    private val a = doubleArrayOf(
        2.0,
        7.0, 12.5, 1.04, 0.25, 1.0, 1.0, 1.0, 1.0, 8.0,
        -1.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
    )

    @Test
    fun fromArrayReadsEachDeck() {
        val s = DjStatus.fromArray(a)
        assertEquals(DjStatus.DJ, s.mode)
        assertEquals(DeckStatus(7, 12.5, 1.04, 0.25, playing = true, live = true, everLive = true, stretched = true, loopBeats = 8), s.decks[0])
        assertEquals(-1L, s.decks[1].token)
        assertTrue(s.decks[1].empty)
        assertFalse(s.decks[0].empty)
        assertFalse(s.decks[1].playing)
    }

    @Test
    fun fromArrayRejectsWrongLength() {
        assertThrows<IllegalArgumentException> { DjStatus.fromArray(DoubleArray(18)) }
    }

    @Test
    fun djEventsDecode() {
        assertEquals(EngineEvent.DeckDone(7), EngineEvent.fromNative(4, 7))
        assertEquals(EngineEvent.DjEntered(8), EngineEvent.fromNative(5, 8))
        assertEquals(EngineEvent.DjExited(-1), EngineEvent.fromNative(6, -1))
    }
}
