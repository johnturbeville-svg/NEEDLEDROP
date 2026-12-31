package com.needledrop.engine

import com.needledrop.domain.engine.DjApi
import com.needledrop.domain.engine.DjStatus
import com.needledrop.domain.engine.Edges
import com.needledrop.domain.engine.EngineApi
import com.needledrop.domain.engine.EngineEvent
import com.needledrop.domain.engine.FastAnalysis
import com.needledrop.domain.engine.FullAnalysis

/**
 * JNI facade over the C++ audio core (core/) and its Oboe output.
 * File descriptors passed in are owned (and closed) by native code: pass ParcelFileDescriptor.detachFd().
 */
class NativeEngine : EngineApi, DjApi {
    private var handle: Long = nativeCreate()

    fun start(): Boolean = nativeStart(handle)
    fun stop() = nativeStop(handle)

    fun release() {
        if (handle != 0L) {
            nativeDestroy(handle)
            handle = 0L
        }
    }

    override fun playNow(fd: Int, ext: String, gainDb: Double, edges: Edges, token: Long, startSec: Double) =
        nativePlayNow(handle, fd, ext, gainDb, edges.toArray(), token, startSec)

    override fun setNext(fd: Int, ext: String, gainDb: Double, edges: Edges, token: Long) =
        nativeSetNext(handle, fd, ext, gainDb, edges.toArray(), token)

    override fun clearNext() = nativeClearNext(handle)
    override fun dropAll() = nativeDropAll(handle)
    override fun skip() = nativeSkip(handle)
    override fun pause() = nativePause(handle)
    override fun resume() = nativeResume(handle)
    override fun setMasterGain(linear: Float) = nativeSetMasterGain(handle, linear)
    override fun setSpeakerEq(gainsDb: FloatArray, mono: Boolean) {
        require(gainsDb.size == 5)
        nativeSetSpeakerEq(handle, gainsDb, mono)
    }
    override fun lastCallFade(seconds: Double) = nativeLastCallFade(handle, seconds)
    override fun cancelLastCallFade() = nativeCancelLastCallFade(handle)
    override fun positionSec(): Double = nativePositionSec(handle)
    override fun nextTransitionAtSec(): Double = nativeNextTransitionAtSec(handle)
    override fun mixing(): Boolean = nativeMixing(handle)
    override fun setBeatmixAllowed(on: Boolean) = nativeSetBeatmixAllowed(handle, on)
    override fun nextTransitionKind(): Int = nativeNextTransitionKind(handle)

    /** Latency calibration: clicks over silence (music holds its place) until [stopClicks]. */
    fun startClicks(bpm: Double) = nativeStartClicks(handle, bpm)
    fun stopClicks() = nativeStopClicks(handle)
    /** CLOCK_MONOTONIC ns at which each click since the last call left the engine. */
    fun clickTimesNs(): LongArray = nativeClickTimesNs(handle)
    /** Oboe's write-to-speaker estimate; null while the output is closed or it can't tell. */
    fun outputLatencyMs(): Int? = nativeOutputLatencyMs(handle).takeIf { it >= 0 }
    /** AudioDeviceInfo id of the routed output; 0 if unknown. */
    fun outputDeviceId(): Int = nativeOutputDeviceId(handle)

    override fun enterDj() = nativeEnterDj(handle)
    override fun exitDj() = nativeExitDj(handle)
    override fun djLoad(deck: Int, fd: Int, ext: String, gainDb: Double, edges: Edges, token: Long, startSec: Double) =
        nativeDjLoad(handle, deck, fd, ext, gainDb, edges.toArray(), token, startSec)
    override fun djPlay(deck: Int, on: Boolean) = nativeDjPlay(handle, deck, on)
    override fun djSetFader(deck: Int, level: Float) = nativeDjSetFader(handle, deck, level)
    override fun djSetCrossfader(x: Float) = nativeDjSetCrossfader(handle, x)
    override fun djSetEq(deck: Int, low: Float, mid: Float, high: Float) = nativeDjSetEq(handle, deck, low, mid, high)
    override fun djSetPitch(deck: Int, ratio: Double) = nativeDjSetPitch(handle, deck, ratio)
    override fun djBend(deck: Int, dir: Int) = nativeDjBend(handle, deck, dir)
    override fun djSetKeyLock(deck: Int, on: Boolean) = nativeDjSetKeyLock(handle, deck, on)
    override fun djSetLoop(deck: Int, beats: Int) = nativeDjSetLoop(handle, deck, beats)
    override fun djSync(deck: Int) = nativeDjSync(handle, deck)
    override fun djSetGrid(deck: Int, bpm: Double, firstBeatSec: Double, downbeatPhase: Int, steadiness: Double) =
        nativeDjSetGrid(handle, deck, bpm, firstBeatSec, downbeatPhase, steadiness)
    override fun djStatus(): DjStatus = DjStatus.fromArray(nativeDjStatus(handle))
    override fun startRecording() = nativeStartRecording(handle)
    override fun stopRecording() = nativeStopRecording(handle)
    override fun recordedFrames(maxFrames: Int): FloatArray = nativeRecordedFrames(handle, maxFrames)
    override fun recordDroppedFrames(): Long = nativeRecordDroppedFrames(handle)

    override fun pollEvents(): List<EngineEvent> {
        val raw = nativePollEvents(handle)
        return (raw.indices step 2).mapNotNull { EngineEvent.fromNative(raw[it].toInt(), raw[it + 1]) }
    }

    companion object {
        init {
            System.loadLibrary("needledrop")
        }

        val version: String get() = nativeVersion()

        /** Fast analysis (loudness + edges). Takes ownership of [fd]. */
        fun analyzeFast(fd: Int, ext: String): FastAnalysis? = nativeAnalyzeFast(fd, ext)?.let(FastAnalysis::fromArray)

        /** Closes [fd]. Null if the file can't be decoded. */
        fun analyzeFull(fd: Int, ext: String): FullAnalysis? = nativeAnalyzeFull(fd, ext)?.let(FullAnalysis::fromArray)

        /** Peak per 1/[pointsPerSec] s for the DJ deck's scrolling waveform. Takes ownership of [fd]. */
        fun zoomWaveform(fd: Int, ext: String, pointsPerSec: Int): FloatArray? = nativeZoomWaveform(fd, ext, pointsPerSec)

        fun computeGainDb(lufs: Double, target: Double): Double = nativeComputeGainDb(lufs, target)

        fun volumeStepToGain(step: Int, totalSteps: Int, capStep: Int): Float =
            nativeVolumeStepToGain(step, totalSteps, capStep)

        @JvmStatic private external fun nativeVersion(): String
        @JvmStatic private external fun nativeCreate(): Long
        @JvmStatic private external fun nativeDestroy(h: Long)
        @JvmStatic private external fun nativeStart(h: Long): Boolean
        @JvmStatic private external fun nativeStop(h: Long)
        @JvmStatic private external fun nativePlayNow(h: Long, fd: Int, ext: String, gainDb: Double, edges: DoubleArray, token: Long, startSec: Double): Boolean
        @JvmStatic private external fun nativeSetNext(h: Long, fd: Int, ext: String, gainDb: Double, edges: DoubleArray, token: Long): Boolean
        @JvmStatic private external fun nativeClearNext(h: Long)
        @JvmStatic private external fun nativeDropAll(h: Long)
        @JvmStatic private external fun nativeSkip(h: Long)
        @JvmStatic private external fun nativePause(h: Long)
        @JvmStatic private external fun nativeResume(h: Long)
        @JvmStatic private external fun nativeSetMasterGain(h: Long, g: Float)
        @JvmStatic private external fun nativeSetSpeakerEq(h: Long, gainsDb: FloatArray, mono: Boolean)
        @JvmStatic private external fun nativeLastCallFade(h: Long, seconds: Double)
        @JvmStatic private external fun nativeCancelLastCallFade(h: Long)
        @JvmStatic private external fun nativePositionSec(h: Long): Double
        @JvmStatic private external fun nativeNextTransitionAtSec(h: Long): Double
        @JvmStatic private external fun nativeMixing(h: Long): Boolean
        @JvmStatic private external fun nativeStartClicks(h: Long, bpm: Double)
        @JvmStatic private external fun nativeStopClicks(h: Long)
        @JvmStatic private external fun nativeClickTimesNs(h: Long): LongArray
        @JvmStatic private external fun nativeOutputLatencyMs(h: Long): Int
        @JvmStatic private external fun nativeOutputDeviceId(h: Long): Int
        @JvmStatic private external fun nativeSetBeatmixAllowed(h: Long, on: Boolean)
        @JvmStatic private external fun nativeNextTransitionKind(h: Long): Int
        @JvmStatic private external fun nativePollEvents(h: Long): LongArray
        @JvmStatic private external fun nativeAnalyzeFast(fd: Int, ext: String): DoubleArray?
        @JvmStatic private external fun nativeAnalyzeFull(fd: Int, ext: String): DoubleArray?
        @JvmStatic private external fun nativeComputeGainDb(lufs: Double, target: Double): Double
        @JvmStatic private external fun nativeEnterDj(h: Long)
        @JvmStatic private external fun nativeExitDj(h: Long)
        @JvmStatic private external fun nativeDjLoad(h: Long, deck: Int, fd: Int, ext: String, gainDb: Double, edges: DoubleArray, token: Long, startSec: Double): Boolean
        @JvmStatic private external fun nativeDjPlay(h: Long, deck: Int, on: Boolean)
        @JvmStatic private external fun nativeDjSetFader(h: Long, deck: Int, level: Float)
        @JvmStatic private external fun nativeDjSetCrossfader(h: Long, x: Float)
        @JvmStatic private external fun nativeDjSetEq(h: Long, deck: Int, low: Float, mid: Float, high: Float)
        @JvmStatic private external fun nativeDjSetPitch(h: Long, deck: Int, ratio: Double)
        @JvmStatic private external fun nativeDjBend(h: Long, deck: Int, dir: Int)
        @JvmStatic private external fun nativeDjSetKeyLock(h: Long, deck: Int, on: Boolean)
        @JvmStatic private external fun nativeDjSetLoop(h: Long, deck: Int, beats: Int)
        @JvmStatic private external fun nativeDjSync(h: Long, deck: Int)
        @JvmStatic private external fun nativeDjSetGrid(h: Long, deck: Int, bpm: Double, firstBeatSec: Double, downbeatPhase: Int, steadiness: Double)
        @JvmStatic private external fun nativeDjStatus(h: Long): DoubleArray
        @JvmStatic private external fun nativeStartRecording(h: Long)
        @JvmStatic private external fun nativeStopRecording(h: Long)
        @JvmStatic private external fun nativeRecordedFrames(h: Long, maxFrames: Int): FloatArray
        @JvmStatic private external fun nativeRecordDroppedFrames(h: Long): Long
        @JvmStatic private external fun nativeZoomWaveform(fd: Int, ext: String, pointsPerSec: Int): FloatArray?
        @JvmStatic private external fun nativeVolumeStepToGain(step: Int, total: Int, cap: Int): Float
    }
}
