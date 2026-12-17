package com.needledrop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.needledrop.domain.PlayOrder
import com.needledrop.domain.Track
import com.needledrop.library.PlaylistSummary

private enum class Expand { None, Playlist, Artist, Album, Year }

@Composable
fun OrderPicker(tracks: List<Track>, playlists: List<PlaylistSummary>, onPick: (PlayOrder) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(Expand.None) }
    val available = tracks.filter { it.available }
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text("Play order", style = MaterialTheme.typography.titleLarge)
        Option("Shuffle entire library") { onPick(PlayOrder.ShuffleLibrary) }
        Text("Shuffle newest additions", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PlayOrder.ShuffleNewest.COUNTS.forEach { n -> AssistChip(onClick = { onPick(PlayOrder.ShuffleNewest(n)) }, label = { Text("Newest $n") }) }
        }
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        Option("Date added: newest → oldest") { onPick(PlayOrder.ByDateAdded(newestFirst = true)) }
        Option("Date added: oldest → newest") { onPick(PlayOrder.ByDateAdded(newestFirst = false)) }
        Option("Release year: newest → oldest") { onPick(PlayOrder.ByReleaseYear(newestFirst = true)) }
        Option("Release year: oldest → newest") { onPick(PlayOrder.ByReleaseYear(newestFirst = false)) }
        HorizontalDivider(Modifier.padding(vertical = 8.dp))

        Option("Shuffle a playlist…") { open = if (open == Expand.Playlist) Expand.None else Expand.Playlist }
        if (open == Expand.Playlist) {
            if (playlists.isEmpty()) Sub("No playlists yet") {}
            playlists.forEach { p -> Sub(p.name) { onPick(PlayOrder.ShufflePlaylist(p.id)) } }
        }
        Option("Shuffle an artist…") { open = if (open == Expand.Artist) Expand.None else Expand.Artist }
        if (open == Expand.Artist) {
            available.groupingBy { it.artist }.eachCount().toSortedMap(String.CASE_INSENSITIVE_ORDER)
                .forEach { (a, n) -> Sub("$a ($n)") { onPick(PlayOrder.ShuffleArtist(a)) } }
        }
        Option("Shuffle an album…") { open = if (open == Expand.Album) Expand.None else Expand.Album }
        if (open == Expand.Album) {
            available.map { it.artist to it.album }.distinct().sortedBy { "${it.first} ${it.second}".lowercase() }
                .forEach { (a, al) -> Sub("$al — $a") { onPick(PlayOrder.ShuffleAlbum(a, al)) } }
        }
        Option("Shuffle a year…") { open = if (open == Expand.Year) Expand.None else Expand.Year }
        if (open == Expand.Year) {
            val (rows, missing) = PartyUiLogic.yearRows(available)
            rows.forEach { r -> Sub("${r.year} (${r.count})") { onPick(PlayOrder.ShuffleYear(r.year)) } }
            if (missing > 0) Text("No year tag ($missing song${if (missing == 1) "" else "s"})", Modifier.padding(start = 32.dp, top = 8.dp), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun Option(label: String, onClick: () -> Unit) =
    TextButton(onClick = onClick, modifier = Modifier.fillMaxWidth()) { Row(Modifier.fillMaxWidth()) { Text(label) } }

@Composable
private fun Sub(label: String, onClick: () -> Unit) =
    TextButton(onClick = onClick, modifier = Modifier.fillMaxWidth().padding(start = 24.dp)) { Row(Modifier.fillMaxWidth()) { Text(label) } }
