package com.needledrop.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.needledrop.domain.SpeakerEqLibrary
import com.needledrop.playback.EqControls
import com.needledrop.playback.EqUiState

private val BAND_LABELS = listOf("60 Hz", "230 Hz", "910 Hz", "3.6 kHz", "14 kHz")

@Composable
fun EqChip(name: String, onClick: () -> Unit) = AssistChip(onClick = onClick, label = { Text("EQ: $name") })

/** Pick, edit and (with [manage], from Settings) rename or delete speaker EQ presets. */
@Composable
fun EqSheet(s: EqUiState, controls: EqControls, manage: Boolean) {
    val sel = s.selected
    val editable = sel.id != SpeakerEqLibrary.FLAT.id
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Speaker EQ", style = MaterialTheme.typography.titleLarge)
        Text("Remembered for each speaker. Recordings stay clean.", style = MaterialTheme.typography.bodySmall)
        s.presets.forEach { p ->
            Row(Modifier.fillMaxWidth().clickable { controls.eqSelect(p.id) }, verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = p.id == sel.id, onClick = { controls.eqSelect(p.id) })
                Text(p.name + if (p.mono) " · mono" else "")
            }
        }
        OutlinedButton(onClick = controls::eqNew) { Text("New preset") }
        if (!editable) Text("Flat is no EQ. Make a new preset to shape the sound.", style = MaterialTheme.typography.bodySmall)
        HorizontalDivider()
        BAND_LABELS.forEachIndexed { band, label ->
            val db = sel.gainsDb[band]
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.width(64.dp))
                Slider(
                    value = db, onValueChange = { controls.eqGain(band, it) }, enabled = editable,
                    valueRange = -SpeakerEqLibrary.MAX_DB..SpeakerEqLibrary.MAX_DB, steps = 47,
                    modifier = Modifier.weight(1f).semantics { contentDescription = label },
                )
                Text("%+.1f dB".format(db), Modifier.width(72.dp))
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Mono", Modifier.weight(1f))
            Switch(sel.mono, controls::eqMono, enabled = editable, modifier = Modifier.semantics { contentDescription = "Mono" })
        }
        if (manage && editable) {
            HorizontalDivider()
            var draft by remember(sel.id) { mutableStateOf(sel.name) }
            var error by remember(sel.id) { mutableStateOf(false) }
            OutlinedTextField(draft, { draft = it; error = false }, label = { Text("Name") }, singleLine = true,
                isError = error, supportingText = if (error) {{ Text("Use 1–24 characters, not already taken") }} else null)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { error = !controls.eqRename(sel.id, draft) }) { Text("Rename") }
                TextButton(onClick = { controls.eqDelete(sel.id) }) { Text("Delete") }
            }
        }
    }
}
