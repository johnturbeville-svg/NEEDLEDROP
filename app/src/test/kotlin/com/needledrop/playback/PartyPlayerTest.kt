package com.needledrop.playback

import com.needledrop.domain.PartyQueue
import com.needledrop.domain.PlayOrder
import com.needledrop.domain.Track
import com.needledrop.domain.VolumeSettings
import com.needledrop.domain.engine.Edges
import com.needledrop.domain.engine.EngineApi
import com.needledrop.domain.engine.EngineEvent
import com.needledrop.library.AnalysisEntity
import com.needledrop.library.MusicAnalysisEntity
import com.needledrop.library.Overrides
import com.needledrop.library.TrackOverrideEntity
import org.junit.Assert.assertFalse
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class FakeEngine : EngineApi {
    data class Load(val kind: String, val token: Long, val gainDb: Double, val edges: Edges, val startSec: Double = -1.0)
    val loads = mutableListOf<Load>()
    val events = ArrayDeque<EngineEvent>()
    var cleared = 0
    var skipped = 0
    var paused = false
    var lastMasterGain = -1f
    var beatmixAllowed: Boolean? = null
    override fun setBeatmixAllowed(on: Boolean) { beatmixAllowed = on }
    override fun nextTransitionKind() = -1
    override fun playNow(fd: Int, ext: String, gainDb: Double, edges: Edges, token: Long, startSec: Double) = true.also { loads += Load("now", token, gainDb, edges, startSec) }
    override fun setNext(fd: Int, ext: String, gainDb: Double, edges: Edges, token: Long) = true.also { loads += Load("next", token, gainDb, edges) }
    override fun clearNext() { cleared++ }
    var drops = 0
    override fun dropAll() { drops++ }
    override fun skip() { skipped++ }
    override fun pause() { paused = true }
    override fun resume() { paused = false }
    override fun setMasterGain(linear: Float) { lastMasterGain = linear }
    var eq: Pair<List<Float>, Boolean>? = null
    var fadeSec: Double? = null
    var fadeCancelled = 0
    override fun setSpeakerEq(gainsDb: FloatArray, mono: Boolean) { eq = gainsDb.toList() to mono }
    override fun lastCallFade(seconds: Double) { fadeSec = seconds }
    override fun cancelLastCallFade() { fadeCancelled++ }
    var position = 0.0
    override fun positionSec() = position
    var nextAt = -1.0
    override fun nextTransitionAtSec() = nextAt
    var mixing = false
    override fun mixing() = mixing
    override fun pollEvents(): List<EngineEvent> = events.toList().also { events.clear() }
}

class FakeAccess : TrackAccess {
    val analyses = mutableMapOf<Long, AnalysisEntity>()
    val jit = mutableMapOf<Long, AnalysisEntity>()
    val jitCalls = mutableListOf<Long>()
    val unopenable = mutableSetOf<Long>()
    val goneSource = mutableSetOf<Long>()
    val openCalls = mutableListOf<Long>()
    val music = mutableMapOf<Long, MusicAnalysisEntity>()
    val overrides = mutableMapOf<Long, TrackOverrideEntity>()
    override suspend fun musicFor(trackId: Long) = Overrides.merge(trackId, music[trackId], overrides[trackId])
    override suspend fun overrideFor(trackId: Long) = overrides[trackId]
    override suspend fun saveOverride(o: TrackOverrideEntity) { overrides[o.trackId] = o }
    override suspend fun clearOverride(trackId: Long) { overrides.remove(trackId) }
    override suspend fun analysisFor(trackId: Long) = analyses[trackId]
    override suspend fun analyzeNow(trackId: Long): AnalysisEntity? { jitCalls += trackId; delay(jitDelayMs); return jit[trackId]?.also { analyses[trackId] = it } }
    var onOpen: suspend (Track) -> Unit = {}
    val closed = mutableListOf<Int>()
    var jitDelayMs = 0L
    override suspend fun openFd(track: Track): Int? { openCalls += track.id; onOpen(track); return if (track.id in unopenable) null else 7 }
    override fun closeFd(fd: Int) { closed += fd }
    override suspend fun unreachableTracksWith(track: Track): Set<Long> = if (track.id in goneSource) goneSource else emptySet()
    override suspend fun extOf(trackId: Long) = "mp3"
    var zoom: suspend (Track) -> FloatArray? = { null }
    override suspend fun zoomWaveform(track: Track): FloatArray? = zoom(track)
}

class FakeSettings(boost: Boolean = false, beatmix: Boolean = true) : SettingsStore {
    override var partyBoost = boost
    override var beatmix = beatmix
    override var volume = VolumeSettings(100, 60, null)
    override var minSongSec = 0
}

fun analysis(id: Long, lufs: Double = -20.0) = AnalysisEntity(id, failed = false, integratedLufs = lufs, durationSec = 200.0,
    leadingSilenceSec = 0.5, endOfAudioSec = 199.0, fadeStartSec = 190.0, coldEnding = false)

class PartyPlayerTest {
    private val lib = (1L..10L).map { Track(it, "u$it", "S$it", "A${it % 3}", "Al", 1980, "Rock", 200_000, it, true) }
    private val queue = PartyQueue({ lib }, { emptyMap() }, Random(1))
    private val engine = FakeEngine()
    private val access = FakeAccess().apply { lib.forEach { analyses[it.id] = analysis(it.id) } }
    private val settings = FakeSettings()
    private val player = PartyPlayer(engine, access, queue, settings, computeGainDb = { lufs, target -> target - lufs }, gainFor = { it.level / 100f })

    @Test
    fun startPlaysCurrentWithTargetGain() = runTest {
        player.start(PlayOrder.ByDateAdded(false))
        assertEquals(FakeEngine.Load("now", 1, 6.0, Edges(200.0, 0.5, 199.0, 190.0, false)), engine.loads.single())
    }

    @Test
    fun cueOverrideBecomesPartyStart() = runTest {
        access.overrides[1] = TrackOverrideEntity(1, cueSec = 12.0)
        player.start(PlayOrder.ByDateAdded(false))
        assertEquals(12.0, engine.loads.single().edges.leadingSilenceSec, 0.0)
    }

    @Test
    fun lastCallStopsPreloadingAndEndsOnQueueEmpty() = runTest {
        player.start(PlayOrder.ByDateAdded(false))
        engine.events += EngineEvent.NeedNext(1)
        player.pump()
        assertEquals("next", engine.loads.last().kind)
        val cleared = engine.cleared
        player.lastCall = true
        assertEquals(cleared + 1, engine.cleared)
        val loads = engine.loads.size
        engine.events += EngineEvent.NeedNext(1)
        player.pump()
        assertEquals(loads, engine.loads.size)
        engine.events += EngineEvent.QueueEmpty(0)
        player.pump()
        assertEquals(PartyPlayer.State.STOPPED, player.state)
        assertEquals(loads, engine.loads.size)
        assertTrue(engine.paused)
    }

    @Test
    fun cancelLastCallPreloadsAgain() = runTest {
        player.start(PlayOrder.ByDateAdded(false))
        player.lastCall = true
        player.lastCall = false
        engine.events += EngineEvent.NeedNext(1)
        player.pump()
        assertEquals(FakeEngine.Load("next", 2, 6.0, Edges(200.0, 0.5, 199.0, 190.0, false)), engine.loads.last())
    }

    @Test
    fun cancelLastCallPreloadsWithoutWaitingForTheEngine() = runTest {
        player.start(PlayOrder.ByDateAdded(false))
        player.lastCall = true
        engine.events += EngineEvent.NeedNext(1)  // ignored: last call
        player.pump()
        player.lastCall = false
        player.pump()  // NeedNext only comes once per song
        assertEquals("next", engine.loads.last().kind)
    }

    @Test
    fun remainingSecUsesEndOfAudio() = runTest {
        access.analyses[1] = analysis(1).copy(endOfAudioSec = 200.0)
        assertEquals(null, player.remainingSec())
        player.start(PlayOrder.ByDateAdded(false))
        engine.position = 150.0
        assertEquals(50.0, player.remainingSec()!!, 1e-9)
    }

    @Test
    fun aStoppedPartyStartsAgainWithSound() = runTest {
        player.start(PlayOrder.ByDateAdded(false))
        player.stop()
        assertTrue(engine.paused)
        assertEquals(PartyPlayer.State.STOPPED, player.state)
        player.start(PlayOrder.ByDateAdded(false))
        assertFalse(engine.paused)
        assertEquals(PartyPlayer.State.PLAYING, player.state)
    }

    @Test
    fun resumeAfterDjPreloadsTheSongAfterTheLiveOne() = runTest {
        player.start(PlayOrder.ByDateAdded(false))
        queue.advance()  // DJ Mode made song 2 (the live deck's) current
        player.resumeAfterDj(2)
        assertEquals(FakeEngine.Load("next", 3, 6.0, Edges(200.0, 0.5, 199.0, 190.0, false)), engine.loads.last())
        assertEquals(PartyPlayer.State.PLAYING, player.state)
    }

    @Test
    fun resumeAfterDjWithNothingLivePlaysTheNextSong() = runTest {
        player.start(PlayOrder.ByDateAdded(false))
        player.resumeAfterDj(-1)
        assertEquals("now", engine.loads.last().kind)
        assertEquals(2L, engine.loads.last().token)
    }

    @Test
    fun fullAnalysisPassesGrid() = runTest {
        access.music[1] = MusicAnalysisEntity(1, failed = false, bpm = 124.0, firstBeatSec = 0.3, steadiness = 0.9)
        player.start(PlayOrder.ByDateAdded(false))
        val e = engine.loads.single().edges
        assertTrue(e.hasGrid)
        assertEquals(124.0, e.bpm, 0.0)
        assertEquals(0.3, e.firstBeatSec, 0.0)
        assertEquals(0.9, e.steadiness, 0.0)
    }

    @Test
    fun downbeatReachesEngine() = runTest {
        access.music[1] = MusicAnalysisEntity(1, failed = false, bpm = 124.0, firstBeatSec = 0.3, steadiness = 0.9, downbeatPhase = 2)
        player.start(PlayOrder.ByDateAdded(false))
        assertEquals(2, engine.loads.single().edges.downbeatPhase)
    }

    @Test
    fun unknownDownbeatIsMinusOne() = runTest {
        access.music[1] = MusicAnalysisEntity(1, failed = false, bpm = 124.0, firstBeatSec = 0.3, steadiness = 0.9)
        player.start(PlayOrder.ByDateAdded(false))
        assertEquals(-1, engine.loads.single().edges.downbeatPhase)
    }

    @Test
    fun roundingNegativeFirstBeatDoesNotCrash() = runTest {
        access.music[1] = MusicAnalysisEntity(1, failed = false, bpm = 124.0, firstBeatSec = -1e-17, steadiness = 0.9)
        player.start(PlayOrder.ByDateAdded(false))
        assertEquals(0.0, engine.loads.single().edges.firstBeatSec, 0.0)
    }

    @Test
    fun noFullAnalysisMeansNoGrid() = runTest {
        access.music[2] = MusicAnalysisEntity(2, failed = true)
        access.music[3] = MusicAnalysisEntity(3, failed = false, bpm = 0.0)  // analysed, no tempo found
        player.start(PlayOrder.ByDateAdded(false))
        engine.events += EngineEvent.TrackStarted(1)
        engine.events += EngineEvent.NeedNext(1)
        player.pump()
        engine.events += EngineEvent.TrackStarted(2)
        engine.events += EngineEvent.NeedNext(2)
        player.pump()
        assertEquals(listOf(1L, 2L, 3L), engine.loads.map { it.token })
        engine.loads.forEach { assertFalse("token ${it.token}", it.edges.hasGrid) }
    }

    @Test
    fun beatmixSettingReachesEngine() = runTest {
        val off = FakeSettings(beatmix = false)
        val p = PartyPlayer(engine, access, queue, off, computeGainDb = { l, t -> t - l }, gainFor = { 1f })
        assertEquals(false, engine.beatmixAllowed)
        p.start(PlayOrder.ByDateAdded(false))
        engine.events += EngineEvent.TrackStarted(1)
        engine.events += EngineEvent.NeedNext(1)
        p.pump()
        p.setBeatmix(true)
        assertEquals(true, engine.beatmixAllowed)
        assertTrue(off.beatmix)
        // the preloaded next is re-planned with the new setting
        assertEquals(1, engine.cleared)
        assertEquals(listOf("now", "next", "next"), engine.loads.map { it.kind })
    }

    @Test
    fun needNextLoadsPeekWithTargetGain() = runTest {
        player.start(PlayOrder.ByDateAdded(false))
        engine.events += EngineEvent.TrackStarted(1)
        engine.events += EngineEvent.NeedNext(1)
        player.pump()
        val next = engine.loads.last()
        assertEquals("next", next.kind)
        assertEquals(2L, next.token)
        assertEquals(6.0, next.gainDb, 0.0)
    }

    @Test
    fun partyBoostUsesMinus10() = runTest {
        settings.partyBoost = true
        player.start(PlayOrder.ByDateAdded(false))
        assertEquals(10.0, engine.loads.single().gainDb, 0.0)
    }

    @Test
    fun missingAnalysisRunsJustInTime() = runTest {
        access.analyses.remove(2L)
        access.jit[2L] = analysis(2L, lufs = -8.0)
        player.start(PlayOrder.ByDateAdded(false))
        engine.events += EngineEvent.NeedNext(1)
        player.pump()
        assertEquals(listOf(2L), access.jitCalls)
        assertEquals(-6.0, engine.loads.last().gainDb, 0.0)
    }

    @Test
    fun undecodableNextIsDiscardedAndAnotherLoaded() = runTest {
        access.analyses.remove(2L)  // jit returns null -> undecodable
        player.start(PlayOrder.ByDateAdded(false))
        engine.events += EngineEvent.NeedNext(1)
        player.pump()
        assertEquals(3L, engine.loads.last().token)
    }

    @Test
    fun trackFailedAdvances() = runTest {
        player.start(PlayOrder.ByDateAdded(false))
        engine.events += EngineEvent.NeedNext(1)
        player.pump()
        engine.events += EngineEvent.TrackFailed(2)
        engine.events += EngineEvent.NeedNext(2)
        player.pump()
        assertEquals(3L, engine.loads.last().token)
        assertTrue(queue.upNext.none { it.id == 2L })
    }

    @Test
    fun trackStartedAdvancesQueue() = runTest {
        player.start(PlayOrder.ByDateAdded(false))
        engine.events += EngineEvent.NeedNext(1)
        player.pump()
        engine.events += EngineEvent.TrackStarted(2)
        player.pump()
        assertEquals(2L, queue.current?.id)
    }

    @Test
    fun queueChangeReplacesPreloadedNext() = runTest {
        player.start(PlayOrder.ByDateAdded(false))
        engine.events += EngineEvent.NeedNext(1)
        player.pump()
        queue.playNext(lib[6])
        player.pump()
        assertEquals(1, engine.cleared)
        assertEquals(7L, engine.loads.last().token)
    }

    @Test
    fun everySongFailingSaysHowManyAndWhy() = runTest {
        access.analyses.clear()  // nothing analysed and nothing decodes
        player.start(PlayOrder.ByDateAdded(false))
        assertEquals(PartyPlayer.State.STOPPED, player.state)
        assertEquals("Couldn't play 10 songs in a row. Last: S10 (.mp3): couldn't read or decode the file.", player.problem)
    }

    @Test
    fun unopenableSongsSayWhy() = runTest {
        access.unopenable += lib.map { it.id }
        player.start(PlayOrder.ByDateAdded(false))
        assertEquals("Couldn't play 10 songs in a row. Last: S10 (.mp3): couldn't open the file.", player.problem)
    }

    @Test
    fun noSongsToPlaySaysSo() = runTest {
        val empty = PartyPlayer(engine, access, PartyQueue({ emptyList() }, { emptyMap() }, Random(1)), settings,
            computeGainDb = { lufs, target -> target - lufs }, gainFor = { it.level / 100f })
        empty.start(PlayOrder.ShuffleLibrary)
        assertEquals("No songs to play.", empty.problem)
    }

    @Test
    fun aSongThatPlaysClearsTheProblem() = runTest {
        access.unopenable += 1L
        player.start(PlayOrder.ByDateAdded(false))
        assertEquals(2L, engine.loads.single().token)
        assertEquals(null, player.problem)
    }

    @Test
    fun unopenableFileIsDiscarded() = runTest {
        access.unopenable += 2L
        player.start(PlayOrder.ByDateAdded(false))
        engine.events += EngineEvent.NeedNext(1)
        player.pump()
        assertEquals(3L, engine.loads.last().token)
    }

    @Test
    fun volumeAppliesMasterGain() = runTest {
        player.setVolume(VolumeSettings(100, 40, null))
        assertEquals(0.4f, engine.lastMasterGain)
        assertEquals(40, settings.volume.level)
    }

    @Test
    fun queueEmptyStopsWhenNothingElseIsPlayable() = runTest {
        access.unopenable += (2L..10L)
        player.start(PlayOrder.ByDateAdded(false))
        engine.events += EngineEvent.QueueEmpty(0)
        player.pump()
        assertEquals(PartyPlayer.State.STOPPED, player.state)
    }

    @Test
    fun staleQueueEmptyIsIgnoredWhenNextAlreadyLoaded() = runTest {
        player.start(PlayOrder.ByDateAdded(false))
        engine.events += EngineEvent.NeedNext(1)
        player.pump()  // preloads 2
        // song 1 ended before the preload landed; the engine then started 2 straight away
        engine.events += EngineEvent.QueueEmpty(0)
        engine.events += EngineEvent.TrackStarted(2)
        engine.events += EngineEvent.NeedNext(2)
        player.pump()
        assertEquals(PartyPlayer.State.PLAYING, player.state)
        assertEquals(2L, queue.current?.id)
        assertEquals(3L, engine.loads.last().token)
    }

    @Test
    fun queueEmptyWithoutPreloadPlaysNextRightAway() = runTest {
        player.start(PlayOrder.ByDateAdded(false))
        engine.events += EngineEvent.QueueEmpty(0)
        player.pump()
        assertEquals(PartyPlayer.State.PLAYING, player.state)
        assertEquals(FakeEngine.Load("now", 2, 6.0, Edges(200.0, 0.5, 199.0, 190.0, false)), engine.loads.last())
    }

    @Test
    fun trackStartedFollowsWhatIsAudibleEvenIfQueueChanged() = runTest {
        player.start(PlayOrder.ByDateAdded(false))
        engine.events += EngineEvent.NeedNext(1)
        player.pump()  // preloads 2
        queue.playNext(lib[4])  // song 5 jumps the line, but 2 already started in the engine
        engine.events += EngineEvent.TrackStarted(2)
        player.pump()
        assertEquals(2L, queue.current?.id)
        assertEquals(5L, queue.upNext.first().id)
        assertTrue(queue.upNext.none { it.id == 2L })
    }

    @Test
    fun unpluggedSourceIsSkippedInOneGo() = runTest {
        access.unopenable += (2L..9L)
        access.goneSource += (2L..9L)
        player.start(PlayOrder.ByDateAdded(false))
        engine.events += EngineEvent.NeedNext(1)
        player.pump()
        assertEquals(10L, engine.loads.last().token)
        assertEquals(1, access.openCalls.count { it in 2L..9L })
    }

    @Test
    fun seekRestartsTheSongAtTheSpot() = runTest {
        player.start(PlayOrder.ByDateAdded(false))
        assertTrue(player.seek(90.0))
        // the edges stay as analysed: the next mix still counts its phrases from the song's real start
        assertEquals(FakeEngine.Load("now", 1, 6.0, Edges(200.0, 0.5, 199.0, 190.0, false), 90.0), engine.loads.last())
    }

    @Test
    fun seekPastTheEndStopsOneSecondShort() = runTest {
        player.start(PlayOrder.ByDateAdded(false))
        player.seek(500.0)
        assertEquals(198.0, engine.loads.last().startSec, 0.0)
    }

    @Test
    fun noSeekDuringAMix() = runTest {
        player.start(PlayOrder.ByDateAdded(false))
        engine.mixing = true
        assertFalse(player.canSeek())
        assertFalse(player.seek(30.0))
        assertEquals(1, engine.loads.size)
    }

    @Test
    fun noSeekInLastCall() = runTest {
        player.start(PlayOrder.ByDateAdded(false))
        player.lastCall = true
        assertFalse(player.seek(30.0))
        assertEquals(1, engine.loads.size)
    }

    @Test
    fun seekReloadsTheNextSong() = runTest {
        player.start(PlayOrder.ByDateAdded(false))
        engine.events += EngineEvent.NeedNext(1)
        player.pump()
        player.seek(60.0)
        engine.events += EngineEvent.NeedNext(1)
        player.pump()
        assertEquals(FakeEngine.Load("next", 2, 6.0, Edges(200.0, 0.5, 199.0, 190.0, false)), engine.loads.last())
    }

    @Test
    fun durationComesFromTheAnalysis() = runTest {
        access.analyses[1] = analysis(1).copy(durationSec = 215.0)  // the tag says 200 s
        player.start(PlayOrder.ByDateAdded(false))
        assertEquals(215.0, player.currentDurationSec!!, 0.0)
    }

    @Test
    fun aJumpWhilePausedStaysPaused() = runTest {
        player.start(PlayOrder.ByDateAdded(false))
        player.pause()
        assertTrue(player.seek(30.0))
        assertEquals(PartyPlayer.State.PAUSED, player.state)
        assertTrue(engine.paused)
        assertEquals(30.0, engine.loads.last().startSec, 0.0)
    }

    @Test
    fun stopDropsTheOldSongSoStartCantReplayIt() = runTest {  // its last 0.3 s used to bleed into the new party
        player.start(PlayOrder.ByDateAdded(false))
        player.stop()
        assertEquals(1, engine.drops)
    }

    @Test
    fun nextStaysLockedWhileAJumpReloadsIt() = runTest {  // the engine drops its next song on a jump; 9 s left is too close
        player.start(PlayOrder.ByDateAdded(false))
        engine.position = 190.0
        engine.nextAt = -1.0
        assertTrue(player.nextLocked())
    }

    @Test
    fun switchingPlayOrderNearTheMixKeepsTheNextSong() = runTest {
        lockedParty()
        player.switchOrder(PlayOrder.ByDateAdded(true))
        assertEquals(listOf(2L, 10L, 9L), queue.upNext.take(3).map { it.id })
    }

    @Test
    fun editsFollowTheSongWhenTheListShifts() = runTest {  // a song change between seeing the row and tapping it
        player.start(PlayOrder.ByDateAdded(false))
        engine.events += EngineEvent.NeedNext(1)
        player.pump()
        engine.events += EngineEvent.TrackStarted(2)
        player.pump()  // up next is now 3, 4, 5...
        assertTrue(player.remove(5))
        assertTrue(player.move(4, 1))
        assertEquals(listOf(3L, 6L, 4L), queue.upNext.take(3).map { it.id })
    }

    @Test
    fun aSongChangeDuringASeekCancelsIt() = runTest {
        player.start(PlayOrder.ByDateAdded(false))
        engine.events += EngineEvent.NeedNext(1)
        player.pump()
        access.onOpen = {  // the next song starts while the seek is opening the file
            access.onOpen = {}
            engine.events += EngineEvent.TrackStarted(2)
            player.pump()
        }
        assertFalse(player.seek(60.0))
        assertEquals(2L, queue.current!!.id)
        assertEquals("next", engine.loads.last().kind)
        assertEquals(listOf(7), access.closed)
    }

    @Test
    fun aSecondStartWhileStartingIsIgnored() = runTest {  // a double tap on Start the party
        access.analyses.clear()
        lib.forEach { access.jit[it.id] = analysis(it.id) }
        access.jitDelayMs = 100
        val a = launch { player.start(PlayOrder.ShuffleLibrary) }
        val b = launch { player.start(PlayOrder.ShuffleLibrary) }
        a.join(); b.join()
        assertEquals(queue.current!!.id, engine.loads.single().token)
    }

    // Order by date: playing 1, up next 2..10. At 100 s, a mix planned at 115 s is 15 s away.
    private suspend fun lockedParty(locked: Boolean = true): PartyPlayer {
        player.start(PlayOrder.ByDateAdded(false))
        engine.position = 100.0
        engine.nextAt = if (locked) 115.0 else 116.0
        return player
    }

    @Test
    fun nextLocksFifteenSecondsBeforeTheMix() = runTest {
        lockedParty(locked = false)
        assertFalse(player.nextLocked())
        engine.nextAt = 115.0
        assertTrue(player.nextLocked())
        engine.nextAt = -1.0
        assertFalse(player.nextLocked())
        player.lastCall = true
        assertTrue(player.nextLocked())
    }

    @Test
    fun replacingTheNextSongIsRefusedNearTheMix() = runTest {
        lockedParty()
        assertFalse(player.replace(2, lib[9]))
        assertEquals(listOf(2L, 10L, 3L), queue.upNext.take(3).map { it.id })  // the pick plays right after instead
        assertTrue(player.replace(4, lib[8]))
        assertEquals(listOf(2L, 10L, 3L, 9L, 5L), queue.upNext.take(5).map { it.id })
    }

    @Test
    fun movingIntoTheNextSlotIsRefusedNearTheMix() = runTest {
        lockedParty()
        assertFalse(player.move(3, -1))  // song 3 up into the next slot
        assertFalse(player.remove(2))  // the next song
        assertEquals(2L, queue.peekNext()?.id)
        assertTrue(player.move(4, -1))
        assertEquals(listOf(2L, 4L, 3L), queue.upNext.take(3).map { it.id })
    }

    @Test
    fun addingNearTheMixQueuesAfterTheNextSong() = runTest {
        lockedParty()
        player.playNext(lib[9])
        assertEquals(listOf(2L, 10L, 3L), queue.upNext.take(3).map { it.id })
    }

    @Test
    fun addingNearTheMixKeepsTheKeepGoingPickNext() = runTest {
        val q = PartyQueue({ lib }, { mapOf(1L to listOf(3L)) }, Random(1))
        val p = PartyPlayer(engine, access, q, settings, computeGainDb = { l, t -> t - l }, gainFor = { 1f })
        p.start(PlayOrder.ShufflePlaylist(1))
        val pick = q.peekNext()!!
        engine.position = 100.0
        engine.nextAt = 110.0
        val add = lib.first { it.id != pick.id && it.id != 3L }
        p.playNext(add)
        assertEquals(listOf(pick.id, add.id), q.upNext.map { it.id })
    }

    @Test
    fun unlockedAddPlaysNext() = runTest {
        lockedParty(locked = false)
        player.playNext(lib[9])
        assertEquals(10L, queue.peekNext()?.id)
    }

    @Test
    fun lockedNextSongCantBePulledOutByADuplicate() = runTest {
        lockedParty()
        assertFalse(player.replace(4, lib[1]))  // song 2 is the locked next song
        player.playNext(lib[1])
        assertEquals(listOf(2L, 3L, 4L, 5L), queue.upNext.take(4).map { it.id })
    }

    @Test
    fun replacingASongThatAlreadyStartedPlaysThePickNext() = runTest {  // the song changed while the library was open
        player.start(PlayOrder.ByDateAdded(false))
        assertFalse(player.replace(1, lib[9]))
        assertEquals(10L, queue.peekNext()?.id)
    }

    @Test
    fun stopWhileASkipIsLoadingStaysStopped() = runTest {
        player.start(PlayOrder.ByDateAdded(false))  // nothing preloaded: Skip opens song 2 itself
        access.onOpen = { access.onOpen = {}; player.stop() }
        player.skip()
        assertEquals(PartyPlayer.State.STOPPED, player.state)
        assertTrue(engine.paused)
        assertEquals(1, engine.loads.size)
        assertEquals(listOf(7), access.closed)
    }

    @Test
    fun aJumpsOwnBlendDoesNotBlockTheNextJump() = runTest {
        player.start(PlayOrder.ByDateAdded(false))
        engine.events += EngineEvent.NeedNext(1)
        player.pump()
        assertTrue(player.seek(60.0))
        engine.mixing = true  // the seek's 0.3 s blend
        engine.position = 60.1
        assertTrue(player.canSeek())
        engine.position = 61.0  // much later: a real mix
        assertFalse(player.canSeek())
        engine.events += EngineEvent.NeedNext(1)  // the seek reloads song 2
        player.pump()
        engine.events += EngineEvent.TrackStarted(2)
        player.pump()
        engine.position = 1.0  // the new song's start, the old one still fading out
        assertFalse(player.canSeek())
    }
}
