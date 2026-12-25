package com.needledrop.domain.engine

/** Mirrors nd::EdgeAnalysis. All times in seconds. */
data class Edges(
    val durationSec: Double,
    val leadingSilenceSec: Double,
    val endOfAudioSec: Double,
    val fadeStartSec: Double,
    val coldEnding: Boolean,
) {
    init {
        listOf(durationSec, leadingSilenceSec, endOfAudioSec, fadeStartSec).forEach {
            require(it.isFinite() && it >= 0.0) { "Edge times must be finite and >= 0: $this" }
        }
    }

    fun toArray() = doubleArrayOf(durationSec, leadingSilenceSec, endOfAudioSec, fadeStartSec, if (coldEnding) 1.0 else 0.0)

    companion object {
        /** Layout: duration, leadingSilence, endOfAudio, fadeStart, cold(1)/fade(0). */
        fun fromArray(a: DoubleArray, offset: Int = 0) =
            Edges(a[offset], a[offset + 1], a[offset + 2], a[offset + 3], a[offset + 4] != 0.0)
    }
}

data class FastAnalysis(val integratedLufs: Double, val truePeakDbtp: Double, val edges: Edges) {
    companion object {
        /** Layout: lufs, truePeak, then [Edges.fromArray] layout. */
        fun fromArray(a: DoubleArray) = FastAnalysis(a[0], a[1], Edges.fromArray(a, 2))
    }
}

sealed interface EngineEvent {
    val token: Long

    data class TrackStarted(override val token: Long) : EngineEvent
    data class NeedNext(override val token: Long) : EngineEvent
    data class TrackFailed(override val token: Long) : EngineEvent
    data class QueueEmpty(override val token: Long) : EngineEvent

    companion object {
        /** Maps nd::EngineEvent::Type ordinals. */
        fun fromNative(type: Int, token: Long): EngineEvent? = when (type) {
            0 -> TrackStarted(token)
            1 -> NeedNext(token)
            2 -> TrackFailed(token)
            3 -> QueueEmpty(token)
            else -> null
        }
    }
}

/** What the playback layer needs from the audio engine. NativeEngine implements it; tests fake it. */
interface EngineApi {
    fun playNow(fd: Int, ext: String, gainDb: Double, edges: Edges, token: Long): Boolean
    fun setNext(fd: Int, ext: String, gainDb: Double, edges: Edges, token: Long): Boolean
    fun clearNext()
    fun skip()
    fun pause()
    fun resume()
    fun setMasterGain(linear: Float)
    fun positionSec(): Double
    fun nextTransitionAtSec(): Double
    fun pollEvents(): List<EngineEvent>
}
