package com.needledrop.library

/** Lays the DJ's song fixes over the analysis, so every reader (Party, DJ, library) sees the fixed values. */
object Overrides {
    /** Override fields win; gridFixed -> steadiness 1.0 and failed false; no music row + a grid or key override -> a synthesized row. */
    fun merge(trackId: Long, m: MusicAnalysisEntity?, o: TrackOverrideEntity?): MusicAnalysisEntity? {
        if (o == null) return m
        val grid = o.bpm != null || o.firstBeatSec != null || o.downbeatPhase != null || o.gridFixed
        if (!grid && o.keyTonic == null) return m  // a cue fix is not music
        val base = m?.takeUnless { it.failed } ?: MusicAnalysisEntity(trackId, failed = false)
        return base.copy(
            bpm = o.bpm ?: base.bpm,
            firstBeatSec = o.firstBeatSec ?: base.firstBeatSec,
            downbeatPhase = o.downbeatPhase ?: base.downbeatPhase,
            steadiness = if (o.gridFixed) 1.0 else base.steadiness,
            keyTonic = o.keyTonic ?: base.keyTonic,
            keyMinor = o.keyMinor ?: base.keyMinor,
        )
    }
}
