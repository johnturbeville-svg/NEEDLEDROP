package com.needledrop.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

class PartyQueueTest {
    private var lib = library(20)
    private val queue = PartyQueue({ lib }, { mapOf(1L to listOf(3L, 4L, 5L)) }, Random(42))

    @Test
    fun handPickedShortSongStillPlays() {
        val short = track(99, durationMs = 10_000)
        lib = library(20) + short
        val q = PartyQueue({ lib }, { emptyMap() }, Random(42), minSongMs = { 45_000 })
        q.start(PlayOrder.ByDateAdded(newestFirst = false))
        assertTrue(q.upNext.none { it.id == 99L })
        q.playNext(short)
        assertEquals(99L, q.peekNext()?.id)
    }

    @Test
    fun advanceFollowsOrder() {
        queue.start(PlayOrder.ByDateAdded(newestFirst = false))
        assertEquals(1L, queue.current?.id)
        assertEquals(2L, queue.peekNext()?.id)
        assertEquals(2L, queue.advance()?.id)
        assertEquals(2L, queue.current?.id)
    }

    @Test
    fun exhaustedOrderKeepsGoingWithSimilar() {
        queue.start(PlayOrder.ShufflePlaylist(1))
        repeat(2) { queue.advance() }
        assertTrue(queue.upNext.isEmpty())
        val next = queue.advance()
        assertNotNull(next)
        assertTrue(next!!.id !in setOf(3L, 4L, 5L))
    }

    @Test
    fun peekNextWhenExhaustedIsSimilarAndStable() {
        queue.start(PlayOrder.ShufflePlaylist(1))
        repeat(2) { queue.advance() }
        val peek = queue.peekNext()
        assertNotNull(peek)
        assertEquals(peek, queue.peekNext())
        assertEquals(peek, queue.advance())
    }

    @Test
    fun noRepeatsWithinSession() {
        queue.start(PlayOrder.ShuffleLibrary)
        val seen = mutableListOf(queue.current!!.id)
        while (true) seen += (queue.advance() ?: break).id
        assertEquals(20, seen.size)
        assertEquals(20, seen.toSet().size)
        assertNull(queue.current)
    }

    @Test
    fun playNextInsertsFirst() {
        queue.start(PlayOrder.ByDateAdded(false))
        queue.playNext(lib[14])
        assertEquals(15L, queue.peekNext()?.id)
        assertEquals(15L, queue.upNext.first().id)
        assertEquals(1, queue.upNext.count { it.id == 15L })
    }

    // A DJ library pick: plays next, once, and the song it displaced stays queued right after it.
    @Test
    fun libraryPickPlaysNextOnceAndKeepsDisplaced() {
        queue.start(PlayOrder.ByDateAdded(false))  // current 1, upNext 2, 3, 4, ...
        queue.playNext(lib[3])
        assertEquals(listOf(4L, 2L, 3L, 5L), queue.upNext.take(4).map { it.id })
        assertEquals(4L, queue.advance()?.id)
        val later = generateSequence { queue.advance()?.id }.toList()
        assertTrue(4L !in later)
        assertEquals(2L, later.first())
    }

    @Test
    fun moveAndRemove() {
        queue.start(PlayOrder.ByDateAdded(false))  // current 1, upNext 2..20
        queue.move(0, 2)                            // 3,4,2,5...
        assertEquals(listOf(3L, 4L, 2L, 5L), queue.upNext.take(4).map { it.id })
        queue.remove(0)
        assertEquals(listOf(4L, 2L, 5L), queue.upNext.take(3).map { it.id })
    }

    @Test
    fun switchOrderKeepsCurrent() {
        queue.start(PlayOrder.ByDateAdded(false))
        queue.advance()  // current 2, played {1,2}
        queue.switchOrder(PlayOrder.ByDateAdded(newestFirst = true))
        assertEquals(2L, queue.current?.id)
        assertEquals(20L, queue.upNext.first().id)
        assertTrue(queue.upNext.none { it.id == 1L || it.id == 2L })
        assertEquals(PlayOrder.ByDateAdded(true), queue.order)
    }

    @Test
    fun unavailableTracksSkipped() {
        queue.start(PlayOrder.ByDateAdded(false))
        lib = lib.map { if (it.id == 2L) it.copy(available = false) else it }
        assertEquals(3L, queue.peekNext()?.id)
        assertEquals(3L, queue.advance()?.id)
    }

    @Test
    fun listenerFiresOnChange() {
        var calls = 0
        queue.addListener { calls++ }
        queue.start(PlayOrder.ShuffleLibrary)
        queue.advance()
        queue.playNext(lib[0])
        queue.remove(0)
        queue.skip()
        assertEquals(5, calls)
    }

    @Test
    fun emptyLibraryStartsNothing() {
        lib = emptyList()
        queue.start(PlayOrder.ShuffleLibrary)
        assertNull(queue.current)
        assertNull(queue.advance())
    }

    @Test
    fun discardDropsSongAndNeverPlaysIt() {
        queue.start(PlayOrder.ByDateAdded(false))
        queue.discard(2L)
        assertEquals(3L, queue.peekNext()?.id)
        queue.start(PlayOrder.ShufflePlaylist(1))
        val p = queue.peekNext()!!
        queue.discard(p.id)
        assertTrue(queue.peekNext()?.id != p.id)
    }

    @Test
    fun discardOfSimilarPickChoosesAnother() {
        queue.start(PlayOrder.ShufflePlaylist(1))
        repeat(2) { queue.advance() }
        val pick = queue.peekNext()!!
        queue.discard(pick.id)
        val again = queue.peekNext()
        assertNotNull(again)
        assertTrue(again!!.id != pick.id)
    }

    @Test
    fun discardAllDropsEverySongOnce() {
        queue.start(PlayOrder.ByDateAdded(false))
        var changes = 0
        queue.addListener { changes++ }
        queue.discardAll(setOf(2L, 3L, 4L))
        assertEquals(5L, queue.peekNext()?.id)
        assertEquals(1, changes)
    }

    // Order 1..20 by date added: current 1, up next 2..20. Song 30 joins the library after the start.
    private fun byDate(): PartyQueue {
        queue.start(PlayOrder.ByDateAdded(newestFirst = false))
        lib = lib + track(30)
        return queue
    }

    @Test
    fun editsKeepAnUnpluggedSongsPlace() {  // its drive comes back: the song is still coming up where it was
        val q = byDate()
        lib = lib.map { if (it.id == 4L) it.copy(available = false) else it }
        q.playNext(track(30))
        q.remove(2)  // song 3, the one before it
        lib = lib.map { if (it.id == 4L) it.copy(available = true) else it }
        assertEquals(listOf(30L, 2L, 4L, 5L), q.upNext.take(4).map { it.id })
    }

    @Test
    fun replaceSwapsInPlace() {
        val q = byDate()
        assertTrue(q.replace(4, track(30)))
        assertEquals(listOf(2L, 3L, 30L, 5L), q.upNext.take(4).map { it.id })
    }

    @Test
    fun replaceFollowsTheSongNotThePosition() {  // the song changed while the picker was open
        val q = byDate()
        q.advance()
        q.replace(4, track(30))
        assertEquals(listOf(3L, 30L, 5L), q.upNext.take(3).map { it.id })
    }

    @Test
    fun replaceWithASongAlreadyQueuedMovesIt() {
        val q = byDate()
        q.replace(4, track(6))
        assertEquals(listOf(2L, 3L, 6L, 5L), q.upNext.take(4).map { it.id })
        assertEquals(1, q.upNext.count { it.id == 6L })
    }

    @Test
    fun replaceTheKeepGoingPick() {
        queue.start(PlayOrder.ShufflePlaylist(1))
        repeat(2) { queue.advance() }
        assertTrue(queue.upNext.isEmpty())
        val k = queue.peekNext()!!
        assertTrue(queue.replace(k.id, track(15)))
        assertEquals(15L, queue.peekNext()?.id)
    }

    @Test
    fun replaceOfAGoneSongChangesNothing() {
        val q = byDate()
        val before = q.upNext
        assertFalse(q.replace(1, track(30)))  // 1 is playing now
        assertEquals(before, q.upNext)
    }

    @Test
    fun playNextAtInsertsThere() {
        val q = byDate()
        q.playNext(track(30), at = 1)
        assertEquals(listOf(2L, 30L, 3L), q.upNext.take(3).map { it.id })
    }
}
