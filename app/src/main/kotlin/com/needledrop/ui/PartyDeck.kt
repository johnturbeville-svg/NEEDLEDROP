package com.needledrop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.needledrop.domain.Track
import com.needledrop.playback.PartyUiState
import kotlinx.coroutines.delay

private const val JUMP_SEC = 10.0

/** One deck of the party screen: its song's art (or a record), title and artist, and whatever [footer] adds. */
@Composable
internal fun Turntable(label: String, track: Track?, loadArt: suspend (Track) -> ImageBitmap?, modifier: Modifier = Modifier,
                       footer: @Composable ColumnScope.() -> Unit = {}) {
    OutlinedCard(modifier) {
        Column(Modifier.fillMaxWidth().padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(4.dp))
            CoverArt(track, 64.dp, loadArt)
            track?.let {
                Text(it.title, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(it.artist, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            footer()
        }
    }
}

/** The up-next deck's footer: when the mix starts and Replace, which locks 15 s before the mix. */
@Composable
internal fun NextFooter(s: PartyUiState, onReplaceNext: () -> Unit) {
    if (s.lastCall) {
        Text("Last song: the party ends after this one", style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
        return
    }
    Text(PartyUiLogic.mixLabel(s.secondsToNext, s.nextKind), style = MaterialTheme.typography.bodySmall)
    OutlinedButton(onClick = onReplaceNext, enabled = !s.nextLocked && s.next != null) { Text(if (s.nextLocked) "Locked in" else "Replace") }
}

/** ⏪10 · play/pause · 10⏩ · skip · stop. Stop asks first, so a bumped phone doesn't end the party. */
@Composable
internal fun Transport(s: PartyUiState, onPlayPause: () -> Unit, onNudge: (Double) -> Unit, onSkip: () -> Unit, onStop: () -> Unit) {
    var confirmStop by remember { mutableStateOf(false) }
    // Sized to the room: a tablet's two-pane layout can leave the party pane ~260 dp wide.
    BoxWithConstraints {
        val gap = 6.dp
        val play = (maxWidth * 0.2f).coerceIn(48.dp, 64.dp)
        val side = ((maxWidth - play - gap * 4) / 4).coerceIn(40.dp, 56.dp)
        Row(horizontalArrangement = Arrangement.spacedBy(gap), verticalAlignment = Alignment.CenterVertically) {
            JumpButton("⏪10", "Back 10 seconds", s.seekable, side) { onNudge(-JUMP_SEC) }
            FilledIconButton(onClick = onPlayPause, modifier = Modifier.size(play).semantics { contentDescription = if (s.playing) "Pause" else "Play" }) {
                Text(if (s.playing) "❚❚" else "▶", fontSize = 24.sp)
            }
            JumpButton("10⏩", "Forward 10 seconds", s.seekable, side) { onNudge(JUMP_SEC) }
            FilledTonalIconButton(onClick = onSkip, modifier = Modifier.size(side).semantics { contentDescription = "Skip to the next song" }) {
                Text("⏭", fontSize = 20.sp)
            }
            FilledTonalIconButton(onClick = { confirmStop = true }, modifier = Modifier.size(side).semantics { contentDescription = "Stop the party" }) {
                Text("⏹", fontSize = 20.sp)
            }
        }
    }
    if (confirmStop) AlertDialog(
        onDismissRequest = { confirmStop = false },
        title = { Text("End the party?") },
        text = { Text("The music stops. Start plays a new shuffle.") },
        confirmButton = { TextButton(onClick = { confirmStop = false; onStop() }) { Text("End party") } },
        dismissButton = { TextButton(onClick = { confirmStop = false }) { Text("Keep playing") } },
    )
}

/** A tap jumps once; holding jumps after 500 ms and then every 400 ms, like a CD player's search. */
@Composable
private fun JumpButton(text: String, description: String, enabled: Boolean, size: Dp, onJump: () -> Unit) {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val jump by rememberUpdatedState(onJump)
    var repeated by remember { mutableStateOf(false) }
    LaunchedEffect(pressed) {
        if (!pressed) return@LaunchedEffect
        repeated = false
        delay(500)
        while (true) { repeated = true; jump(); delay(400) }
    }
    // Stays enabled while held: each jump's short blend briefly reads as "mixing", which must not cancel the hold.
    // a hold's release clicks once (dropped); a screen reader's tap clicks without a press, so it always jumps
    FilledTonalIconButton(onClick = { if (repeated) repeated = false else jump() }, enabled = enabled || pressed, interactionSource = src,
        modifier = Modifier.size(size).semantics { contentDescription = description }) { Text(text, fontSize = 14.sp) }
}

/** Stands in for missing cover art. */
@Composable
internal fun RecordGraphic(modifier: Modifier = Modifier) {
    val label = MaterialTheme.colorScheme.primary
    Canvas(modifier) {
        val r = size.minDimension / 2
        drawCircle(Color(0xFF111111), r)
        for (k in 1..4) drawCircle(Color(0xFF333333), r * (0.45f + k * 0.12f), style = Stroke(1.dp.toPx()))
        drawCircle(label, r * 0.33f)
        drawCircle(Color(0xFF111111), r * 0.05f)
    }
}
