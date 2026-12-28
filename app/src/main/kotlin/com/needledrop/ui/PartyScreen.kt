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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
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
    onNudge: (Double) -> Unit = {},
    onStop: () -> Unit = {},
    onReplaceNext: () -> Unit = {},
    /** The Up next list, under the transport; null when it has its own pane (unfolded screen). */
    queue: (@Composable (Modifier) -> Unit)? = null,
) {
    Column(modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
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
        if (!s.active || s.current == null) {
            Spacer(Modifier.weight(1f))
            Text("Ready when you are", style = MaterialTheme.typography.headlineSmall)
            s.notice?.let { Text(it, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center) }
            Spacer(Modifier.height(16.dp))
            Button(onClick = onStart) { Text("Start the party") }
            Text("Shuffles your whole library. Play order has more choices.", Modifier.padding(top = 8.dp),
                style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
            Spacer(Modifier.weight(1f))
        } else {
            val t = s.current
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Turntable("NOW PLAYING", t, loadArt, Modifier.weight(1f).fillMaxHeight()) {
                    Text(PartyUiLogic.musicInfo(s.music?.takeIf { it.trackId == t.id }, s.displayPositionSec),
                        style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
                }
                Turntable("UP NEXT", s.next.takeUnless { s.lastCall }, loadArt, Modifier.weight(1f).fillMaxHeight()) {
                    NextFooter(s, onReplaceNext)
                }
            }
            s.durationSec?.let { dur ->
                Spacer(Modifier.height(4.dp))
                val peaks = s.music?.takeIf { it.trackId == t.id }?.waveform ?: FloatArray(0)
                SeekWave(peaks, s.displayPositionSec, dur, s.seekable, onSeek)
            }
            Spacer(Modifier.height(4.dp))
            Transport(s, onPlayPause, onNudge, onSkip, onStop)
            if (queue != null) queue(Modifier.weight(1f).fillMaxWidth().padding(top = 8.dp)) else Spacer(Modifier.weight(1f))
        }
        // One row (wrapping only when it must) so the Up next list keeps its five rows on the folded phone.
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedIconButton(onClick = onVolumeDown, modifier = Modifier.semantics { contentDescription = "Volume down" }) { Text("−", fontSize = 22.sp) }
                Text("Vol ${PartyUiLogic.volumeLabel(s.volume)}", Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.titleMedium)
                OutlinedIconButton(onClick = onVolumeUp, modifier = Modifier.semantics { contentDescription = "Volume up" }) { Text("+", fontSize = 22.sp) }
            }
            OutlinedButton(onClick = onOrder, contentPadding = PaddingValues(horizontal = 14.dp)) { Text("Play order") }
            if (s.active) FilledTonalButton(onClick = onDj, contentPadding = PaddingValues(horizontal = 14.dp)) { Text("DJ") }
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
            ?: RecordGraphic(Modifier.fillMaxSize().padding(4.dp))
    }
}
