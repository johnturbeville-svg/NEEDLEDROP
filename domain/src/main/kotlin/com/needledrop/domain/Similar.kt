package com.needledrop.domain

import kotlin.math.abs
import kotlin.random.Random

/**
 * Picks a "similar" next song when a play order runs out: genre + era tiers first, then, within the chosen
 * tier, a tempo the engine can beatmix and then a Camelot-compatible key, each only if any candidate has it.
 */
object Similar {
    private const val YEAR_WINDOW = 5

    fun pick(last: Track, library: List<Track>, played: Set<Long>, random: Random, minSongMs: Long = 0): Track? {
        val unplayed = library.filter { it.available && it.id != last.id && it.id !in played && AutoPick.eligible(it, minSongMs) }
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
            if (c.isNotEmpty()) return narrow(last, c).random(random)
        }
        return null
    }

    private fun narrow(last: Track, tier: List<Track>): List<Track> {
        val lastBpm = last.bpm
        val mixable = if (lastBpm == null) tier
            else tier.filter { it.bpm != null && MusicNotation.tempoMixable(lastBpm, it.bpm) }.ifEmpty { tier }
        val tonic = last.keyTonic ?: return mixable
        return mixable.filter {
            it.keyTonic != null && MusicNotation.keysCompatible(tonic, last.keyMinor, it.keyTonic, it.keyMinor)
        }.ifEmpty { mixable }
    }
}
