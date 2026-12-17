package com.needledrop.domain

sealed interface PlayOrder {
    data class ShufflePlaylist(val playlistId: Long) : PlayOrder
    data object ShuffleLibrary : PlayOrder
    data class ShuffleNewest(val count: Int) : PlayOrder {
        companion object { val COUNTS = listOf(10, 20, 50, 100) }
    }
    data class ByDateAdded(val newestFirst: Boolean) : PlayOrder
    data class ByReleaseYear(val newestFirst: Boolean) : PlayOrder
    data class ShuffleArtist(val artist: String) : PlayOrder
    data class ShuffleAlbum(val artist: String, val album: String) : PlayOrder
    data class ShuffleYear(val year: Int) : PlayOrder
}
