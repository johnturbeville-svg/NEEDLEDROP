package com.needledrop.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.needledrop.domain.Track

@Composable
fun QueueScreen(
    upNext: List<Track>,
    library: List<Track>,
    onPlayNext: (Track) -> Unit,
    onMove: (Int, Int) -> Unit,
    onRemove: (Int) -> Unit,
    onSaveAsPlaylist: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var query by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    Column(modifier.fillMaxSize().padding(16.dp)) {
        Text("Up next", style = MaterialTheme.typography.titleLarge)
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("Find a song to play next") }, singleLine = true)
        if (query.length >= 2) {
            val q = query.lowercase()
            library.filter { it.available && (q in it.title.lowercase() || q in it.artist.lowercase()) }.take(8).forEach { t ->
                TextButton(onClick = { onPlayNext(t); query = "" }, modifier = Modifier.fillMaxWidth()) {
                    Text("▶ Play next: ${t.title} — ${t.artist}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            HorizontalDivider()
        }
        LazyColumn(Modifier.weight(1f)) {
            itemsIndexed(upNext, key = { _, t -> t.id }) { i, t ->
                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(t.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(t.artist, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                    }
                    TextButton(onClick = { onMove(i, i - 1) }, enabled = i > 0) { Text("↑") }
                    TextButton(onClick = { onMove(i, i + 1) }, enabled = i < upNext.lastIndex) { Text("↓") }
                    TextButton(onClick = { onRemove(i) }) { Text("✕") }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(name, { name = it }, Modifier.weight(1f), label = { Text("Save up next as playlist") }, singleLine = true)
            TextButton(onClick = { onSaveAsPlaylist(name.ifBlank { "Party" }); name = "" }, enabled = upNext.isNotEmpty()) { Text("Save") }
        }
    }
}
