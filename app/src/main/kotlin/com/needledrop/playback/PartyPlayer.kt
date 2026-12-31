package com.needledrop.playback

import com.needledrop.domain.PartyQueue
import com.needledrop.domain.PlayOrder
import com.needledrop.domain.Track
import com.needledrop.domain.VolumeSettings
import com.needledrop.domain.engine.Edges
import com.needledrop.domain.engine.EngineApi
import com.needledrop.domain.engine.EngineEvent
import com.needledrop.engine.NativeEngine
import com.needledrop.library.AnalysisEntity
import com.needledrop.library.MusicAnalysisEntity
import com.needledrop.library.TrackOverrideEntity

/** What the player needs from the library. */
interface TrackAccess {
    suspend fun analysisFor(trackId: Long): AnalysisEntity?
    suspend fun analyzeNow(trackId: Long): AnalysisEntity?
    /** Full-pass result (beats, key...), or null if that pass hasn't reached this song yet. */
    suspend fun musicFor(trackId: Long): MusicAnalysisEntity?
    /** Detached fd (ownership passes to the engine), or null if the file can't be opened. */
    suspend fun openFd(track: Track): Int?
    /** Closes an fd from [openFd] that was never handed to the engine. */
    fun closeFd(fd: Int)
    suspend fun extOf(trackId: Long): String?
    /** After [openFd] failed: ids of every song on the same source if that whole source is gone (e.g. USB unplugged). */
    suspend fun unreachableTracksWith(track: Track): Set<Long>
    /** DJ deck waveform: peak per 10 ms of the whole song, or null if it can't be read. */
    suspend fun zoomWaveform(track: Track): FloatArray?
    /** The DJ's fixes ([musicFor] already includes the grid and key ones). */
    suspend fun overrideFor(trackId: Long): TrackOverrideEntity?
    suspend fun saveOverride(o: TrackOverrideEntity)
    suspend fun clearOverride(trackId: Long)
}

interface SettingsStore {
    var partyBoost: Boolean
    var volume: VolumeSettings
    var beatmix: Boolean
    /** Automatic play skips songs shorter than this many seconds (0 = off). */
    var minSongSec: Int
}

internal fun SettingsStore.targetLufs() = if (partyBoost) PartyPlayer.PARTY_BOOST_LUFS else PartyPlayer.BALANCED_LUFS

/** A song ready for the engine. music is the full-pass result only when it found a tempo. */
internal class Prepared(val fd: Int, val ext: String, val gainDb: Double, val edges: Edges,
                        val analysis: AnalysisEntity, val music: MusicAnalysisEntity?, val cueOverride: Double? = null,
                        val startSec: Double? = null)

/** Analyzes just in time and opens the file; null if it can't be played (a whole gone source is discarded). */
internal suspend fun TrackAccess.prepare(t: Track, queue: PartyQueue, startSec: Double? = null, why: (String) -> Unit = {},
                                        gainDb: (lufs: Double) -> Double): Prepared? {
    val a = analysisFor(t.id) ?: analyzeNow(t.id) ?: return null.also { why("couldn't read or decode the file") }
    val ext = extOf(t.id) ?: return null.also { why("unknown file type") }
    val fd = openFd(t) ?: run {
        why("couldn't open the file")
        queue.discardAll(unreachableTracksWith(t))
        return null
    }
    val m = musicFor(t.id)?.takeIf { !it.failed && it.bpm > 0 }
    val cue = overrideFor(t.id)?.cueSec?.coerceIn(0.0, a.durationSec)  // a set cue is where the song starts
    val edges = Edges(a.durationSec, cue ?: a.leadingSilenceSec, a.endOfAudioSec, a.fadeStartSec, a.coldEnding,
        bpm = m?.bpm ?: 0.0, firstBeatSec = (m?.firstBeatSec ?: 0.0).coerceAtLeast(0.0), steadiness = m?.steadiness ?: 0.0, hasGrid = m != null,
        downbeatPhase = m?.downbeatPhase?.takeIf { it in 0..3 } ?: -1)
    // a seek starts elsewhere but keeps the edges, so the next mix still counts phrases from the song's start
    val seekTo = startSec?.coerceIn(0.0, maxOf(0.0, a.endOfAudioSec - 1.0))
    return Prepared(fd, ext, gainDb(a.integratedLufs), edges, a, m, cue, seekTo)
}

/**
 * Glue between the live [PartyQueue] and the audio engine: keeps the engine's "next" slot in sync with
 * the queue, analyzes just in time, applies loudness targets and volume, and drops unplayable songs.
 * Call [pump] regularly (the service does every ~50 ms) to process engine events.
 */
class PartyPlayer(
    private val engine: EngineApi,
    private val access: TrackAccess,
    val queue: PartyQueue,
    private val settings: SettingsStore,
    private val computeGainDb: (Double, Double) -> Double = NativeEngine::computeGainDb,
    private val gainFor: (VolumeSettings) -> Float = { NativeEngine.volumeStepToGain(it.level, it.steps, it.capStep) },
) {
    enum class State { STOPPED, PLAYING, PAUSED }

    var state = State.STOPPED
        private set

    private var preloaded: Track? = null
    private val preloadedId get() = preloaded?.id
    private var queueDirty = false
    private var currentEndSec: Double? = null  // current song's end of audio, when this player loaded it
    private var preloadedEndSec: Double? = null
    private var currentDurSec: Double? = null  // current song's analysed length, when this player loaded it
    private var preloadedDurSec: Double? = null
    private var engineStopped = false  // stop() paused the engine: the next song must resume it
    private var preloadAfterLastCall = false

    /** Last call: no next song is loaded and the party stops when the current one ends. */
    var lastCall = false
        set(on) {
            if (on && !field) { engine.clearNext(); preloaded = null }
            if (!on && field) preloadAfterLastCall = true  // NeedNext came (and was ignored) when the song started
            field = on
        }

    init {
        queue.addListener { queueDirty = true }
        engine.setBeatmixAllowed(settings.beatmix)
    }

    private suspend fun prepare(t: Track, startSec: Double? = null, why: (String) -> Unit = {}) =
        access.prepare(t, queue, startSec, why) { computeGainDb(it, settings.targetLufs()) }

    /** Why the last start or skip played nothing (shown on screen; the app is otherwise silent about it), else null. */
    var problem: String? = null
        private set

    private var starting = false
    /** Bumped by start() and stop(): a song that finishes loading after either is dropped, not played. */
    private var generation = 0
    /** A seek's own short blend ends at this song position; until then mixing() is that blend, not a mix between songs. */
    private var seekBlendEndSec = -1.0

    /** A second start while one is still opening its first song (a double tap) is ignored. */
    suspend fun start(order: PlayOrder) {
        if (starting) return
        starting = true
        try {
            generation++
            queue.start(order)
            preloaded = null
            playCurrent()
            queueDirty = false
        } finally {
            starting = false
        }
    }

    /** Plays queue.current right away (fading out whatever is playing), skipping unplayable songs. */
    private suspend fun playCurrent() {
        val gen = generation
        var failed = 0
        var last = ""
        repeat(MAX_ATTEMPTS) {
            val t = queue.current ?: run {
                state = State.STOPPED
                problem = if (failed == 0) "No songs to play." else "Couldn't play $failed songs in a row. Last: $last."
                return
            }
            var reason = ""
            val p = prepare(t) { reason = it }
            if (gen != generation) { p?.let { access.closeFd(it.fd) }; return }  // stopped while it loaded
            if (p != null) {
                problem = null
                playNow(t, p)
                return
            }
            failed++
            last = "${t.title} (.${access.extOf(t.id) ?: "?"}): $reason"
            queue.advance()
        }
        state = State.STOPPED
        problem = "Couldn't play $failed songs in a row. Last: $last."
    }

    /** [play] false keeps a paused party paused (a jump while paused): the engine then drops the old song, no blend. */
    private fun playNow(t: Track, p: Prepared, play: Boolean = true) {
        engine.playNow(p.fd, p.ext, p.gainDb, p.edges, t.id, p.startSec ?: -1.0)
        seekBlendEndSec = if (play) p.startSec?.let { it + SEEK_BLEND_SEC } ?: -1.0 else -1.0
        engine.setMasterGain(gainFor(settings.volume))
        currentEndSec = p.edges.endOfAudioSec
        currentDurSec = p.edges.durationSec
        if (!play) return
        if (state == State.PAUSED || engineStopped) engine.resume()
        engineStopped = false
        state = State.PLAYING
    }

    /**
     * The next song is locked in: its mix starts within [NEXT_LOCK_SEC] (a change now could leave nothing loaded in
     * time for it), or last call is on. Queue edits that would change the next song are refused, or go after it.
     * With no mix planned (a jump just dropped the next song, which is loading again), the song's end stands in.
     */
    fun nextLocked(): Boolean {
        if (state == State.STOPPED) return false
        val at = engine.nextTransitionAtSec()
        val left = if (at >= 0) at - engine.positionSec() else remainingSec() ?: return lastCall
        return lastCall || left <= NEXT_LOCK_SEC
    }

    /**
     * Swaps the coming-up song [oldId] for [t] in its place. When it can't (it is the locked-in next song, or it has
     * already started), [t] plays next instead, after a locked-in song, and false is returned.
     */
    fun replace(oldId: Long, t: Track): Boolean {
        val next = queue.peekNext()?.id
        // swapping the next song, or pulling it out of its slot as a duplicate, would reload it inside the lock
        if (!(nextLocked() && (oldId == next || t.id == next)) && queue.replace(oldId, t)) return true
        playNext(t)
        return false
    }

    /** Moves song [id] [step] places in [PartyQueue.upNext] (by song, so a song change since the tap can't hit another). */
    fun move(id: Long, step: Int): Boolean {
        val from = queue.upNext.indexOfFirst { it.id == id }
        val to = from + step
        if (from < 0 || ((from == 0 || to == 0) && nextLocked())) return false
        queue.move(from, to)
        return true
    }

    fun remove(id: Long): Boolean {
        val i = queue.upNext.indexOfFirst { it.id == id }
        if (i < 0 || (i == 0 && nextLocked())) return false
        queue.remove(i)
        return true
    }

    /** A new play order; a locked-in next song stays next. */
    fun switchOrder(order: PlayOrder) {
        val locked = queue.peekNext()?.takeIf { nextLocked() }
        queue.switchOrder(order)
        locked?.let { queue.playNext(it) }
    }

    /** Plays [t] next, or right after the next song once that one is locked in. */
    fun playNext(t: Track) {
        if (!nextLocked()) return queue.playNext(t)
        if (t.id == queue.peekNext()?.id) return  // already locked in as the next song
        queue.peekNext()?.takeIf { it.id != queue.upNext.firstOrNull()?.id }?.let { queue.playNext(it) }  // pin a keep-going pick
        queue.playNext(t, at = 1)
    }

    /** A seek would neither cut into a mix between songs nor undo last call. */
    fun canSeek() = state != State.STOPPED && !lastCall && queue.current != null &&
        (!engine.mixing() || engine.positionSec() < seekBlendEndSec)

    /**
     * Restarts the current song at [sec] (a 0.3 s blend; paused stays paused); false if refused or the song can't be
     * opened (the queue stays put). The engine drops its next song on a play-now: NeedNext loads it again.
     */
    suspend fun seek(sec: Double): Boolean {
        if (!canSeek()) return false
        val t = queue.current ?: return false
        val p = prepare(t, startSec = sec) ?: return false
        if (queue.current?.id != t.id || !canSeek()) {  // the next song started while the file was opening
            access.closeFd(p.fd)
            return false
        }
        preloaded = null
        playNow(t, p, play = state != State.PAUSED)
        return true
    }

    /** The current song's length (analysed, else its tag), or null when nothing is playing. */
    val currentDurationSec: Double?
        get() = if (state == State.STOPPED) null
        else currentDurSec ?: queue.current?.durationMs?.takeIf { it > 0 }?.let { it / 1000.0 }

    private suspend fun preloadNext() {
        if (lastCall) return
        val gen = generation
        repeat(MAX_ATTEMPTS) {
            val t = queue.peekNext() ?: return
            val p = prepare(t)
            if (gen != generation) { p?.let { access.closeFd(it.fd) }; return }  // stopped while it loaded
            if (p != null) {
                engine.setNext(p.fd, p.ext, p.gainDb, p.edges, t.id)
                preloaded = t
                preloadedEndSec = p.edges.endOfAudioSec
                preloadedDurSec = p.edges.durationSec
                return
            }
            queue.discard(t.id)
        }
    }

    suspend fun pump() {
        for (ev in engine.pollEvents()) {
            when (ev) {
                is EngineEvent.TrackStarted -> preloaded?.takeIf { it.id == ev.token }?.let { started ->
                    preloaded = null
                    seekBlendEndSec = -1.0  // a real song change: any mixing now is the mix between songs
                    currentEndSec = preloadedEndSec
                    currentDurSec = preloadedDurSec
                    // the queue may have changed since this song was loaded: follow what is actually playing
                    if (queue.peekNext()?.id != started.id) queue.playNext(started)
                    queue.advance()
                }
                is EngineEvent.NeedNext -> if (preloadedId == null) preloadNext()
                is EngineEvent.TrackFailed -> {
                    if (preloadedId == ev.token) preloaded = null
                    queue.discard(ev.token)
                }
                // Stale if a preloaded song was handed to the engine after the old one ended: the engine starts it
                // itself. Otherwise nothing was ready in time (slow analysis, unplugged stick): start the next one now.
                is EngineEvent.QueueEmpty -> if (preloaded == null && state != State.STOPPED) {
                    if (lastCall) stop() else {
                        queue.advance()
                        playCurrent()
                    }
                }
                is EngineEvent.DeckDone, is EngineEvent.DjEntered, is EngineEvent.DjExited -> Unit  // DjSession's
            }
        }
        if (preloadAfterLastCall) {
            preloadAfterLastCall = false
            if (!lastCall && state != State.STOPPED && preloaded == null) preloadNext()
        }
        if (queueDirty) {
            queueDirty = false
            val pre = preloadedId
            if (state != State.STOPPED && pre != null && queue.peekNext()?.id != pre) {
                engine.clearNext()
                preloaded = null
                preloadNext()
            }
        }
    }

    suspend fun skip() {
        if (preloadedId != null) {
            engine.skip()  // engine starts the preloaded song; TrackStarted advances the queue
        } else {
            queue.advance()
            playCurrent()
        }
    }

    /**
     * DJ Mode handed the party back: [liveToken] is the song the engine now plays (queue.current already follows
     * it), or -1 when no deck had one. The old preloaded song is gone with DJ Mode.
     */
    suspend fun resumeAfterDj(liveToken: Long) {
        preloaded = null
        queueDirty = false
        currentEndSec = null  // DJ Mode loaded it: remainingSec falls back to the song's length
        currentDurSec = null
        if (liveToken < 0) {
            queue.advance()
            playCurrent()
            return
        }
        if (state == State.STOPPED) state = State.PLAYING
        preloadNext()
    }

    /** Seconds left in the current song (end of audio, else its length), or null when nothing is playing. */
    fun remainingSec(): Double? {
        if (state == State.STOPPED) return null
        val end = currentEndSec ?: queue.current?.durationMs?.takeIf { it > 0 }?.let { it / 1000.0 } ?: return null
        return end - engine.positionSec()
    }

    /** The party is over: silence, nothing queued in the engine. start() plays again. */
    fun stop() {
        if (state == State.STOPPED && engineStopped) return
        engine.dropAll()  // or Start would play the old song's fade-out
        engine.pause()
        preloaded = null
        engineStopped = true
        state = State.STOPPED
        generation++
    }

    fun pause() {
        if (state == State.PLAYING) { engine.pause(); state = State.PAUSED }
    }

    fun resume() {
        if (state == State.PAUSED) { engine.resume(); state = State.PLAYING }
    }

    fun setVolume(v: VolumeSettings) {
        settings.volume = v
        engine.setMasterGain(gainFor(v))
    }

    /** Re-applies the loudness target to songs loaded from now on (current song keeps its gain). */
    suspend fun setPartyBoost(on: Boolean) {
        settings.partyBoost = on
        if (preloadedId != null) { engine.clearNext(); preloaded = null; preloadNext() }
    }

    /** Beatmix on/off; the already-loaded next song is re-planned with the new setting. */
    suspend fun setBeatmix(on: Boolean) {
        settings.beatmix = on
        engine.setBeatmixAllowed(on)
        if (preloadedId != null) { engine.clearNext(); preloaded = null; preloadNext() }
    }

    companion object {
        const val BALANCED_LUFS = -14.0
        const val PARTY_BOOST_LUFS = -10.0
        private const val MAX_ATTEMPTS = 25
        const val NEXT_LOCK_SEC = 15.0
        private const val SEEK_BLEND_SEC = 0.5  // the engine's 0.3 s playNow fade, with room
    }
}
