package com.needledrop.domain

/** Which songs automatic play (play orders, "keep going", DJ auto-load) may choose. Hand picks ignore this. */
object AutoPick {
    /** Seconds; 0 = off. */
    val MIN_SONG_CHOICES = listOf(0, 30, 45, 60, 90)
    const val DEFAULT_MIN_SONG_SEC = 45

    private val recordingFolder = Regex("""(^|/)needledrop/recordings/""", RegexOption.IGNORE_CASE)
    private val recordingName = Regex("""^Needledrop \d{4}-\d{2}-\d{2} \d{2}\.\d{2}\.m4a$""", RegexOption.IGNORE_CASE)

    /** Unknown durations (0) count as long enough. */
    fun eligible(t: Track, minSongMs: Long): Boolean =
        !t.isRecording && (minSongMs <= 0 || t.durationMs <= 0 || t.durationMs >= minSongMs)

    /** A file SetRecorder made: in a Needledrop/Recordings folder, or named like "Needledrop 2026-12-24 21.30.m4a". */
    fun isRecording(relPath: String): Boolean {
        val path = relPath.replace('\\', '/')
        return recordingFolder.containsMatchIn(path) || recordingName.matches(path.substringAfterLast('/'))
    }
}
