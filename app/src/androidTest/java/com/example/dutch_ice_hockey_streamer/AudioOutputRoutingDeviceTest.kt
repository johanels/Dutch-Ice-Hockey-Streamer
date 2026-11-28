package com.example.dutch_ice_hockey_streamer

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AudioOutputRoutingDeviceTest {
    @Test
    fun actualPlaybackUsesSpeakerOrBluetoothAndNeverUsb() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
            )
            .setAudioFormat(
                AudioFormat.Builder().setSampleRate(48_000)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
            )
            .setBufferSizeInBytes(19_200)
            .build()
        var routing: AudioOutputRouting? = null
        try {
            routing = AudioOutputRouting(context, track)
            assertNotNull(track.preferredDevice)
            track.play()
            val silence = ByteArray(3_840)
            val deadline = SystemClock.elapsedRealtime() + 3_000
            while (SystemClock.elapsedRealtime() < deadline) {
                assertTrue(track.write(silence, 0, silence.size, AudioTrack.WRITE_BLOCKING) > 0)
                if (track.routedDevice?.id == track.preferredDevice?.id) break
            }
            val actual = track.routedDevice
            assertNotNull("Playback must have an actual route", actual)
            assertEquals(track.preferredDevice?.id, actual?.id)
            assertTrue(
                actual?.type in listOf(
                    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                    AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET
                )
            )
        } finally {
            routing?.close()
            track.pause()
            track.flush()
            track.release()
        }
    }
}
