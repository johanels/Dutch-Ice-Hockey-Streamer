package com.example.dutch_ice_hockey_streamer

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import com.example.dutch_ice_hockey_streamer.logging.AppLog as Log
import java.io.Closeable

/** Local playback never uses a USB microphone's output endpoint. */
class AudioOutputRouting(context: Context, private val track: AudioTrack) : Closeable {
    private val manager = context.getSystemService(AudioManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var closed = false
    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = refresh()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = refresh()

        private fun refresh() {
            try {
                updatePreference()
            } catch (e: IllegalStateException) {
                Log.e(TAG, "Could not update playback output", e)
                // Do not continue audible playback through an unsupported default route.
                synchronized(this@AudioOutputRouting) {
                    if (!closed) track.pause()
                }
            }
        }
    }

    init {
        try {
            updatePreference()
            manager.registerAudioDeviceCallback(deviceCallback, handler)
        } catch (e: RuntimeException) {
            close()
            throw e
        }
    }

    @Synchronized
    private fun updatePreference() {
        if (closed) return
        val device = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .filter { priority(it.type) != Int.MAX_VALUE }
            .minByOrNull { priority(it.type) }
            ?: throw IllegalStateException("No phone speaker or Bluetooth headphone output is available")
        check(track.setPreferredDevice(device)) {
            "Could not route playback to ${device.productName}"
        }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        manager.unregisterAudioDeviceCallback(deviceCallback)
    }

    companion object {
        private const val TAG = "AudioOutputRouting"

        internal fun priority(type: Int): Int = when (type) {
            AudioDeviceInfo.TYPE_BLE_HEADSET -> 0
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> 1
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> 2
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> 3
            else -> Int.MAX_VALUE
        }
    }
}
