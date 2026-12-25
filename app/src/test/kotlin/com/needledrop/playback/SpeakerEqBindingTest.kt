package com.needledrop.playback

import com.needledrop.domain.SpeakerEqLibrary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class SpeakerEqBindingTest {
    private val engine = FakeEngine()
    private var saved: SpeakerEqLibrary? = null
    private var ids = 0
    private val start = SpeakerEqLibrary.EMPTY.create("flat", "a").setGain("a", 0, 6f).select("bt:JBL", "a")
        .create("flat", "b").setMono("b", true)
    private val eq = SpeakerEqBinding(start, save = { saved = it }, apply = { engine.setSpeakerEq(it.gainsDb.toFloatArray(), it.mono) },
        newId = { "n${++ids}" })
    private val flat = List(5) { 0f } to false

    @Test(timeout = 5_000)
    fun currentNeverWaitsForAnEditInProgress() {
        // The engine's first setup reads current() while holding its own lazy lock; an edit's apply() holds the
        // binding and touches the engine. If current() waited for the binding, the two would deadlock.
        val inApply = CountDownLatch(1)
        val release = CountDownLatch(1)
        val hold = AtomicBoolean(false)
        val b = SpeakerEqBinding(start, save = {}, newId = { "x" }, apply = { if (hold.get()) { inApply.countDown(); release.await() } })
        b.onSpeaker("bt:JBL")
        hold.set(true)
        val editor = thread { b.eqGain(1, 3f) }  // stuck inside apply, holding the binding
        inApply.await()
        assertEquals(listOf(6f, 3f, 0f, 0f, 0f), b.current().gainsDb)  // the edit is visible, and nothing waited
        release.countDown()
        editor.join()
    }

    @Test
    fun speakerChangeAppliesItsPreset() {
        eq.onSpeaker("bt:JBL")
        assertEquals(listOf(6f, 0f, 0f, 0f, 0f) to false, engine.eq)
        assertEquals("a", eq.state.value.selectedId)
        eq.onSpeaker("bt:Bose")
        assertEquals(flat, engine.eq)
        assertEquals("flat", eq.state.value.selectedId)
    }

    @Test
    fun deletingTheSelectedPresetFallsBackToFlat() {
        eq.onSpeaker("bt:JBL")
        eq.eqDelete("a")
        assertEquals(flat, engine.eq)
        assertEquals("flat", eq.state.value.selectedId)
        assertTrue(saved!!.presets.none { it.id == "a" })
        assertEquals(SpeakerEqLibrary.FLAT, saved!!.presetFor("bt:JBL"))
    }

    @Test
    fun namelessSpeakerGetsFlatAndSessionOnlyPicks() {
        eq.onSpeaker("bt:JBL")
        eq.onSpeaker(null)
        assertEquals(flat, engine.eq)
        eq.eqSelect("b")
        assertEquals(List(5) { 0f } to true, engine.eq)
        assertEquals(start.bySpeaker, saved!!.bySpeaker)
    }

    @Test
    fun outputOffKeepsTheLastSpeaker() {
        eq.onSpeaker("bt:JBL")
        eq.eqSelect("b")  // no onSpeaker call while the output is off
        assertEquals("b", saved!!.bySpeaker["bt:JBL"])
    }

    @Test
    fun editsSaveAndReapply() {
        eq.onSpeaker("bt:Bose")
        eq.eqNew()
        assertEquals("n1", eq.state.value.selectedId)
        assertEquals("n1", saved!!.bySpeaker["bt:Bose"])
        eq.eqGain(4, -3.2f)
        assertEquals(listOf(0f, 0f, 0f, 0f, -3f) to false, engine.eq)
        eq.eqMono(true)
        assertEquals(true, engine.eq!!.second)
        assertTrue(eq.eqRename("n1", "Garage"))
        assertFalse(eq.eqRename("flat", "Nope"))
        assertEquals("Garage", eq.state.value.selected.name)
    }

    @Test
    fun flatCannotBeEdited() {
        eq.onSpeaker("bt:Bose")
        eq.eqGain(0, 6f)
        assertEquals(flat, engine.eq)
    }
}
