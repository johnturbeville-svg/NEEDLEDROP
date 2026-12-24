package com.needledrop.playback

import com.needledrop.domain.LastCall
import com.needledrop.domain.LatencyCalibrator
import com.needledrop.domain.PartyQueue
import com.needledrop.domain.SafetyNet
import com.needledrop.domain.SongFix
import com.needledrop.domain.Track
import com.needledrop.domain.engine.DeckStatus
import com.needledrop.domain.engine.DjApi
import com.needledrop.domain.engine.DjStatus
import com.needledrop.domain.engine.EngineEvent
import com.needledrop.engine.NativeEngine
import com.needledrop.library.AnalysisEntity
import com.needledrop.library.MusicAnalysisEntity
import com.needledrop.library.TrackOverrideEntity
import kotlin.math.ceil
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class DeckUi(val track: Track?, val status: DeckStatus, val music: MusicAnalysisEntity?, val waveform: FloatArray?,
                  val cueSec: Double)

/** What the DJ screen can do (PartyController); an interface so the screen can be tested. */
interface DjControls {
    fun djPlay(deck: Int, on: Boolean)
    fun djBackToStart(deck: Int)
    fun djSync(deck: Int)
    fun djPitch(deck: Int, ratio: Double)
    fun djPitchRange(deck: Int, percent: Int)
    fun djBend(deck: Int, dir: Int)
    fun djKeyLock(deck: Int, on: Boolean)
    fun djLoop(deck: Int, beats: Int)
    fun djEq(deck: Int, band: Int, value: Float)
    fun djFader(deck: Int, level: Float)
    fun djCrossfader(x: Float)
    // Fix sheet: the DJ corrects the song's analysis (saved for every later play).
    fun djFixHalve(deck: Int)
    fun djFixDouble(deck: Int)
    fun djFixBpm(deck: Int, bpm: Double)
    fun djFixOne(deck: Int)
    fun djFixKey(deck: Int, tonic: Int, minor: Boolean)
    fun djFixCue(deck: Int)
    fun djFixReset(deck: Int)
    fun toggleRecording()
    fun togglePause()
}

/** Mixer positions as last set from the screen; the engine resets them on entry (A up, B down, crossfader at A, EQ flat). */
data class DjMix(
    val fader: List<Float> = listOf(1f, 0f),
    val xfader: Float = 0f,
    val eq: List<List<Float>> = List(2) { listOf(1f, 1f, 1f) },  // low, mid, high: 0 = kill, 1 = flat, 2 = +6 dB
    val pitchRange: List<Int> = listOf(8, 8),
    val keyLock: List<Boolean> = listOf(true, true),
)

data class DjUiState(
    val mode: Int = DjStatus.PARTY,
    val decks: List<DeckUi> = emptyList(),
    val countdownSec: Int? = null,
    val recording: Boolean = false,
    val recordingSec: Int = 0,
    val recordingGap: Boolean = false,
    /** The last recording hit an error and stopped by itself (what it had is kept). */
    val recordingError: Boolean = false,
    val mix: DjMix = DjMix(),
    /** Last call: play and load are locked. */
    val lastCall: Boolean = false,
)

/**
 * DJ Mode glue: keeps both decks loaded from the party queue (or the library), keeps queue.current on the live
 * deck's song, and runs the safety net. While [active], call [pump] with the engine's events every ~50 ms.
 * [onExit] runs when the engine has handed the party back (token of the song it carries on with, or -1).
 */
class DjSession(
    private val engine: DjApi,
    private val access: TrackAccess,
    private val queue: PartyQueue,
    private val settings: SettingsStore,
    private val latencyMs: () -> Int,
    private val nowMs: () -> Long,
    private val computeGainDb: (Double, Double) -> Double = NativeEngine::computeGainDb,
    private val onExit: suspend (liveToken: Long) -> Unit = {},
) {
    private class Slot(val track: Track, val analysis: AnalysisEntity, val music: MusicAnalysisEntity?,
                       val waveform: FloatArray?, val cueSec: Double)

    private val _state = MutableStateFlow(DjUiState())
    val state: StateFlow<DjUiState> = _state

    /** From [enter] until the engine reports DJ Mode over. */
    var active = false
        private set
    private var exiting = false
    private val slots = arrayOfNulls<Slot>(2)
    private var status = DjStatus(DjStatus.PARTY, List(2) { EMPTY })
    private var net = SafetyNet()
    // Loads suspend (analysis, file, waveform); one operation at a time so a library pick can't race an auto-load.
    private val lock = Mutex()
    private var lastCallOn = false
    private var abandoning = false
    private var fadeDeck = -1  // ramping now
    private var fadedDeck = -1  // chosen at last call, kept after the ramp ends so cancel can bring it back
    private var fadeFrom = 1f
    private var fadeStartMs = 0L

    val lastCallLocked: Boolean get() = lastCallOn

    suspend fun enter() = lock.withLock {
        if (active) return@withLock
        active = true
        exiting = false
        abandoning = false
        lastCallOn = false
        fadeDeck = -1
        fadedDeck = -1
        net = SafetyNet()
        slots.fill(null)
        status = DjStatus(DjStatus.ENTERING, List(2) { EMPTY })
        engine.enterDj()
        publish(null)
    }

    /** Auto: the live deck's song becomes the queue's current, then the engine hands it to the party. */
    suspend fun exit() = lock.withLock { exitLocked() }

    private fun exitLocked() {
        if (!active || exiting) return
        exiting = true
        val live = engine.djStatus().decks.indexOfFirst { it.live }
        if (live >= 0) slots[live]?.track?.let(::makeCurrent)
        engine.exitDj()
    }

    suspend fun pump(events: List<EngineEvent>) = lock.withLock {
        for (ev in events) when (ev) {
            is EngineEvent.DjEntered -> lookup(ev.token)?.let { slots[0] = slotFor(it) }  // already playing
            is EngineEvent.DeckDone -> {
                clear(ev.token)
                if (ev.token == queue.current?.id) queue.advance() else queue.discard(ev.token)
            }
            is EngineEvent.TrackFailed -> {
                clear(ev.token)
                queue.discard(ev.token)
            }
            is EngineEvent.TrackStarted -> lookup(ev.token)?.let(::makeCurrent)  // an auto-mix ending before the handoff
            is EngineEvent.DjExited -> {
                active = false
                exiting = false
                slots.fill(null)
                lastCallOn = false
                fadeDeck = -1
                fadedDeck = -1
                if (abandoning) abandoning = false else onExit(ev.token)
            }
            is EngineEvent.NeedNext, is EngineEvent.QueueEmpty -> Unit  // the party's, after DjExited
        }
        if (!active) {
            _state.value = DjUiState()
            return@withLock
        }
        status = engine.djStatus()
        val djing = status.mode == DjStatus.DJ && !exiting
        // the engine's token, not the slot, says a deck is empty: a handoff can land between the event poll and
        // the status read, leaving deck A playing with no slot yet
        if (djing && !lastCallOn) for (d in 0..1) if (slots[d] == null && status.decks[d].token < 0) autoLoad(d)
        if (fadeDeck >= 0) {
            val k = (1f - (nowMs() - fadeStartMs) / (LastCall.FADE_SEC * 1000).toFloat()).coerceIn(0f, 1f)
            engine.djSetFader(fadeDeck, fadeFrom * k)
            if (k == 0f) fadeDeck = -1
        }
        val action = if (djing && !lastCallOn) net.update(nowMs(), remainingSec(ignoreLoop = false), otherAudible()) else SafetyNet.Action.None
        if (action == SafetyNet.Action.Auto) exitLocked()
        publish((action as? SafetyNet.Action.Countdown)?.sec)
    }

    /** Plays [track] next and loads it onto [deck]; refused while that deck plays. */
    suspend fun loadFromLibrary(deck: Int, track: Track): Boolean = lock.withLock {
        if (!active || exiting || lastCallOn || deck !in 0..1 || status.decks[deck].playing) return@withLock false
        queue.playNext(track)
        load(deck, track).also { publish(_state.value.countdownSec) }
    }

    /** Reloads a stopped deck's song at its cue point. */
    suspend fun backToStart(deck: Int) = lock.withLock {
        val slot = slots.getOrNull(deck) ?: return@withLock
        if (!exiting && !lastCallOn && !status.decks[deck].playing) load(deck, slot.track)
    }

    /**
     * Last call wins: loops release, play and load lock, no auto-load or safety net, and with [fadeOthers] the deck
     * that is not live fades from its fader level ([faders]) to silence over 30 s.
     */
    suspend fun lastCall(fadeOthers: Boolean, faders: List<Float> = listOf(1f, 1f)) = lock.withLock {
        if (!active || lastCallOn) return@withLock
        lastCallOn = true
        for (d in 0..1) engine.djSetLoop(d, 0)
        val live = status.decks.indexOfFirst { it.live }
        if (fadeOthers && live >= 0) {
            fadeDeck = 1 - live
            fadedDeck = fadeDeck
            fadeFrom = faders.getOrElse(fadeDeck) { 1f }
            fadeStartMs = nowMs()
        }
        publish(null)
    }

    /** Unlocks, and the deck last call faded goes back to its fader level ([faders], as set on screen). */
    suspend fun cancelLastCall(faders: List<Float> = listOf(1f, 1f)) = lock.withLock {
        lastCallOn = false
        fadeDeck = -1
        if (fadedDeck >= 0) engine.djSetFader(fadedDeck, faders.getOrElse(fadedDeck) { 1f })
        fadedDeck = -1
        publish(_state.value.countdownSec)
    }

    /** Ends DJ Mode for last call: the engine hands back (DjExited) but the party is not resumed. */
    suspend fun abandon() = lock.withLock {
        if (!active) return@withLock
        abandoning = true
        exitLocked()
    }

    // ---- Fix sheet: each saves the override, re-reads the merged music into the deck, and moves its beats ----
    // Fixes that line up with the ear take the song (token) and heard position captured at the tap ([heardSec]):
    // this session's status is up to 50 ms old and the fix may wait behind a load; a replaced song drops the fix.

    suspend fun fixHalve(d: Int) = fixGrid(d, null) { g -> g?.let(SongFix::halve) }
    suspend fun fixDouble(d: Int) = fixGrid(d, null) { g -> g?.let(SongFix::double) }
    /** Tapped tempo: keeps the grid's beats; with no grid, the beat heard at the tap anchors it. */
    suspend fun fixBpm(d: Int, bpm: Double, token: Long, heardSec: Double) = fixGrid(d, token) { g ->
        g?.copy(bpm = bpm) ?: SongFix.thisIsTheOne(bpm, heardSec).copy(downbeatPhase = -1)
    }
    suspend fun fixThisIsTheOne(d: Int, token: Long, heardSec: Double) =
        fixGrid(d, token) { g -> g?.let { SongFix.thisIsTheOne(it.bpm, heardSec) } }

    suspend fun fixKey(d: Int, tonic: Int, minor: Boolean) = fix(d, null) { o, _ -> o.copy(keyTonic = tonic, keyMinor = minor) }

    suspend fun fixCueHere(d: Int, token: Long, heardSec: Double) =
        fix(d, token) { o, s -> o.copy(cueSec = SongFix.snapCue(heardSec, grid(s.music))) }

    suspend fun fixReset(d: Int) = lock.withLock {
        val s = slots.getOrNull(d) ?: return@withLock
        access.clearOverride(s.track.id)
        refresh(d, s, gridChanged = true)
    }

    private suspend fun fixGrid(d: Int, token: Long?, edit: (SongFix.Grid?) -> SongFix.Grid?) = fix(d, token) { o, s ->
        val g = edit(grid(s.music)) ?: return@fix null
        o.copy(bpm = g.bpm, firstBeatSec = g.firstBeatSec, downbeatPhase = g.downbeatPhase, gridFixed = true)
    }

    /** [edit] returns the new override, or null to change nothing. A [token] other than the deck's song drops the fix. */
    private suspend fun fix(d: Int, token: Long?, edit: (TrackOverrideEntity, Slot) -> TrackOverrideEntity?) = lock.withLock {
        val s = slots.getOrNull(d) ?: return@withLock
        if (token != null && token != s.track.id) return@withLock
        val old = access.overrideFor(s.track.id) ?: TrackOverrideEntity(s.track.id)
        val new = edit(old, s) ?: return@withLock
        access.saveOverride(new)
        refresh(d, s, gridChanged = new.bpm != old.bpm || new.firstBeatSec != old.firstBeatSec ||
            new.downbeatPhase != old.downbeatPhase || new.gridFixed != old.gridFixed)
    }

    private suspend fun refresh(d: Int, s: Slot, gridChanged: Boolean) {
        val m = access.musicFor(s.track.id)?.takeIf { !it.failed && it.bpm > 0 }
        slots[d] = Slot(s.track, s.analysis, m, s.waveform, access.overrideFor(s.track.id)?.cueSec ?: cueSec(s.analysis, m))
        if (gridChanged) {
            val g = grid(m) ?: SongFix.Grid(0.0, 0.0, -1)
            engine.djSetGrid(d, g.bpm, g.firstBeatSec, g.downbeatPhase, m?.steadiness ?: 0.0)
        }
        publish(_state.value.countdownSec)
    }

    private fun grid(m: MusicAnalysisEntity?) = m?.takeIf { it.bpm > 0 }?.let { SongFix.Grid(it.bpm, it.firstBeatSec, it.downbeatPhase ?: -1) }

    /** Any fader, crossfader or play touch: the safety net stands down for 30 s. */
    fun touch() {
        net.touched(nowMs())
        publish(null)
    }

    private suspend fun autoLoad(d: Int) {
        repeat(MAX_ATTEMPTS) {
            // the queue's current when no deck has it (its deck was cleared), else the next song
            val t = listOfNotNull(queue.current, queue.peekNext())
                .firstOrNull { c -> slots.none { it?.track?.id == c.id } && status.decks.none { it.token == c.id } } ?: return
            if (load(d, t)) return
            if (t.id == queue.current?.id) queue.advance() else queue.discard(t.id)
        }
    }

    /** Loads at the cue point plus the speaker delay, so a deck started on the beat heard lands on it. */
    private suspend fun load(d: Int, t: Track): Boolean {
        val p = access.prepare(t, queue) { computeGainDb(it, settings.targetLufs()) } ?: return false
        val cue = p.cueOverride ?: cueSec(p.analysis, p.music)
        if (!engine.djLoad(d, p.fd, p.ext, p.gainDb, p.edges, t.id, cue + latencyMs() / 1000.0)) return false
        slots[d] = Slot(t, p.analysis, p.music, access.zoomWaveform(t), cue)
        return true
    }

    private suspend fun slotFor(t: Track): Slot? {
        val a = access.analysisFor(t.id) ?: return null
        val m = access.musicFor(t.id)?.takeIf { !it.failed && it.bpm > 0 }
        return Slot(t, a, m, access.zoomWaveform(t), access.overrideFor(t.id)?.cueSec ?: cueSec(a, m))
    }

    private fun clear(token: Long) {
        for (d in 0..1) if (slots[d]?.track?.id == token) slots[d] = null
    }

    private fun lookup(token: Long): Track? =
        (listOfNotNull(queue.current, queue.peekNext()) + queue.upNext + slots.mapNotNull { it?.track }).firstOrNull { it.id == token }

    private fun makeCurrent(t: Track) {
        if (queue.current?.id == t.id) return
        if (queue.peekNext()?.id != t.id) queue.playNext(t)
        queue.advance()
    }

    /** Output seconds left in the live song as if no loop held it (last call releases loops); null with no live deck. */
    fun liveRemainingSec(): Double? = remainingSec(ignoreLoop = true)

    /** Null with no live deck, or (unless [ignoreLoop]) while it loops: no end in sight. */
    private fun remainingSec(ignoreLoop: Boolean): Double? {
        val d = status.decks.indexOfFirst { it.live }.takeIf { it >= 0 } ?: return null
        val s = status.decks[d]
        val slot = slots[d] ?: return null
        if (s.loopBeats > 0 && !ignoreLoop) return null
        return (slot.analysis.endOfAudioSec - s.positionSec) / s.speed
    }

    private fun otherAudible(): Boolean {
        val live = status.decks.indexOfFirst { it.live }.takeIf { it >= 0 } ?: return false
        val o = status.decks[1 - live]
        return o.playing && o.gain >= SILENT_GAIN
    }

    private fun publish(countdown: Int?) {
        _state.value = _state.value.copy(
            mode = status.mode,
            decks = List(2) { d -> slots[d].let { s -> DeckUi(s?.track, status.decks[d], s?.music, s?.waveform, s?.cueSec ?: 0.0) } },
            countdownSec = countdown,
            lastCall = lastCallOn,
        )
    }

    companion object {
        const val WAVEFORM_POINTS_PER_SEC = 100
        private const val SILENT_GAIN = 0.01  // -40 dB, as the engine counts it
        private const val MAX_ATTEMPTS = 25
        private val EMPTY = DeckStatus(-1, 0.0, 1.0, 0.0, false, false, false, false, 0)

        /** The song position heard through the speaker for a fresh engine status: what the deck waveform draws. */
        fun heardSec(s: DeckStatus, latencyMs: Int) = LatencyCalibrator.displayPositionSec(s.positionSec, latencyMs)

        /** "Back to start": the first confident downbeat after the leading silence, else the first beat, else the silence's end. */
        fun cueSec(a: AnalysisEntity, m: MusicAnalysisEntity?): Double {
            val lead = a.leadingSilenceSec
            if (m == null || m.failed || m.bpm <= 0) return lead
            val beat = 60.0 / m.bpm
            var k = ceil((lead - m.firstBeatSec) / beat - 1e-9).coerceAtLeast(0.0).toInt()
            val phase = m.downbeatPhase ?: -1
            if (phase in 0..3) while (k % 4 != phase) k++
            return m.firstBeatSec + k * beat
        }
    }
}
