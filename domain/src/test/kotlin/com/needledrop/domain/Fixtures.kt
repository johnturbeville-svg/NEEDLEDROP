package com.needledrop.domain

internal fun track(
    id: Long,
    artist: String = "Artist ${id % 3}",
    album: String = "Album ${id % 5}",
    year: Int? = 1970 + (id % 50).toInt(),
    genre: String? = "Rock",
    dateAddedMs: Long = id * 1000,
    available: Boolean = true,
    title: String = "Song $id",
    bpm: Double? = null,
    keyTonic: Int? = null,
    keyMinor: Boolean = false,
    durationMs: Long = 200_000,
    isRecording: Boolean = false,
) = Track(id, "content://t/$id", title, artist, album, year, genre, durationMs, dateAddedMs, available, bpm, keyTonic, keyMinor,
    isRecording = isRecording)

internal fun library(n: Int) = (1..n.toLong()).map { track(it) }
