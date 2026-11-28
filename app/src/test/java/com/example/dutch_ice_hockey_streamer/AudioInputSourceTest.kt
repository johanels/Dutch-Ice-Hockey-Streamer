package com.example.dutch_ice_hockey_streamer

import android.media.AudioDeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioInputSourceTest {
    @Test
    fun externalInputsTakePriorityOverPhoneMicrophone() {
        val phone = AudioInputSource.priority(AudioDeviceInfo.TYPE_BUILTIN_MIC)
        for (type in listOf(
            AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_ACCESSORY, AudioDeviceInfo.TYPE_LINE_ANALOG,
            AudioDeviceInfo.TYPE_LINE_DIGITAL,
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_BLE_HEADSET
        )) {
            assertTrue(AudioInputSource.priority(type) < phone)
        }
        assertEquals(Int.MAX_VALUE, AudioInputSource.priority(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        assertEquals(Int.MAX_VALUE, AudioInputSource.priority(AudioDeviceInfo.TYPE_REMOTE_SUBMIX))
    }

    @Test
    fun iconsDescribeActualDeviceTypeAndInactiveCapture() {
        assertEquals(AudioInputSource.NONE, AudioInputSource.fromDeviceType(null))
        assertEquals(AudioInputSource.PHONE, AudioInputSource.fromDeviceType(AudioDeviceInfo.TYPE_BUILTIN_MIC))
        assertEquals(AudioInputSource.USB, AudioInputSource.fromDeviceType(AudioDeviceInfo.TYPE_USB_HEADSET))
        assertEquals(AudioInputSource.WIRED, AudioInputSource.fromDeviceType(AudioDeviceInfo.TYPE_WIRED_HEADSET))
        assertEquals(AudioInputSource.BLUETOOTH, AudioInputSource.fromDeviceType(AudioDeviceInfo.TYPE_BLE_HEADSET))
    }
}
