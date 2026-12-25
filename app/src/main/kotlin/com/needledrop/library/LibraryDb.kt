package com.needledrop.library

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.needledrop.domain.engine.Chord
import com.needledrop.domain.engine.FullAnalysis
import androidx.room.RoomDatabase
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

enum class SourceKind { FOLDER, REMOVABLE }

@Entity(tableName = "sources", indices = [Index(value = ["treeUri"], unique = true)])
data class SourceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val treeUri: String,
    val kind: String,
    val displayName: String,
    val mounted: Boolean = true,
    val lastScanMs: Long = 0,
)

@Entity(tableName = "tracks", indices = [Index(value = ["fingerprint"], unique = true), Index("sourceId")])
data class TrackEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val fingerprint: String,
    val sourceId: Long,
    val uri: String,
    val relPath: String,
    val ext: String,
    val title: String,
    val artist: String,
    val album: String,
    val year: Int?,
    val genre: String?,
    val durationMs: Long,
    val dateAddedMs: Long,
    val present: Boolean,
)

@Entity(tableName = "analysis")
data class AnalysisEntity(
    @PrimaryKey val trackId: Long,
    val failed: Boolean,
    val integratedLufs: Double = 0.0,
    val truePeakDbtp: Double = 0.0,
    val durationSec: Double = 0.0,
    val leadingSilenceSec: Double = 0.0,
    val endOfAudioSec: Double = 0.0,
    val fadeStartSec: Double = 0.0,
    val coldEnding: Boolean = true,
)

/** Second-pass analysis. chords: "start:root:minor;..." (root -1 = none). waveform: 400 bytes, value x 255. */
@Entity(tableName = "music_analysis")
data class MusicAnalysisEntity(
    @PrimaryKey val trackId: Long,
    val failed: Boolean,
    val bpm: Double = 0.0,
    val firstBeatSec: Double = 0.0,
    val steadiness: Double = 0.0,
    val keyTonic: Int = -1,
    val keyMinor: Boolean = false,
    val chords: String = "",
    val waveform: ByteArray = ByteArray(0),
    /** Grid beat index (mod 4) of the bar's "one", -1 = not confident. NULL = not analysed yet (row from before v3). */
    val downbeatPhase: Int? = null,
    val downbeatConfidence: Double? = null,
) {
    fun chordList(): List<Chord> = if (chords.isEmpty()) emptyList() else chords.split(';').map {
        val (t, r, m) = it.split(':')
        Chord(t.toDouble(), r.toInt(), m == "1")
    }

    fun waveformValues(): FloatArray = FloatArray(waveform.size) { (waveform[it].toInt() and 0xFF) / 255f }

    companion object {
        fun from(trackId: Long, f: FullAnalysis) = MusicAnalysisEntity(
            trackId, failed = false, bpm = f.bpm, firstBeatSec = f.firstBeatSec, steadiness = f.steadiness,
            keyTonic = f.keyTonic, keyMinor = f.keyMinor,
            downbeatPhase = f.downbeatPhase, downbeatConfidence = f.downbeatConfidence,
            chords = f.chords.joinToString(";") { "${it.startSec}:${it.root}:${if (it.minor) 1 else 0}" },
            waveform = ByteArray(f.waveform.size) { (f.waveform[it].coerceIn(0f, 1f) * 255f + 0.5f).toInt().toByte() },
        )
    }
}

@Entity(tableName = "playlists", indices = [Index(value = ["m3uUri"], unique = true)])
data class PlaylistEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val readOnly: Boolean,
    val m3uUri: String?,
)

@Entity(tableName = "playlist_tracks", primaryKeys = ["playlistId", "position"])
data class PlaylistTrackEntity(val playlistId: Long, val position: Int, val trackId: Long)

/** A track joined with its source's mount state. */
/** A DJ's hand fixes to a song (Fix sheet). Null fields keep the analysis; kept across re-analysis and rescans. */
@Entity(tableName = "track_overrides")
data class TrackOverrideEntity(
    @PrimaryKey val trackId: Long,
    val bpm: Double? = null,
    val firstBeatSec: Double? = null,
    val downbeatPhase: Int? = null,
    val keyTonic: Int? = null,
    val keyMinor: Boolean? = null,
    val cueSec: Double? = null,
    /** The grid was fixed by hand: trusted for beatmixing (steadiness 1.0). */
    val gridFixed: Boolean = false,
)

data class TrackRow(
    val id: Long, val uri: String, val relPath: String, val ext: String, val title: String, val artist: String,
    val album: String, val year: Int?, val genre: String?, val durationMs: Long, val dateAddedMs: Long,
    val present: Boolean, val mounted: Boolean,
    val bpm: Double? = null, val keyTonic: Int? = null, val keyMinor: Boolean? = null,
)

@Dao
interface LibraryDao {
    @Insert suspend fun insertSource(s: SourceEntity): Long
    @Upsert suspend fun upsertSource(s: SourceEntity)
    @Query("SELECT * FROM sources") suspend fun sources(): List<SourceEntity>
    @Query("SELECT * FROM sources WHERE treeUri = :uri") suspend fun source(uri: String): SourceEntity?
    @Query("DELETE FROM sources WHERE id = :id") suspend fun deleteSource(id: Long)

    @Insert suspend fun insertTrack(t: TrackEntity): Long
    @Upsert suspend fun upsertTrack(t: TrackEntity)
    @Query("SELECT * FROM tracks WHERE fingerprint = :fp") suspend fun trackByFingerprint(fp: String): TrackEntity?
    @Query("SELECT * FROM tracks WHERE id = :id") suspend fun track(id: Long): TrackEntity?
    @Query("SELECT * FROM tracks WHERE sourceId = :sourceId") suspend fun tracksOf(sourceId: Long): List<TrackEntity>
    @Query("UPDATE tracks SET present = 0 WHERE sourceId = :sourceId") suspend fun markAllMissing(sourceId: Long)
    @Query("UPDATE tracks SET present = 1 WHERE id IN (:ids)") suspend fun markPresent(ids: List<Long>)
    @Query("DELETE FROM tracks WHERE sourceId = :sourceId") suspend fun deleteTracksOf(sourceId: Long)
    @Query(
        "SELECT t.id, t.uri, t.relPath, t.ext, t.title, t.artist, t.album, t.year, t.genre, t.durationMs, " +
            "t.dateAddedMs, t.present, s.mounted, " +
            "COALESCE(o.bpm, CASE WHEN m.failed = 0 AND m.bpm > 0 THEN m.bpm END) AS bpm, " +
            "COALESCE(o.keyTonic, CASE WHEN m.failed = 0 AND m.keyTonic >= 0 THEN m.keyTonic END) AS keyTonic, " +
            "COALESCE(o.keyMinor, m.keyMinor) AS keyMinor " +
            "FROM tracks t JOIN sources s ON s.id = t.sourceId LEFT JOIN music_analysis m ON m.trackId = t.id " +
            "LEFT JOIN track_overrides o ON o.trackId = t.id",
    )
    fun trackRows(): Flow<List<TrackRow>>

    @Upsert suspend fun upsertAnalysis(a: AnalysisEntity)
    @Query("SELECT * FROM analysis WHERE trackId = :id") suspend fun analysis(id: Long): AnalysisEntity?
    @Query(
        "SELECT t.id FROM tracks t JOIN sources s ON s.id = t.sourceId " +
            "WHERE t.present = 1 AND s.mounted = 1 AND t.id NOT IN (SELECT trackId FROM analysis) ORDER BY t.id LIMIT :limit",
    )
    suspend fun pendingAnalysis(limit: Int): List<Long>
    @Query("SELECT COUNT(*) FROM analysis WHERE trackId IN (SELECT id FROM tracks)") fun analyzedCount(): Flow<Int>
    @Query("SELECT COUNT(*) FROM analysis WHERE failed AND trackId IN (SELECT id FROM tracks)") fun failedCount(): Flow<Int>
    @Query("DELETE FROM analysis WHERE failed") suspend fun deleteFailedAnalysis(): Int
    @Query("DELETE FROM music_analysis WHERE failed") suspend fun deleteFailedMusic(): Int
    @Query("SELECT COUNT(*) FROM tracks") fun trackCount(): Flow<Int>
    @Query("DELETE FROM analysis WHERE trackId NOT IN (SELECT id FROM tracks)") suspend fun deleteOrphanAnalysis()
    @Query("DELETE FROM music_analysis WHERE trackId NOT IN (SELECT id FROM tracks)") suspend fun deleteOrphanMusic()

    @Query("SELECT * FROM track_overrides WHERE trackId = :id") suspend fun override(id: Long): TrackOverrideEntity?
    @Upsert suspend fun upsertOverride(o: TrackOverrideEntity)
    @Query("DELETE FROM track_overrides WHERE trackId = :id") suspend fun deleteOverride(id: Long)
    @Query("DELETE FROM track_overrides WHERE trackId NOT IN (SELECT id FROM tracks)") suspend fun deleteOrphanOverrides()

    @Upsert suspend fun upsertMusic(m: MusicAnalysisEntity)
    @Query("SELECT * FROM music_analysis WHERE trackId = :id") suspend fun music(id: Long): MusicAnalysisEntity?
    @Query(
        "SELECT t.id FROM tracks t JOIN sources s ON s.id = t.sourceId JOIN analysis a ON a.trackId = t.id " +
            "LEFT JOIN music_analysis m ON m.trackId = t.id " +
            "WHERE t.present = 1 AND s.mounted = 1 AND a.failed = 0 AND (m.trackId IS NULL OR $NEEDS_DOWNBEAT) " +
            "ORDER BY (m.trackId IS NOT NULL), t.id LIMIT :limit",
    )
    suspend fun pendingFullAnalysis(limit: Int): List<Long>
    @Query("SELECT COUNT(*) FROM music_analysis m WHERE m.trackId IN (SELECT id FROM tracks) AND NOT $NEEDS_DOWNBEAT")
    fun fullAnalyzedCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insertPlaylist(p: PlaylistEntity): Long
    @Query("SELECT * FROM playlists WHERE m3uUri = :uri") suspend fun playlistByM3u(uri: String): PlaylistEntity?
    @Query("SELECT * FROM playlists ORDER BY name") suspend fun playlists(): List<PlaylistEntity>
    @Query("SELECT * FROM playlists WHERE id = :id") suspend fun playlist(id: Long): PlaylistEntity?
    @Insert suspend fun insertPlaylistTracks(rows: List<PlaylistTrackEntity>)
    @Query("DELETE FROM playlist_tracks WHERE playlistId = :id") suspend fun clearPlaylist(id: Long)
    @Query("SELECT * FROM playlist_tracks ORDER BY playlistId, position") suspend fun playlistTracks(): List<PlaylistTrackEntity>
}

@Database(
    entities = [SourceEntity::class, TrackEntity::class, AnalysisEntity::class, MusicAnalysisEntity::class, PlaylistEntity::class,
        PlaylistTrackEntity::class, TrackOverrideEntity::class],
    version = 4,
    exportSchema = true,
)
abstract class LibraryDb : RoomDatabase() {
    abstract fun dao(): LibraryDao
}

/** A music row from before v3 for a song with a tempo: re-run the full pass to find its downbeat (alias m). */
const val NEEDS_DOWNBEAT = "(m.failed = 0 AND m.bpm > 0 AND m.downbeatPhase IS NULL)"

/** v3 (DJ Mode) -> v4: the DJ's song fixes. */
val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `track_overrides` (`trackId` INTEGER NOT NULL, `bpm` REAL, `firstBeatSec` REAL, " +
                "`downbeatPhase` INTEGER, `keyTonic` INTEGER, `keyMinor` INTEGER, `cueSec` REAL, `gridFixed` INTEGER NOT NULL, " +
                "PRIMARY KEY(`trackId`))",
        )
    }
}

/** v2 (Beatmix v0.2.0) -> v3: downbeat columns. Existing rows stay; NULL queues songs with a tempo for a top-up. */
val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `music_analysis` ADD COLUMN `downbeatPhase` INTEGER")
        db.execSQL("ALTER TABLE `music_analysis` ADD COLUMN `downbeatConfidence` REAL")
    }
}

/** v1 (Party Mode v0.1.0) -> v2: adds the second-pass music analysis table. */
val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `music_analysis` (`trackId` INTEGER NOT NULL, `failed` INTEGER NOT NULL, " +
                "`bpm` REAL NOT NULL, `firstBeatSec` REAL NOT NULL, `steadiness` REAL NOT NULL, `keyTonic` INTEGER NOT NULL, " +
                "`keyMinor` INTEGER NOT NULL, `chords` TEXT NOT NULL, `waveform` BLOB NOT NULL, PRIMARY KEY(`trackId`))",
        )
    }
}
