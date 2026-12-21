package com.needledrop.domain

/** Key / tempo notation shared by song choice and display. */
object MusicNotation {
    /** Camelot wheel number 1..12 for a key (pitch class 0..11, C = 0). C major = 8B, A minor = 8A. */
    fun camelotNumber(tonic: Int, minor: Boolean): Int {
        val major = if (minor) (tonic + 3) % 12 else tonic  // relative major shares the number
        return (major * 7 + 7) % 12 + 1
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
