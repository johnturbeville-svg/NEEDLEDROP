package com.needledrop.spike

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** Debug-only "ND Cue Test": low beeps to the Bluetooth speaker, high beeps to the headphones, at the same time. */
class CueTestActivity : ComponentActivity() {
    private lateinit var audio: AudioManager
    private var speaker: ToneStream? = null
    private var cue: ToneStream? = null
    private var devicesVersion by mutableIntStateOf(0)
    private var error by mutableStateOf<String?>(null)
    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) { devicesVersion++ }
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) { devicesVersion++ }
    }

    private fun outputs(): List<AudioDeviceInfo> = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
    private fun OutDevice(d: AudioDeviceInfo) = OutDevice(d.id, d.type, d.productName.toString())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audio.registerAudioDeviceCallback(callback, null)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(Modifier.fillMaxSize()) {
                    var tick by remember { mutableIntStateOf(0) }
                    var playing by remember { mutableStateOf(false) }
                    LaunchedEffect(Unit) { while (true) { delay(500); tick++ } }
                    // re-read devices and routing twice a second and whenever a device is plugged in or removed
                    val all = remember(tick, devicesVersion) { outputs() }
                    val pick = CueRouting.pick(all.map { OutDevice(it) })
                    Column(
                        Modifier.safeDrawingPadding().padding(16.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text("Headphone cue test", style = MaterialTheme.typography.headlineSmall)
                        Text("Connect the Bluetooth speaker and plug in USB-C headphones. Start: the speaker gets LOW beeps, the headphones get HIGH beeps, alternating. Turn the headphone volume down first.")
                        Text("Outputs Android reports:", style = MaterialTheme.typography.titleMedium)
                        all.forEach { Text("• ${it.productName} — ${CueRouting.typeName(it.type)} (id ${it.id})") }
                        Text("Speaker: ${pick.speaker?.name ?: "none found"}    Headphones: ${pick.cue?.name ?: "none found"}")
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Button(enabled = !playing && pick.speaker != null && pick.cue != null, onClick = {
                                playing = start(all, pick)
                            }) { Text("Start") }
                            Button(enabled = playing, onClick = { stop(); playing = false }) { Text("Stop") }
                        }
                        error?.let { Text("Error: $it", color = MaterialTheme.colorScheme.error) }
                        val s = speaker; val c = cue
                        if (playing && s != null && c != null) {
                            Text("Low beeps → asked: ${pick.speaker?.name}, Android routed to: ${s.routedName}, underruns ${s.underruns}")
                            Text("High beeps → asked: ${pick.cue?.name}, Android routed to: ${c.routedName}, underruns ${c.underruns}")
                            Text(CueRouting.verdict(s.wantedId, s.routedId, c.wantedId, c.routedId).text, style = MaterialTheme.typography.titleLarge)
                            Text("Trust your ears over this line: do you hear ONLY low beeps on the speaker and ONLY high beeps in the headphones?")
                        }
                    }
                }
            }
        }
    }

    private fun start(all: List<AudioDeviceInfo>, pick: Pick): Boolean {
        error = null
        return try {
            val spk = all.first { it.id == pick.speaker!!.id }
            val hp = all.first { it.id == pick.cue!!.id }
            speaker = ToneStream(spk, hz = 330.0, offsetSec = 0.0, gain = 0.3f).also { it.start() }
            cue = ToneStream(hp, hz = 1320.0, offsetSec = 0.25, gain = 0.05f).also { it.start() }
            true
        } catch (e: Exception) {
            error = e.toString()
            stop()
            false
        }
    }

    private fun stop() {
        speaker?.stop(); cue?.stop()
        speaker = null; cue = null
    }

    override fun onDestroy() {
        stop()
        audio.unregisterAudioDeviceCallback(callback)
        super.onDestroy()
    }
}
