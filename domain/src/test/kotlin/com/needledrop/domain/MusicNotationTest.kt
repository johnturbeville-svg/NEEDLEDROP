package com.needledrop.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MusicNotationTest {
    private val names = listOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")

    @Test
    fun all24CamelotCodes() {
        val major = mapOf("C" to "8B", "G" to "9B", "D" to "10B", "A" to "11B", "E" to "12B", "B" to "1B",
            "F#" to "2B", "C#" to "3B", "G#" to "4B", "D#" to "5B", "A#" to "6B", "F" to "7B")
        val minor = mapOf("A" to "8A", "E" to "9A", "B" to "10A", "F#" to "11A", "C#" to "12A", "G#" to "1A",
            "D#" to "2A", "A#" to "3A", "F" to "4A", "C" to "5A", "G" to "6A", "D" to "7A")
        names.forEachIndexed { pc, n ->
            assertEquals(major[n], MusicNotation.camelot(pc, false), "$n major")
            assertEquals(minor[n], MusicNotation.camelot(pc, true), "$n minor")
        }
    }

    @Test
    fun fromCamelotRoundTrips() {
        for (t in 0..11) for (m in listOf(true, false)) assertEquals(t to m, MusicNotation.fromCamelot(MusicNotation.camelot(t, m)))
        assertEquals(9 to true, MusicNotation.fromCamelot("8A"))
        assertEquals(0 to false, MusicNotation.fromCamelot("8B"))
        for (bad in listOf("13A", "8C", "", "A", "0B")) assertEquals(null, MusicNotation.fromCamelot(bad), bad)
    }

    @Test
    fun keyLabel() {
        assertEquals("A minor / 8A", MusicNotation.keyLabel(9, true))
        assertEquals("F# major / 2B", MusicNotation.keyLabel(6, false))
        assertEquals("—", MusicNotation.keyLabel(null, false))
        assertEquals("—", MusicNotation.keyLabel(-1, true))
    }

    @Test
    fun chordLabelUsesSharps() {
        assertEquals("≈ F#m", MusicNotation.chordLabel(6, true))
        assertEquals("≈ A#", MusicNotation.chordLabel(10, false))
        assertEquals("≈ —", MusicNotation.chordLabel(-1, false))
    }

    @Test
    fun bpmLabel() {
        assertEquals("124", MusicNotation.bpmLabel(123.6))
        assertEquals("—", MusicNotation.bpmLabel(null))
        assertEquals("—", MusicNotation.bpmLabel(0.0))
    }

    @Test
    fun compatibility() {
        assertTrue(MusicNotation.keysCompatible(9, true, 0, false))   // 8A - 8B
        assertTrue(MusicNotation.keysCompatible(9, true, 2, true))    // 8A - 7A
        assertTrue(MusicNotation.keysCompatible(11, false, 4, false)) // 1B - 12B wraps
        assertFalse(MusicNotation.keysCompatible(5, true, 2, true))   // 4A - 7A
        assertFalse(MusicNotation.keysCompatible(9, true, 7, false))  // 8A - 9B
    }
}
