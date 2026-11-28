package com.example.dutch_ice_hockey_streamer.replay

import android.media.MediaFormat
import java.io.File

internal object ReplayRuntime {
    fun fromMediaFormat(track: Int, format: MediaFormat): ReplayWire.Format {
        val mime = format.getString(MediaFormat.KEY_MIME) ?: ""
        val csd = mutableListOf<ByteArray>()
        for (key in listOf("csd-0", "csd-1")) {
            val bytes = runCatching { format.getByteBuffer(key)?.let { byteBuffer ->
                ByteArray(byteBuffer.remaining()).also(byteBuffer::get)
            } }.getOrNull()
            if (bytes != null) csd += bytes
        }
        val value = if (track == ReplayWire.VIDEO) {
            ReplayWire.Format(
                track,
                mime,
                format.getInteger(MediaFormat.KEY_WIDTH),
                format.getInteger(MediaFormat.KEY_HEIGHT),
                csd = csd
            )
        } else {
            ReplayWire.Format(
                track,
                mime,
                sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE),
                channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT),
                csd = csd
            )
        }
        ReplayWire.validate(value)
        return value
    }

    fun toMediaFormat(format: ReplayWire.Format): MediaFormat {
        ReplayWire.validate(format)
        val media = if (format.track == ReplayWire.VIDEO) {
            MediaFormat.createVideoFormat(format.mime, format.width, format.height)
        } else {
            MediaFormat.createAudioFormat(format.mime, format.sampleRate, format.channels)
        }
        format.csd.forEachIndexed { index, bytes ->
            val value = bytes.copyOf()
            media.setByteBuffer("csd-$index", java.nio.ByteBuffer.wrap(value))
        }
        if (format.track == ReplayWire.AUDIO) {
            media.setInteger(MediaFormat.KEY_SAMPLE_RATE, format.sampleRate)
            media.setInteger(MediaFormat.KEY_CHANNEL_COUNT, format.channels)
        }
        return media
    }

    fun delete(file: File) {
        runCatching { if (file.exists()) file.delete() }
    }
}
