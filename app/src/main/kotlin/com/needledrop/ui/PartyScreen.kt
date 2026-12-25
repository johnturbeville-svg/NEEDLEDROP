package com.needledrop.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import com.needledrop.domain.Track
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.needledrop.playback.PartyUiState

@Composable
fun PartyScreen(
    s: PartyUiState,
    onStart: () -> Unit,
    onPlayPause: () -> Unit,
    onSkip: () -> Unit,
    onVolumeDown: () -> Unit,
    onVolumeUp: () -> Unit,
    onDnd: () -> Unit,
    onOrder: () -> Unit,
    onQueue: (() -> Unit)?,
    onSettings: () -> Unit,
    modifier: Modifier = Modifier,
    onDj: () -> Unit = {},
    onStopRecording: () -> Unit = {},
    eqName: String? = null,
    onEq: () -> Unit = {},
    loadArt: suspend (Track) -> ImageBitmap? = { null },
    onLastCall: (() -> Unit)? = null,
    daylight: Boolean = false,
    onDaylight: (() -> Unit)? = null,
    onSeek: (Double) -> Unit = {},
) {
    Column(modifier.fillMaxSize().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("Needledrop", style = MaterialTheme.typography.titleLarge)
            Row(verticalAlignment = Alignment.CenterVertically) {
                onDaylight?.let { SunButton(daylight, it); Spacer(Modifier.width(8.dp)) }
                FilterChip(selected = s.dndOn, onClick = onDnd, label = { Text(if (s.dndOn) "Alerts muted" else "Mute alerts") })
                OutlinedButton(onClick = onSettings, modifier = Modifier.padding(start = 8.dp)) { Text("Settings") }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            eqName?.let { EqChip(it, onEq) }
            if (s.active) onLastCall?.let { LastCallChip(s.lastCallAtMs, rememberNowMs(s.lastCallAtMs != null), it) }
        }
        Spacer(Modifier.weight(1f))
        if (!s.active || s.current == null) {
            Text("Ready when you are", style = MaterialTheme.typography.headlineSmall)
            s.notice?.let { Text(it, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center) }
            Spacer(Modifier.height(16.dp))
            Button(onClick = onStart) { Text("Start the party") }
            Text("Shuffles your whole library. Play order has more choices.", Modifier.padding(top = 8.dp),
                style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
        } else {
            val t = s.current
            CoverArt(t, 160.dp, loadArt)
            Spacer(Modifier.height(12.dp))
            Text(t.title, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(t.artist, style = MaterialTheme.typography.titleMedium)
            Text(listOfNotNull(t.album, t.year?.toString()).joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
            s.durationSec?.let { dur ->
                Spacer(Modifier.height(12.dp))
                val peaks = s.music?.takeIf { it.trackId == t.id }?.waveform ?: FloatArray(0)
                SeekWave(peaks, s.displayPositionSec, dur, s.seekable, onSeek)
            }
            Spacer(Modifier.height(12.dp))
            Text(PartyUiLogic.musicInfo(s.music?.takeIf { it.trackId == t.id }, s.displayPositionSec), style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(12.dp))
            Text(PartyUiLogic.nextLabel(s.next, s.secondsToNext, s.nextKind), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                FilledIconButton(onClick = onPlayPause, modifier = Modifier.size(72.dp)) { Text(if (s.playing) "❚❚" else "▶", fontSize = 26.sp) }
                FilledTonalButton(onClick = onSkip) { Text("Skip ⏭") }
            }
        }
        Spacer(Modifier.weight(1f))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = onVolumeDown) { Text("−", fontSize = 22.sp) }
            Text("Vol ${PartyUiLogic.volumeLabel(s.volume)}", style = MaterialTheme.typography.titleMedium)
            OutlinedButton(onClick = onVolumeUp) { Text("+", fontSize = 22.sp) }
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = onOrder) { Text("Play order") }
            if (onQueue != null) OutlinedButton(onClick = onQueue) { Text("Up next") }
            if (s.active) FilledTonalButton(onClick = onDj) { Text("DJ") }
        }
        s.recordingSec?.let { sec ->
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = onStopRecording) { Text("● REC ${DjUiLogic.clock(sec)} · Stop") }
        }
    }
}

/** Square cover; a same-size placeholder while loading or when there is none, so the layout never jumps. */
@Composable
internal fun CoverArt(track: Track?, size: Dp, loadArt: suspend (Track) -> ImageBitmap?) {
    val art by produceState<ImageBitmap?>(null, track?.id) { value = track?.let { loadArt(it) } }
    Box(Modifier.size(size).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center) {
        art?.let { Image(it, contentDescription = "Album art", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            ?: Text("♪", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
