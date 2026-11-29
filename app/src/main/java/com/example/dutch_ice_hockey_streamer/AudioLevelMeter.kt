package com.example.dutch_ice_hockey_streamer

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import com.example.dutch_ice_hockey_streamer.logging.AppLog as Log
import androidx.core.content.ContextCompat
import com.pedro.encoder.input.audio.CustomAudioEffect
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max

/** Per-channel PPM readings in dBFS. */
data class AudioLevels(val levels: List<Float>, val peaks: List<Float>) {
    companion object {
        const val FLOOR_DB = -60f
        val SILENT = AudioLevels(listOf(FLOOR_DB, FLOOR_DB), listOf(FLOOR_DB, FLOOR_DB))
    }
}

/**
 * Peak programme meter fed with 16-bit little-endian interleaved PCM. Uses instant attack,
 * IEC Type I style decay (20 dB in 1.7 s) and a short peak hold.
 */
class AudioLevelMeter {
    private val _levels = MutableStateFlow(AudioLevels.SILENT)
    val levels: StateFlow<AudioLevels> = _levels.asStateFlow()
    private val _inputSource = MutableStateFlow(AudioInputSource.NONE)
    val inputSource: StateFlow<AudioInputSource> = _inputSource.asStateFlow()

    fun updateInputSource(source: AudioInputSource) {
        _inputSource.value = source
    }

    @Volatile
    var channels: Int = 2

    private var display = FloatArray(2) { AudioLevels.FLOOR_DB }
    private var hold = FloatArray(2) { AudioLevels.FLOOR_DB }
    private var holdSince = LongArray(2)
    private var lastNanos = 0L

    @Synchronized
    fun analyze(pcm: ByteArray, size: Int = pcm.size) {
        val ch = channels.coerceIn(1, 2)
        if (display.size != ch) {
            display = FloatArray(ch) { AudioLevels.FLOOR_DB }
            hold = FloatArray(ch) { AudioLevels.FLOOR_DB }
            holdSince = LongArray(ch)
        }
        val peaks = IntArray(ch)
        var i = 0
        var c = 0
        val end = size - (size % 2)
        while (i < end) {
            val sample = (pcm[i].toInt() and 0xFF) or (pcm[i + 1].toInt() shl 8)
            val a = abs(sample.toShort().toInt())
            if (a > peaks[c]) peaks[c] = a
            c = (c + 1) % ch
            i += 2
        }

        val now = System.nanoTime()
        val dt = if (lastNanos == 0L) 0f else ((now - lastNanos) / 1e9f).coerceAtMost(0.5f)
        lastNanos = now
        for (n in 0 until ch) {
            val db = if (peaks[n] == 0) AudioLevels.FLOOR_DB
            else max(AudioLevels.FLOOR_DB, 20f * log10(peaks[n] / 32768f))
            display[n] = max(db, display[n] - DECAY_DB_PER_SEC * dt)
            if (db >= hold[n] || now - holdSince[n] > PEAK_HOLD_NANOS) {
                hold[n] = db
                holdSince[n] = now
            }
        }
        _levels.value = AudioLevels(display.toList(), hold.toList())
    }

    @Synchronized
    fun reset() {
        display.fill(AudioLevels.FLOOR_DB)
        hold.fill(AudioLevels.FLOOR_DB)
        lastNanos = 0L
        _levels.value = AudioLevels(display.toList(), hold.toList())
    }

    companion object {
        private const val DECAY_DB_PER_SEC = 20f / 1.7f
        private const val PEAK_HOLD_NANOS = 1_500_000_000L
    }
}

/**
 * Audio effect in the encoder's microphone path: meters the raw input and applies muting afterwards,
 * so the meter keeps showing input levels while the encoded audio is silent. While muted, background
 * music replaces the microphone if the music player has something to play.
 */
class MeteringMuteEffect(
    private val meter: AudioLevelMeter,
    private val music: MusicPlayer? = null
) : CustomAudioEffect() {
    @Volatile
    var muted: Boolean = false

    private var replacement = ByteArray(0)

    override fun process(pcmBuffer: ByteArray): ByteArray {
        meter.analyze(pcmBuffer)
        if (!muted) return pcmBuffer
        if (replacement.size != pcmBuffer.size) replacement = ByteArray(pcmBuffer.size)
        if (music?.readPcm(replacement, replacement.size) != true) replacement.fill(0)
        return replacement
    }
}

/** Standalone microphone reader used to drive the meter while the encoder pipeline is idle. */
class MicrophoneLevelMonitor(
    private val context: Context,
    private val meter: AudioLevelMeter
) {
    private var thread: Thread? = null
    private var config: Pair<Int, Boolean>? = null

    fun start(sampleRate: Int, stereo: Boolean) {
        if (thread != null && config == (sampleRate to stereo)) return
        stop()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) return
        config = sampleRate to stereo
        meter.channels = if (stereo) 2 else 1
        thread = Thread({ readLoop(sampleRate, stereo) }, "AudioLevelMonitor").apply { start() }
    }

    fun stop() {
        val t = thread ?: return
        thread = null
        config = null
        t.interrupt()
        try {
            t.join(500)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        meter.reset()
    }

    private fun readLoop(sampleRate: Int, stereo: Boolean) {
        val channelMask = if (stereo) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
        val minSize = AudioRecord.getMinBufferSize(sampleRate, channelMask, AudioFormat.ENCODING_PCM_16BIT)
        if (minSize <= 0) return
        val record = try {
            AudioRecord(RearMicrophone.AUDIO_SOURCE, sampleRate, channelMask, AudioFormat.ENCODING_PCM_16BIT, minSize * 2)
        } catch (e: SecurityException) {
            Log.w(TAG, "Microphone permission denied", e)
            return
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Unsupported monitor format", e)
            return
        }
        var routing: MicrophoneRouting? = null
        try {
            if (record.state != AudioRecord.STATE_INITIALIZED) return
            routing = RearMicrophone.configure(context, record, meter::updateInputSource)
            record.startRecording()
            // ~20 ms per read keeps the meter responsive.
            val bytesPerFrame = if (stereo) 4 else 2
            val buffer = ByteArray(max(minSize / 2, sampleRate / 50 * bytesPerFrame))
            while (!Thread.currentThread().isInterrupted) {
                val read = record.read(buffer, 0, buffer.size)
                if (read < 0) break
                if (read > 0) {
                    routing.refreshSource()
                    meter.analyze(buffer, read)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Level monitor stopped", e)
        } finally {
            routing?.close()
            try {
                record.stop()
            } catch (_: IllegalStateException) {
            }
            record.release()
        }
    }

    companion object {
        private const val TAG = "MicLevelMonitor"
    }
}
