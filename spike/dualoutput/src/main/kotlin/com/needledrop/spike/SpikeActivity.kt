package com.needledrop.spike

import android.app.Activity
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.VolumeProvider
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.sin

/**
 * Throwaway spike. Answers two questions on the owner's phone:
 * 1. Can one app play to a Bluetooth speaker and wired/USB-C headphones at the same time?
 * 2. Do hardware volume keys reach an app-defined 0..100 volume with the screen locked?
 */
class SpikeActivity : Activity() {
    private lateinit var log: TextView
    private val am by lazy { getSystemService(AudioManager::class.java) }
    private val tracks = mutableListOf<AudioTrack>()
    @Volatile private var playing = false
    private var session: MediaSession? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 32, 32, 32) }
        fun button(label: String, action: () -> Unit) =
            col.addView(Button(this).apply { text = label; setOnClickListener { action() } })
        button("1. List output devices") { listDevices() }
        button("2. Play both: 440 Hz -> Bluetooth, 880 Hz -> headphones") { playBoth() }
        button("Stop tones") { stopTones() }
        button("3. Start volume-key test (0..100)") { startVolumeTest() }
        log = TextView(this).apply { textSize = 15f }
        col.addView(log)
        setContentView(ScrollView(this).apply { addView(col) })
        listDevices()
    }

    private fun say(s: String) = runOnUiThread { log.append(s + "\n") }

    private fun name(d: AudioDeviceInfo) = "${typeName(d.type)} '${d.productName}' id=${d.id}"

    private fun typeName(t: Int) = when (t) {
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "BT_A2DP"
        AudioDeviceInfo.TYPE_BLE_SPEAKER -> "BLE_SPEAKER"
        AudioDeviceInfo.TYPE_BLE_HEADSET -> "BLE_HEADSET"
        AudioDeviceInfo.TYPE_USB_HEADSET -> "USB_HEADSET"
        AudioDeviceInfo.TYPE_USB_DEVICE -> "USB_DEVICE"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "WIRED_HEADPHONES"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "WIRED_HEADSET"
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "PHONE_SPEAKER"
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "EARPIECE"
        else -> "type$t"
    }

    private fun outputs() = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()

    private fun listDevices() {
        say("--- Output devices (${android.os.Build.MODEL}, Android ${android.os.Build.VERSION.RELEASE}) ---")
        outputs().forEach { say(name(it)) }
    }

    private fun tone(hz: Double, device: AudioDeviceInfo?): AudioTrack {
        val rate = 48000
        val t = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                .setSampleRate(rate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
            .setBufferSizeInBytes(rate * 2 * 4 / 5)
            .build()
        if (device != null) say("setPreferredDevice(${name(device)}) -> ${t.setPreferredDevice(device)}")
        thread(name = "tone$hz") {
            val buf = FloatArray(960 * 2)
            var phase = 0.0
            t.play()
            while (playing) {
                for (i in 0 until 960) {
                    val v = (0.2 * sin(phase)).toFloat()
                    buf[2 * i] = v; buf[2 * i + 1] = v
                    phase += 2 * PI * hz / rate
                }
                t.write(buf, 0, buf.size, AudioTrack.WRITE_BLOCKING)
            }
            t.stop(); t.release()
        }
        return t
    }

    private fun playBoth() {
        stopTones()
        val outs = outputs()
        val bt = outs.firstOrNull { it.type in setOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_BLE_HEADSET) }
        val hp = outs.firstOrNull { it.type in setOf(AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET) }
        if (bt == null) say("!! No Bluetooth output connected")
        if (hp == null) say("!! No wired/USB-C headphones connected")
        playing = true
        tracks += tone(440.0, bt)
        tracks += tone(880.0, hp)
        log.postDelayed({
            tracks.forEachIndexed { i, t ->
                val r = t.routedDevice
                say("Tone ${if (i == 0) "440 Hz (wanted BT)" else "880 Hz (wanted headphones)"} actually routed to: ${r?.let { name(it) } ?: "unknown"}")
            }
            say("LISTEN: low tone only in speaker AND high tone only in headphones = PASS")
        }, 1500)
    }

    private fun stopTones() {
        playing = false
        tracks.clear()
    }

    private fun startVolumeTest() {
        session?.release()
        val provider = object : VolumeProvider(VOLUME_CONTROL_ABSOLUTE, 100, 50) {
            override fun onAdjustVolume(direction: Int) {
                currentVolume = (currentVolume + direction).coerceIn(0, 100)
                say("Volume key -> $currentVolume  (at ${java.text.DateFormat.getTimeInstance().format(java.util.Date())})")
            }
            override fun onSetVolumeTo(volume: Int) {
                currentVolume = volume.coerceIn(0, 100)
                say("Volume set -> $currentVolume")
            }
        }
        session = MediaSession(this, "spike").apply {
            setPlaybackToRemote(provider)
            setPlaybackState(PlaybackState.Builder()
                .setState(PlaybackState.STATE_PLAYING, 0, 1f)
                .setActions(PlaybackState.ACTION_PLAY_PAUSE).build())
            isActive = true
        }
        say("Volume test running (starts at 50). Press volume keys unlocked, then LOCK the screen, press keys, unlock and read the log. Try folded (cover screen) and unfolded.")
    }

    override fun onDestroy() {
        stopTones()
        session?.release()
        super.onDestroy()
    }
}
