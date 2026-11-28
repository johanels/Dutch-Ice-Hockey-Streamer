package com.example.dutch_ice_hockey_streamer

import android.media.AudioDeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioOutputRoutingTest {
    @Test
    fun bluetoothHeadphonesTakePriorityOverSpeaker() {
        val speaker = AudioOutputRouting.priority(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        for (type in listOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_BLE_HEADSET
        )) {
            assertTrue(AudioOutputRouting.priority(type) < speaker)
        }
    }

    @Test
    fun usbAndOtherOutputsAreNeverSelected() {
        for (type in listOf(
            AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_ACCESSORY, AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, AudioDeviceInfo.TYPE_LINE_ANALOG
        )) {
            assertEquals(Int.MAX_VALUE, AudioOutputRouting.priority(type))
        }
    }
}
