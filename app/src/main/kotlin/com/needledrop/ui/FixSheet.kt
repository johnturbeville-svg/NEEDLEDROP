package com.needledrop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.needledrop.domain.MusicNotation
import com.needledrop.domain.SongFix
import com.needledrop.playback.DeckUi
import com.needledrop.playback.DjControls

private val CAMELOT = (1..12).map { "${it}A" } + (1..12).map { "${it}B" }

/** Fix sheet: the DJ corrects a deck's song by ear. Fixes are saved for every later play of the song. */
@Composable
fun FixSheet(deck: DeckUi, d: Int, party: DjControls, nowMs: () -> Long) {
    val m = deck.music
    val grid = m != null && m.bpm > 0
    val playing = deck.status.playing
    var taps by remember { mutableStateOf(emptyList<Long>()) }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Fix ${deck.track?.title ?: "song"}", style = MaterialTheme.typography.titleLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${MusicNotation.bpmLabel(m?.bpm)} BPM", style = MaterialTheme.typography.titleMedium)
            OutlinedButton(onClick = { party.djFixHalve(d) }, enabled = grid) { Text("½") }
            OutlinedButton(onClick = { party.djFixDouble(d) }, enabled = grid) { Text("×2") }
            OutlinedButton(onClick = {
                taps = (taps + nowMs()).takeLast(TAPS_KEPT)
                SongFix.tapBpm(taps)?.let { party.djFixBpm(d, it) }
            }) { Text("Tap") }
        }
        // these line up with what is heard, so the deck must be playing
        OutlinedButton(onClick = { party.djFixOne(d) }, enabled = grid && playing, modifier = Modifier.fillMaxWidth()) { Text("This is the 1") }
        Text("Key", style = MaterialTheme.typography.titleMedium)
        val key = m?.keyTonic?.takeIf { it in 0..11 }?.let { MusicNotation.camelot(it, m.keyMinor) }
        for (row in CAMELOT.chunked(6)) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (code in row) FilterChip(selected = code == key, label = { Text(code) }, modifier = Modifier.weight(1f), onClick = {
                MusicNotation.fromCamelot(code)?.let { (t, minor) -> party.djFixKey(d, t, minor) }
            })
        }
        OutlinedButton(onClick = { party.djFixCue(d) }, enabled = playing, modifier = Modifier.fillMaxWidth()) { Text("Set cue here") }
        TextButton(onClick = { party.djFixReset(d) }) { Text("Reset to analysis") }
    }
}

private const val TAPS_KEPT = 16
