package com.needledrop.domain

data class Track(
    val id: Long,
    val uri: String,
    val title: String,
    val artist: String,
    val album: String,
    val year: Int?,
    val genre: String?,
    val durationMs: Long,
    val dateAddedMs: Long,
    val available: Boolean,
    /** From the full analysis pass; null until it has run or when the song has no steady tempo. */
    val bpm: Double? = null,
    /** Pitch class 0..11 (C = 0); null when unknown. */
    val keyTonic: Int? = null,
    val keyMinor: Boolean = false,
    /** A set recording Needledrop made: playable by hand, never chosen automatically. */
    val isRecording: Boolean = false,
)

object TrackDefaults {
    const val UNKNOWN_ARTIST = "Unknown Artist"
    const val UNKNOWN_ALBUM = "Unknown Album"

    private val leadingTrackNumber = Regex("""^\d{1,3}\s*([-._)]\s*|\s+)""")

    /** "03 - Saturday in the Park.mp3" -> "Saturday in the Park". */
    fun titleFromFileName(name: String): String {
        val base = name.substringBeforeLast('.', name).replace('_', ' ').trim()
        val stripped = base.replace(leadingTrackNumber, "").trim()
        return stripped.ifEmpty { base }
    }
}

object YearTags {
    private val leadingYear = Regex("""^(\d{4})(?:$|[-/.\s])""")

    /** "1976", "1976-05-01", "1976/05" -> 1976. Anything else (or outside 1900..2100) -> null. */
    fun parse(raw: String?): Int? {
        val m = leadingYear.find(raw?.trim() ?: return null) ?: return null
        return m.groupValues[1].toInt().takeIf { it in 1900..2100 }
    }
}
