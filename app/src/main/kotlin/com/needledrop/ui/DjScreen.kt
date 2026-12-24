package com.needledrop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.needledrop.domain.Track
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.needledrop.domain.LatencyCalibrator
import com.needledrop.domain.MusicNotation
import com.needledrop.domain.engine.DjStatus
import com.needledrop.playback.DeckUi
import com.needledrop.playback.DjControls
import com.needledrop.playback.DjMix
import com.needledrop.playback.DjSession
import com.needledrop.playback.DjUiState
import kotlinx.coroutines.launch
import kotlin.math.max

private fun deckName(d: Int) = "deck ${"AB"[d]}"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DjScreen(s: DjUiState, latencyMs: Int, party: DjControls, onLoad: (Int) -> Unit, onAuto: () -> Unit, playing: Boolean = true,
             eqName: String? = null, onEq: () -> Unit = {}, loadArt: suspend (Track) -> ImageBitmap? = { null },
             lastCallAtMs: Long? = null, onLastCall: (() -> Unit)? = null, daylight: Boolean = false, onDaylight: (() -> Unit)? = null) {
    // Controls wait for the engine: entering resets the mixer, so a touch before then would be lost.
    val enabled = s.mode == DjStatus.DJ && s.decks.size == 2
    var fixing by remember { mutableStateOf<Int?>(null) }
    fixing?.takeIf { enabled }?.let { d ->
        ModalBottomSheet(onDismissRequest = { fixing = null }) { FixSheet(s.decks[d], d, party, System::currentTimeMillis) }
    }
    val onFix: (Int) -> Unit = { fixing = it }
    val wide = DjUiLogic.wide(LocalConfiguration.current.screenWidthDp, LocalConfiguration.current.screenHeightDp)
    Column(Modifier.fillMaxSize().padding(12.dp).let { if (wide) it else it.verticalScroll(rememberScrollState()) },
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            eqName?.let { EqChip(it, onEq) }
            onLastCall?.let { LastCallChip(lastCallAtMs, rememberNowMs(lastCallAtMs != null), it) }
            onDaylight?.let { SunButton(daylight, it) }
        }
        s.countdownSec?.let {
            Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
                Text("Auto-mixing in $it s · touch a fader or play to keep mixing", Modifier.padding(12.dp))
            }
        }
        // speaker gone, a call, another app: the engine is paused and nothing here would make a sound
        if (!playing) Button(onClick = { party.togglePause() }, modifier = Modifier.fillMaxWidth()) { Text("Paused · tap to resume") }
        if (!enabled) Text("Waiting for the mix in progress to finish…", style = MaterialTheme.typography.titleMedium)
        s.decks.forEachIndexed { d, deck -> DeckWave(d, deck, latencyMs, running = playing, loadArt) }
        if (enabled) {
            if (wide) {
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DeckControls(0, s.decks[0], s.mix, party, onLoad, Modifier.weight(1f), s.lastCall, onFix)
                    VerticalDivider()
                    Mixer(s.mix, party, Modifier.weight(1.2f))
                    VerticalDivider()
                    DeckControls(1, s.decks[1], s.mix, party, onLoad, Modifier.weight(1f), s.lastCall, onFix)
                }
            } else {
                Mixer(s.mix, party, Modifier.fillMaxWidth())
                // ordinary phones: one deck's controls at a time, swiped (or picked) between A and B
                val pager = rememberPagerState { 2 }
                val scope = rememberCoroutineScope()
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (d in 0..1) FilterChip(selected = pager.currentPage == d, onClick = { scope.launch { pager.animateScrollToPage(d) } },
                        label = { Text("Deck ${"AB"[d]}") })
                }
                HorizontalPager(pager) { d -> DeckControls(d, s.decks[d], s.mix, party, onLoad, Modifier.fillMaxWidth(), s.lastCall, onFix) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = onAuto, modifier = Modifier.semantics { contentDescription = "Auto: hand the mix back to the party" }) { Text("AUTO") }
            OutlinedButton(onClick = { party.toggleRecording() }) {
                Text(if (s.recording) "■ STOP REC ${DjUiLogic.clock(s.recordingSec)}" else "● REC")
            }
            if (s.recordingGap) Text("The recording has a gap: the phone fell behind", color = MaterialTheme.colorScheme.error)
            if (s.recordingError) Text("Recording stopped early; the set up to then is saved", color = MaterialTheme.colorScheme.error)
        }
    }
}

/** Header line plus the zoomed waveform around the heard position, with beat ticks; both decks share the time scale. */
@Composable
private fun DeckWave(d: Int, deck: DeckUi, latencyMs: Int, running: Boolean, loadArt: suspend (Track) -> ImageBitmap?) {
    val st = deck.status
    val t = deck.track
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("AB"[d].toString(), style = MaterialTheme.typography.titleMedium)
        CoverArt(t, 48.dp, loadArt)
        Text(t?.let { "${it.title} · ${it.artist}" } ?: "Empty", Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(deck.music?.let { m -> m.keyTonic.takeIf { it in 0..11 }?.let { MusicNotation.camelot(it, m.keyMinor) } } ?: MusicNotation.NONE)
        Text(DjUiLogic.effectiveBpm(deck.music?.bpm ?: 0.0, st.speed), Modifier.width(52.dp))
        if (st.live) Text("LIVE", color = MaterialTheme.colorScheme.primary)
    }
    // The engine reports every ~50 ms; between reports the playhead moves on at the deck's speed, but only while
    // the deck plays and the engine isn't paused.
    val moving = st.playing && running
    val status by rememberUpdatedState(st)
    val stamp by rememberUpdatedState(remember(st) { System.nanoTime() })
    val lat by rememberUpdatedState(latencyMs)
    var heard by remember { mutableDoubleStateOf(0.0) }
    LaunchedEffect(moving) {
        if (moving) while (true) withFrameNanos {
            heard = LatencyCalibrator.displayPositionSec(status.positionSec + status.speed * (System.nanoTime() - stamp) / 1e9, lat)
        }
    }
    val wave = if (st.live) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary
    val sun = LocalDaylight.current
    val k = if (sun) DAYLIGHT_STROKE_SCALE else 1f
    val tick = MaterialTheme.colorScheme.onSurface.copy(alpha = if (sun) 0.8f else 0.5f)
    val head = MaterialTheme.colorScheme.error
    Canvas(Modifier.fillMaxWidth().height(64.dp).semantics { contentDescription = "Waveform, ${deckName(d)}" }) {
        val pos = if (moving) heard else LatencyCalibrator.displayPositionSec(st.positionSec, latencyMs)
        val (from, to) = DjUiLogic.sourceWindow(pos, st.speed)
        fun x(sec: Double) = (DjUiLogic.windowFraction(sec, pos, st.speed) * size.width).toFloat()
        val mid = size.height / 2
        val pps = DjSession.WAVEFORM_POINTS_PER_SEC
        deck.waveform?.let { peaks ->
            val step = 2f
            var x = 0f
            val secPerPx = (to - from) / size.width
            var px = 0f
            while (px < size.width) {
                val i0 = ((from + px * secPerPx) * pps).toInt().coerceAtLeast(0)
                val i1 = ((from + (px + step) * secPerPx) * pps).toInt().coerceAtMost(peaks.size)
                var v = 0f
                for (i in i0 until i1) v = max(v, peaks[i])
                if (v > 0) drawLine(wave, Offset(px, mid - v * mid), Offset(px, mid + v * mid), strokeWidth = step * 0.8f * k)
                px += step
            }
        }
        deck.music?.let { m ->
            for (t in DjUiLogic.beatTicks(m.firstBeatSec, m.bpm, m.downbeatPhase ?: -1, from, to)) {
                drawLine(tick, Offset(x(t.sec), 0f), Offset(x(t.sec), size.height), strokeWidth = (if (t.bar) 3 else 1).dp.toPx() * k)
            }
        }
        drawLine(head, Offset(size.width / 2, 0f), Offset(size.width / 2, size.height), strokeWidth = 2.dp.toPx() * k)
    }
}

@Composable
private fun DeckControls(d: Int, deck: DeckUi, mix: DjMix, party: DjControls, onLoad: (Int) -> Unit, modifier: Modifier,
                         lastCall: Boolean = false, onFix: (Int) -> Unit = {}) {
    val st = deck.status
    val name = deckName(d)
    val stretch = st.stretched  // false: deck A still on the party's song, which can't change tempo or key here
    val grid = deck.music != null
    val range = mix.pitchRange[d]
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            // last call wins: a deck may stop, but nothing new starts or loads
            val playLocked = lastCall && !st.playing
            FilledIconButton(onClick = { party.djPlay(d, !st.playing) }, enabled = !st.empty && !playLocked,
                modifier = Modifier.size(56.dp).semantics {
                    contentDescription = if (playLocked) "Last call, $name" else (if (st.playing) "Pause " else "Play ") + name
                }) {
                Text(if (st.playing) "❚❚" else "▶")
            }
            OutlinedButton(onClick = { party.djBackToStart(d) }, enabled = !st.playing && !st.empty && !lastCall,
                modifier = Modifier.semantics { contentDescription = "Back to start, $name" }) { Text("CUE") }
            OutlinedButton(onClick = { onLoad(d) }, enabled = !st.playing && !lastCall,
                modifier = Modifier.semantics { contentDescription = "Load a song on $name" }) { Text(if (lastCall) "Last call" else "LOAD") }
            OutlinedButton(onClick = { party.djSync(d) }, enabled = stretch && grid,
                modifier = Modifier.semantics { contentDescription = "Sync $name to the other deck" }) { Text("SYNC") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { party.djPitchRange(d, if (range == 8) 16 else 8) }, enabled = stretch,
                modifier = Modifier.semantics { contentDescription = "Pitch range plus or minus $range percent, $name" }) { Text("±$range") }
            var dragging by remember { mutableStateOf<Float?>(null) }
            // follows the engine (Sync moves it) except while the finger is on it
            Slider(value = dragging ?: DjUiLogic.pitchFader(st.speed, range), valueRange = -1f..1f, enabled = stretch,
                onValueChange = { dragging = it; party.djPitch(d, DjUiLogic.pitchRatio(it, range)) },
                onValueChangeFinished = { dragging = null },
                modifier = Modifier.weight(1f).semantics { contentDescription = "Pitch, $name" })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            BendButton("−", "Slow down $name while held", stretch) { party.djBend(d, it * -1) }
            BendButton("+", "Speed up $name while held", stretch) { party.djBend(d, it) }
            FilterChip(selected = mix.keyLock[d], onClick = { party.djKeyLock(d, !mix.keyLock[d]) }, enabled = stretch,
                label = { Text("KEY LOCK") }, modifier = Modifier.semantics { contentDescription = "Key lock, $name" })
            TextButton(onClick = { onFix(d) }, enabled = deck.track != null,
                modifier = Modifier.semantics { contentDescription = "Fix the song on $name" }) { Text("FIX") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (b in listOf(4, 8, 16)) FilterChip(selected = st.loopBeats == b, enabled = grid && !st.empty,
                onClick = { party.djLoop(d, if (st.loopBeats == b) 0 else b) }, label = { Text("LOOP $b") },
                modifier = Modifier.semantics { contentDescription = "Loop $b beats, $name" })
        }
    }
}

/** Nudges while held: [bend] gets 1 on press and 0 on release. */
@Composable
private fun BendButton(label: String, description: String, enabled: Boolean, bend: (Int) -> Unit) {
    val color = if (enabled) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant
    Surface(color = color, shape = MaterialTheme.shapes.small, modifier = Modifier.size(56.dp, 48.dp)
        .semantics { contentDescription = description; role = Role.Button }
        .pointerInput(enabled) {
            if (enabled) detectTapGestures(onPress = {
                bend(1)
                try { tryAwaitRelease() } finally { bend(0) }
            })
        }) {
        Box(contentAlignment = Alignment.Center) { Text(label, style = MaterialTheme.typography.titleLarge) }
    }
}

@Composable
private fun Mixer(mix: DjMix, party: DjControls, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            for (d in 0..1) Column(Modifier.weight(1f)) {
                for ((band, label) in listOf(2 to "HI", 1 to "MID", 0 to "LOW")) {
                    val v = mix.eq[d][band]
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        // tap the band to kill it, tap again for flat
                        FilterChip(selected = v == 0f, onClick = { party.djEq(d, band, if (v == 0f) 1f else 0f) }, label = { Text(label) },
                            modifier = Modifier.width(64.dp).semantics { contentDescription = "Kill $label, ${deckName(d)}" })
                        Slider(value = v, onValueChange = { party.djEq(d, band, it) }, valueRange = 0f..2f,
                            modifier = Modifier.weight(1f).semantics { contentDescription = "$label, ${deckName(d)}" })
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("▮${"AB"[d]}", Modifier.width(64.dp))
                    Slider(value = mix.fader[d], onValueChange = { party.djFader(d, it) },
                        modifier = Modifier.weight(1f).semantics { contentDescription = "Volume, ${deckName(d)}" })
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("A")
            Slider(value = mix.xfader, onValueChange = { party.djCrossfader(it) },
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp).semantics { contentDescription = "Crossfader" })
            Text("B")
        }
    }
}
