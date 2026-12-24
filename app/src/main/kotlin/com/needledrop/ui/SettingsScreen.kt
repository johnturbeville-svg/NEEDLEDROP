package com.needledrop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.needledrop.domain.AutoPick
import com.needledrop.domain.VolumeSettings
import com.needledrop.library.PlaylistSummary
import com.needledrop.library.SourceEntity
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(
    partyBoost: Boolean,
    volume: VolumeSettings,
    sources: List<SourceEntity>,
    progress: Pair<Int, Int>,
    fullProgress: Pair<Int, Int>,
    scanning: Boolean,
    playlists: List<PlaylistSummary>,
    onPartyBoost: (Boolean) -> Unit,
    onSteps: (Int) -> Unit,
    onCap: (Int?) -> Unit,
    onAddSource: () -> Unit,
    onRemoveSource: (String) -> Unit,
    onRescan: () -> Unit,
    onAnalyze: (Boolean) -> Unit,
    onExport: (PlaylistSummary) -> Unit,
    onBack: () -> Unit,
    speakerDelay: String = "",
    onCalibrate: () -> Unit = {},
    beatmix: Boolean = true,
    onBeatmix: (Boolean) -> Unit = {},
    minSongSec: Int = AutoPick.DEFAULT_MIN_SONG_SEC,
    onMinSongSec: (Int) -> Unit = {},
    eqName: String = "Flat",
    onSpeakerEq: () -> Unit = {},
    unreadable: Int = 0,
) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("← Back") }
            Text("Settings", style = MaterialTheme.typography.titleLarge)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Party boost")
                Text("Louder overall (−10 LUFS instead of −14). Quiet old songs get more limiting.", style = MaterialTheme.typography.bodySmall)
            }
            Switch(partyBoost, onPartyBoost)
        }
        HorizontalDivider()
        Text("Transitions")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(beatmix, { onBeatmix(true) }, label = { Text("Smart (beatmix when possible)") })
            FilterChip(!beatmix, { onBeatmix(false) }, label = { Text("Fades only") })
        }
        Text("Smart beatmixes steady-beat songs with close tempos and fades everything else.", style = MaterialTheme.typography.bodySmall)
        HorizontalDivider()
        Text("Skip songs shorter than")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AutoPick.MIN_SONG_CHOICES.forEach { sec ->
                FilterChip(minSongSec == sec, { onMinSongSec(sec) }, label = { Text(if (sec == 0) "Off" else "$sec s") })
            }
        }
        Text("Automatic play leaves out skits, intros and your set recordings. Songs you pick still play.",
            style = MaterialTheme.typography.bodySmall)
        HorizontalDivider()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(speakerDelay)
                Text("Keeps the beat display in time with what you hear. Calibrate once per speaker.", style = MaterialTheme.typography.bodySmall)
            }
            OutlinedButton(onClick = onCalibrate) { Text("Calibrate") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Speaker EQ: $eqName")
                Text("Named presets, remembered for each speaker. Rename or delete them here.", style = MaterialTheme.typography.bodySmall)
            }
            OutlinedButton(onClick = onSpeakerEq) { Text("Edit") }
        }
        HorizontalDivider()
        Text("Volume steps")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            VolumeSettings.ALLOWED_STEPS.sorted().forEach { n -> FilterChip(volume.steps == n, { onSteps(n) }, label = { Text("$n steps") }) }
        }
        Text("Volume cap: ${volume.capPercent?.let { "$it" } ?: "off"}")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Slider(
                value = (volume.capPercent ?: 100).toFloat(),
                onValueChange = { onCap(it.roundToInt().takeIf { v -> v < 100 }) },
                valueRange = 50f..100f,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { onCap(null) }) { Text("Off") }
        }
        HorizontalDivider()
        Text("Music locations", style = MaterialTheme.typography.titleMedium)
        sources.forEach { s ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${s.displayName}${if (!s.mounted) " (not connected)" else ""}", Modifier.weight(1f))
                TextButton(onClick = { onRemoveSource(s.treeUri) }) { Text("Remove") }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onAddSource) { Text("Add folder / SD / USB") }
            OutlinedButton(onClick = onRescan, enabled = !scanning) { Text(if (scanning) "Scanning…" else "Rescan") }
        }
        val (done, total) = progress
        Text("Fast pass $done/$total${if (unreadable > 0) " ($unreadable couldn't be read)" else ""} · Beats & key ${fullProgress.first}/${fullProgress.second}")
        if (total > 0) LinearProgressIndicator(progress = { done.toFloat() / total }, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { onAnalyze(false) }) { Text("Analyze now") }
            OutlinedButton(onClick = { onAnalyze(true) }) { Text("When charging") }
        }
        HorizontalDivider()
        Text("Playlists", style = MaterialTheme.typography.titleMedium)
        playlists.forEach { p ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(p.name + if (p.readOnly) " (from .m3u)" else "", Modifier.weight(1f))
                TextButton(onClick = { onExport(p) }) { Text("Export .m3u8") }
            }
        }
    }
}
