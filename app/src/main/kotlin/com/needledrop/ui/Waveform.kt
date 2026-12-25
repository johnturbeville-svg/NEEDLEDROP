package com.needledrop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp

object Waveform {
    const val TAG = "waveform"
}

/** Whole-song overview (peak per column); the part already heard is drawn in the primary colour. */
@Composable
fun Waveform(peaks: FloatArray, progress: Float, modifier: Modifier = Modifier) {
    val p = progress.coerceIn(0f, 1f)
    val played = MaterialTheme.colorScheme.primary
    val ahead = MaterialTheme.colorScheme.outlineVariant
    val k = if (LocalDaylight.current) DAYLIGHT_STROKE_SCALE else 1f
    Canvas(
        modifier.fillMaxWidth().height(56.dp).testTag(Waveform.TAG)
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo(p, 0f..1f) },
    ) {
        if (peaks.isEmpty()) return@Canvas
        val step = size.width / peaks.size
        val mid = size.height / 2
        val stroke = (step * 0.7f * k).coerceAtLeast(1f)
        peaks.forEachIndexed { i, v ->
            val x = (i + 0.5f) * step
            val h = (v.coerceIn(0f, 1f) * mid).coerceAtLeast(1f)
            drawLine(if (x <= p * size.width) played else ahead, Offset(x, mid - h), Offset(x, mid + h), stroke)
        }
    }
}

/**
 * The Party screen's seek bar: the song's waveform with elapsed time under its left end and time remaining under
 * its right. Touch or drag along it; the jump happens when the finger lifts, so the audio never stutters.
 */
@Composable
fun SeekWave(peaks: FloatArray, positionSec: Double, durationSec: Double, enabled: Boolean, onSeek: (Double) -> Unit,
             modifier: Modifier = Modifier) {
    var drag by remember { mutableStateOf<Float?>(null) }  // finger's place along the bar, 0..1, while touching
    val seek by rememberUpdatedState(onSeek)
    val on by rememberUpdatedState(enabled)
    val dur = durationSec.coerceAtLeast(0.0)
    val shown = drag?.let { it * dur } ?: positionSec.coerceIn(0.0, dur)
    val bar = if (enabled) Modifier.pointerInput(dur) {
        awaitEachGesture {
            val down = awaitFirstDown()
            val frac = { x: Float -> (x / size.width).coerceIn(0f, 1f) }
            drag = frac(down.position.x)
            down.consume()
            try {
                while (true) {
                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) break
                    drag = frac(change.position.x)
                    change.consume()
                }
                // greyed out mid-drag (a mix or last call began): Compose sends a lift, which must not seek
                if (on) drag?.let { seek(it * dur) }
            } finally {
                drag = null  // also when the song's length changes mid-drag and the gesture is cancelled
            }
        }
    }.semantics { setProgress { seek(it.coerceIn(0f, 1f) * dur); true } } else Modifier.alpha(0.38f)
    Column(modifier.fillMaxWidth()) {
        Waveform(peaks.takeIf { it.isNotEmpty() } ?: FloatArray(120), if (dur > 0) (shown / dur).toFloat() else 0f, bar)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            val elapsed = shown.toInt()
            Text(DjUiLogic.clock(elapsed), style = MaterialTheme.typography.bodySmall)
            Text("-" + DjUiLogic.clock((dur.toInt() - elapsed).coerceAtLeast(0)), style = MaterialTheme.typography.bodySmall)
        }
    }
}
