package com.needledrop.domain

import kotlin.math.abs
import kotlin.random.Random

/** Picks a "similar" next song when a play order runs out (v1: genre + era; BPM/key come in Plan 2). */
object Similar {
    private const val YEAR_WINDOW = 5

    fun pick(last: Track, library: List<Track>, played: Set<Long>, random: Random): Track? {
        val unplayed = library.filter { it.available && it.id != last.id && it.id !in played }
        if (unplayed.isEmpty()) return null
        val pool = unplayed.filter { it.artist != last.artist }.ifEmpty { unplayed }
        fun sameGenre(t: Track) = last.genre != null && t.genre.equals(last.genre, ignoreCase = true)
        fun closeYear(t: Track) = last.year != null && t.year != null && abs(t.year - last.year) <= YEAR_WINDOW
        val tiers = listOf<(Track) -> Boolean>(
            { sameGenre(it) && closeYear(it) },
            { sameGenre(it) },
            { closeYear(it) },
            { true },
        )
        for (tier in tiers) {
            val c = pool.filter(tier)
            if (c.isNotEmpty()) return c.random(random)
        }
        return null
    }
}
