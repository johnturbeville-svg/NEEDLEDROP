package com.needledrop.ui

import com.needledrop.domain.Track
import com.needledrop.domain.VolumeSettings
import kotlin.math.roundToInt

data class YearRow(val year: Int, val count: Int)

enum class DndAction { Toggle, OpenSettings }

object PartyUiLogic {
    fun speakerDelayLabel(ms: Int, calibrated: Boolean, outputName: String?): String = when {
        calibrated -> "Speaker delay: $ms ms" + (outputName?.let { " ($it)" } ?: "")
        ms > 0 -> "Speaker delay: ~$ms ms (estimated, not calibrated)"
        else -> "Speaker delay: not measured yet"
    }

    fun nextLabel(next: Track?, secondsToNext: Double?): String {
        next ?: return ""
        if (secondsToNext == null) return "Next: ${next.title}"
        val s = secondsToNext.roundToInt()
        return "Next: ${next.title} in ${s / 60}:${"%02d".format(s % 60)}"
    }

    fun volumeLabel(v: VolumeSettings): String =
        if (v.capPercent != null && v.level >= v.capStep) "${v.percent} (cap)" else "${v.percent}"

    /** Years present (newest first) with song counts, plus how many songs have no usable year tag. */
    fun yearRows(tracks: List<Track>): Pair<List<YearRow>, Int> {
        val rows = tracks.mapNotNull { it.year }.groupingBy { it }.eachCount()
            .map { YearRow(it.key, it.value) }.sortedByDescending { it.year }
        return rows to tracks.count { it.year == null }
    }

    fun dndAction(hasAccess: Boolean, currentlyOn: Boolean): DndAction =
        if (hasAccess || currentlyOn) DndAction.Toggle else DndAction.OpenSettings

    /** Key/BPM/chord arrive in Plan 2. */
    fun musicInfoPlaceholder() = "Key —   BPM —   Chord —"
}
