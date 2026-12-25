package com.needledrop.ui

import android.os.Build
import android.view.MotionEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.unit.dp
import com.needledrop.domain.LatencyCalibrator
import kotlinx.coroutines.delay

private sealed interface CalState {
    data object Intro : CalState
    data object Tapping : CalState
    data object Working : CalState
    data class Done(val ms: Int?) : CalState
}

/** Tap-along speaker delay measurement: one click a second; the user taps the pad in time with what they hear. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun CalibrationScreen(
    outputName: String?,
    onStart: () -> Unit,
    onFinish: suspend (List<Long>) -> Int?,
    onSave: (Int) -> Unit,
    onCancel: () -> Unit,
) {
    var state by remember { mutableStateOf<CalState>(CalState.Intro) }
    var secondsLeft by remember { mutableIntStateOf(LatencyCalibrator.DURATION_SEC) }
    val taps = remember { mutableListOf<Long>() }
    var tapCount by remember { mutableIntStateOf(0) }

    // Leaving the screen any way at all (back, activity destroyed while the party service lives on) must
    // stop the clicks, or the speaker keeps ticking.
    val clicking = state == CalState.Tapping || state == CalState.Working
    val stillClicking by rememberUpdatedState(clicking)
    val cancel by rememberUpdatedState(onCancel)
    DisposableEffect(Unit) { onDispose { if (stillClicking) cancel() } }

    LaunchedEffect(state) {
        if (state == CalState.Tapping) {
            for (s in LatencyCalibrator.DURATION_SEC downTo 1) { secondsLeft = s; delay(1000) }
            state = CalState.Working
            state = CalState.Done(onFinish(taps.toList()))
        }
    }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onCancel) { Text("← Back") }
            Text("Speaker delay", style = MaterialTheme.typography.titleLarge)
        }
        Text("Output: ${outputName ?: "default"}", style = MaterialTheme.typography.bodyMedium)
        when (val st = state) {
            CalState.Intro -> {
                Text("You'll hear one click a second for ${LatencyCalibrator.DURATION_SEC} seconds. Tap the pad exactly when you hear each click. " +
                    "Use the speaker you'll party with, at a normal volume.")
                Button(onClick = { taps.clear(); tapCount = 0; onStart(); state = CalState.Tapping }) { Text("Start") }
            }
            CalState.Tapping, CalState.Working -> {
                Text(if (st == CalState.Tapping) "Tap with the clicks… ${secondsLeft}s  ($tapCount taps)" else "Working it out…")
                Box(
                    Modifier.fillMaxWidth().weight(1f)
                        .background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(24.dp))
                        .pointerInteropFilter { ev ->
                            if (ev.actionMasked == MotionEvent.ACTION_DOWN && state == CalState.Tapping) {
                                // CLOCK_MONOTONIC, the same clock the engine's click times use
                                taps += if (Build.VERSION.SDK_INT >= 34) ev.eventTimeNanos else ev.eventTime * 1_000_000L
                                tapCount = taps.size
                            }
                            true
                        },
                    contentAlignment = Alignment.Center,
                ) { Text("TAP", style = MaterialTheme.typography.displayLarge) }
            }
            is CalState.Done -> {
                if (st.ms != null) {
                    Text("Measured delay: ${st.ms} ms", style = MaterialTheme.typography.headlineSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { onSave(st.ms) }) { Text("Save") }
                        OutlinedButton(onClick = { state = CalState.Intro }) { Text("Try again") }
                    }
                } else {
                    Text("Couldn't get a steady reading. Tap on every click you hear (at least 8), as evenly as you can.")
                    OutlinedButton(onClick = { state = CalState.Intro }) { Text("Try again") }
                }
            }
        }
    }
}
