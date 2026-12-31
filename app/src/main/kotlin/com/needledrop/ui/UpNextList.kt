package com.needledrop.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.needledrop.domain.Track

private const val COLLAPSED_ROWS = 5

/**
 * The songs after the next one (upNext[0] sits on the right turntable). Callbacks take [upNext] indices; Replace takes
 * the song, so a song change while the library is open can't replace the wrong one. [collapsible] false (the unfolded
 * screen's side pane) always shows the whole list.
 */
@Composable
fun UpNextList(
    upNext: List<Track>,
    nextLocked: Boolean,
    onAdd: () -> Unit,
    onMove: (Track, Int) -> Unit,  // the song and its step: -1 up, 1 down
    onRemove: (Track) -> Unit,
    onReplace: (Track) -> Unit,
    onSave: (String) -> Unit,
    modifier: Modifier = Modifier,
    collapsible: Boolean = true,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    val rows = upNext.drop(1)
    val all = !collapsible || expanded
    LazyColumn(modifier) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Up next", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                if (collapsible && rows.size > COLLAPSED_ROWS) {
                    TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Show fewer" else "Show all (${rows.size})") }
                }
                TextButton(onClick = onAdd) { Text("+ Add") }
            }
        }
        if (rows.isEmpty()) item {
            Text("Nothing else queued: the party keeps going with similar songs.", style = MaterialTheme.typography.bodySmall)
        }
        itemsIndexed(if (all) rows else rows.take(COLLAPSED_ROWS), key = { _, t -> t.id }) { k, t ->
            val i = k + 1
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(t.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(t.artist, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                RowButton("↑", "Move ${t.title} up", enabled = !(i == 1 && nextLocked)) { onMove(t, -1) }  // up into the locked next slot
                RowButton("↓", "Move ${t.title} down", enabled = i < upNext.lastIndex) { onMove(t, 1) }
                RowButton("⇄", "Replace ${t.title}") { onReplace(t) }
                RowButton("✕", "Remove ${t.title}") { onRemove(t) }
            }
        }
        if ((all || rows.size <= COLLAPSED_ROWS) && upNext.isNotEmpty()) item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(name, { name = it }, Modifier.weight(1f), label = { Text("Save up next as playlist") }, singleLine = true)
                TextButton(onClick = { onSave(name.ifBlank { "Party" }); name = "" }) { Text("Save") }
            }
        }
    }
}

@Composable
private fun RowButton(glyph: String, description: String, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.semantics { contentDescription = description }) { Text(glyph) }
}
