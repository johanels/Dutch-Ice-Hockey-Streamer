package com.example.dutch_ice_hockey_streamer

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.DocumentsContract
import com.example.dutch_ice_hockey_streamer.logging.AppLog as Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt
import androidx.core.net.toUri

/** A music file found in the configured folder. */
data class MusicTrack(val uri: Uri, val title: String)

/** Snapshot of the background music player for the UI. */
data class MusicState(
    val trackCount: Int = 0,
    val title: String? = null,
    val active: Boolean = false,
    val playing: Boolean = false,
    val error: String? = null
)

/** Fixed-size circular PCM buffer shared by the decoder thread and the audio encoder thread. */
private class PcmRing(private val capacity: Int) {
    private val buffer = ByteArray(capacity)
    private var head = 0
    private var count = 0

    @Synchronized
    fun clear() {
        head = 0
        count = 0
    }

    @Synchronized
    fun write(src: ByteArray, offset: Int, size: Int): Int {
        val total = min(size, capacity - count)
        var tail = (head + count) % capacity
        var written = 0
        while (written < total) {
            val chunk = min(total - written, capacity - tail)
            System.arraycopy(src, offset + written, buffer, tail, chunk)
            tail = (tail + chunk) % capacity
            written += chunk
        }
        count += total
        return total
    }

    @Synchronized
    fun read(dest: ByteArray, size: Int): Int {
        val total = min(size, count)
        var read = 0
        while (read < total) {
            val chunk = min(total - read, capacity - head)
            System.arraycopy(buffer, head, dest, read, chunk)
            head = (head + chunk) % capacity
            read += chunk
        }
        count -= total
        return total
    }
}

/**
 * Plays the tracks from the configured folder in an endless shuffled loop and hands the
 * decoded PCM to the encoder audio path, so the music replaces the microphone while it is muted.
 */
class MusicPlayer(context: Context) {
    private enum class Command { NEXT, PREVIOUS, RESTART, RELOAD }

    private val appContext = context.applicationContext
    private val ring = PcmRing(RING_BYTES)
    private val speakerLock = Any()

    private val _state = MutableStateFlow(MusicState())
    val state: StateFlow<MusicState> = _state.asStateFlow()

    private var thread: Thread? = null
    private var speaker: AudioTrack? = null
    private var speakerRouting: AudioOutputRouting? = null
    private var speakerFormat: Pair<Int, Int>? = null

    @Volatile private var running = false
    @Volatile private var active = false
    @Volatile private var paused = false
    @Volatile private var command: Command? = null
    @Volatile private var trackStartedAt = 0L
    @Volatile private var targetSampleRate = 44_100
    @Volatile private var targetChannels = 2
    @Volatile private var folderUri = ""
    @Volatile private var libraryError: String? = null

    fun setFolder(uri: String) {
        if (folderUri == uri) return
        folderUri = uri
        libraryError = null
        flushOutputs()
        publish(null, 0)
    }

    /** Matches the music output to the audio encoder format. */
    fun configure(sampleRate: Int, channels: Int) {
        if (targetSampleRate == sampleRate && targetChannels == channels) return
        targetSampleRate = sampleRate
        targetChannels = channels.coerceIn(1, 2)
        ring.clear()
    }

    /** Runs the playlist while the microphone is muted. */
    @Synchronized
    fun setActive(active: Boolean) {
        if (this.active == active) return
        this.active = active
        if (active) start() else stop()
    }

    fun playPause() {
        paused = !paused
        if (paused) {
            ring.clear()
            synchronized(speakerLock) {
                speaker?.let {
                    it.pause()
                    it.flush()
                }
            }
        } else {
            synchronized(speakerLock) { speaker?.play() }
        }
        publish()
    }

    fun next() {
        command = Command.NEXT
        flushOutputs()
    }

    /** Restarts the current track, or jumps back one track when pressed right after it started. */
    fun previous() {
        command = if (SystemClock.elapsedRealtime() - trackStartedAt > RESTART_WINDOW_MS) {
            Command.RESTART
        } else {
            Command.PREVIOUS
        }
        flushOutputs()
    }

    private fun flushOutputs() {
        ring.clear()
        synchronized(speakerLock) {
            speaker?.let {
                it.pause()
                it.flush()
                if (!paused) it.play()
            }
        }
    }

    /**
     * Fills [dest] up to [size] bytes with music, padding with silence on underrun.
     * Returns false when nothing is playing, in which case [dest] is left untouched.
     */
    fun readPcm(dest: ByteArray, size: Int): Boolean {
        if (!active || paused || !running) return false
        val read = ring.read(dest, size)
        if (read == 0) return false
        if (read < size) dest.fill(0, read, size)
        return true
    }

    @Synchronized
    fun release() {
        active = false
        stop()
    }

    private fun start() {
        if (thread != null) return
        running = true
        paused = false
        command = null
        ring.clear()
        publish()
        thread = Thread({ runPlaylist() }, "MusicPlayer").apply {
            priority = Thread.NORM_PRIORITY + 1
            start()
        }
    }

    private fun stop() {
        val worker = thread ?: return
        thread = null
        running = false
        worker.interrupt()
        try {
            worker.join(500)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        ring.clear()
        publish()
    }

    private fun publish(title: String? = _state.value.title, trackCount: Int = _state.value.trackCount) {
        _state.value = MusicState(
            trackCount = trackCount,
            title = if (running && trackCount > 0) title else null,
            active = active,
            playing = running && !paused && trackCount > 0,
            error = libraryError
        )
    }

    private fun runPlaylist() {
        var order: List<MusicTrack> = emptyList()
        var index = 0
        var loadedFolder = folderUri
        try {
            while (running) {
                if (loadedFolder != folderUri) {
                    flushOutputs()
                    order = emptyList()
                    loadedFolder = folderUri
                    command = null
                }
                if (order.isEmpty()) {
                    order = loadTracks(loadedFolder).shuffled()
                    if (loadedFolder != folderUri) continue
                    index = 0
                    publish(null, order.size)
                    if (order.isEmpty()) {
                        // The folder may be empty or the permission not granted yet; retry later.
                        if (!sleepQuietly(RELOAD_DELAY_MS)) return
                        continue
                    }
                }
                if (index < 0) index = order.size - 1
                if (index >= order.size) {
                    order = order.shuffled()
                    index = 0
                }
                val track = order[index]
                trackStartedAt = SystemClock.elapsedRealtime()
                publish(track.title, order.size)
                index += when (decodeTrack(track, loadedFolder)) {
                    Command.PREVIOUS -> -1
                    Command.RESTART -> 0
                    Command.NEXT -> 1
                    Command.RELOAD -> 0
                }
            }
        } finally {
            releaseSpeaker()
        }
    }

    /** Opens (or reopens) the speaker output for the current target format. */
    private fun ensureSpeaker(): AudioTrack? {
        val format = targetSampleRate to targetChannels
        synchronized(speakerLock) {
            val existing = speaker
            if (existing != null && speakerFormat == format) return existing
            releaseSpeakerLocked()
            val channelMask =
                if (format.second >= 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
            val minSize = AudioTrack.getMinBufferSize(
                format.first,
                channelMask,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minSize <= 0) return null
            val track = try {
                AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(format.first)
                            .setChannelMask(channelMask)
                            .build()
                    )
                    .setBufferSizeInBytes(minSize * 2)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
            } catch (e: Exception) {
                Log.w(TAG, "Could not open the speaker output", e)
                return null
            }
            if (track.state != AudioTrack.STATE_INITIALIZED) {
                track.release()
                return null
            }
            try {
                speakerRouting = AudioOutputRouting(appContext, track)
            } catch (e: RuntimeException) {
                track.release()
                throw e
            }
            speaker = track
            speakerFormat = format
            if (!paused) track.play()
            return track
        }
    }

    private fun releaseSpeaker() = synchronized(speakerLock) { releaseSpeakerLocked() }

    private fun releaseSpeakerLocked() {
        val track = speaker ?: return
        speakerRouting?.close()
        speakerRouting = null
        speaker = null
        speakerFormat = null
        try {
            track.pause()
            track.flush()
            track.stop()
        } catch (_: IllegalStateException) {
        }
        track.release()
    }

    /** Decodes one track into the ring buffer; returns how the playlist should advance. */
    private fun decodeTrack(track: MusicTrack, loadedFolder: String): Command {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(appContext, track.uri, null)
            val trackIndex = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return Command.NEXT
            extractor.selectTrack(trackIndex)
            val format = extractor.getTrackFormat(trackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return Command.NEXT
            format.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            val resampler = Resampler(
                format.getInteger(MediaFormat.KEY_SAMPLE_RATE),
                format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            )
            var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT
            var inputDone = false
            val info = MediaCodec.BufferInfo()

            while (running) {
                if (folderUri != loadedFolder) return Command.RELOAD
                takeCommand()?.let { return it }
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (inIndex >= 0) {
                        val input = codec.getInputBuffer(inIndex)
                        val read = if (input == null) -1 else extractor.readSampleData(input, 0)
                        if (read < 0) {
                            codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIndex, 0, read, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIndex = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val out = codec.outputFormat
                    resampler.reconfigure(
                        out.getInteger(MediaFormat.KEY_SAMPLE_RATE),
                        out.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    )
                    pcmEncoding = if (out.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                        out.getInteger(MediaFormat.KEY_PCM_ENCODING)
                    } else {
                        AudioFormat.ENCODING_PCM_16BIT
                    }
                } else if (outIndex >= 0) {
                    val endOfStream = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    if (info.size > 0) {
                        val buffer = codec.getOutputBuffer(outIndex)
                        val samples = buffer?.let { readSamples(it, info, pcmEncoding) }
                        codec.releaseOutputBuffer(outIndex, false)
                        if (samples != null) {
                            val pcm = resampler.resample(samples, targetSampleRate, targetChannels)
                            if (!pushBlocking(pcm, loadedFolder)) {
                                if (folderUri != loadedFolder) return Command.RELOAD
                                return takeCommand() ?: Command.NEXT
                            }
                        }
                    } else {
                        codec.releaseOutputBuffer(outIndex, false)
                    }
                    if (endOfStream) return Command.NEXT
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not play ${track.title}", e)
            if (!sleepQuietly(SKIP_DELAY_MS)) return Command.NEXT
        } finally {
            try {
                codec?.stop()
            } catch (_: IllegalStateException) {
            }
            codec?.release()
            extractor.release()
        }
        return Command.NEXT
    }

    private fun takeCommand(): Command? {
        val pending = command ?: return null
        command = null
        return pending
    }

    /**
     * Writes the whole buffer to the speaker and the encoder ring. The speaker write paces playback;
     * when no speaker is available the ring provides the back pressure instead. Returns false when
     * playback was interrupted by a control command or shutdown.
     */
    private fun pushBlocking(pcm: ShortArray, loadedFolder: String): Boolean {
        if (pcm.isEmpty()) return true
        val bytes = ByteArray(pcm.size * 2)
        for (i in pcm.indices) {
            val value = MusicVolume.scale(pcm[i])
            bytes[i * 2] = (value and 0xFF).toByte()
            bytes[i * 2 + 1] = ((value shr 8) and 0xFF).toByte()
        }
        val track = ensureSpeaker()
        var offset = 0
        while (offset < bytes.size) {
            if (!running || command != null || folderUri != loadedFolder) return false
            if (paused) {
                if (!sleepQuietly(WAIT_MS)) return false
                continue
            }
            val remaining = bytes.size - offset
            val written = if (track == null) {
                ring.write(bytes, offset, remaining)
            } else {
                // Blocks until the speaker accepts the data, which paces decoding to real time.
                val speakerWritten = track.write(bytes, offset, remaining, AudioTrack.WRITE_BLOCKING)
                if (speakerWritten < 0) {
                    Log.w(TAG, "Speaker write failed ($speakerWritten)")
                    releaseSpeaker()
                    return false
                }
                // The encoder only drains while it runs; surplus is dropped rather than stalling audio.
                ring.write(bytes, offset, speakerWritten)
                speakerWritten
            }
            offset += written
            if (written == 0 && !sleepQuietly(WAIT_MS)) return false
        }
        return true
    }

    private fun readSamples(buffer: java.nio.ByteBuffer, info: MediaCodec.BufferInfo, pcmEncoding: Int): ShortArray {
        buffer.position(info.offset)
        buffer.limit(info.offset + info.size)
        val ordered = buffer.order(java.nio.ByteOrder.nativeOrder())
        return if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
            val floats = ordered.asFloatBuffer()
            ShortArray(floats.remaining()) {
                (floats.get(it).coerceIn(-1f, 1f) * Short.MAX_VALUE).roundToInt().toShort()
            }
        } else {
            val shorts = ordered.asShortBuffer()
            ShortArray(shorts.remaining()) { shorts.get(it) }
        }
    }

    private fun sleepQuietly(millis: Long): Boolean = try {
        Thread.sleep(millis)
        running
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        false
    }

    private fun loadTracks(folder: String): List<MusicTrack> {
        libraryError = null
        if (folder.isNotEmpty()) {
            return try {
                loadFolderTracks(folder.toUri())
            } catch (e: RuntimeException) {
                Log.w(TAG, "Could not read the selected music folder", e)
                libraryError = "Cannot read the music folder. Select it again in Music Player settings."
                emptyList()
            }
        }
        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.READ_MEDIA_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            libraryError = "Allow music access in Android settings or choose a folder in Music Player settings."
            return emptyList()
        }
        val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.DISPLAY_NAME
        )
        val selection = "${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ?"
        val tracks = mutableListOf<MusicTrack>()
        try {
            val cursor = appContext.contentResolver.query(
                collection,
                projection,
                selection,
                arrayOf("$MUSIC_RELATIVE_PATH%"),
                "${MediaStore.Audio.Media.DISPLAY_NAME} ASC"
            ) ?: throw IllegalStateException("The music provider returned no cursor")
            cursor.use {
                val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idColumn)
                    val name = cursor.getString(nameColumn) ?: ""
                    val title = cursor.getString(titleColumn)?.takeIf { it.isNotBlank() }
                        ?: name.substringBeforeLast('.').ifBlank { "Unknown track" }
                    tracks += MusicTrack(ContentUris.withAppendedId(collection, id), title)
                }
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not read $MUSIC_RELATIVE_PATH", e)
            libraryError = "Cannot read $MUSIC_RELATIVE_PATH. Choose a folder in Music Player settings."
        }
        return tracks
    }

    private fun loadFolderTracks(tree: Uri): List<MusicTrack> {
        val tracks = mutableListOf<MusicTrack>()
        val folders = ArrayDeque<String>()
        val visited = mutableSetOf<String>()
        folders.add(DocumentsContract.getTreeDocumentId(tree))
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        while (folders.isNotEmpty() && running && folderUri == tree.toString()) {
            val folder = folders.removeFirst()
            if (!visited.add(folder)) continue
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, folder)
            val cursor = appContext.contentResolver.query(children, projection, null, null, null)
                ?: throw IllegalStateException("The music folder provider returned no cursor")
            cursor.use {
                val idColumn = it.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameColumn = it.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeColumn = it.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
                while (it.moveToNext()) {
                    val id = it.getString(idColumn)
                    val mime = it.getString(mimeColumn).orEmpty()
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        folders.add(id)
                    } else if (mime.startsWith("audio/")) {
                        val name = it.getString(nameColumn).orEmpty()
                        tracks += MusicTrack(
                            DocumentsContract.buildDocumentUriUsingTree(tree, id),
                            name.substringBeforeLast('.').ifBlank { "Unknown track" }
                        )
                    }
                }
            }
        }
        return tracks
    }

    /** Linear resampler and channel mapper that keeps its phase across decoder buffers. */
    private class Resampler(private var sourceRate: Int, private var sourceChannels: Int) {
        private var position = 0.0
        private var previous = ShortArray(2)

        fun reconfigure(rate: Int, channels: Int) {
            if (rate == sourceRate && channels == sourceChannels) return
            sourceRate = rate
            sourceChannels = channels.coerceAtLeast(1)
            position = 0.0
            previous = ShortArray(2)
        }

        fun resample(samples: ShortArray, targetRate: Int, targetChannels: Int): ShortArray {
            val channels = sourceChannels.coerceAtLeast(1)
            val frames = samples.size / channels
            if (frames == 0) return ShortArray(0)
            val step = sourceRate.toDouble() / targetRate
            val capacity = ((frames / step).toInt() + 2) * targetChannels
            val out = ShortArray(capacity)
            var written = 0
            while (position <= frames - 1 && written + targetChannels <= capacity) {
                val index = floor(position).toInt()
                val fraction = position - index
                for (channel in 0 until targetChannels) {
                    val first = sampleAt(samples, frames, channels, index, channel, targetChannels)
                    val second = sampleAt(samples, frames, channels, index + 1, channel, targetChannels)
                    out[written++] = (first + (second - first) * fraction).roundToInt()
                        .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                }
                position += step
            }
            position -= frames
            previous = ShortArray(channels) { samples[(frames - 1) * channels + it] }
            return if (written == capacity) out else out.copyOf(written)
        }

        /** Reads frame [index] (-1 is the last frame of the previous buffer) mapped to the output channel. */
        private fun sampleAt(
            samples: ShortArray,
            frames: Int,
            channels: Int,
            index: Int,
            outChannel: Int,
            outChannels: Int
        ): Double {
            val frame = index.coerceIn(-1, frames - 1)
            fun value(channel: Int): Double {
                val safe = channel.coerceIn(0, channels - 1)
                return if (frame < 0) {
                    previous.getOrNull(safe)?.toDouble() ?: 0.0
                } else {
                    samples[frame * channels + safe].toDouble()
                }
            }
            return if (outChannels == 1 && channels > 1) {
                (value(0) + value(1)) / 2.0
            } else {
                value(outChannel)
            }
        }
    }

    companion object {
        private const val TAG = "MusicPlayer"
        const val MUSIC_RELATIVE_PATH = "Music/YouTube/"
        private const val TIMEOUT_US = 10_000L
        private const val WAIT_MS = 5L
        private const val SKIP_DELAY_MS = 200L
        private const val RELOAD_DELAY_MS = 2_000L
        private const val RESTART_WINDOW_MS = 3_000L

        // ~1 s of 48 kHz stereo PCM keeps the encoder fed without adding noticeable latency.
        private const val RING_BYTES = 48_000 * 2 * 2
    }
}
