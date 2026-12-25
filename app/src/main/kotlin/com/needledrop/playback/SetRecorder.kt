package com.needledrop.playback

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Log
import com.needledrop.domain.engine.DjApi
import java.nio.ByteOrder
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

/**
 * Records the speaker output (after the limiter) to Music/Needledrop/Recordings as M4A (AAC LC, 192 kbps, 48 kHz
 * stereo). Its own thread drains the engine's recording ring every 20 ms; if it falls behind, the engine drops
 * audio from the recording (never from the party) and [hadGap] turns true.
 */
class SetRecorder(private val context: Context, private val engine: DjApi) {
    @Volatile var recording = false
        private set
    @Volatile var elapsedSec = 0
        private set
    @Volatile var hadGap = false
        private set
    /** The last recording stopped by itself on an error (what was recorded is kept). */
    @Volatile var failed = false
        private set

    private var thread: Thread? = null
    @Volatile private var stopRequested = false

    private class Output(val uri: Uri, val pfd: ParcelFileDescriptor, val muxer: MediaMuxer, val codec: MediaCodec)

    fun start(): Boolean {
        if (recording) return true
        val out = open() ?: return false
        stopRequested = false
        hadGap = false
        failed = false
        elapsedSec = 0
        engine.startRecording()
        recording = true
        thread = Thread({ run(out) }, "SetRecorder").apply { start() }
        return true
    }

    /** Finishes the file (it appears in the music library) and waits for the encoder to flush. */
    fun stop() {
        if (!recording) return
        engine.stopRecording()
        stopRequested = true
        thread?.join()
        thread = null
        recording = false
    }

    private fun open(): Output? {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, fileName(LocalDateTime.now()))
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/mp4")
            put(MediaStore.Audio.Media.RELATIVE_PATH, RELATIVE_PATH)
            put(MediaStore.Audio.Media.IS_PENDING, 1)  // hidden until finished; Android removes stale pending items
        }
        val uri = resolver.insert(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values) ?: return null
        var pfd: ParcelFileDescriptor? = null
        var muxer: MediaMuxer? = null
        return try {
            pfd = resolver.openFileDescriptor(uri, "rw") ?: error("no descriptor")
            muxer = MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 2).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, CHUNK_FRAMES * 4)
            }
            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            Output(uri, pfd, muxer, codec)
        } catch (e: Exception) {
            Log.w(TAG, "can't start recording", e)
            muxer?.release()
            pfd?.close()
            resolver.delete(uri, null, null)
            null
        }
    }

    private fun run(out: Output) {
        val floats = FloatArray(CHUNK_FRAMES * 2)
        val shorts = ShortArray(CHUNK_FRAMES * 2)
        val info = MediaCodec.BufferInfo()
        var framesIn = 0L
        var track = -1
        var ok = true
        var draining = false

        fun drainOutput(): Boolean {  // true once the encoder has emitted end of stream
            while (true) {
                val i = out.codec.dequeueOutputBuffer(info, if (draining) 10_000 else 0)
                when {
                    i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        track = out.muxer.addTrack(out.codec.outputFormat)
                        out.muxer.start()
                    }
                    i >= 0 -> {
                        val buf = out.codec.getOutputBuffer(i)
                        if (buf != null && info.size > 0 && track >= 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            out.muxer.writeSampleData(track, buf, info)
                        }
                        out.codec.releaseOutputBuffer(i, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return true
                    }
                    else -> return false  // try again later
                }
            }
        }

        try {
            while (true) {
                val last = stopRequested  // read before draining: everything recorded before stop() is kept
                var got = engine.recordedFrames(CHUNK_FRAMES)
                while (got.isNotEmpty()) {
                    val frames = got.size / 2
                    got.copyInto(floats)
                    toPcm16(floats, shorts, frames * 2)
                    var done = 0
                    while (done < frames) {
                        val idx = out.codec.dequeueInputBuffer(10_000)
                        if (idx < 0) { drainOutput(); continue }
                        val buf = out.codec.getInputBuffer(idx)!!.order(ByteOrder.nativeOrder())
                        val n = minOf(frames - done, buf.remaining() / 4)
                        buf.asShortBuffer().put(shorts, done * 2, n * 2)
                        out.codec.queueInputBuffer(idx, 0, n * 4, framesIn * 1_000_000 / RATE, 0)
                        framesIn += n
                        done += n
                    }
                    drainOutput()
                    got = engine.recordedFrames(CHUNK_FRAMES)
                }
                elapsedSec = (framesIn / RATE).toInt()
                if (engine.recordDroppedFrames() > 0) hadGap = true
                if (last) break
                Thread.sleep(DRAIN_MS)
            }
            draining = true
            var idx = -1
            while (idx < 0) idx = out.codec.dequeueInputBuffer(10_000).also { if (it < 0) drainOutput() }
            out.codec.queueInputBuffer(idx, 0, 0, framesIn * 1_000_000 / RATE, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            var tries = 0
            while (!drainOutput()) check(++tries < 300) { "encoder never finished" }  // ~3 s: stop() must return
        } catch (e: Exception) {
            Log.w(TAG, "recording failed", e)
            ok = false
        }
        finish(out, trackStarted = track >= 0)
        if (!ok && !stopRequested) {  // died mid-set: stop the engine's copy and let the UI know
            engine.stopRecording()
            failed = true
            recording = false
        }
    }

    private fun finish(out: Output, trackStarted: Boolean) {
        runCatching { out.codec.stop() }
        out.codec.release()
        val finalized = trackStarted && runCatching { out.muxer.stop() }.isSuccess
        runCatching { out.muxer.release() }
        out.pfd.close()
        val resolver = context.contentResolver
        if (keepFile(trackStarted, finalized)) {
            resolver.update(out.uri, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null)
        } else {
            resolver.delete(out.uri, null, null)
        }
    }

    companion object {
        private const val TAG = "SetRecorder"
        private const val RATE = 48_000  // the engine's output rate (OboeOutput::kSampleRate)
        private const val BIT_RATE = 192_000
        private const val CHUNK_FRAMES = 4096
        private const val DRAIN_MS = 20L
        const val RELATIVE_PATH = "Music/Needledrop/Recordings"
        private val NAME_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH.mm")

        fun fileName(t: LocalDateTime) = "Needledrop ${t.format(NAME_TIME)}.m4a"

        /** Whether the file stays in the library when recording ends, normally or on an error: whatever was recorded. */
        fun keepFile(trackStarted: Boolean, finalized: Boolean) = trackStarted && finalized

        /** Float samples to 16-bit, clamped to ±1 (NaN = silence). */
        fun toPcm16(src: FloatArray, dst: ShortArray, count: Int = src.size) {
            for (i in 0 until count) {
                val x = src[i]
                dst[i] = if (x.isNaN()) 0 else (x.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
            }
        }
    }
}
