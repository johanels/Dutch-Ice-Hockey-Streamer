package com.example.dutch_ice_hockey_streamer

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRouting
import android.os.Handler
import android.os.Looper
import com.example.dutch_ice_hockey_streamer.logging.AppLog as Log
import java.io.Closeable

enum class AudioInputSource(val description: String) {
    NONE("Microphone inactive"),
    PHONE("Phone microphone"),
    WIRED("Wired external microphone"),
    USB("USB external microphone"),
    BLUETOOTH("Bluetooth microphone"),
    OTHER("Other audio input");

    companion object {
        fun fromDeviceType(type: Int?): AudioInputSource = when (type) {
            null -> NONE
            AudioDeviceInfo.TYPE_BUILTIN_MIC -> PHONE
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_LINE_ANALOG,
            AudioDeviceInfo.TYPE_LINE_DIGITAL -> WIRED
            AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_ACCESSORY -> USB
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET -> BLUETOOTH
            else -> OTHER
        }

        internal fun priority(type: Int): Int = when (fromDeviceType(type)) {
            USB -> 0
            WIRED -> 1
            BLUETOOTH -> 2
            PHONE -> 3
            else -> Int.MAX_VALUE
        }
    }
}

/** Keeps a recorder's preference in sync with hotplug events; reports its actual route, not preference. */
class MicrophoneRouting(
    context: Context,
    private val record: AudioRecord,
    private val onSource: (AudioInputSource) -> Unit
) : Closeable {
    private val manager = context.getSystemService(AudioManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var closed = false
    private val routeListener = AudioRouting.OnRoutingChangedListener { refreshSource() }
    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = updatePreference()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = updatePreference()
    }

    init {
        try {
            updatePreference()
            record.addOnRoutingChangedListener(routeListener, handler)
            manager.registerAudioDeviceCallback(deviceCallback, handler)
        } catch (e: RuntimeException) {
            close()
            throw e
        }
    }

    @Synchronized
    private fun updatePreference() {
        if (closed) return
        val device = manager.getDevices(AudioManager.GET_DEVICES_INPUTS)
            .filter { AudioInputSource.priority(it.type) != Int.MAX_VALUE }
            .minByOrNull { AudioInputSource.priority(it.type) }
        if (device == null) {
            Log.e("MicrophoneRouting", "No supported microphone is available")
        }
        if (!record.setPreferredDevice(device)) {
            Log.e("MicrophoneRouting", "Could not select microphone: ${device?.productName}")
        }
        val direction = if (device?.type == AudioDeviceInfo.TYPE_BUILTIN_MIC) {
            AudioRecord.MIC_DIRECTION_AWAY_FROM_USER
        } else {
            AudioRecord.MIC_DIRECTION_UNSPECIFIED
        }
        if (!record.setPreferredMicrophoneDirection(direction) &&
            direction == AudioRecord.MIC_DIRECTION_AWAY_FROM_USER
        ) {
            Log.w("MicrophoneRouting", "Rear direction unsupported; using camcorder pickup")
        }
        refreshSource()
    }

    @Synchronized
    fun refreshSource() {
        if (!closed) onSource(AudioInputSource.fromDeviceType(record.routedDevice?.type))
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        manager.unregisterAudioDeviceCallback(deviceCallback)
        record.removeOnRoutingChangedListener(routeListener)
        onSource(AudioInputSource.NONE)
    }
}
