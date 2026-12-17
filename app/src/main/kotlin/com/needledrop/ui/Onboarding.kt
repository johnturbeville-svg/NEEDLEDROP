package com.needledrop.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.needledrop.library.SourceEntity

object SystemIntents {
    @SuppressLint("BatteryLife")
    fun batteryExemption(ctx: Context) =
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))

    fun dndAccess() = Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)

    val isSamsung get() = Build.MANUFACTURER.equals("samsung", ignoreCase = true)
}

@Composable
fun Onboarding(
    sources: List<SourceEntity>,
    progress: Pair<Int, Int>,
    scanning: Boolean,
    onAddSource: () -> Unit,
    onAnalyze: (Boolean) -> Unit,
    onDone: () -> Unit,
) {
    val ctx = LocalContext.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Welcome to Needledrop", style = MaterialTheme.typography.headlineSmall)

        Text("1. Where's your music?", style = MaterialTheme.typography.titleMedium)
        Text("Pick one or more folders: on the phone, the microSD card, or a USB-C drive. Repeat for each place.")
        sources.forEach { Text("• ${it.displayName}") }
        OutlinedButton(onClick = onAddSource) { Text(if (sources.isEmpty()) "Choose a folder" else "Add another") }
        if (scanning) Text("Scanning…")
        HorizontalDivider()

        Text("2. Keep the music playing", style = MaterialTheme.typography.titleMedium)
        Text("Let Needledrop run in the background so Android doesn't stop the party.")
        OutlinedButton(onClick = { ctx.startActivity(SystemIntents.batteryExemption(ctx)) }) { Text("Allow background playback") }
        if (SystemIntents.isSamsung) {
            Text("On Samsung also: Settings → Apps → Needledrop → Battery → Unrestricted.", style = MaterialTheme.typography.bodySmall)
        }
        HorizontalDivider()

        Text("3. Mute-alerts button (optional)", style = MaterialTheme.typography.titleMedium)
        Text("To silence texts and notifications during the party, allow Do Not Disturb access for Needledrop.")
        OutlinedButton(onClick = { ctx.startActivity(SystemIntents.dndAccess()) }) { Text("Allow Do Not Disturb access") }
        HorizontalDivider()

        Text("4. Analyze your songs", style = MaterialTheme.typography.titleMedium)
        Text("A one-time scan measures each song's loudness and ending (about 1–3 seconds per song). Songs not scanned yet are checked right before they play.")
        val (done, total) = progress
        Text("Analyzed $done of $total songs")
        OutlinedButton(onClick = { onAnalyze(false) }, enabled = total > 0) { Text("Analyze now") }
        OutlinedButton(onClick = { onAnalyze(true) }, enabled = total > 0) { Text("Analyze overnight while charging") }

        Button(onClick = onDone, enabled = sources.isNotEmpty()) { Text("Done") }
    }
}
