package com.needledrop.playback

import androidx.core.content.ContextCompat
import android.widget.Toast
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.app.NotificationManager
import com.needledrop.domain.AutoPick
import com.needledrop.domain.LastCall
import com.needledrop.domain.LastCallTimer
import com.needledrop.domain.LatencyCalibrator
import com.needledrop.domain.PartyQueue
import com.needledrop.domain.PlayOrder
import com.needledrop.domain.Track
import com.needledrop.domain.VolumeSettings
import com.needledrop.domain.engine.Chord
import com.needledrop.domain.engine.DjStatus
import com.needledrop.engine.NativeEngine
import com.needledrop.library.FileAccess
import com.needledrop.library.LibraryRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.Executors
import kotlin.random.Random

/** Full-pass results for the song playing now (UI form of MusicAnalysisEntity). */
class NowPlayingMusic(
    val trackId: Long,
    val bpm: Double?,
    val keyTonic: Int?,
    val keyMinor: Boolean,
    val chords: List<Chord>,
    val waveform: FloatArray,
    val firstBeatSec: Double = 0.0,
    /** Grid beat index (mod 4) of the bar's "one"; null or -1 = not known. */
    val downbeatPhase: Int? = null,
)

data class PartyUiState(
    val current: Track? = null,
    val upNext: List<Track> = emptyList(),
    val next: Track? = null,
    val secondsToNext: Double? = null,
    val playing: Boolean = false,
    val active: Boolean = false,
    val order: PlayOrder? = null,
    val volume: VolumeSettings = VolumeSettings.DEFAULT,
    val partyBoost: Boolean = false,
    val beatmix: Boolean = true,
    val minSongSec: Int = AutoPick.DEFAULT_MIN_SONG_SEC,
    val dndOn: Boolean = false,
    /** Where the listener is in the current song: engine position minus the speaker delay. */
    val displayPositionSec: Double = 0.0,
    /** Length of the current song, or null when nothing is playing. */
    val durationSec: Double? = null,
    /** The seek bar works: a party song is playing, with no mix between songs and no last call under way. */
    val seekable: Boolean = false,
    /** The next song can't change: its mix starts within 15 s, or last call is on. */
    val nextLocked: Boolean = false,
    /** Last call is under way: no next song plays. */
    val lastCall: Boolean = false,
    /** Speaker delay applied to everything shown on screen (calibrated, else Oboe's estimate, else 0). */
    val displayLatencyMs: Int = 0,
    val latencyCalibrated: Boolean = false,
    /** Product name of the audio output, when the output is open. */
    val outputName: String? = null,
    /** Key/BPM/chords/waveform of the current song; null until its full analysis exists. */
    val music: NowPlayingMusic? = null,
    /** Planned transition into [next]: 0 cold, 1 fade, 2 beatmix, -1 none. */
    val nextKind: Int = -1,
    /** What the last Start is doing or why it played nothing (the only report a phone without adb gives), else null. */
    val notice: String? = null,
    /** Seconds recorded so far while a set recording runs (it outlives DJ Mode), else null. */
    val recordingSec: Int? = null,
    /** Last call's end time (wall clock), or null when none is set. */
    val lastCallAtMs: Long? = null,
)

/**
 * Owns the engine and the PartyPlayer. All player calls run on one dedicated thread.
 * Keeps [PartyService] running (foreground media service) while a party is active.
 */
class PartyController(
    private val context: Context,
    private val library: LibraryRepository,
    files: FileAccess,
    val settings: PrefsSettingsStore,
) : DjControls, EqControls {
    private val thread = Executors.newSingleThreadExecutor { Thread(it, "needledrop-player") }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + thread)
    private val am = context.getSystemService(AudioManager::class.java)
    val dnd = DndController(context.getSystemService(NotificationManager::class.java))
    private val policy = PlaybackPolicy()

    @Volatile private var tracks: List<Track> = emptyList()
    @Volatile private var playlists: Map<Long, List<Long>> = emptyMap()
    @Volatile private var engineCreated = false
    private val eqBinding: SpeakerEqBinding = SpeakerEqStore(context).let { store ->
        SpeakerEqBinding(store.load(), save = store::save, newId = { java.util.UUID.randomUUID().toString() },
            apply = { p -> if (engineCreated) engine.setSpeakerEq(p.gainsDb.toFloatArray(), p.mono) })
    }
    /** Speaker EQ presets and the one playing now. */
    val eq: StateFlow<EqUiState> = eqBinding.state
    private val engine: NativeEngine by lazy {
        NativeEngine().also { e ->
            engineCreated = true
            eqBinding.current().let { e.setSpeakerEq(it.gainsDb.toFloatArray(), it.mono) }
        }
    }
    private var outputOn = false
    private var outputIdleSinceMs = 0L
    private var lastOutputAttemptMs = 0L
    private var wasActive = false
    private val latencyStore = OutputLatencyStore(context)
    @Volatile private var calibrating = false
    private var outputDevice: Pair<Int, android.media.AudioDeviceInfo?> = 0 to null
    private val queue = PartyQueue({ tracks }, { playlists }, Random.Default, minSongMs = { settings.minSongSec * 1000L })
    private val player by lazy { PartyPlayer(engine, LibraryTrackAccess(library, files), queue, settings) }
    private val dj by lazy {
        DjSession(engine, LibraryTrackAccess(library, files), queue, settings, latencyMs = { _state.value.displayLatencyMs },
            nowMs = { android.os.SystemClock.elapsedRealtime() }, onExit = { player.resumeAfterDj(it) })
    }
    private val recorder by lazy { SetRecorder(context, engine) }
    private fun djActive() = engineCreated && dj.active
    private fun recording() = engineCreated && recorder.recording
    @Volatile private var mix = DjMix()
    private val lastCallTimer = LastCallTimer()  // player thread only
    private var lastCallEnding = false  // waiting for DJ Mode to hand back before stopping
    private val _dj = MutableStateFlow(DjUiState())
    val djState: StateFlow<DjUiState> = _dj

    private val _state = MutableStateFlow(PartyUiState(volume = settings.volume, partyBoost = settings.partyBoost, beatmix = settings.beatmix,
        minSongSec = settings.minSongSec))
    val state: StateFlow<PartyUiState> = _state

    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
        .setOnAudioFocusChangeListener { change ->
            // pause right away (the player thread may be busy analysing a song); the policy then settles state
            if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) pauseNow()
            scope.launch { apply(policy.onFocusChange(change)) }
        }
        .build()

    init {
        scope.launch { library.tracks().collect { tracks = it; playlists = library.playlists() } }
        scope.launch {
            while (isActive) {
                if (_state.value.active) {
                    if (dj.active) { dj.pump(engine.pollEvents()); publishDj() } else player.pump()
                    publish()
                }
                if (engineCreated) tickLastCall()
                if (engineCreated) { syncOutput(); refreshLatency() }
                delay(50)
            }
        }
    }

    /** Audio output runs only while playing (or briefly paused), so an idle party doesn't drain the battery. */
    private fun syncOutput() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (player.state == PartyPlayer.State.PLAYING || calibrating || dj.active) {
            outputIdleSinceMs = 0
            if (!outputOn && now - lastOutputAttemptMs >= 1000) {  // retry once a second if the device refused
                lastOutputAttemptMs = now
                outputOn = engine.start()
            }
        } else if (outputOn) {
            if (outputIdleSinceMs == 0L) outputIdleSinceMs = now
            if (now - outputIdleSinceMs >= OUTPUT_IDLE_STOP_MS) { engine.stop(); outputOn = false }
        }
    }

    private fun device(): android.media.AudioDeviceInfo? {
        val id = if (outputOn) engine.outputDeviceId() else 0
        if (id != outputDevice.first) {
            outputDevice = id to if (id == 0) null
                else am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.id == id }
        }
        return outputDevice.second
    }

    private fun deviceKey(): String? = device()?.let { OutputLatencyStore.deviceKey(it.type, it.productName) }

    private fun refreshLatency() {
        val calibrated = deviceKey()?.let(latencyStore::get)
        val ms = calibrated ?: (if (outputOn) engine.outputLatencyMs() else null) ?: 0
        val name = device()?.productName?.toString()
        val st = _state.value
        if (st.displayLatencyMs != ms || st.latencyCalibrated != (calibrated != null) || st.outputName != name) {
            _state.value = st.copy(displayLatencyMs = ms, latencyCalibrated = calibrated != null, outputName = name)
        }
        // a speaker without a name gets Flat: its picks can't be told apart from other nameless speakers
        device()?.let { d -> eqBinding.onSpeaker(d.productName.takeIf { it.isNotBlank() }?.let { OutputLatencyStore.deviceKey(d.type, it) }) }
    }

    override fun eqSelect(id: String) = eqBinding.eqSelect(id)
    override fun eqGain(band: Int, db: Float) = eqBinding.eqGain(band, db)
    override fun eqMono(on: Boolean) = eqBinding.eqMono(on)
    override fun eqNew() = eqBinding.eqNew()
    override fun eqRename(id: String, name: String) = eqBinding.eqRename(id, name)
    override fun eqDelete(id: String) = eqBinding.eqDelete(id)

    /** Pauses the party and plays calibration clicks on the current output until [finishCalibration]. */
    fun startCalibration() = scope.launch {
        if (player.state == PartyPlayer.State.PLAYING) player.pause()
        focusGranted()
        calibrating = true
        if (!outputOn) { outputOn = engine.start(); lastOutputAttemptMs = android.os.SystemClock.elapsedRealtime() }
        engine.clickTimesNs()  // drop anything stale
        engine.startClicks(LatencyCalibrator.CLICK_BPM)
        publish()
    }

    /** Stops the clicks; the estimated delay in ms, or null when the taps were too few or too scattered. */
    fun finishCalibration(tapNs: List<Long>): Deferred<Int?> = scope.async {
        val clicks = engine.clickTimesNs().toList()
        engine.stopClicks()
        calibrating = false
        LatencyCalibrator.estimateMs(clicks, tapNs)
    }

    fun cancelCalibration() = scope.launch {
        if (calibrating) { engine.stopClicks(); calibrating = false }
    }

    fun saveCalibration(ms: Int) = scope.launch {
        deviceKey()?.let { latencyStore.set(it, ms) }
        refreshLatency()
    }

    /** Thread-safe immediate silence; used where waiting for the player thread could leak sound to the phone speaker. */
    private fun pauseNow() {
        if (engineCreated) engine.pause()
    }

    private var musicFor: Long = -1
    private var music: NowPlayingMusic? = null

    private suspend fun currentMusic(): NowPlayingMusic? {
        val id = queue.current?.id ?: return null
        if (id != musicFor) {
            musicFor = id
            music = library.musicFor(id)?.takeUnless { it.failed }?.let {
                NowPlayingMusic(id, it.bpm.takeIf { b -> b > 0 }, it.keyTonic.takeIf { k -> k in 0..11 }, it.keyMinor,
                    it.chordList(), it.waveformValues(), it.firstBeatSec.coerceAtLeast(0.0), it.downbeatPhase)
            }
        }
        return music
    }

    private suspend fun publish() {
        val pos = if (_state.value.active) engine.positionSec() else 0.0
        val nt = if (_state.value.active) engine.nextTransitionAtSec() else -1.0
        val lat = _state.value.displayLatencyMs
        _state.value = _state.value.copy(
            displayPositionSec = LatencyCalibrator.displayPositionSec(pos, lat),
            current = queue.current,
            upNext = queue.upNext,
            next = queue.peekNext(),
            // what the listener hears lags the engine by the speaker delay
            secondsToNext = if (nt >= 0) (nt - LatencyCalibrator.displayPositionSec(pos, lat)).coerceAtLeast(0.0) else null,
            playing = player.state == PartyPlayer.State.PLAYING,
            active = player.state != PartyPlayer.State.STOPPED,
            order = queue.order,
            volume = settings.volume,
            partyBoost = settings.partyBoost,
            beatmix = settings.beatmix,
            minSongSec = settings.minSongSec,
            dndOn = dnd.enabled.value,
            music = currentMusic(),
            nextKind = if (_state.value.active) engine.nextTransitionKind() else -1,
            recordingSec = if (recording()) recorder.elapsedSec else null,
            lastCallAtMs = lastCallTimer.endAtMs,
            durationSec = player.currentDurationSec,
            seekable = player.state != PartyPlayer.State.STOPPED && !djActive() && player.canSeek(),
            nextLocked = player.nextLocked(),
            lastCall = player.lastCall,
        )
        val active = _state.value.active
        if (wasActive && !active) partyOver()
        wasActive = active
    }

    /** Last call at [endAtMs] (wall clock): the song then playing finishes (<= 2 min left) or fades, then the party ends. */
    fun setLastCall(endAtMs: Long) = scope.launch { lastCallTimer.set(endAtMs); publish() }

    fun cancelLastCall() = scope.launch {
        lastCallTimer.cancel()
        lastCallEnding = false
        if (engineCreated) {
            engine.cancelLastCallFade()
            player.lastCall = false
            if (dj.active) { dj.cancelLastCall(faders = mix.fader); publishDj() }
        }
        publish()
    }

    private suspend fun tickLastCall() {
        if (lastCallEnding) {
            if (!dj.active) { lastCallEnding = false; endLastCall() }
            return
        }
        if (lastCallTimer.phase == LastCallTimer.Phase.OFF) return
        val inDj = dj.active
        val remaining = if (inDj) dj.liveRemainingSec() else player.remainingSec()
        when (lastCallTimer.tick(System.currentTimeMillis(), paused = !_state.value.playing, remainingSec = remaining)) {
            LastCallTimer.Action.NONE -> return
            LastCallTimer.Action.PLAY_OUT -> beginLastCall(inDj, fade = false)
            LastCallTimer.Action.FADE -> beginLastCall(inDj, fade = true)
            // the engine drops new songs while DJ Mode is handing back, so stop only once it has
            LastCallTimer.Action.END -> if (inDj) { dj.abandon(); lastCallEnding = true } else endLastCall()
        }
        publish()
    }

    private suspend fun beginLastCall(inDj: Boolean, fade: Boolean) {
        player.lastCall = true
        if (inDj) { dj.lastCall(fadeOthers = true, faders = mix.fader); publishDj() }
        if (fade) engine.lastCallFade(LastCall.FADE_SEC)
    }

    private suspend fun endLastCall() {
        player.stop()
        player.lastCall = false
        engine.cancelLastCallFade()  // takes effect when the next party starts: the engine is paused
        publish()  // inactive now: partyOver() stops the recording, turns alerts back on, releases focus
    }

    /** The music ran out: give the phone back (alerts and audio focus). */
    private fun partyOver() {
        if (recording()) recorder.stop()
        dnd.disable()
        am.abandonAudioFocusRequest(focusRequest)
    }

    private fun report(msg: String) = msg.also { android.util.Log.w("Needledrop", "Start: $it") }

    private fun focusGranted() = am.requestAudioFocus(focusRequest) != AudioManager.AUDIOFOCUS_REQUEST_FAILED

    private suspend fun apply(a: PlaybackPolicy.Action) {
        when (a) {
            PlaybackPolicy.Action.Pause -> player.pause()
            PlaybackPolicy.Action.Resume -> player.resume()
            PlaybackPolicy.Action.Duck -> engine.setMasterGain(NativeEngine.volumeStepToGain(settings.volume.level, settings.volume.steps, settings.volume.capStep) * 0.3f)
            PlaybackPolicy.Action.Unduck -> player.setVolume(settings.volume)
            PlaybackPolicy.Action.None -> Unit
        }
        publish()
    }

    fun start(order: PlayOrder) = scope.launch {
        _state.value = _state.value.copy(notice = "Starting the party…")
        tracks = library.tracksSnapshot()
        playlists = library.playlists()
        if (!focusGranted()) {  // e.g. during a phone call
            _state.value = _state.value.copy(notice = report("Couldn't get the audio: a call or another app has it."))
            return@launch
        }
        am.setStreamVolume(AudioManager.STREAM_MUSIC, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC), 0)
        player.start(order)
        val why = player.problem?.let { p ->
            if (player.state == PartyPlayer.State.STOPPED && p.startsWith("No songs")) {
                val avail = tracks.filter { it.available }
                "$p ${tracks.size} in the library, ${avail.size} available, " +
                    "${avail.count { AutoPick.eligible(it, settings.minSongSec * 1000L) }} long enough to auto-play."
            } else p
        }
        _state.value = _state.value.copy(active = true, notice = why?.let(::report))
        publish()
        connectSession()
    }

    // Binding a MediaController starts PartyService; Media3 then manages the foreground notification.
    private var sessionController: com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.MediaController>? = null

    private fun connectSession() {
        if (sessionController != null) return
        val token = androidx.media3.session.SessionToken(context, android.content.ComponentName(context, PartyService::class.java))
        sessionController = androidx.media3.session.MediaController.Builder(context, token).buildAsync()
    }

    override fun togglePause() {
        scope.launch {
            if (player.state == PartyPlayer.State.PLAYING) player.pause()
            else if (player.state == PartyPlayer.State.PAUSED && focusGranted()) player.resume()  // stopped: nothing to resume, keep off the audio
            publish()
        }
    }

    fun skip() = scope.launch { if (!djActive()) player.skip(); publish() }
    fun seek(sec: Double) = scope.launch { if (!djActive()) player.seek(sec); publish() }  // the decks own the music in DJ Mode
    /** Bluetooth speaker gone: silence at once, from the caller's thread, so nothing plays out of the phone. */
    fun becomingNoisy(): Job {
        if (_state.value.active) pauseNow()
        return scope.launch { apply(policy.onBecomingNoisy()) }
    }
    fun volumeUp() = scope.launch { player.setVolume(settings.volume.up()); publish() }
    fun volumeDown() = scope.launch { player.setVolume(settings.volume.down()); publish() }
    fun setVolumeLevel(level: Int) = scope.launch {
        val v = settings.volume
        player.setVolume(v.copy(level = level.coerceIn(0, v.capStep))); publish()
    }
    fun setVolumeSteps(steps: Int) = scope.launch { player.setVolume(settings.volume.withSteps(steps)); publish() }
    fun setVolumeCap(capPercent: Int?) = scope.launch { player.setVolume(settings.volume.withCap(capPercent)); publish() }
    fun setPartyBoost(on: Boolean) = scope.launch { player.setPartyBoost(on); publish() }
    fun setBeatmix(on: Boolean) = scope.launch { player.setBeatmix(on); publish() }
    fun setMinSongSec(sec: Int) = scope.launch { settings.minSongSec = sec; publish() }
    fun playNext(t: Track) = scope.launch { player.playNext(t); publish() }
    fun move(id: Long, step: Int) = scope.launch { player.move(id, step); publish() }
    fun remove(id: Long) = scope.launch { player.remove(id); publish() }
    /** Swaps the coming-up song [oldId] for [t] in its place; refused for the next song in its last 15 s. */
    fun replace(oldId: Long, t: Track) = scope.launch {
        if (!player.replace(oldId, t)) {  // too close to the mix, or the song already started: the pick went next instead
            val next = queue.peekNext()
            say(if (next?.id == t.id) "${t.title} plays next." else "Too close to the mix: ${t.title} plays after ${next?.title}.")
        }
        publish()
    }

    private fun say(msg: String) = ContextCompat.getMainExecutor(context).execute { Toast.makeText(context, msg, Toast.LENGTH_LONG).show() }

    private var nudging = false
    /** ⏪/⏩: jumps [deltaSec] from where the listener is. A jump asked for while one is still loading is dropped. */
    fun nudge(deltaSec: Double) = scope.launch {
        if (djActive() || nudging) return@launch
        nudging = true
        try {
            val heard = LatencyCalibrator.displayPositionSec(engine.positionSec(), _state.value.displayLatencyMs)
            player.seek((heard + deltaSec).coerceAtLeast(0.0))
        } finally {
            nudging = false
        }
        publish()
    }

    /** ⏹: the party ends now, as at the end of last call (a pending last call is cancelled). Start plays a new shuffle. */
    fun stop() = scope.launch {
        if (djActive() || !_state.value.active) return@launch
        lastCallTimer.cancel()
        lastCallEnding = false
        endLastCall()
    }
    fun switchOrder(o: PlayOrder) = scope.launch { player.switchOrder(o); publish() }

    /** False when Do Not Disturb access hasn't been granted (UI then opens the settings screen). */
    fun toggleDnd(): Boolean {
        val ok = if (dnd.enabled.value) { dnd.disable(); true } else dnd.enable()
        scope.launch { publish() }
        return ok
    }

    private fun publishDj() {
        _dj.value = dj.state.value.copy(recording = recording(), recordingSec = if (recording()) recorder.elapsedSec else 0,
            recordingGap = recording() && recorder.hadGap, recordingError = engineCreated && recorder.failed, mix = mix)
    }

    private fun setMix(m: DjMix) {
        mix = m
        _dj.value = _dj.value.copy(mix = m)
    }

    /** Fader, crossfader and play touches stand the safety net down. */
    private fun touch() = scope.launch { dj.touch(); publishDj() }

    fun enterDj() {
        mix = DjMix()
        _dj.value = DjUiState(mode = DjStatus.ENTERING)  // at once, so the screen doesn't see the old PARTY state
        scope.launch {
            if (player.state == PartyPlayer.State.PAUSED && focusGranted()) player.resume()
            dj.enter()
            publishDj()
        }
    }

    /** Auto: the live deck carries on as the party's song. */
    fun exitDj() = scope.launch { dj.exit(); publishDj() }

    // Continuous controls are lock-free engine parameters: set them straight from the UI thread.
    override fun djFader(deck: Int, level: Float) {
        engine.djSetFader(deck, level)
        setMix(mix.copy(fader = mix.fader.with(deck, level)))
        touch()
    }

    override fun djCrossfader(x: Float) {
        engine.djSetCrossfader(x)
        setMix(mix.copy(xfader = x))
        touch()
    }

    override fun djEq(deck: Int, band: Int, value: Float) {
        val eq = mix.eq[deck].with(band, value)
        engine.djSetEq(deck, eq[0], eq[1], eq[2])
        setMix(mix.copy(eq = mix.eq.with(deck, eq)))
    }

    override fun djPitch(deck: Int, ratio: Double) = engine.djSetPitch(deck, ratio)
    override fun djPitchRange(deck: Int, percent: Int) = setMix(mix.copy(pitchRange = mix.pitchRange.with(deck, percent)))
    override fun djBend(deck: Int, dir: Int) = engine.djBend(deck, dir)

    // Discrete actions are engine commands (one producer): the player thread sends them.
    override fun djPlay(deck: Int, on: Boolean) {
        scope.launch {
            if (on && dj.lastCallLocked) return@launch  // last call wins
            engine.djPlay(deck, on); dj.touch(); publishDj()
        }
    }
    override fun djKeyLock(deck: Int, on: Boolean) {
        setMix(mix.copy(keyLock = mix.keyLock.with(deck, on)))
        scope.launch { engine.djSetKeyLock(deck, on) }
    }
    override fun djLoop(deck: Int, beats: Int) {
        scope.launch { if (beats == 0 || !dj.lastCallLocked) engine.djSetLoop(deck, beats) }  // a loop would hold off the end
    }
    override fun djSync(deck: Int) { scope.launch { engine.djSync(deck) } }
    fun djLoad(deck: Int, t: Track) = scope.launch { dj.loadFromLibrary(deck, t); publishDj(); publish() }
    override fun djBackToStart(deck: Int) { scope.launch { dj.backToStart(deck); publishDj() } }
    override fun djFixHalve(deck: Int) { scope.launch { dj.fixHalve(deck); publishDj() } }
    override fun djFixDouble(deck: Int) { scope.launch { dj.fixDouble(deck); publishDj() } }
    override fun djFixBpm(deck: Int, bpm: Double) {
        val (token, heard) = heardNow(deck) ?: return
        scope.launch { dj.fixBpm(deck, bpm, token, heard); publishDj() }
    }
    override fun djFixOne(deck: Int) {
        val (token, heard) = heardNow(deck) ?: return
        scope.launch { dj.fixThisIsTheOne(deck, token, heard); publishDj() }
    }
    override fun djFixKey(deck: Int, tonic: Int, minor: Boolean) { scope.launch { dj.fixKey(deck, tonic, minor); publishDj() } }
    override fun djFixCue(deck: Int) {
        val (token, heard) = heardNow(deck) ?: return
        scope.launch { dj.fixCueHere(deck, token, heard); publishDj() }
    }

    /** At the tap, on the caller's thread: the deck's song and the position heard right now (a lock-free engine read). */
    private fun heardNow(deck: Int): Pair<Long, Double>? {
        if (!engineCreated) return null
        val s = engine.djStatus().decks.getOrNull(deck)?.takeIf { it.token >= 0 } ?: return null
        return s.token to DjSession.heardSec(s, _state.value.displayLatencyMs)
    }
    override fun djFixReset(deck: Int) { scope.launch { dj.fixReset(deck); publishDj() } }

    override fun toggleRecording() {
        scope.launch {
            if (recorder.recording) recorder.stop() else recorder.start()
            publishDj()
            publish()
        }
    }

    companion object {
        private const val OUTPUT_IDLE_STOP_MS = 30_000L
        private fun <T> List<T>.with(i: Int, v: T) = toMutableList().also { it[i] = v }
    }

    fun endSession() = scope.launch {
        player.pause()
        if (recording()) recorder.stop()
        dnd.disable()
        am.abandonAudioFocusRequest(focusRequest)
        publish()
    }
}
