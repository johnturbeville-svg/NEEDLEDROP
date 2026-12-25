package com.needledrop.domain.engine

/** Mirrors nd::DeckStatus. gain = fader² × crossfader; stretched = pitch, bend, key lock and sync apply. */
data class DeckStatus(
    val token: Long,
    val positionSec: Double,
    val speed: Double,
    val gain: Double,
    val playing: Boolean,
    val live: Boolean,
    val everLive: Boolean,
    val stretched: Boolean,
    val loopBeats: Int,
) {
    val empty get() = token < 0
}

data class DjStatus(val mode: Int, val decks: List<DeckStatus>) {
    companion object {
        const val PARTY = 0
        const val ENTERING = 1
        const val DJ = 2
        const val PER_DECK = 9

        /** Layout: mode, then per deck token, position, speed, gain, playing, live, everLive, stretched, loopBeats. */
        fun fromArray(a: DoubleArray): DjStatus {
            require(a.size == 1 + 2 * PER_DECK) { "DJ status needs ${1 + 2 * PER_DECK} values, got ${a.size}" }
            val decks = List(2) { d ->
                val o = 1 + d * PER_DECK
                DeckStatus(a[o].toLong(), a[o + 1], a[o + 2], a[o + 3], a[o + 4] != 0.0, a[o + 5] != 0.0,
                    a[o + 6] != 0.0, a[o + 7] != 0.0, a[o + 8].toInt())
            }
            return DjStatus(a[0].toInt(), decks)
        }
    }
}

/** DJ Mode and set recording on the audio engine. NativeEngine implements it; tests fake it. */
interface DjApi {
    fun enterDj()
    fun exitDj()
    /** Takes ownership of [fd]. False (and TrackFailed(token)) if the file can't be decoded. */
    fun djLoad(deck: Int, fd: Int, ext: String, gainDb: Double, edges: Edges, token: Long, startSec: Double): Boolean
    fun djPlay(deck: Int, on: Boolean)
    fun djSetFader(deck: Int, level: Float)
    fun djSetCrossfader(x: Float)
    fun djSetEq(deck: Int, low: Float, mid: Float, high: Float)
    fun djSetPitch(deck: Int, ratio: Double)
    fun djBend(deck: Int, dir: Int)
    fun djSetKeyLock(deck: Int, on: Boolean)
    /** 0 (off), 4, 8 or 16 beats. */
    fun djSetLoop(deck: Int, beats: Int)
    fun djSync(deck: Int)
    /** The DJ fixed the song's beat grid; the deck keeps playing. [steadiness] is what the party plans with after DJ Mode. */
    fun djSetGrid(deck: Int, bpm: Double, firstBeatSec: Double, downbeatPhase: Int, steadiness: Double)
    fun djStatus(): DjStatus
    fun startRecording()
    fun stopRecording()
    /** Interleaved stereo frames recorded since the last call (at most [maxFrames]). */
    fun recordedFrames(maxFrames: Int): FloatArray
    fun recordDroppedFrames(): Long
}
