package com.needledrop.playback

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.app.NotificationManager
import com.needledrop.domain.PartyQueue
import com.needledrop.domain.PlayOrder
import com.needledrop.domain.Track
import com.needledrop.domain.VolumeSettings
import com.needledrop.engine.NativeEngine
import com.needledrop.library.FileAccess
import com.needledrop.library.LibraryRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.Executors
import kotlin.random.Random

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
    val dndOn: Boolean = false,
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
) {
    private val thread = Executors.newSingleThreadExecutor { Thread(it, "needledrop-player") }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + thread)
    private val am = context.getSystemService(AudioManager::class.java)
    val dnd = DndController(context.getSystemService(NotificationManager::class.java))
    private val policy = PlaybackPolicy()

    @Volatile private var tracks: List<Track> = emptyList()
    @Volatile private var playlists: Map<Long, List<Long>> = emptyMap()
    private val engine by lazy { NativeEngine().also { it.start() } }
    private val queue = PartyQueue({ tracks }, { playlists }, Random.Default)
    private val player by lazy { PartyPlayer(engine, LibraryTrackAccess(library, files), queue, settings) }

    private val _state = MutableStateFlow(PartyUiState(volume = settings.volume, partyBoost = settings.partyBoost))
    val state: StateFlow<PartyUiState> = _state

    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
        .setOnAudioFocusChangeListener { change -> scope.launch { apply(policy.onFocusChange(change)) } }
        .build()

    init {
        scope.launch { library.tracks().collect { tracks = it; playlists = library.playlists() } }
        scope.launch {
            while (isActive) {
                if (_state.value.active) {
                    player.pump()
                    publish()
                }
                delay(50)
            }
        }
    }

    private fun publish() {
        val pos = if (_state.value.active) engine.positionSec() else 0.0
        val nt = if (_state.value.active) engine.nextTransitionAtSec() else -1.0
        _state.value = _state.value.copy(
            current = queue.current,
            upNext = queue.upNext,
            next = queue.peekNext(),
            secondsToNext = if (nt >= 0) (nt - pos).coerceAtLeast(0.0) else null,
            playing = player.state == PartyPlayer.State.PLAYING,
            active = player.state != PartyPlayer.State.STOPPED,
            order = queue.order,
            volume = settings.volume,
            partyBoost = settings.partyBoost,
            dndOn = dnd.enabled.value,
        )
    }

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
        tracks = library.tracksSnapshot()
        playlists = library.playlists()
        am.requestAudioFocus(focusRequest)
        am.setStreamVolume(AudioManager.STREAM_MUSIC, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC), 0)
        player.start(order)
        _state.value = _state.value.copy(active = true)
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

    fun togglePause() = scope.launch {
        if (player.state == PartyPlayer.State.PLAYING) player.pause() else {
            am.requestAudioFocus(focusRequest)
            player.resume()
        }
        publish()
    }

    fun skip() = scope.launch { player.skip(); publish() }
    fun becomingNoisy() = scope.launch { apply(policy.onBecomingNoisy()) }
    fun volumeUp() = scope.launch { player.setVolume(settings.volume.up()); publish() }
    fun volumeDown() = scope.launch { player.setVolume(settings.volume.down()); publish() }
    fun setVolumeLevel(level: Int) = scope.launch {
        val v = settings.volume
        player.setVolume(v.copy(level = level.coerceIn(0, v.capStep))); publish()
    }
    fun setVolumeSteps(steps: Int) = scope.launch { player.setVolume(settings.volume.withSteps(steps)); publish() }
    fun setVolumeCap(capPercent: Int?) = scope.launch { player.setVolume(settings.volume.withCap(capPercent)); publish() }
    fun setPartyBoost(on: Boolean) = scope.launch { player.setPartyBoost(on); publish() }
    fun playNext(t: Track) = scope.launch { queue.playNext(t); publish() }
    fun move(from: Int, to: Int) = scope.launch { queue.move(from, to); publish() }
    fun remove(i: Int) = scope.launch { queue.remove(i); publish() }
    fun switchOrder(o: PlayOrder) = scope.launch { queue.switchOrder(o); publish() }

    /** False when Do Not Disturb access hasn't been granted (UI then opens the settings screen). */
    fun toggleDnd(): Boolean {
        val ok = if (dnd.enabled.value) { dnd.disable(); true } else dnd.enable()
        scope.launch { publish() }
        return ok
    }

    fun endSession() = scope.launch {
        player.pause()
        dnd.disable()
        am.abandonAudioFocusRequest(focusRequest)
        publish()
    }
}
