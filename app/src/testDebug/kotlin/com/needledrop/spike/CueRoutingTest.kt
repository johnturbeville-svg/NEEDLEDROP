package com.needledrop.spike

import android.media.AudioDeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CueRoutingTest {
    private val phone = OutDevice(1, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "Phone speaker")
    private val bt = OutDevice(7, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "JBL Flip")
    private val usb = OutDevice(9, AudioDeviceInfo.TYPE_USB_HEADSET, "USB-C headphones")
    private val dongle = OutDevice(10, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, "3.5 mm dongle")

    @Test fun picksBluetoothSpeakerAndUsbHeadphones() {
        val p = CueRouting.pick(listOf(phone, usb, bt))
        assertEquals(bt, p.speaker)
        assertEquals(usb, p.cue)
    }

    @Test fun dongleCountsAsHeadphones() = assertEquals(dongle, CueRouting.pick(listOf(bt, dongle)).cue)

    @Test fun missingDevicesAreNull() {
        val p = CueRouting.pick(listOf(phone))
        assertNull(p.speaker)
        assertNull(p.cue)
    }

    @Test fun passOnlyWhenEachStreamLandsOnItsOwnDevice() {
        assertEquals(Verdict.PASS, CueRouting.verdict(speakerWanted = 7, speakerRouted = 7, cueWanted = 9, cueRouted = 9))
        // Android moved the cue onto the speaker (or vice versa): both sounds come out of one device
        assertEquals(Verdict.SAME_DEVICE, CueRouting.verdict(7, 7, 9, 7))
        assertEquals(Verdict.SAME_DEVICE, CueRouting.verdict(7, 9, 9, 9))
        // routed somewhere else entirely (e.g. the phone speaker)
        assertEquals(Verdict.MISROUTED, CueRouting.verdict(7, 1, 9, 9))
        // a stream isn't routed yet / failed to start
        assertEquals(Verdict.NOT_RUNNING, CueRouting.verdict(7, null, 9, 9))
    }
}
