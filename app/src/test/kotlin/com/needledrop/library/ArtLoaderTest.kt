package com.needledrop.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ArtLoaderTest {
    @Test
    fun folderImagePrefersCoverThenFolderThenFront() {
        assertEquals("cover.png", ArtLoader.folderImage(listOf("Folder.JPG", "cover.png")))
        assertEquals("FOLDER.jpg", ArtLoader.folderImage(listOf("front.jpeg", "FOLDER.jpg")))
        assertEquals("Front.JPEG", ArtLoader.folderImage(listOf("song.mp3", "Front.JPEG")))
        assertNull(ArtLoader.folderImage(listOf("back.jpg", "cover.gif")))
        assertNull(ArtLoader.folderImage(emptyList()))
    }

    @Test
    fun sampleSizeKeepsLongSideAtLeastMax() {
        assertEquals(4, ArtLoader.sampleSize(3000, 3000))
        assertEquals(2, ArtLoader.sampleSize(1100, 600))
        assertEquals(1, ArtLoader.sampleSize(400, 400))
        assertEquals(1, ArtLoader.sampleSize(0, 0))
    }
}
