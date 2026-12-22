package com.needledrop.spike

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.sin

/**
 * One tone stream pinned to one output device: a short beep every half second (120 BPM).
 * [offsetSec] shifts the beeps so the two streams alternate and are easy to tell apart.
 */
class ToneStream(private val device: AudioDeviceInfo, private val hz: Double, private val offsetSec: Double, private val gain: Float) {
    private val rate = 48_000
    private val track: AudioTrack = AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
        .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
        .setTransferMode(AudioTrack.MODE_STREAM)
        .setBufferSizeInBytes(AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT) * 2)
        .build()
    @Volatile private var running = false
    private var thread: Thread? = null

    val wantedId: Int get() = device.id
    val routedId: Int? get() = track.routedDevice?.id
    val routedName: String get() = track.routedDevice?.let { "${it.productName} (${CueRouting.typeName(it.type)})" } ?: "—"
    val underruns: Int get() = track.underrunCount

    fun start() {
        track.setPreferredDevice(device)
        running = true
        track.play()
        thread = Thread({
            val buf = FloatArray(960 * 2)
            var n = 0L
            while (running) {
                for (i in 0 until buf.size / 2) {
                    val t = n++ / rate.toDouble() + offsetSec
                    val inBeep = (t % 0.5) < 0.12
                    val x = if (inBeep) (gain * sin(2 * PI * hz * t)).toFloat() else 0f
                    buf[2 * i] = x
                    buf[2 * i + 1] = x
                }
                track.write(buf, 0, buf.size, AudioTrack.WRITE_BLOCKING)
            }
        }, "tone-$hz").apply { start() }
    }

    fun stop() {
        running = false
        thread?.join(500)
        track.stop()
        track.release()
    }
}
