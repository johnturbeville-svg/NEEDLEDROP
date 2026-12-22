package com.needledrop.spike

import android.media.AudioDeviceInfo

/** Debug-only spike (spec §11): can the phone play the master on Bluetooth and the cue on headphones at once? */
data class OutDevice(val id: Int, val type: Int, val name: String)

data class Pick(val speaker: OutDevice?, val cue: OutDevice?)

enum class Verdict(val text: String) {
    PASS("PASS: each sound is on its own device"),
    SAME_DEVICE("FAIL: Android put both sounds on one device"),
    MISROUTED("FAIL: a sound went to a different device than asked"),
    NOT_RUNNING("Not running (a stream didn't start or isn't routed yet)"),
}

object CueRouting {
    private val speakerTypes = listOf(
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_BLE_HEADSET,
    )
    private val cueTypes = listOf(
        AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_USB_DEVICE,
    )

    fun pick(devices: List<OutDevice>): Pick = Pick(
        speaker = speakerTypes.firstNotNullOfOrNull { t -> devices.firstOrNull { it.type == t } },
        cue = cueTypes.firstNotNullOfOrNull { t -> devices.firstOrNull { it.type == t } },
    )

    fun verdict(speakerWanted: Int, speakerRouted: Int?, cueWanted: Int, cueRouted: Int?): Verdict = when {
        speakerRouted == null || cueRouted == null -> Verdict.NOT_RUNNING
        speakerRouted == cueRouted -> Verdict.SAME_DEVICE
        speakerRouted != speakerWanted || cueRouted != cueWanted -> Verdict.MISROUTED
        else -> Verdict.PASS
    }

    fun typeName(type: Int): String = when (type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth (A2DP)"
        AudioDeviceInfo.TYPE_BLE_SPEAKER -> "Bluetooth LE speaker"
        AudioDeviceInfo.TYPE_BLE_HEADSET -> "Bluetooth LE headset"
        AudioDeviceInfo.TYPE_USB_HEADSET -> "USB headset"
        AudioDeviceInfo.TYPE_USB_DEVICE -> "USB audio device"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "Wired headphones"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired headset"
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Phone speaker"
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "Phone earpiece"
        else -> "Type $type"
    }
}
