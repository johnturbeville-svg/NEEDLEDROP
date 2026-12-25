package com.needledrop.playback

import com.needledrop.domain.PartyQueue
import com.needledrop.domain.PlayOrder
import com.needledrop.domain.SongFix
import com.needledrop.domain.Track
import com.needledrop.domain.engine.DeckStatus
import com.needledrop.domain.engine.DjApi
import com.needledrop.domain.engine.DjStatus
import com.needledrop.domain.engine.Edges
import com.needledrop.domain.engine.EngineEvent
import com.needledrop.library.AnalysisEntity
import com.needledrop.library.MusicAnalysisEntity
import com.needledrop.library.TrackOverrideEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class FakeDjEngine : DjApi {
    data class Load(val deck: Int, val token: Long, val startSec: Double, val edges: Edges)
    val loads = mutableListOf<Load>()
    var entered = 0
    var exited = 0
    var status = DjStatus(DjStatus.DJ, List(2) { deck(-1) })
    override fun enterDj() { entered++ }
    override fun exitDj() { exited++ }
    override fun djLoad(deck: Int, fd: Int, ext: String, gainDb: Double, edges: Edges, token: Long, startSec: Double) =
        true.also { loads += Load(deck, token, startSec, edges) }
    override fun djPlay(deck: Int, on: Boolean) {}
    val faders = mutableListOf<Pair<Int, Float>>()
    override fun djSetFader(deck: Int, level: Float) { faders += deck to level }
    override fun djSetCrossfader(x: Float) {}
    override fun djSetEq(deck: Int, low: Float, mid: Float, high: Float) {}
    override fun djSetPitch(deck: Int, ratio: Double) {}
    override fun djBend(deck: Int, dir: Int) {}
    override fun djSetKeyLock(deck: Int, on: Boolean) {}
    val loops = mutableListOf<Pair<Int, Int>>()
    override fun djSetLoop(deck: Int, beats: Int) { loops += deck to beats }
    override fun djSync(deck: Int) {}
    val grids = mutableMapOf<Int, Pair<SongFix.Grid, Double>>()  // deck -> grid, steadiness
    override fun djSetGrid(deck: Int, bpm: Double, firstBeatSec: Double, downbeatPhase: Int, steadiness: Double) {
        grids[deck] = SongFix.Grid(bpm, firstBeatSec, downbeatPhase) to steadiness
    }
    override fun djStatus() = status
    override fun startRecording() {}
    override fun stopRecording() {}
    override fun recordedFrames(maxFrames: Int) = FloatArray(0)
    override fun recordDroppedFrames() = 0L
}

fun deck(token: Long, pos: Double = 0.0, playing: Boolean = false, live: Boolean = false, gain: Double = 0.0, loop: Int = 0) =
    DeckStatus(token, pos, 1.0, gain, playing, live, live, true, loop)

class DjSessionTest {
    private val lib = (1L..10L).map { Track(it, "u$it", "S$it", "A", "Al", 1980, "Rock", 200_000, it, true) }
    private val queue = PartyQueue({ lib }, { emptyMap() }, Random(1))
    private val engine = FakeDjEngine()
    private val access = FakeAccess().apply { lib.forEach { analyses[it.id] = analysis(it.id) } }  // lead 0.5, end 199
    private var now = 0L
    private var exitedWith: Long? = null
    private val dj = DjSession(engine, access, queue, FakeSettings(), latencyMs = { 150 }, nowMs = { now },
        computeGainDb = { lufs, target -> target - lufs }, onExit = { exitedWith = it })

    /** Party playing song 1 (next 2), DJ Mode entered with it on deck A. */
    private suspend fun entered() {
        queue.start(PlayOrder.ByDateAdded(false))
        dj.enter()
        engine.status = DjStatus(DjStatus.DJ, listOf(deck(1, 10.0, playing = true, live = true, gain = 1.0), deck(-1)))
        dj.pump(listOf(EngineEvent.DjEntered(1)))
    }

    /** Song 2 on deck B with an analysed grid (100 BPM, first beat 0.2, downbeat phase 1, steadiness 0.8). */
    private suspend fun gridOnB() {
        access.music[2] = MusicAnalysisEntity(2, failed = false, bpm = 100.0, firstBeatSec = 0.2, steadiness = 0.8, downbeatPhase = 1)
        entered()
        engine.status = DjStatus(DjStatus.DJ, listOf(deck(1, 10.0, playing = true, live = true, gain = 1.0), deck(2, 10.55, playing = true)))
        dj.pump(emptyList())
    }

    @Test
    fun fixDoubleWritesOverrideAndUpdatesDeck() = runTest {
        gridOnB()
        dj.fixDouble(1)
        val o = access.overrides[2]!!
        assertTrue(o.gridFixed)
        assertEquals(200.0, o.bpm!!, 1e-9)
        assertEquals(SongFix.Grid(200.0, 0.2, 2) to 1.0, engine.grids[1])
        assertEquals(200.0, dj.state.value.decks[1].music!!.bpm, 1e-9)
    }

    @Test
    fun fixThisIsTheOneUsesHeardPosition() = runTest {
        gridOnB()  // the session last saw deck B at 10.55 s; the tap captured a fresher position
        dj.fixThisIsTheOne(1, token = 2, heardSec = 10.5)
        val (g, steadiness) = engine.grids[1]!!
        assertEquals(100.0, g.bpm, 1e-9)
        assertEquals(0.3, g.firstBeatSec, 1e-9)  // 10.5 - 17 beats of 0.6 s
        assertEquals(1, g.downbeatPhase)  // beat 17 from the first is the one
        assertEquals(1.0, steadiness, 0.0)
        assertTrue(access.overrides[2]!!.gridFixed)
    }

    @Test
    fun fixCueHereSnapsToBeat() = runTest {
        gridOnB()  // beats every 0.6 s from 0.2 -> 10.4 is a beat
        dj.fixCueHere(1, token = 2, heardSec = 10.47)  // nearest beat 10.4
        assertEquals(10.4, access.overrides[2]!!.cueSec!!, 1e-9)
        assertEquals(10.4, dj.state.value.decks[1].cueSec, 1e-9)
        assertTrue(engine.grids.isEmpty())
    }

    @Test
    fun fixKeyDoesNotTouchGrid() = runTest {
        gridOnB()
        dj.fixKey(1, 4, false)
        val o = access.overrides[2]!!
        assertEquals(4, o.keyTonic)
        assertEquals(false, o.keyMinor)
        assertFalse(o.gridFixed)
        assertTrue(engine.grids.isEmpty())
        assertEquals(4, dj.state.value.decks[1].music!!.keyTonic)
    }

    @Test
    fun fixResetClearsOverride() = runTest {
        gridOnB()
        dj.fixDouble(1)
        dj.fixCueHere(1, token = 2, heardSec = 10.4)
        dj.fixReset(1)
        assertNull(access.overrides[2])
        assertEquals(SongFix.Grid(100.0, 0.2, 1) to 0.8, engine.grids[1])
        assertEquals(100.0, dj.state.value.decks[1].music!!.bpm, 1e-9)
    }

    @Test
    fun tappedTempoWithoutAGridAnchorsOnTheHeardBeat() = runTest {
        entered()
        engine.status = DjStatus(DjStatus.DJ, listOf(deck(1, 10.0, playing = true, live = true, gain = 1.0), deck(2, 10.55, playing = true)))
        dj.pump(emptyList())
        dj.fixBpm(1, 120.0, token = 2, heardSec = 10.4)
        val (g, steadiness) = engine.grids[1]!!
        assertEquals(120.0, g.bpm, 1e-9)
        assertEquals(0.4, g.firstBeatSec, 1e-9)
        assertEquals(-1, g.downbeatPhase)
        assertEquals(1.0, steadiness, 0.0)
    }

    @Test
    fun aFixForASongNoLongerOnTheDeckIsDropped() = runTest {
        gridOnB()
        dj.fixThisIsTheOne(1, token = 7, heardSec = 10.5)  // tapped on song 7, which was replaced before the fix ran
        dj.fixCueHere(1, token = 7, heardSec = 10.5)
        assertNull(access.overrides[2])
        assertTrue(engine.grids.isEmpty())
    }

    @Test
    fun heardPositionIsTheEnginePositionLessTheSpeakerDelay() =
        assertEquals(10.3, DjSession.heardSec(deck(2, 10.55, playing = true), latencyMs = 250), 1e-9)

    @Test
    fun cueOverrideWinsOnLoad() = runTest {
        access.overrides[2] = TrackOverrideEntity(2, cueSec = 12.0)
        entered()  // loads song 2 on deck B
        assertEquals(12.0 + 0.15, engine.loads.single().startSec, 1e-9)
        assertEquals(12.0, dj.state.value.decks[1].cueSec, 1e-9)
    }

    @Test
    fun cancellingLastCallBringsTheFadedDeckBack() = runTest {
        for (cancelAt in listOf(16_000L, 40_000L)) {  // mid-fade, and after the deck has faded right out
            entered()
            engine.status = DjStatus(DjStatus.DJ, listOf(deck(1, 10.0, playing = true, live = true, gain = 1.0), deck(2, playing = true)))
            dj.pump(emptyList())
            now = 1_000
            dj.lastCall(fadeOthers = true, faders = listOf(1f, 0.8f))
            for (t in 2_000L..cancelAt step 1_000) { now = t; dj.pump(emptyList()) }
            dj.cancelLastCall(faders = listOf(1f, 0.8f))
            assertEquals(1 to 0.8f, engine.faders.last())
            now += 1_000
            dj.pump(emptyList())
            assertEquals(1 to 0.8f, engine.faders.last())  // the ramp stays stopped
            dj.pump(listOf(EngineEvent.DjExited(1)))
        }
    }

    @Test
    fun lastCallLocksAndReleasesLoops() = runTest {
        entered()  // A live (song 1), B loaded with song 2
        engine.status = DjStatus(DjStatus.DJ, listOf(deck(1, 10.0, playing = true, live = true, gain = 1.0, loop = 4), deck(2)))
        dj.pump(emptyList())
        now = 1_000
        dj.lastCall(fadeOthers = true, faders = listOf(1f, 0.8f))
        assertEquals(listOf(0 to 0, 1 to 0), engine.loops)
        assertTrue(dj.state.value.lastCall)
        assertFalse(dj.loadFromLibrary(1, lib[5]))
        // half way through the 30 s fade, the other deck is at half its fader
        now = 16_000
        dj.pump(emptyList())
        assertEquals(1 to 0.4f, engine.faders.last())
        // the live song nearly over and the other deck silent: the safety net would count down; last call keeps it quiet
        engine.status = DjStatus(DjStatus.DJ, listOf(deck(1, 195.0, playing = true, live = true, gain = 1.0), deck(2)))
        for (t in 31_000L..60_000L step 1_000) { now = t; dj.pump(emptyList()) }
        assertEquals(1 to 0f, engine.faders.last())
        assertEquals(null, dj.state.value.countdownSec)
        assertEquals(0, engine.exited)
        // the live song ends: its deck stays empty
        val loads = engine.loads.size
        engine.status = DjStatus(DjStatus.DJ, listOf(deck(-1), deck(2)))
        dj.pump(listOf(EngineEvent.DeckDone(1)))
        assertEquals(loads, engine.loads.size)
        dj.cancelLastCall()
        assertFalse(dj.state.value.lastCall)
        assertTrue(dj.loadFromLibrary(1, lib[5]))
    }

    @Test
    fun liveRemainingIgnoresTheLoopLastCallReleases() = runTest {
        entered()
        engine.status = DjStatus(DjStatus.DJ, listOf(deck(1, 150.0, playing = true, live = true, gain = 1.0, loop = 8), deck(2)))
        dj.pump(emptyList())
        assertEquals(49.0, dj.liveRemainingSec()!!, 1e-9)  // end of audio 199
    }

    @Test
    fun abandonDoesNotResumeParty() = runTest {
        entered()
        dj.abandon()
        assertEquals(1, engine.exited)
        dj.pump(listOf(EngineEvent.DjExited(1)))
        assertFalse(dj.active)
        assertEquals(null, exitedWith)
    }

    @Test
    fun enterLoadsNextOnDeckB() = runTest {
        entered()
        assertEquals(1, engine.entered)
        val l = engine.loads.single()
        assertEquals(1, l.deck)
        assertEquals(2L, l.token)
        assertEquals(0.5 + 0.15, l.startSec, 1e-9)
        assertEquals(1L, dj.state.value.decks[0].track?.id)
        assertEquals(2L, dj.state.value.decks[1].track?.id)
    }

    @Test
    fun autoLoadNeverReplacesAPlayingDeck() = runTest {
        queue.start(PlayOrder.ByDateAdded(false))
        dj.enter()
        // the handoff landed after this pump's events were polled: deck A plays song 1, DjEntered comes next time
        engine.status = DjStatus(DjStatus.DJ, listOf(deck(1, 10.0, playing = true, live = true, gain = 1.0), deck(-1)))
        dj.pump(emptyList())
        assertTrue(engine.loads.none { it.deck == 0 })
        assertEquals(2L, engine.loads.single().token)
    }

    @Test
    fun cueIsFirstConfidentDownbeat() {
        val a = AnalysisEntity(1, failed = false, leadingSilenceSec = 1.0, endOfAudioSec = 100.0)
        fun m(phase: Int) = MusicAnalysisEntity(1, failed = false, bpm = 120.0, firstBeatSec = 0.2, steadiness = 0.9, downbeatPhase = phase)
        assertEquals(1.7, DjSession.cueSec(a, m(3)), 1e-9)
        assertEquals(1.2, DjSession.cueSec(a, m(-1)), 1e-9)
        assertEquals(1.0, DjSession.cueSec(a, null), 1e-9)
    }

    @Test
    fun deckDoneAdvancesQueueAndReloads() = runTest {
        entered()
        engine.status = DjStatus(DjStatus.DJ, listOf(deck(-1), deck(2, 30.0, playing = true, live = true, gain = 1.0)))
        dj.pump(listOf(EngineEvent.DeckDone(1)))
        assertEquals(2L, queue.current?.id)
        assertEquals(FakeDjEngine.Load(0, 3, 0.65, engine.loads.last().edges), engine.loads.last())
    }

    @Test
    fun libraryPickReplacesIdleDeck() = runTest {
        entered()
        assertTrue(dj.loadFromLibrary(1, lib[6]))
        assertEquals(7L, queue.upNext.first().id)
        assertEquals(2L, queue.upNext[1].id)
        assertEquals(7L, engine.loads.last().token)
        assertEquals(1, engine.loads.last().deck)
        engine.status = DjStatus(DjStatus.DJ, listOf(deck(1, 12.0, playing = true, live = true, gain = 1.0), deck(7, 1.0, playing = true)))
        dj.pump(emptyList())
        assertFalse(dj.loadFromLibrary(1, lib[7]))
        assertEquals(7L, engine.loads.last().token)
    }

    @Test
    fun libraryPickWaitsForAutoLoad() = runTest {
        entered()
        val gate = CompletableDeferred<FloatArray?>()
        var first = true
        access.zoom = { if (first) { first = false; gate.await() } else null }
        engine.status = DjStatus(DjStatus.DJ, listOf(deck(-1), deck(2, 30.0, playing = true, live = true, gain = 1.0)))
        launch { dj.pump(listOf(EngineEvent.DeckDone(1))) }  // auto-loads deck A, held at its waveform
        advanceUntilIdle()
        launch { dj.loadFromLibrary(0, lib[6]) }
        advanceUntilIdle()
        gate.complete(null)
        advanceUntilIdle()
        assertEquals(engine.loads.last { it.deck == 0 }.token, dj.state.value.decks[0].track?.id)
    }

    @Test
    fun unreadableAutoLoadIsSkipped() = runTest {
        access.unopenable += 2L
        entered()
        assertEquals(3L, engine.loads.single().token)
        assertTrue(queue.upNext.none { it.id == 2L })
    }

    @Test
    fun gridlessTrackLoadsWithoutGrid() = runTest {
        entered()
        val b = dj.state.value.decks[1]
        assertNull(b.music)
        assertEquals(0.5, b.cueSec, 1e-9)
        assertFalse(engine.loads.single().edges.hasGrid)
    }

    @Test
    fun countdownThenAuto() = runTest {
        entered()
        engine.status = DjStatus(DjStatus.DJ, listOf(deck(1, 199.0 - 35, playing = true, live = true, gain = 1.0), deck(2)))
        dj.pump(emptyList())
        assertEquals(15, dj.state.value.countdownSec)
        engine.status = DjStatus(DjStatus.DJ, listOf(deck(1, 199.0 - 20, playing = true, live = true, gain = 1.0), deck(2)))
        dj.pump(emptyList())
        assertEquals(1, engine.exited)
    }

    @Test
    fun touchCancelsCountdown() = runTest {
        entered()
        engine.status = DjStatus(DjStatus.DJ, listOf(deck(1, 199.0 - 35, playing = true, live = true, gain = 1.0), deck(2)))
        dj.pump(emptyList())
        dj.touch()
        assertNull(dj.state.value.countdownSec)
        engine.status = DjStatus(DjStatus.DJ, listOf(deck(1, 199.0 - 30, playing = true, live = true, gain = 1.0), deck(2)))
        dj.pump(emptyList())
        assertNull(dj.state.value.countdownSec)
        assertEquals(0, engine.exited)
        engine.status = DjStatus(DjStatus.DJ, listOf(deck(1, 199.0 - 9, playing = true, live = true, gain = 1.0), deck(2)))
        dj.pump(emptyList())
        assertEquals(1, engine.exited)
    }

    @Test
    fun exitMakesLiveDeckCurrent() = runTest {
        entered()
        engine.status = DjStatus(DjStatus.DJ, listOf(deck(1, 50.0, playing = true, gain = 0.1), deck(2, 20.0, playing = true, live = true, gain = 1.0)))
        dj.exit()
        assertEquals(2L, queue.current?.id)
        assertEquals(1, engine.exited)
        dj.pump(listOf(EngineEvent.DjExited(2)))
        assertFalse(dj.active)
        assertEquals(2L, exitedWith)
    }
}
