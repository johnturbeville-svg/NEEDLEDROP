package com.needledrop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.needledrop.domain.LastCall
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
fun LastCallChip(atMs: Long?, nowMs: Long, onClick: () -> Unit) {
    val label = atMs?.let {
        val left = ((it - nowMs) / 1000).coerceAtLeast(0)
        "Last call %d:%02d:%02d".format(left / 3600, left / 60 % 60, left % 60)
    } ?: "Last call"
    AssistChip(onClick = onClick, label = { Text(label) })
}

/** The wall clock, once a second while [ticking] (for the last-call countdown). */
@Composable
fun rememberNowMs(ticking: Boolean): Long =
    produceState(System.currentTimeMillis(), ticking) {
        while (ticking) { value = System.currentTimeMillis(); delay(1000 - value % 1000) }
    }.value

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LastCallSheet(atMs: Long?, now: () -> Long, onSet: (Long) -> Unit, onCancel: () -> Unit) {
    val zone = ZoneId.systemDefault()
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Last call", style = MaterialTheme.typography.titleLarge)
        if (atMs != null) {
            val at = Instant.ofEpochMilli(atMs).atZone(zone).format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT))
            Text("The party ends at $at: the song playing then finishes if it has 2 minutes or less left, otherwise it fades out.")
            OutlinedButton(onClick = onCancel) { Text("Cancel last call") }
            return@Column
        }
        Text("When should the party end? The song playing then finishes (2 minutes or less left) or fades out over 30 s.",
            style = MaterialTheme.typography.bodySmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LastCall.LENGTH_CHOICES_MIN.forEach { m ->
                AssistChip(onClick = { onSet(now() + m * 60_000L) }, label = { Text(if (m % 60 == 0) "${m / 60} h" else "$m min") })
            }
        }
        var picking by remember { mutableStateOf(false) }
        if (!picking) {
            OutlinedButton(onClick = { picking = true }) { Text("Pick a time") }
        } else {
            val start = Instant.ofEpochMilli(now()).atZone(zone)
            val state = rememberTimePickerState((start.hour + 1) % 24, 0,
                is24Hour = android.text.format.DateFormat.is24HourFormat(LocalContext.current))
            TimePicker(state)
            Button(onClick = {
                onSet(LastCall.endAt(Instant.ofEpochMilli(now()).atZone(zone), state.hour, state.minute).toInstant().toEpochMilli())
            }) { Text("Set") }
        }
    }
}
