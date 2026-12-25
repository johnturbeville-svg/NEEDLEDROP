package com.needledrop.domain

import kotlin.random.Random

object QueueBuilder {
    private val tieBreak = compareBy<Track>({ it.artist.lowercase() }, { it.album.lowercase() }, { it.title.lowercase() })

    /** Every order except a playlist (a hand-made list) skips songs shorter than [minSongMs] and set recordings. */
    fun build(order: PlayOrder, library: List<Track>, playlists: Map<Long, List<Long>>, random: Random, minSongMs: Long = 0): List<Track> {
        val all = library.filter { it.available }
        val lib = all.filter { AutoPick.eligible(it, minSongMs) }
        fun shuffled(tracks: List<Track>) = spreadArtists(tracks.shuffled(random), random)
        return when (order) {
            is PlayOrder.ShufflePlaylist -> {
                val byId = all.associateBy { it.id }
                shuffled(playlists[order.playlistId].orEmpty().distinct().mapNotNull { byId[it] })
            }
            PlayOrder.ShuffleLibrary -> shuffled(lib)
            is PlayOrder.ShuffleNewest -> shuffled(lib.sortedByDescending { it.dateAddedMs }.take(order.count))
            is PlayOrder.ByDateAdded ->
                if (order.newestFirst) lib.sortedWith(compareByDescending<Track> { it.dateAddedMs }.then(tieBreak))
                else lib.sortedWith(compareBy<Track> { it.dateAddedMs }.then(tieBreak))
            is PlayOrder.ByReleaseYear -> {
                val dated = lib.filter { it.year != null }
                if (order.newestFirst) dated.sortedWith(compareByDescending<Track> { it.year }.then(tieBreak))
                else dated.sortedWith(compareBy<Track> { it.year }.then(tieBreak))
            }
            is PlayOrder.ShuffleArtist -> shuffled(lib.filter { it.artist == order.artist })
            is PlayOrder.ShuffleAlbum -> shuffled(lib.filter { it.artist == order.artist && it.album == order.album })
            is PlayOrder.ShuffleYear -> shuffled(lib.filter { it.year == order.year })
        }
    }

    /**
     * Reorders so no two adjacent tracks share an artist when that is possible.
     * Keeps each artist's tracks in their incoming (already shuffled) order.
     */
    fun spreadArtists(tracks: List<Track>, random: Random): List<Track> {
        val byArtist = tracks.groupBy { it.artist }.mapValues { ArrayDeque(it.value) }.toMutableMap()
        val out = ArrayList<Track>(tracks.size)
        var last: String? = null
        while (byArtist.isNotEmpty()) {
            val remaining = byArtist.values.sumOf { it.size }
            val forced = byArtist.entries.firstOrNull { it.key != last && it.value.size * 2 > remaining }
            val pick = forced?.key ?: run {
                val choices = byArtist.keys.filter { it != last }
                if (choices.isEmpty()) byArtist.keys.first()
                else {
                    // weight by remaining count so the shuffle stays uniform-ish
                    var r = random.nextInt(choices.sumOf { byArtist.getValue(it).size })
                    choices.first { a -> r -= byArtist.getValue(a).size; r < 0 }
                }
            }
            val q = byArtist.getValue(pick)
            out += q.removeFirst()
            if (q.isEmpty()) byArtist.remove(pick)
            last = pick
        }
        return out
    }
}
