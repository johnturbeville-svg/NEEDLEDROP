package com.needledrop.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SpeakerEqLibraryTest {
    private val flat = SpeakerEqLibrary.FLAT
    private val one = SpeakerEqLibrary.EMPTY.create(copyOf = "flat", id = "a")

    @Test
    fun unknownSpeakerGetsFlat() {
        assertEquals(flat, one.presetFor("bt:Nobody"))
        assertEquals(flat, one.presetFor(null))
    }

    @Test
    fun selectRemembersPerSpeaker() {
        val l = one.select("bt:JBL", "a")
        assertEquals("a", l.presetFor("bt:JBL").id)
        assertEquals(flat, l.presetFor("bt:Bose"))
    }

    @Test
    fun selectWithoutSpeakerKeepsMap() = assertEquals(one.bySpeaker, one.select(null, "a").bySpeaker)

    @Test
    fun createNamesLowestUnusedNumber() {
        assertEquals("Preset 1", one.presets.single { it.id == "a" }.name)
        val two = one.create("flat", "b")
        assertEquals("Preset 2", two.presets.single { it.id == "b" }.name)
        val renamed = two.rename("a", "Beach")!!.create("flat", "c")
        assertEquals("Preset 1", renamed.presets.single { it.id == "c" }.name)
    }

    @Test
    fun createCopiesGainsAndMono() {
        val src = one.setGain("a", 2, 4f).setMono("a", true)
        val copy = src.create("a", "b").presets.single { it.id == "b" }
        assertEquals(src.presets.single { it.id == "a" }.gainsDb, copy.gainsDb)
        assertEquals(true, copy.mono)
    }

    @Test
    fun renameRules() {
        assertNull(one.rename("flat", "Mine"))
        assertNull(one.rename("a", "  "))
        assertNull(one.rename("a", "x".repeat(25)))
        val beach = one.rename("a", "Beach")!!.create("flat", "b")
        assertNull(beach.rename("b", "beach"))
        assertEquals("Beach", one.rename("a", "  Beach  ")!!.presets.single { it.id == "a" }.name)
        assertEquals("x".repeat(24), one.rename("a", "x".repeat(24))!!.presets.single { it.id == "a" }.name)
    }

    @Test
    fun deleteSendsItsSpeakersToFlat() {
        val l = one.select("bt:JBL", "a").select("bt:Bose", "a").delete("a")
        assertEquals(flat, l.presetFor("bt:JBL"))
        assertEquals(flat, l.presetFor("bt:Bose"))
        assertEquals(listOf(flat), l.presets)
        assertEquals(l, l.delete("flat"))
    }

    @Test
    fun gainsAreClampedAndSnapped() {
        val l = one.setGain("a", 0, 12.3f).setGain("a", 1, 3.26f).setGain("a", 2, -20f)
        assertEquals(listOf(12f, 3.5f, -12f, 0f, 0f), l.presets.single { it.id == "a" }.gainsDb)
        assertEquals(one, one.setGain("flat", 0, 6f))
        assertEquals(one, one.setMono("flat", true))
        assertEquals(one, one.setGain("a", 5, 6f))
    }
}
