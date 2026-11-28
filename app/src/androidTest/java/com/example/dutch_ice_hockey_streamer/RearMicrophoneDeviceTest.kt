package com.example.dutch_ice_hockey_streamer

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pedro.encoder.Frame
import com.pedro.encoder.input.audio.GetMicrophoneData
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RearMicrophoneDeviceTest {
    private fun contextWithPermission() =
        InstrumentationRegistry.getInstrumentation().let { instrumentation ->
            instrumentation.targetContext.also { context ->
                if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    instrumentation.uiAutomation.grantRuntimePermission(
                        context.packageName, Manifest.permission.RECORD_AUDIO
                    )
                }
            }
        }

    @Test
    fun camcorderCaptureReportsActualMicrophoneRoute() {
        val context = contextWithPermission()
        val record = AudioRecord.Builder()
            .setAudioSource(RearMicrophone.AUDIO_SOURCE)
            .setAudioFormat(
                AudioFormat.Builder().setSampleRate(48_000)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
            )
            .setBufferSizeInBytes(40_960)
            .build()
        val source = AtomicReference(AudioInputSource.NONE)
        var routing: MicrophoneRouting? = null
        try {
            routing = RearMicrophone.configure(context, record, source::set)
            assertTrue(record.preferredDevice != null)
            record.startRecording()
            val buffer = ByteArray(4_096)
            assertTrue(record.read(buffer, 0, buffer.size) > 0)
            routing.refreshSource()
            assertEquals(AudioInputSource.fromDeviceType(record.routedDevice?.type), source.get())
            assertTrue(source.get() != AudioInputSource.NONE)
        } finally {
            routing?.close()
            if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) record.stop()
            record.release()
        }
        assertEquals(AudioInputSource.NONE, source.get())
    }

    @Test
    fun encoderSourceDeliversPcmAndRestartsWithConfiguredFormat() {
        val input = AtomicReference(AudioInputSource.NONE)
        val source = RearMicrophoneSource(contextWithPermission(), input::set)
        try {
            for (stereo in listOf(false, true)) {
                assertTrue(source.init(48_000, stereo, false, false))
                assertEquals(48_000, source.sampleRate)
                assertEquals(stereo, source.isStereo)
                val received = CountDownLatch(1)
                source.start(object : GetMicrophoneData {
                    override fun inputPCMData(frame: Frame) {
                        if (frame.size > 0 && frame.timeStamp > 0) received.countDown()
                    }
                })
                assertTrue("Rear microphone must deliver PCM", received.await(5, TimeUnit.SECONDS))
                assertTrue(source.isRunning())
                assertTrue(input.get() != AudioInputSource.NONE)
                source.stop()
                assertFalse(source.isRunning())
                assertEquals(AudioInputSource.NONE, input.get())
            }
        } finally {
            source.release()
        }
    }
}
