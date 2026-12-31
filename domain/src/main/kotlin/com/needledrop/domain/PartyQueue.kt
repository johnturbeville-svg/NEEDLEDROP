package com.needledrop.domain

import kotlin.random.Random

/**
 * The live Party Mode queue: a play order plus the user's edits (play next, reorder, remove).
 * Never repeats a song within a session; when the order runs out it keeps going with similar songs.
 * Availability is re-read from [libraryProvider] on every query, so a removed USB drive's songs are skipped.
 */
class PartyQueue(
    private val libraryProvider: () -> List<Track>,
    private val playlists: () -> Map<Long, List<Long>>,
    private val random: Random,
    /** Automatic picks skip songs shorter than this (0 = off); read on every pick so a settings change applies at once. */
    private val minSongMs: () -> Long = { 0 },
) {
    var current: Track? = null
        private set
    var order: PlayOrder? = null
        private set

    private val upNextIds = mutableListOf<Long>()
    private val played = mutableSetOf<Long>()
    private var similarPeek: Track? = null
    private val listeners = mutableListOf<(PartyQueue) -> Unit>()

    private fun availableById() = libraryProvider().filter { it.available }.associateBy { it.id }

    /** Upcoming songs from the play order (available ones only). Does not include "keep going" picks. */
    val upNext: List<Track>
        get() {
            val byId = availableById()
            return upNextIds.mapNotNull { byId[it] }
        }

    fun addListener(l: (PartyQueue) -> Unit) {
        listeners += l
    }

    private fun changed() = listeners.forEach { it(this) }

    fun start(order: PlayOrder) {
        this.order = order
        played.clear()
        similarPeek = null
        val q = QueueBuilder.build(order, libraryProvider(), playlists(), random, minSongMs())
        current = q.firstOrNull()
        current?.let { played += it.id }
        upNextIds.clear()
        upNextIds += q.drop(1).map { it.id }
        changed()
    }

    /** What the engine should preload as the next song. */
    fun peekNext(): Track? {
        upNext.firstOrNull()?.let { return it }
        val last = current ?: return null
        val cached = similarPeek
        val lib = libraryProvider()
        if (cached != null && lib.any { it.id == cached.id && it.available } && cached.id !in played) return cached
        return Similar.pick(last, lib, played, random, minSongMs()).also { similarPeek = it }
    }

    fun advance(): Track? {
        val next = peekNext()
        if (next != null) {
            val idx = upNextIds.indexOf(next.id)
            if (idx >= 0) repeat(idx + 1) { upNextIds.removeAt(0) }  // also drops unavailable ones before it
            played += next.id
        }
        similarPeek = null
        current = next
        changed()
        return next
    }

    fun skip(): Track? = advance()

    /** Drops a song that could not be loaded (e.g. undecodable) so it is never offered again this session. */
    fun discard(trackId: Long) {
        upNextIds.remove(trackId)
        played += trackId
        if (similarPeek?.id == trackId) similarPeek = null
        changed()
    }

    /** [discard] for many songs at once (e.g. a whole unplugged USB stick), with one change notification. */
    fun discardAll(trackIds: Set<Long>) {
        if (trackIds.isEmpty()) return
        upNextIds.removeAll(trackIds)
        played += trackIds
        if (similarPeek?.id in trackIds) similarPeek = null
        changed()
    }

    /** Puts [track] at [upNext] index [at] (0 = the next song). */
    fun playNext(track: Track, at: Int = 0) {
        val ids = upNext.map { it.id }.filter { it != track.id }.toMutableList()
        ids.add(at.coerceIn(0, ids.size), track.id)
        setUpNext(ids)
    }

    /**
     * Swaps the song [oldId] (in [upNext], or the "keep going" pick) for [track] in its place; [track] leaves any
     * other place in the list. By song, not position, so a song change while choosing can't hit the wrong one.
     * False when [oldId] is no longer coming up.
     */
    fun replace(oldId: Long, track: Track): Boolean {
        val ids = upNext.map { it.id }
        val at = ids.indexOf(oldId)
        if (at < 0 && (ids.isNotEmpty() || peekNext()?.id != oldId)) return false
        setUpNext(if (at < 0) listOf(track.id)
            else ids.mapIndexedNotNull { i, id -> if (i == at) track.id else id.takeIf { it != track.id } })
        return true
    }

    /** Writes [shown] (the new order of [upNext]) back; an unavailable song stays after the shown song it followed. */
    private fun setUpNext(shown: List<Long>) {
        val keep = shown.toSet()
        val avail = availableById().keys
        val hiddenAfter = mutableMapOf<Long?, MutableList<Long>>()  // null: before the first shown song
        var prev: Long? = null
        for (id in upNextIds) {
            if (id in avail) { if (id in keep) prev = id } else if (id !in keep) hiddenAfter.getOrPut(prev) { mutableListOf() } += id
        }
        upNextIds.clear()
        upNextIds += hiddenAfter[null].orEmpty()
        for (id in shown) { upNextIds += id; upNextIds += hiddenAfter[id].orEmpty() }
        similarPeek = null
        changed()
    }

    /** Indices refer to [upNext]. */
    fun move(from: Int, to: Int) {
        val ids = upNext.map { it.id }.toMutableList()
        if (from !in ids.indices || to !in ids.indices) return
        ids.add(to, ids.removeAt(from))
        setUpNext(ids)
    }

    /** Index refers to [upNext]. */
    fun remove(index: Int) {
        val ids = upNext.map { it.id }.toMutableList()
        if (index !in ids.indices) return
        ids.removeAt(index)
        setUpNext(ids)
    }

    fun switchOrder(order: PlayOrder) {
        this.order = order
        similarPeek = null
        val q = QueueBuilder.build(order, libraryProvider(), playlists(), random, minSongMs())
        upNextIds.clear()
        upNextIds += q.map { it.id }.filter { it !in played && it != current?.id }
        changed()
    }
}
