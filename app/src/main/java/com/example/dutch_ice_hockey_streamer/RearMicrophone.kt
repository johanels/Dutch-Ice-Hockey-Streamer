package com.example.dutch_ice_hockey_streamer

import android.content.Context
import android.media.AudioRecord
import android.media.MediaRecorder
import com.pedro.encoder.Frame
import com.pedro.encoder.input.audio.CustomAudioEffect
import com.pedro.encoder.input.audio.GetMicrophoneData
import com.pedro.encoder.input.audio.MicrophoneManager
import com.pedro.encoder.input.sources.audio.AudioSource

/** External inputs take priority; phone pickup requests the rear side independently of the camera. */
object RearMicrophone {
    const val AUDIO_SOURCE = MediaRecorder.AudioSource.CAMCORDER

    fun configure(
        context: Context,
        record: AudioRecord,
        onSource: (AudioInputSource) -> Unit = {}
    ): MicrophoneRouting = MicrophoneRouting(context, record, onSource)
}

/** Retains RootEncoder's PCM processing and timestamps while configuring its actual AudioRecord. */
class RearMicrophoneSource(
    context: Context,
    onSource: (AudioInputSource) -> Unit = {}
) : AudioSource() {
    private var routing: MicrophoneRouting? = null
    private val manager = object : MicrophoneManager(object : GetMicrophoneData {
        override fun inputPCMData(frame: Frame) {
            routing?.refreshSource()
            getMicrophoneData?.inputPCMData(frame)
        }
    }) {
        override fun createMicrophone(
            audioSource: Int,
            sampleRate: Int,
            isStereo: Boolean,
            echoCanceler: Boolean,
            noiseSuppressor: Boolean
        ): Boolean {
            stop()
            if (!super.createMicrophone(
                    RearMicrophone.AUDIO_SOURCE, sampleRate, isStereo, echoCanceler, noiseSuppressor
                )) return false
            try {
                routing = RearMicrophone.configure(context.applicationContext, audioRecord, onSource)
            } catch (e: RuntimeException) {
                stop()
                throw e
            }
            return true
        }

        override fun stop() {
            routing?.close()
            routing = null
            super.stop()
        }
    }

    fun setAudioEffect(effect: CustomAudioEffect) = manager.setCustomAudioEffect(effect)

    override fun create(
        sampleRate: Int,
        isStereo: Boolean,
        echoCanceler: Boolean,
        noiseSuppressor: Boolean
    ): Boolean = manager.createMicrophone(
        RearMicrophone.AUDIO_SOURCE, sampleRate, isStereo, echoCanceler, noiseSuppressor
    )

    override fun start(getMicrophoneData: GetMicrophoneData) {
        if (manager.isRunning) return
        this.getMicrophoneData = getMicrophoneData
        check(manager.isCreated || manager.createMicrophone(
            RearMicrophone.AUDIO_SOURCE, sampleRate, isStereo, echoCanceler, noiseSuppressor
        )) { "Could not initialize the rear microphone" }
        manager.start()
    }

    override fun stop() {
        getMicrophoneData = null
        manager.stop()
    }

    override fun isRunning(): Boolean = manager.isRunning

    override fun release() = stop()
}
