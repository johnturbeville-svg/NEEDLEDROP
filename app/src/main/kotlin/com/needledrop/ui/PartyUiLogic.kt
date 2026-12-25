package com.needledrop.ui

import com.needledrop.domain.MusicNotation
import com.needledrop.domain.Track
import com.needledrop.domain.engine.Chord
import com.needledrop.playback.NowPlayingMusic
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

    /** [kind] is the engine's planned transition: 2 = beatmix (0 cold / 1 fade / -1 unknown read as "Next"). */
    fun nextLabel(next: Track?, secondsToNext: Double?, kind: Int = -1): String {
        next ?: return ""
        val head = if (kind == 2) "Beatmix into ${next.title}" else "Next: ${next.title}"
        if (secondsToNext == null) return head
        val s = secondsToNext.roundToInt()
        return "$head in ${s / 60}:${"%02d".format(s % 60)}"
    }

    /** The chord sounding at [sec] (chords sorted by start); null before the first. */
    fun chordAt(chords: List<Chord>, sec: Double): Chord? {
        var lo = 0
        var hi = chords.size - 1
        var found: Chord? = null
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (chords[mid].startSec <= sec) { found = chords[mid]; lo = mid + 1 } else hi = mid - 1
        }
        return found
    }

    /** "Key A minor / 8A   BPM 124   Chord ≈ Am" (dashes for anything not analysed yet). */
    fun musicInfo(m: NowPlayingMusic?, positionSec: Double): String {
        val chord = m?.let { chordAt(it.chords, positionSec) }
        val beat = m?.let { beatInBar(it.bpm, it.firstBeatSec, it.downbeatPhase, positionSec) }
        return "Key ${MusicNotation.keyLabel(m?.keyTonic, m?.keyMinor == true)}   " +
            "BPM ${MusicNotation.bpmLabel(m?.bpm)}   " +
            "Beat ${beat?.let { "$it/4" } ?: MusicNotation.NONE}   " +
            "Chord ${chord?.let { MusicNotation.chordLabel(it.root, it.minor) } ?: "≈ ${MusicNotation.NONE}"}"
    }

    /** Beat within the bar (1..4) at [positionSec] of the song's own time; null when there's no confident downbeat. */
    fun beatInBar(bpm: Double?, firstBeatSec: Double, downbeatPhase: Int?, positionSec: Double): Int? {
        if (bpm == null || bpm <= 0 || downbeatPhase == null || downbeatPhase !in 0..3 || positionSec < firstBeatSec) return null
        val index = kotlin.math.floor((positionSec - firstBeatSec) / (60.0 / bpm)).toLong()
        return (((index - downbeatPhase) % 4 + 4) % 4).toInt() + 1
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
}
