package com.needledrop.library

import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LibraryMigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), LibraryDb::class.java)

    @Test
    fun v1ToV2KeepsTracksAndAnalysis() {
        helper.createDatabase("mig.db", 1).apply {
            execSQL("INSERT INTO sources (id, treeUri, kind, displayName, mounted, lastScanMs) VALUES (1, 'content://t', 'FOLDER', 'Music', 1, 5)")
            execSQL(
                "INSERT INTO tracks (id, fingerprint, sourceId, uri, relPath, ext, title, artist, album, year, genre, durationMs, dateAddedMs, present) " +
                    "VALUES (7, 'fp', 1, 'content://t/a.mp3', 'a.mp3', 'mp3', 'Saturday', 'Chicago', 'VII', 1976, 'Rock', 200000, 9, 1)",
            )
            execSQL(
                "INSERT INTO analysis (trackId, failed, integratedLufs, truePeakDbtp, durationSec, leadingSilenceSec, endOfAudioSec, fadeStartSec, coldEnding) " +
                    "VALUES (7, 0, -11.5, -0.4, 200, 0.5, 195, 185, 0)",
            )
            close()
        }
        val db = helper.runMigrationsAndValidate("mig.db", 2, true, MIGRATION_1_2)
        db.query("SELECT title FROM tracks WHERE id = 7").use { it.moveToFirst(); assertEquals("Saturday", it.getString(0)) }
        db.query("SELECT integratedLufs FROM analysis WHERE trackId = 7").use { it.moveToFirst(); assertEquals(-11.5, it.getDouble(0), 0.0) }
        db.query("SELECT COUNT(*) FROM music_analysis").use { it.moveToFirst(); assertEquals(0, it.getInt(0)) }
    }
}
