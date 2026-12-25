package com.needledrop.domain

/** Key / tempo notation shared by song choice and display. */
object MusicNotation {
    /** Sharps only (DJ software convention). */
    val NOTE_NAMES = listOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
    const val NONE = "—"

    fun camelot(tonic: Int, minor: Boolean): String = "${camelotNumber(tonic, minor)}${if (minor) "A" else "B"}"

    /** "A minor / 8A"; "—" when unknown. */
    fun keyLabel(tonic: Int?, minor: Boolean): String {
        if (tonic == null || tonic !in 0..11) return NONE
        return "${NOTE_NAMES[tonic]} ${if (minor) "minor" else "major"} / ${camelot(tonic, minor)}"
    }

    /** Chords are estimates, so always "≈": "≈ F#m", or "≈ —" for no chord. */
    fun chordLabel(root: Int, minor: Boolean): String =
        if (root !in 0..11) "≈ $NONE" else "≈ ${NOTE_NAMES[root]}${if (minor) "m" else ""}"

    fun bpmLabel(bpm: Double?): String = if (bpm == null || bpm <= 0) NONE else Math.round(bpm).toString()

    /** Camelot wheel number 1..12 for a key (pitch class 0..11, C = 0). C major = 8B, A minor = 8A. */
    fun camelotNumber(tonic: Int, minor: Boolean): Int {
        val major = if (minor) (tonic + 3) % 12 else tonic  // relative major shares the number
        return (major * 7 + 7) % 12 + 1
    }

    /** "8A" -> (9 = A, minor); "8B" -> (0 = C, major); null if not a Camelot code. */
    fun fromCamelot(code: String): Pair<Int, Boolean>? {
        val n = code.dropLast(1).toIntOrNull()?.takeIf { it in 1..12 } ?: return null
        val minor = when (code.lastOrNull()) { 'A' -> true; 'B' -> false; else -> return null }
        val tonic = (0..11).firstOrNull { camelotNumber(it, minor) == n } ?: return null
        return tonic to minor
    }

    /** Same number (A/B switch) or one step either way on the same letter. */
    fun keysCompatible(aTonic: Int, aMinor: Boolean, bTonic: Int, bMinor: Boolean): Boolean {
        val a = camelotNumber(aTonic, aMinor)
        val b = camelotNumber(bTonic, bMinor)
        if (a == b) return true
        return aMinor == bMinor && ((a - b + 12) % 12 == 1 || (b - a + 12) % 12 == 1)
    }

    const val BPM_TOLERANCE = 0.06

    /** Within ±6% after half/double-time folding: the engine's beatmix rule. */
    fun tempoMixable(a: Double, b: Double): Boolean {
        if (a <= 0 || b <= 0) return false
        return listOf(b, b * 2, b / 2).any { kotlin.math.abs(it / a - 1) <= BPM_TOLERANCE }
    }
}
