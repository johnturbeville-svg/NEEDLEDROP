package com.needledrop.domain.engine

/** Mirrors nd::TrackTiming (edges plus the beat grid from the full pass). All times in seconds. */
data class Edges(
    val durationSec: Double,
    val leadingSilenceSec: Double,
    val endOfAudioSec: Double,
    val fadeStartSec: Double,
    val coldEnding: Boolean,
    val bpm: Double = 0.0,
    val firstBeatSec: Double = 0.0,
    val steadiness: Double = 0.0,
    /** False until the full analysis pass found a tempo: the engine then never beatmixes this song. */
    val hasGrid: Boolean = false,
    /** Grid beat index (mod 4) of the bar's "one"; -1 = not confident or not analysed. */
    val downbeatPhase: Int = -1,
) {
    init {
        listOf(durationSec, leadingSilenceSec, endOfAudioSec, fadeStartSec, bpm, firstBeatSec, steadiness).forEach {
            require(it.isFinite() && it >= 0.0) { "Edge times must be finite and >= 0: $this" }
        }
    }

    /** Layout: [fromArray]'s five values, then bpm, firstBeat, steadiness, hasGrid(1/0), downbeatPhase. */
    fun toArray() = doubleArrayOf(durationSec, leadingSilenceSec, endOfAudioSec, fadeStartSec, if (coldEnding) 1.0 else 0.0,
        bpm, firstBeatSec, steadiness, if (hasGrid) 1.0 else 0.0, downbeatPhase.toDouble())

    companion object {
        /** Layout: duration, leadingSilence, endOfAudio, fadeStart, cold(1)/fade(0). No grid. */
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

data class Chord(val startSec: Double, val root: Int, val minor: Boolean)  // root -1 = no chord

/** Second-pass analysis (beats, key, approximate chords, waveform overview). keyTonic -1 = no key; bpm 0 = no tempo. */
class FullAnalysis(
    val bpm: Double,
    val firstBeatSec: Double,
    val steadiness: Double,
    /** Grid beat index (mod 4) of the bar's "one"; -1 = not confident. */
    val downbeatPhase: Int,
    val downbeatConfidence: Double,
    val keyTonic: Int,
    val keyMinor: Boolean,
    val chords: List<Chord>,
    val waveform: FloatArray,
) {
    companion object {
        const val WAVEFORM_POINTS = 400

        /**
         * Layout: bpm, firstBeat, steadiness, downbeatPhase, downbeatConfidence, tonic, minor, keyConfidence, nChords,
         * (start, root, minor) x n, 400 waveform values.
         */
        fun fromArray(a: DoubleArray): FullAnalysis? {
            if (a.size < 9) return null
            val n = a[8].toInt()
            if (n < 0 || a.size != 9 + 3 * n + WAVEFORM_POINTS) return null
            val chords = List(n) { i -> Chord(a[9 + 3 * i], a[10 + 3 * i].toInt(), a[11 + 3 * i] != 0.0) }
            val wave = FloatArray(WAVEFORM_POINTS) { a[9 + 3 * n + it].toFloat() }
            return FullAnalysis(a[0], a[1], a[2], a[3].toInt(), a[4], a[5].toInt(), a[6] != 0.0, chords, wave)
        }
    }
}

sealed interface EngineEvent {
    val token: Long

    data class TrackStarted(override val token: Long) : EngineEvent
    data class NeedNext(override val token: Long) : EngineEvent
    data class TrackFailed(override val token: Long) : EngineEvent
    data class QueueEmpty(override val token: Long) : EngineEvent
    /** A DJ deck was cleared (played to its end, or live and then silent for 8 bars). */
    data class DeckDone(override val token: Long) : EngineEvent
    /** DJ Mode began; token = the song on deck A (-1 if none). */
    data class DjEntered(override val token: Long) : EngineEvent
    /** DJ Mode ended; token = the song the party carries on with (-1 if none). */
    data class DjExited(override val token: Long) : EngineEvent

    companion object {
        /** Maps nd::EngineEvent::Type ordinals. */
        fun fromNative(type: Int, token: Long): EngineEvent? = when (type) {
            0 -> TrackStarted(token)
            1 -> NeedNext(token)
            2 -> TrackFailed(token)
            3 -> QueueEmpty(token)
            4 -> DeckDone(token)
            5 -> DjEntered(token)
            6 -> DjExited(token)
            else -> null
        }
    }
}

/** What the playback layer needs from the audio engine. NativeEngine implements it; tests fake it. */
interface EngineApi {
    /** [startSec] ≥ 0 starts the song there (a seek) instead of at edges.leadingSilenceSec; the edges still plan the mix. */
    fun playNow(fd: Int, ext: String, gainDb: Double, edges: Edges, token: Long, startSec: Double = -1.0): Boolean
    fun setNext(fd: Int, ext: String, gainDb: Double, edges: Edges, token: Long): Boolean
    fun clearNext()
    /** Drops every song at once, no fade: the party is over (a later playNow starts clean). */
    fun dropAll()
    fun skip()
    fun pause()
    fun resume()
    fun setMasterGain(linear: Float)
    /** Five band gains in dB (60 / 230 / 910 / 3600 / 14000 Hz) and mono, for the speaker only (recordings stay clean). */
    fun setSpeakerEq(gainsDb: FloatArray, mono: Boolean)
    /** Fades the whole output and the recording to silence over [seconds], then holds at 0. */
    fun lastCallFade(seconds: Double)
    fun cancelLastCallFade()
    /** Applies to transitions planned from now on. */
    fun setBeatmixAllowed(on: Boolean)
    /** 0 cold, 1 fade, 2 beatmix; -1 when no next song is loaded. */
    fun nextTransitionKind(): Int
    fun positionSec(): Double
    fun nextTransitionAtSec(): Double
    /** True while an outgoing song is still audible (a mix into the next song, or a skip / play-now fade-out). */
    fun mixing(): Boolean
    fun pollEvents(): List<EngineEvent>
}
