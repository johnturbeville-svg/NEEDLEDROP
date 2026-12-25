package com.needledrop.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.needledrop.domain.LibraryBrowse
import com.needledrop.domain.LibrarySort
import com.needledrop.domain.MusicNotation
import com.needledrop.domain.Track

/** DJ Mode's library: pick a song to play next (it loads onto the next free deck). */
@Composable
fun LibraryScreen(tracks: List<Track>, onPick: (Track) -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier, pickLabel: String = "Play next") {
    var query by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf(LibrarySort.TITLE) }
    val shown = remember(tracks, query, sort) { LibraryBrowse.filter(tracks, query, sort) }
    Column(modifier.fillMaxSize().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ Back") }
            Text("Library", style = MaterialTheme.typography.titleLarge)
        }
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("Search title, artist, album") }, singleLine = true)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Sort", Modifier.padding(end = 8.dp))
            for ((s, label) in listOf(LibrarySort.TITLE to "Title", LibrarySort.BPM to "BPM", LibrarySort.KEY to "Key")) {
                FilterChip(selected = sort == s, onClick = { sort = s }, label = { Text(label) }, modifier = Modifier.padding(end = 8.dp))
            }
        }
        LazyColumn(Modifier.weight(1f)) {
            items(shown, key = { it.id }) { t ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClickLabel = pickLabel) { onPick(t) }.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(t.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(t.artist, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text(MusicNotation.bpmLabel(t.bpm), Modifier.width(48.dp))
                    Text(t.keyTonic?.let { MusicNotation.camelot(it, t.keyMinor) } ?: MusicNotation.NONE, Modifier.width(40.dp))
                }
            }
        }
    }
}
