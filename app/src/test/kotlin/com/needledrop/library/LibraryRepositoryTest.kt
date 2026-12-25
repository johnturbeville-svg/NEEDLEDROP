package com.needledrop.library

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.needledrop.domain.TrackDefaults
import com.needledrop.domain.engine.Edges
import com.needledrop.domain.engine.Chord
import com.needledrop.domain.engine.FastAnalysis
import com.needledrop.domain.engine.FullAnalysis
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private const val SRC = "content://tree/music"

class FakeTree(val entries: MutableList<DocEntry> = mutableListOf()) : DocumentTree {
    var failWalk = false
    override fun walk(): Sequence<DocEntry> = if (failWalk) sequence { throw IllegalStateException("volume removed") } else entries.asSequence()
}

class FakeFiles : FileAccess {
    val fingerprints = mutableMapOf<String, String>()
    val tags = mutableMapOf<String, Tags>()
    val texts = mutableMapOf<String, String>()
    val opened = mutableListOf<String>()
    override fun fingerprint(uri: String) = fingerprints[uri]
    override fun readTags(uri: String) = tags[uri]
    override fun readText(uri: String) = texts[uri]
    override fun openFd(uri: String): Int? = if (uri in fingerprints) { opened += uri; 42 } else null
}

@RunWith(RobolectricTestRunner::class)
class LibraryRepositoryTest {
    private lateinit var db: LibraryDb
    private val tree = FakeTree()
    private var mounted = true
    private val files = FakeFiles()
    private var now = 1_000_000L
    private val analysis = FastAnalysis(-9.0, -0.5, Edges(200.0, 0.5, 195.0, 185.0, coldEnding = false))
    private var analyzerCalls = 0
    private var full: FullAnalysis? = FullAnalysis(124.0, 0.25, 0.9, 1, 0.8, 9, true,
        listOf(Chord(0.0, 9, true), Chord(2.5, 5, false)), FloatArray(400) { it / 400f })
    private lateinit var repo: LibraryRepository

    private fun add(rel: String, fp: String, lastModified: Long = 500L, t: Tags? = Tags("T $rel", "Chicago", "VII", "1976", "Rock", 200_000)) {
        val uri = "$SRC/$rel"
        tree.entries += DocEntry(uri, rel, 1000, lastModified)
        files.fingerprints[uri] = fp
        if (t != null) files.tags[uri] = t
    }

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), LibraryDb::class.java)
            .allowMainThreadQueries().build()
        repo = LibraryRepository(
            db = db,
            trees = { if (it == SRC && mounted) tree else null },
            files = files,
            analyzer = { _, _ -> analyzerCalls++; analysis },
            fullAnalyzer = { _, _ -> full },
            clock = { now },
        )
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun initialImportUsesLastModifiedAsDateAdded() = runTest {
        repo.addSource(SRC, SourceKind.FOLDER, "Music")
        add("a.mp3", "fp-a", lastModified = 777L)
        repo.rescan()
        assertEquals(777L, repo.tracks().first().single().dateAddedMs)
    }

    @Test
    fun scanPicksUpM4aAacAndOpus() = runTest {
        repo.addSource(SRC, SourceKind.FOLDER, "Music")
        for ((i, name) in listOf("a.m4a", "b.AAC", "c.opus", "d.mp4", "e.mp3").withIndex()) add(name, "fp-$i")
        repo.rescan()
        val names = repo.tracks().first().map { it.uri.substringAfterLast('/') }.toSet()
        assertEquals(setOf("a.m4a", "b.AAC", "c.opus", "e.mp3"), names)
    }

    @Test
    fun laterAdditionsUseScanTime() = runTest {
        repo.addSource(SRC, SourceKind.FOLDER, "Music")
        add("a.mp3", "fp-a")
        repo.rescan()
        now = 2_000_000L
        add("b.mp3", "fp-b", lastModified = 1L)
        repo.rescan()
        assertEquals(2_000_000L, repo.tracks().first().first { it.uri.endsWith("b.mp3") }.dateAddedMs)
    }

    @Test
    fun movedFileKeepsAnalysisAndDateAdded() = runTest {
        repo.addSource(SRC, SourceKind.FOLDER, "Music")
        add("a.mp3", "fp-a", lastModified = 777L)
        repo.rescan()
        val id = repo.tracks().first().single().id
        repo.analyzeNow(id)
        tree.entries.clear()
        add("Rock/renamed.mp3", "fp-a", lastModified = 999L)
        now += 10
        repo.rescan()
        val t = repo.tracks().first().single()
        assertEquals(id, t.id)
        assertTrue(t.uri.endsWith("Rock/renamed.mp3"))
        assertEquals(777L, t.dateAddedMs)
        assertNotNull(repo.analysisFor(id))
        assertEquals(1, analyzerCalls)
    }

    @Test
    fun missingSourceMarksUnavailable() = runTest {
        repo.addSource(SRC, SourceKind.REMOVABLE, "USB")
        add("a.mp3", "fp-a")
        repo.rescan()
        repo.analyzeNow(repo.tracks().first().single().id)
        mounted = false
        repo.rescan()
        val t = repo.tracks().first().single()
        assertFalse(t.available)
        assertNotNull(repo.analysisFor(t.id))
    }

    @Test
    fun remountedSourceRestoresAvailability() = runTest {
        repo.addSource(SRC, SourceKind.REMOVABLE, "USB")
        add("a.mp3", "fp-a")
        repo.rescan()
        mounted = false
        repo.rescan()
        mounted = true
        repo.rescan()
        assertTrue(repo.tracks().first().single().available)
    }

    @Test
    fun deletedFileBecomesUnavailable() = runTest {
        repo.addSource(SRC, SourceKind.FOLDER, "Music")
        add("a.mp3", "fp-a")
        add("b.mp3", "fp-b")
        repo.rescan()
        tree.entries.removeAt(0)
        repo.rescan()
        val byName = repo.tracks().first().associateBy { it.uri.substringAfterLast('/') }
        assertFalse(byName.getValue("a.mp3").available)
        assertTrue(byName.getValue("b.mp3").available)
    }

    @Test
    fun m3uBecomesPlaylist() = runTest {
        repo.addSource(SRC, SourceKind.FOLDER, "Music")
        add("Rock/saturday.mp3", "fp-1")
        add("Pop/levitating.flac", "fp-2")
        add("Pop/other.flac", "fp-3")
        tree.entries += DocEntry("$SRC/Lists/party.m3u", "Lists/party.m3u", 100, 1)
        files.texts["$SRC/Lists/party.m3u"] = "#EXTM3U\n../Rock/saturday.mp3\nC:\\Users\\me\\Music\\Pop\\levitating.flac\nmissing.mp3\n"
        repo.rescan()
        val pls = repo.playlistSummaries()
        assertEquals(listOf("party"), pls.map { it.name })
        assertTrue(pls.single().readOnly)
        val ids = repo.playlists().getValue(pls.single().id)
        val uris = repo.tracks().first().associate { it.id to it.uri.substringAfterLast('/') }
        assertEquals(listOf("saturday.mp3", "levitating.flac"), ids.map { uris.getValue(it) })
    }

    @Test
    fun rescanDoesNotDuplicateM3uPlaylists() = runTest {
        repo.addSource(SRC, SourceKind.FOLDER, "Music")
        add("a.mp3", "fp-a")
        tree.entries += DocEntry("$SRC/p.m3u8", "p.m3u8", 10, 1)
        files.texts["$SRC/p.m3u8"] = "a.mp3"
        repo.rescan()
        repo.rescan()
        assertEquals(1, repo.playlistSummaries().size)
    }

    @Test
    fun unsupportedExtensionsIgnored() = runTest {
        repo.addSource(SRC, SourceKind.FOLDER, "Music")
        add("a.mp3", "fp-a")
        add("b.wma", "fp-b")
        add("cover.jpg", "fp-c")
        add("c.OGG", "fp-d")
        add("d.wav", "fp-e")
        add("e.Flac", "fp-f")
        repo.rescan()
        assertEquals(setOf("a.mp3", "c.OGG", "d.wav", "e.Flac"), repo.tracks().first().map { it.uri.substringAfterLast('/') }.toSet())
    }

    @Test
    fun missingTagsUseFallbacks() = runTest {
        repo.addSource(SRC, SourceKind.FOLDER, "Music")
        add("03 - Saturday in the Park.mp3", "fp-a", t = null)
        add("x.mp3", "fp-b", t = Tags(" ", null, "", "19xx", null, 0))
        repo.rescan()
        val ts = repo.tracks().first().associateBy { it.uri.substringAfterLast('/') }
        val a = ts.getValue("03 - Saturday in the Park.mp3")
        assertEquals("Saturday in the Park", a.title)
        assertEquals(TrackDefaults.UNKNOWN_ARTIST, a.artist)
        assertEquals(TrackDefaults.UNKNOWN_ALBUM, a.album)
        assertNull(a.year)
        val x = ts.getValue("x.mp3")
        assertEquals("x", x.title)
        assertEquals(TrackDefaults.UNKNOWN_ARTIST, x.artist)
        assertNull(x.year)
    }

    @Test
    fun analyzeNowStoresGainInputsAndPendingShrinks() = runTest {
        repo.addSource(SRC, SourceKind.FOLDER, "Music")
        add("a.mp3", "fp-a")
        add("b.mp3", "fp-b")
        repo.rescan()
        assertEquals(0 to 2, repo.analysisProgress().first())
        val id = repo.pendingAnalysis(10).first()
        val a = repo.analyzeNow(id)!!
        assertEquals(-9.0, a.integratedLufs, 0.0)
        assertEquals(185.0, a.fadeStartSec, 0.0)
        assertEquals(1, repo.pendingAnalysis(10).size)
        assertEquals(1 to 2, repo.analysisProgress().first())
    }

    @Test
    fun failedAnalysisIsMarkedAndNotRetriedForever() = runTest {
        repo = LibraryRepository(db, { tree }, files, { _, _ -> null }, { _, _ -> full }, { now })
        repo.addSource(SRC, SourceKind.FOLDER, "Music")
        add("bad.mp3", "fp-a")
        repo.rescan()
        val id = repo.pendingAnalysis(10).single()
        assertNull(repo.analyzeNow(id))
        assertTrue(repo.pendingAnalysis(10).isEmpty())
        assertTrue(repo.isUndecodable(id))
    }

    @Test
    fun savedPlaylistExportsM3u() = runTest {
        repo.addSource(SRC, SourceKind.FOLDER, "Music")
        add("Rock/a.mp3", "fp-a")
        add("b.mp3", "fp-b")
        repo.rescan()
        val ids = repo.tracks().first().sortedBy { it.uri }.map { it.id }
        val pid = repo.savePlaylist("Beach", ids)
        assertEquals(ids, repo.playlists().getValue(pid))
        assertEquals("#EXTM3U\nRock/a.mp3\nb.mp3\n", repo.exportPlaylistM3u(pid))
    }

    @Test
    fun overridesSurviveReanalysis() = runTest {
        repo.addSource(SRC, SourceKind.FOLDER, "Music")
        add("a.mp3", "fp-a")
        repo.rescan()
        val id = repo.tracks().first().single().id
        repo.analyzeNow(id)
        repo.analyzeFullNow(id)
        repo.saveOverride(TrackOverrideEntity(id, bpm = 128.0, keyTonic = 4, keyMinor = false, gridFixed = true))
        repo.analyzeFullNow(id)
        repo.rescan()
        val m = repo.musicFor(id)!!
        assertEquals(128.0, m.bpm, 0.0)
        assertEquals(4, m.keyTonic)
        assertEquals(1.0, m.steadiness, 0.0)
        val t = repo.tracks().first().single()
        assertEquals(128.0, t.bpm)
        assertEquals(4, t.keyTonic)
        assertEquals(false, t.keyMinor)
        repo.clearOverride(id)
        assertEquals(124.0, repo.musicFor(id)!!.bpm, 0.0)
        assertEquals(9, repo.tracks().first().single().keyTonic)
    }

    @Test
    fun removingASourceDeletesItsOverrides() = runTest {
        repo.addSource(SRC, SourceKind.FOLDER, "Music")
        add("a.mp3", "fp-a")
        repo.rescan()
        val id = repo.tracks().first().single().id
        repo.saveOverride(TrackOverrideEntity(id, cueSec = 3.0))
        repo.removeSource(SRC)
        assertEquals(null, repo.overrideFor(id))
    }

    @Test
    fun removeSourceDropsItsTracks() = runTest {
        repo.addSource(SRC, SourceKind.FOLDER, "Music")
        add("a.mp3", "fp-a")
        repo.rescan()
        repo.removeSource(SRC)
        assertTrue(repo.tracks().first().isEmpty())
    }

    @Test
    fun pendingAnalysisSkipsUnmountedAndMissingTracks() = runTest {
        repo.addSource(SRC, SourceKind.REMOVABLE, "Stick")
        add("a.mp3", "fp-a"); add("b.mp3", "fp-b")
        repo.rescan()
        tree.entries.removeAt(1)
        repo.rescan()  // b.mp3 is now missing
        assertEquals(1, repo.pendingAnalysis(10).size)
        mounted = false
        repo.rescan()  // stick unplugged
        assertTrue(repo.pendingAnalysis(10).isEmpty())
    }

    @Test
    fun rescanSurvivesVolumeRemovedMidScan() = runTest {
        repo.addSource(SRC, SourceKind.REMOVABLE, "Stick")
        add("a.mp3", "fp-a")
        repo.rescan()
        tree.failWalk = true
        repo.rescan()  // must not throw
        assertFalse(repo.tracks().first().single().available)
    }

    @Test
    fun rescanMarksMissingInLargeSources() = runTest {
        repo.addSource(SRC, SourceKind.FOLDER, "Music")
        repeat(1200) { add("t$it.mp3", "fp-$it", t = null) }
        repo.rescan()
        tree.entries.removeAt(0)
        repo.rescan()
        assertEquals(1, repo.tracks().first().count { !it.available })
    }

    @Test
    fun unreachableSourceMarksAllItsTracksUnavailable() = runTest {
        repo.addSource(SRC, SourceKind.REMOVABLE, "Stick")
        add("a.mp3", "fp-a"); add("b.mp3", "fp-b")
        repo.rescan()
        val ids = repo.tracks().first().map { it.id }.toSet()
        assertTrue(repo.unreachableTracksWith(ids.first()).isEmpty())  // still mounted
        mounted = false
        assertEquals(ids, repo.unreachableTracksWith(ids.first()))
        assertTrue(repo.tracks().first().none { it.available })
    }

    private suspend fun oneTrack(): Long {
        repo.addSource(SRC, SourceKind.FOLDER, "Music")
        add("a.mp3", "fp-a")
        repo.rescan()
        return repo.tracks().first().single().id
    }

    @Test
    fun fullPassRunsOnlyAfterFastPass() = runTest {
        val id = oneTrack()
        assertTrue(repo.pendingFullAnalysis(10).isEmpty())
        repo.analyzeNow(id)
        assertEquals(listOf(id), repo.pendingFullAnalysis(10))
        repo.analyzeFullNow(id)
        assertTrue(repo.pendingFullAnalysis(10).isEmpty())
    }

    @Test
    fun tracksCarryTempoAndKeyAfterFullPass() = runTest {
        val id = oneTrack()
        repo.tracks().first().single().let { assertNull(it.bpm); assertNull(it.keyTonic) }
        repo.analyzeNow(id)
        repo.analyzeFullNow(id)
        val t = repo.tracks().first().single()
        assertEquals(124.0, t.bpm!!, 0.0)
        assertEquals(9, t.keyTonic)
        assertTrue(t.keyMinor)
    }

    @Test
    fun noTempoOrKeyFoundStaysNull() = runTest {
        val id = oneTrack()
        repo.analyzeNow(id)
        full = FullAnalysis(0.0, 0.0, 0.0, -1, 0.0, -1, false, emptyList(), FloatArray(400))
        repo.analyzeFullNow(id)
        repo.tracks().first().single().let { assertNull(it.bpm); assertNull(it.keyTonic) }
    }

    @Test
    fun downbeatTopUpRunsOnceForTempoSongs() = runTest {
        repo.addSource(SRC, SourceKind.FOLDER, "Music")
        add("a.mp3", "fp-a"); add("b.mp3", "fp-b"); add("c.mp3", "fp-c")
        repo.rescan()
        val (a, b, c) = repo.tracks().first().map { it.id }.sorted()
        listOf(a, b, c).forEach { repo.analyzeNow(it) }
        val dao = db.dao()
        dao.upsertMusic(MusicAnalysisEntity(a, failed = false, bpm = 124.0))  // v2 row: tempo, no downbeat yet
        dao.upsertMusic(MusicAnalysisEntity(b, failed = false, bpm = 0.0))    // v2 row: no tempo, nothing to find
        dao.upsertMusic(MusicAnalysisEntity(c, failed = true))
        assertEquals(listOf(a), repo.pendingFullAnalysis(10))
        assertEquals(2 to 3, repo.fullAnalysisProgress().first())
        repo.analyzeFullNow(a)
        assertTrue(repo.pendingFullAnalysis(10).isEmpty())
        assertEquals(3 to 3, repo.fullAnalysisProgress().first())
        assertEquals(1, repo.musicFor(a)!!.downbeatPhase)
    }

    @Test
    fun failedTopUpKeepsEarlierAnalysis() = runTest {
        val id = oneTrack()
        repo.analyzeNow(id)
        db.dao().upsertMusic(MusicAnalysisEntity(id, failed = false, bpm = 124.0, keyTonic = 9, keyMinor = true))
        full = null  // the re-run fails (e.g. the card dropped mid-read)
        repo.analyzeFullNow(id)
        val m = repo.musicFor(id)!!
        assertFalse(m.failed)
        assertEquals(124.0, m.bpm, 0.0)
        assertEquals(9, m.keyTonic)
        assertEquals(-1, m.downbeatPhase)
        assertTrue(repo.pendingFullAnalysis(10).isEmpty())
    }

    @Test
    fun fullPassSkipsUnmounted() = runTest {
        val id = oneTrack()
        repo.analyzeNow(id)
        mounted = false
        repo.rescan()
        assertTrue(repo.pendingFullAnalysis(10).isEmpty())
    }

    @Test
    fun undecodableFullMarksFailedOnce() = runTest {
        val id = oneTrack()
        repo.analyzeNow(id)
        full = null
        assertNull(repo.analyzeFullNow(id))
        assertTrue(repo.musicFor(id)!!.failed)
        assertTrue(repo.pendingFullAnalysis(10).isEmpty())
    }

    @Test
    fun unreadableFileIsNotMarkedFailed() = runTest {
        val id = oneTrack()
        repo.analyzeNow(id)
        files.fingerprints.clear()  // openFd now fails
        assertNull(repo.analyzeFullNow(id))
        assertNull(repo.musicFor(id))
    }

    @Test
    fun chordsRoundTripThroughStorage() = runTest {
        val id = oneTrack()
        repo.analyzeNow(id)
        repo.analyzeFullNow(id)
        val m = repo.musicFor(id)!!
        assertEquals(124.0, m.bpm, 0.0)
        assertEquals(9, m.keyTonic)
        assertTrue(m.keyMinor)
        assertEquals(listOf(Chord(0.0, 9, true), Chord(2.5, 5, false)), m.chordList())
        assertEquals(400, m.waveformValues().size)
        assertEquals(0.5f, m.waveformValues()[200], 1f / 255)
        assertEquals(1 to 1, repo.fullAnalysisProgress().first())
    }

    @Test
    fun failedSongsAreRetriedOnceAfterADecoderUpdate() = runTest {
        repo.addSource(SRC, SourceKind.FOLDER, "Music")
        add("a.mp3", "fp-a"); add("b.mp3", "fp-b"); add("c.mp3", "fp-c")
        repo.rescan()
        val (a, b, c) = repo.tracks().first().map { it.id }.sorted()
        val dao = db.dao()
        dao.upsertAnalysis(AnalysisEntity(a, failed = true))
        dao.upsertAnalysis(AnalysisEntity(b, failed = true))
        repo.analyzeNow(c)
        dao.upsertMusic(MusicAnalysisEntity(a, failed = true))
        assertTrue(repo.retryAfterDecoderUpdate(0))
        assertEquals(listOf(a, b), repo.pendingAnalysis(10).sorted())
        assertNull(dao.music(a))
        assertNotNull(dao.analysis(c))
        dao.upsertAnalysis(AnalysisEntity(a, failed = true))  // still unreadable after the retry
        assertFalse(repo.retryAfterDecoderUpdate(LibraryRepository.ANALYZER_VERSION))
        assertNotNull(dao.analysis(a))
    }

    @Test
    fun noRetryWhenNothingFailed() = runTest {
        val id = oneTrack()
        repo.analyzeNow(id)
        assertFalse(repo.retryAfterDecoderUpdate(0))
        assertNotNull(db.dao().analysis(id))
    }
}
