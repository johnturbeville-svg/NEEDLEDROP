package com.needledrop.library

import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    @Test
    fun v2ToV3KeepsMusicAndQueuesTopUp() {
        helper.createDatabase("mig3.db", 2).apply {
            execSQL(
                "INSERT INTO music_analysis (trackId, failed, bpm, firstBeatSec, steadiness, keyTonic, keyMinor, chords, waveform) " +
                    "VALUES (7, 0, 124, 0.25, 0.9, 9, 1, '0.0:9:1', X'00FF')",
            )
            execSQL(
                "INSERT INTO music_analysis (trackId, failed, bpm, firstBeatSec, steadiness, keyTonic, keyMinor, chords, waveform) " +
                    "VALUES (8, 1, 0, 0, 0, -1, 0, '', X'')",
            )
            close()
        }
        val db = helper.runMigrationsAndValidate("mig3.db", 3, true, MIGRATION_2_3)
        db.query("SELECT bpm, firstBeatSec, keyTonic, chords, downbeatPhase, downbeatConfidence FROM music_analysis WHERE trackId = 7").use {
            it.moveToFirst()
            assertEquals(124.0, it.getDouble(0), 0.0)
            assertEquals(0.25, it.getDouble(1), 0.0)
            assertEquals(9, it.getInt(2))
            assertEquals("0.0:9:1", it.getString(3))
            assertTrue(it.isNull(4))
            assertTrue(it.isNull(5))
        }
        db.query("SELECT downbeatPhase FROM music_analysis WHERE trackId = 8").use { it.moveToFirst(); assertTrue(it.isNull(0)) }
    }

    @Test
    fun migrate3To4KeepsRowsAndAddsOverrides() {
        helper.createDatabase("mig4.db", 3).apply {
            execSQL("INSERT INTO sources (id, treeUri, kind, displayName, mounted, lastScanMs) VALUES (1, 'content://t', 'FOLDER', 'Music', 1, 5)")
            execSQL(
                "INSERT INTO tracks (id, fingerprint, sourceId, uri, relPath, ext, title, artist, album, year, genre, durationMs, dateAddedMs, present) " +
                    "VALUES (7, 'fp', 1, 'content://t/a.mp3', 'a.mp3', 'mp3', 'Saturday', 'Chicago', 'VII', 1976, 'Rock', 200000, 9, 1)",
            )
            execSQL(
                "INSERT INTO music_analysis (trackId, failed, bpm, firstBeatSec, steadiness, keyTonic, keyMinor, chords, waveform, downbeatPhase, downbeatConfidence) " +
                    "VALUES (7, 0, 124, 0.25, 0.9, 9, 1, '', X'', 2, 0.8)",
            )
            close()
        }
        val db = helper.runMigrationsAndValidate("mig4.db", 4, true, MIGRATION_3_4)
        db.query("SELECT title FROM tracks WHERE id = 7").use { it.moveToFirst(); assertEquals("Saturday", it.getString(0)) }
        db.query("SELECT bpm, downbeatPhase FROM music_analysis WHERE trackId = 7").use {
            it.moveToFirst()
            assertEquals(124.0, it.getDouble(0), 0.0)
            assertEquals(2, it.getInt(1))
        }
        db.query("SELECT COUNT(*) FROM track_overrides").use { it.moveToFirst(); assertEquals(0, it.getInt(0)) }
    }
}
