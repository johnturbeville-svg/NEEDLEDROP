package com.needledrop.library

import androidx.room.withTransaction
import com.needledrop.domain.AutoPick
import com.needledrop.domain.M3u
import com.needledrop.domain.Track
import com.needledrop.domain.TrackDefaults
import com.needledrop.domain.YearTags
import com.needledrop.domain.engine.FastAnalysis
import com.needledrop.domain.engine.FullAnalysis
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** One file found while walking a source. [relPath] is '/'-separated, relative to the source root. */
data class DocEntry(val uri: String, val relPath: String, val sizeBytes: Long, val lastModifiedMs: Long)

/** A walkable source folder (SAF tree). */
fun interface DocumentTree {
    fun walk(): Sequence<DocEntry>
}

data class Tags(val title: String?, val artist: String?, val album: String?, val year: String?, val genre: String?, val durationMs: Long)

/** File operations by URI, backed by ContentResolver on Android and fakes in tests. */
interface FileAccess {
    fun fingerprint(uri: String): String?
    fun readTags(uri: String): Tags?
    fun readText(uri: String): String?
    /** A detached fd the caller owns, or null. */
    fun openFd(uri: String): Int?
}

data class PlaylistSummary(val id: Long, val name: String, val readOnly: Boolean)

class LibraryRepository(
    private val db: LibraryDb,
    private val trees: (String) -> DocumentTree?,
    private val files: FileAccess,
    private val analyzer: (Int, String) -> FastAnalysis?,
    private val fullAnalyzer: (Int, String) -> FullAnalysis?,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val dao = db.dao()

    suspend fun addSource(treeUri: String, kind: SourceKind, displayName: String) {
        if (dao.source(treeUri) == null) dao.insertSource(SourceEntity(treeUri = treeUri, kind = kind.name, displayName = displayName))
    }

    suspend fun removeSource(treeUri: String) {
        val s = dao.source(treeUri) ?: return
        db.withTransaction {
            dao.deleteTracksOf(s.id)
            dao.deleteSource(s.id)
            dao.deleteOrphanAnalysis()
            dao.deleteOrphanMusic()
            dao.deleteOrphanOverrides()
        }
    }

    suspend fun sources(): List<SourceEntity> = dao.sources()

    suspend fun rescan() {
        for (source in dao.sources()) {
            val tree = trees(source.treeUri)
            if (tree == null) {
                dao.upsertSource(source.copy(mounted = false))
                continue
            }
            try {
                scanSource(source, tree)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                // volume removed or permission revoked mid-scan: treat the source as not connected
                dao.upsertSource(source.copy(mounted = false))
            }
        }
    }

    /**
     * Called when a song can't be opened. If its whole source (e.g. a USB stick) is gone, marks the source
     * not connected and returns all of its track ids so the party can skip them at once; else empty.
     */
    suspend fun unreachableTracksWith(trackId: Long): Set<Long> {
        val t = dao.track(trackId) ?: return emptySet()
        val source = dao.sources().firstOrNull { it.id == t.sourceId } ?: return emptySet()
        if (trees(source.treeUri) != null) return emptySet()
        dao.upsertSource(source.copy(mounted = false))
        return dao.tracksOf(source.id).map { it.id }.toSet()
    }

    private suspend fun scanSource(source: SourceEntity, tree: DocumentTree) {
        val initialImport = source.lastScanMs == 0L
        val now = clock()
        val seen = mutableListOf<Long>()
        val m3us = mutableListOf<DocEntry>()
        for (e in tree.walk()) {
            val ext = e.relPath.substringAfterLast('.', "").lowercase()
            if (ext == "m3u" || ext == "m3u8") { m3us += e; continue }
            if (ext !in SUPPORTED) continue
            val fp = files.fingerprint(e.uri) ?: continue
            val existing = dao.trackByFingerprint(fp)
            if (existing != null) {
                dao.upsertTrack(existing.copy(sourceId = source.id, uri = e.uri, relPath = e.relPath, ext = ext, present = true))
                seen += existing.id
            } else {
                seen += dao.insertTrack(newTrack(source.id, e, ext, fp, if (initialImport) e.lastModifiedMs else now))
            }
        }
        db.withTransaction {
            // chunked: SQLite before Android 11 allows at most 999 bound variables per statement
            dao.markAllMissing(source.id)
            seen.chunked(500).forEach { dao.markPresent(it) }
            dao.upsertSource(source.copy(mounted = true, lastScanMs = now))
        }
        m3us.forEach { importM3u(source.id, it) }
    }

    private fun newTrack(sourceId: Long, e: DocEntry, ext: String, fp: String, dateAdded: Long): TrackEntity {
        val t = files.readTags(e.uri)
        val fileName = e.relPath.substringAfterLast('/')
        return TrackEntity(
            fingerprint = fp, sourceId = sourceId, uri = e.uri, relPath = e.relPath, ext = ext,
            title = t?.title?.trim().takeUnless { it.isNullOrEmpty() } ?: TrackDefaults.titleFromFileName(fileName),
            artist = t?.artist?.trim().takeUnless { it.isNullOrEmpty() } ?: TrackDefaults.UNKNOWN_ARTIST,
            album = t?.album?.trim().takeUnless { it.isNullOrEmpty() } ?: TrackDefaults.UNKNOWN_ALBUM,
            year = YearTags.parse(t?.year),
            genre = t?.genre?.trim().takeUnless { it.isNullOrEmpty() },
            durationMs = t?.durationMs ?: 0,
            dateAddedMs = dateAdded,
            present = true,
        )
    }

    private suspend fun importM3u(sourceId: Long, e: DocEntry) {
        val text = files.readText(e.uri) ?: return
        val dir = "/" + e.relPath.substringBeforeLast('/', "")
        val tracks = dao.tracksOf(sourceId)
        val byPath = tracks.associateBy { "/" + it.relPath }
        val byName = tracks.groupBy { it.relPath.substringAfterLast('/').lowercase() }
        val ids = M3u.parse(text, dir).mapNotNull { p ->
            byPath[p]?.id ?: byName[p.substringAfterLast('/').lowercase()]?.singleOrNull()?.id
        }
        db.withTransaction {
            val pid = dao.playlistByM3u(e.uri)?.id
                ?: dao.insertPlaylist(PlaylistEntity(name = e.relPath.substringAfterLast('/').substringBeforeLast('.'), readOnly = true, m3uUri = e.uri))
            dao.clearPlaylist(pid)
            dao.insertPlaylistTracks(ids.mapIndexed { i, id -> PlaylistTrackEntity(pid, i, id) })
        }
    }

    fun tracks(): Flow<List<Track>> = dao.trackRows().map { rows ->
        rows.map {
            Track(it.id, it.uri, it.title, it.artist, it.album, it.year, it.genre, it.durationMs, it.dateAddedMs,
                available = it.present && it.mounted, bpm = it.bpm, keyTonic = it.keyTonic, keyMinor = it.keyMinor == true,
                isRecording = AutoPick.isRecording(it.relPath))
        }
    }

    suspend fun tracksSnapshot(): List<Track> = tracks().first()

    suspend fun extOf(trackId: Long): String? = dao.track(trackId)?.ext

    /** (source treeUri, relPath) of a track, for finding art in its folder. */
    suspend fun artLocation(trackId: Long): Pair<String, String>? {
        val t = dao.track(trackId) ?: return null
        val src = dao.sources().firstOrNull { it.id == t.sourceId } ?: return null
        return src.treeUri to t.relPath
    }

    suspend fun analysisFor(trackId: Long): AnalysisEntity? = dao.analysis(trackId)?.takeUnless { it.failed }

    suspend fun isUndecodable(trackId: Long): Boolean = dao.analysis(trackId)?.failed == true

    /** Runs the fast analysis now (also the just-in-time path). Null if the file can't be decoded. */
    suspend fun analyzeNow(trackId: Long): AnalysisEntity? {
        val t = dao.track(trackId) ?: return null
        val fd = files.openFd(t.uri) ?: return null  // unreadable right now (e.g. unmounted): don't mark failed
        val a = analyzer(fd, t.ext)
        val row = if (a == null) {
            AnalysisEntity(trackId, failed = true)
        } else {
            AnalysisEntity(
                trackId, failed = false, integratedLufs = a.integratedLufs, truePeakDbtp = a.truePeakDbtp,
                durationSec = a.edges.durationSec, leadingSilenceSec = a.edges.leadingSilenceSec,
                endOfAudioSec = a.edges.endOfAudioSec, fadeStartSec = a.edges.fadeStartSec, coldEnding = a.edges.coldEnding,
            )
        }
        dao.upsertAnalysis(row)
        return row.takeUnless { it.failed }
    }

    suspend fun pendingAnalysis(limit: Int): List<Long> = dao.pendingAnalysis(limit)

    /** Full-pass result with the DJ's fixes laid over it. */
    suspend fun musicFor(trackId: Long): MusicAnalysisEntity? = Overrides.merge(trackId, dao.music(trackId), dao.override(trackId))

    suspend fun overrideFor(trackId: Long): TrackOverrideEntity? = dao.override(trackId)
    suspend fun saveOverride(o: TrackOverrideEntity) = dao.upsertOverride(o)
    suspend fun clearOverride(trackId: Long) = dao.deleteOverride(trackId)

    /** Second pass (beats, key, chords, waveform). Null if unreadable right now or undecodable. */
    suspend fun analyzeFullNow(trackId: Long): MusicAnalysisEntity? {
        val t = dao.track(trackId) ?: return null
        val fd = files.openFd(t.uri) ?: return null  // unreadable right now: don't mark failed
        val row = fullAnalyzer(fd, t.ext)?.let { MusicAnalysisEntity.from(trackId, it) }
            // A failed downbeat top-up keeps the earlier tempo, key and chords: mark the downbeat unknown instead.
            ?: dao.music(trackId)?.takeUnless { it.failed }?.copy(downbeatPhase = -1, downbeatConfidence = 0.0)
            ?: MusicAnalysisEntity(trackId, failed = true)
        dao.upsertMusic(row)
        return row.takeUnless { it.failed }
    }

    /** Songs with a successful fast pass, present and connected, still lacking the second pass. */
    suspend fun pendingFullAnalysis(limit: Int): List<Long> = dao.pendingFullAnalysis(limit)

    fun fullAnalysisProgress(): Flow<Pair<Int, Int>> = combine(dao.fullAnalyzedCount(), dao.trackCount()) { a, t -> a to t }

    /** Songs the fast pass opened but could not decode. */
    fun analysisFailures(): Flow<Int> = dao.failedCount()

    /**
     * After an update that changed the decoders ([storedVersion] older than [ANALYZER_VERSION]), forgets which songs
     * failed analysis so the background passes try them again. True if any were forgotten.
     */
    suspend fun retryAfterDecoderUpdate(storedVersion: Int): Boolean {
        if (storedVersion >= ANALYZER_VERSION) return false
        return db.withTransaction { dao.deleteFailedAnalysis() + dao.deleteFailedMusic() } > 0
    }
    fun analysisProgress(): Flow<Pair<Int, Int>> = combine(dao.analyzedCount(), dao.trackCount()) { a, t -> a to t }

    suspend fun playlistSummaries(): List<PlaylistSummary> = dao.playlists().map { PlaylistSummary(it.id, it.name, it.readOnly) }

    suspend fun playlists(): Map<Long, List<Long>> =
        dao.playlistTracks().groupBy({ it.playlistId }, { it.trackId })

    suspend fun savePlaylist(name: String, trackIds: List<Long>): Long = db.withTransaction {
        val id = dao.insertPlaylist(PlaylistEntity(name = name, readOnly = false, m3uUri = null))
        dao.insertPlaylistTracks(trackIds.mapIndexed { i, t -> PlaylistTrackEntity(id, i, t) })
        id
    }

    /** M3U text with paths relative to the track's source root. */
    suspend fun exportPlaylistM3u(id: Long): String {
        val paths = playlists()[id].orEmpty().mapNotNull { dao.track(it)?.relPath }
        return M3u.write(paths)
    }

    companion object {
        /** Bump when a decoder or analysis change can make a song that failed readable (2: read through the fd). */
        const val ANALYZER_VERSION = 2
        val SUPPORTED = setOf("mp3", "flac", "ogg", "wav", "m4a", "aac", "opus")
    }
}
