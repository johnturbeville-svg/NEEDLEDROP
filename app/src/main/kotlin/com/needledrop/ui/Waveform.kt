package com.needledrop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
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
