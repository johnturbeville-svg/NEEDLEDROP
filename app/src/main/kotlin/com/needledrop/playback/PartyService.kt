// Media3's session player API (SimpleBasePlayer etc.) is marked unstable; we opt in for this file.
@file:OptIn(UnstableApi::class)

package com.needledrop.playback

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Looper
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.needledrop.AppGraph
import com.needledrop.domain.Track
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground media service: lock-screen/notification controls, Bluetooth buttons, and hardware volume
 * keys mapped to Needledrop's own 25/100-step volume (via a "remote" device volume).
 */
class PartyService : MediaSessionService() {
    private lateinit var session: MediaSession
    private lateinit var controller: PartyController
    private val scope = MainScope()

    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) controller.becomingNoisy()
        }
    }

    override fun onCreate() {
        super.onCreate()
        controller = AppGraph.get(this).party
        val player = SessionPlayer(controller)
        session = MediaSession.Builder(this, player).build()
        scope.launch { controller.state.collect { player.refresh() } }
        ContextCompat.registerReceiver(this, noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!controller.state.value.playing) stopSelf()
    }

    override fun onDestroy() {
        unregisterReceiver(noisy)
        controller.endSession()
        scope.cancel()
        session.player.release()
        session.release()
        super.onDestroy()
    }
}

private class SessionPlayer(private val c: PartyController) : SimpleBasePlayer(Looper.getMainLooper()) {
    fun refresh() = invalidateState()

    private fun item(t: Track) = MediaItemData.Builder(t.id)
        .setMediaItem(
            MediaItem.Builder().setMediaId(t.id.toString())
                .setMediaMetadata(MediaMetadata.Builder().setTitle(t.title).setArtist(t.artist).setAlbumTitle(t.album).build())
                .build(),
        )
        .setDurationUs(t.durationMs * 1000)
        .build()

    override fun getState(): State {
        val s = c.state.value
        val items = listOfNotNull(s.current, s.next?.takeIf { it.id != s.current?.id }).map(::item)
        val v = s.volume
        return State.Builder()
            .setAvailableCommands(
                Player.Commands.Builder().addAll(
                    Player.COMMAND_PLAY_PAUSE, Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                    Player.COMMAND_GET_CURRENT_MEDIA_ITEM, Player.COMMAND_GET_TIMELINE, Player.COMMAND_GET_METADATA,
                    Player.COMMAND_GET_DEVICE_VOLUME, Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS,
                    Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS,
                ).build(),
            )
            .setPlayWhenReady(s.playing, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackState(if (s.active && items.isNotEmpty()) Player.STATE_READY else Player.STATE_IDLE)
            .setPlaylist(items)
            .setCurrentMediaItemIndex(0)
            .setDeviceInfo(DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).setMinVolume(0).setMaxVolume(v.steps).build())
            .setDeviceVolume(v.level)
            .build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        if (playWhenReady != c.state.value.playing) c.togglePause()
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        if (seekCommand == Player.COMMAND_SEEK_TO_NEXT || seekCommand == Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM) c.skip()
        return Futures.immediateVoidFuture()
    }

    override fun handleSetDeviceVolume(deviceVolume: Int, flags: Int): ListenableFuture<*> {
        c.setVolumeLevel(deviceVolume)
        return Futures.immediateVoidFuture()
    }

    override fun handleIncreaseDeviceVolume(flags: Int): ListenableFuture<*> {
        c.volumeUp()
        return Futures.immediateVoidFuture()
    }

    override fun handleDecreaseDeviceVolume(flags: Int): ListenableFuture<*> {
        c.volumeDown()
        return Futures.immediateVoidFuture()
    }

    override fun handleRelease(): ListenableFuture<*> = Futures.immediateVoidFuture()
}
