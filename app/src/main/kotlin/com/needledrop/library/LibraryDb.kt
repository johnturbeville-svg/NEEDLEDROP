package com.needledrop.library

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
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
data class TrackRow(
    val id: Long, val uri: String, val relPath: String, val ext: String, val title: String, val artist: String,
    val album: String, val year: Int?, val genre: String?, val durationMs: Long, val dateAddedMs: Long,
    val present: Boolean, val mounted: Boolean,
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
            "t.dateAddedMs, t.present, s.mounted FROM tracks t JOIN sources s ON s.id = t.sourceId",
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
    @Query("SELECT COUNT(*) FROM tracks") fun trackCount(): Flow<Int>
    @Query("DELETE FROM analysis WHERE trackId NOT IN (SELECT id FROM tracks)") suspend fun deleteOrphanAnalysis()

    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insertPlaylist(p: PlaylistEntity): Long
    @Query("SELECT * FROM playlists WHERE m3uUri = :uri") suspend fun playlistByM3u(uri: String): PlaylistEntity?
    @Query("SELECT * FROM playlists ORDER BY name") suspend fun playlists(): List<PlaylistEntity>
    @Query("SELECT * FROM playlists WHERE id = :id") suspend fun playlist(id: Long): PlaylistEntity?
    @Insert suspend fun insertPlaylistTracks(rows: List<PlaylistTrackEntity>)
    @Query("DELETE FROM playlist_tracks WHERE playlistId = :id") suspend fun clearPlaylist(id: Long)
    @Query("SELECT * FROM playlist_tracks ORDER BY playlistId, position") suspend fun playlistTracks(): List<PlaylistTrackEntity>
}

@Database(
    entities = [SourceEntity::class, TrackEntity::class, AnalysisEntity::class, PlaylistEntity::class, PlaylistTrackEntity::class],
    version = 1,
    exportSchema = false,
)
abstract class LibraryDb : RoomDatabase() {
    abstract fun dao(): LibraryDao
}
