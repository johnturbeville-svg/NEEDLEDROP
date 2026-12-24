package com.needledrop.domain

enum class LibrarySort { TITLE, BPM, KEY }

/** The DJ's library browser: search and sort available songs. */
object LibraryBrowse {
    /** Every query word must appear (any case) in the title, artist or album. Songs without a BPM / key sort last. */
    fun filter(tracks: List<Track>, query: String, sort: LibrarySort): List<Track> {
        val words = query.lowercase().split(' ').filter { it.isNotBlank() }
        val found = tracks.filter { t ->
            t.available && "${t.title} ${t.artist} ${t.album}".lowercase().let { text -> words.all { it in text } }
        }
        val byTitle = compareBy<Track, String>(String.CASE_INSENSITIVE_ORDER) { it.title }
        val camelot = { t: Track -> t.keyTonic?.let { MusicNotation.camelotNumber(it, t.keyMinor) * 2 + if (t.keyMinor) 0 else 1 } }
        return when (sort) {
            LibrarySort.TITLE -> found.sortedWith(byTitle)
            LibrarySort.BPM -> found.sortedWith(compareBy(nullsLast<Double>()) { t: Track -> t.bpm }.then(byTitle))
            LibrarySort.KEY -> found.sortedWith(compareBy(nullsLast<Int>(), camelot).then(byTitle))  // 8A before 8B
        }
    }
}
