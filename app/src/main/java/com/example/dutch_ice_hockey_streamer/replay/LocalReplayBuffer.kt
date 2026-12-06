package com.example.dutch_ice_hockey_streamer.replay

import android.content.Context
import android.database.sqlite.SQLiteException
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.SystemClock
import android.os.storage.StorageManager
import com.example.dutch_ice_hockey_streamer.StreamStorageSession
import com.example.dutch_ice_hockey_streamer.logging.AppLog as Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

data class LocalReplayState(
    val enabled: Boolean = false,
    val bufferedUs: Long = 0,
    val saving: Boolean = false,
    val preparing: Boolean = false,
    val libraryReady: Boolean = false,
    val message: String = "Local replay off",
    val error: String? = null
) {
    val ready get() = enabled && libraryReady && bufferedUs >= ReplayWire.WINDOW_US && !saving
}

/**
 * Bounded encoded A/V ring, independent of program playback and the LAN connection.
 * Only one snapshot may be saved at once; disk I/O never runs on encoder callbacks.
 */
class LocalReplayBuffer internal constructor(
    context: Context,
    private val directory: File,
    databaseName: String,
    private val io: ExecutorService,
    private val exportOverride: ((ReplayClip, String, String) -> Uri)? = null
) : AutoCloseable {
    constructor(
        context: Context,
        directory: File = File(context.filesDir, "local-replays"),
        databaseName: String = "local_replay_metadata.db"
    ) : this(context, directory, databaseName, Executors.newSingleThreadExecutor { Thread(it, "LocalReplay-files") })

    private val gate = Any()
    private val storageManager = context.getSystemService(StorageManager::class.java)
    private val ring = ReplayBuffer()
    private val formats = arrayOfNulls<ReplayWire.Format>(2)
    private val repository = ReplayMetadataRepository(context, databaseName)
    private val resolver = context.contentResolver
    private val clipSaver = ReplayClipSaver(context) { }
    private val _lastGalleryUri = MutableStateFlow<Uri?>(null)
    val lastGalleryUri = _lastGalleryUri.asStateFlow()
    private val _state = MutableStateFlow(LocalReplayState())
    val state = _state.asStateFlow()
    private val _clips = MutableStateFlow<List<ReplayRecord>>(emptyList())
    val clips = _clips.asStateFlow()
    private var closed = false
    private var lastProgressMs = 0L
    private var storageSession: StreamStorageSession? = null
    private var storageLocation = LOCATION

    init {
        io.execute {
            diskTask("Could not open saved replays") {
                if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Replay storage is unavailable")
                refreshLibrary()
                cleanupOrphans()
                synchronized(gate) { _state.value = _state.value.copy(libraryReady = true) }
            }
        }
    }

    fun start() = synchronized(gate) {
        check(!closed) { "Local replay is closed" }
        ring.clear()
        formats.fill(null)
        _state.value = _state.value.copy(enabled = true, bufferedUs = 0,
            message = "Buffering local replay",
            error = if (_state.value.libraryReady) null else _state.value.error)
    }

    fun stop() = synchronized(gate) {
        ring.clear()
        formats.fill(null)
        _state.value = _state.value.copy(enabled = false, bufferedUs = 0, message = "Local replay off")
    }

    fun configureStorage(session: StreamStorageSession) = synchronized(gate) {
        if (!closed) {
            io.execute {
                storageSession = session
                storageLocation = session.matchDirectory
                diskTask("Could not open saved replays") { refreshLibrary() }
            }
        }
    }

    fun setVideoFormat(format: MediaFormat) = setFormat(ReplayWire.VIDEO, format)
    fun setAudioFormat(format: MediaFormat) = setFormat(ReplayWire.AUDIO, format)

    private fun setFormat(track: Int, format: MediaFormat): Unit = synchronized(gate) {
        if (closed || !_state.value.enabled) return
        captureTask {
            formats[track] = ReplayRuntime.fromMediaFormat(track, format)
            ring.clear()
            _state.value = _state.value.copy(bufferedUs = 0, message = "Buffering local replay")
        }
    }

    fun sendVideo(buffer: ByteBuffer, info: MediaCodec.BufferInfo) = add(ReplayWire.VIDEO, buffer, info)
    fun sendAudio(buffer: ByteBuffer, info: MediaCodec.BufferInfo) = add(ReplayWire.AUDIO, buffer, info)

    private fun add(track: Int, buffer: ByteBuffer, info: MediaCodec.BufferInfo): Unit = synchronized(gate) {
        if (closed || !_state.value.enabled || formats.any { it == null } ||
            info.size == 0 || info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) return
        captureTask {
            ReplayWire.check(info.size in 1..ReplayWire.MAX_PACKET - 14 && info.offset >= 0 &&
                info.offset.toLong() + info.size <= buffer.capacity(), "Invalid local replay sample")
            val bytes = ByteArray(info.size)
            buffer.duplicate().apply {
                clear()
                position(info.offset)
                limit(info.offset + info.size)
                get(bytes)
            }
            ring.add(ReplayBuffer.Sample(track, info.presentationTimeUs,
                info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME, bytes))
            val now = SystemClock.elapsedRealtime()
            if (now - lastProgressMs >= 250) {
                lastProgressMs = now
                val buffered = ring.bufferedUs()
                _state.value = _state.value.copy(bufferedUs = buffered, message =
                    if (_state.value.saving) "Saving last 10 seconds"
                    else if (buffered == ReplayWire.WINDOW_US) "Local replay ready"
                    else "Buffering ${buffered / 1_000_000}/10 seconds")
            }
        }
    }

    fun save(): Unit = synchronized(gate) {
        if (closed) return
        if (!_state.value.ready) {
            _state.value = _state.value.copy(message =
                if (_state.value.saving) "A replay is already saving" else "Wait for a complete 10-second local buffer")
            return
        }
        val snapshot = ring.snapshot()
        if (snapshot == null) {
            _state.value = _state.value.copy(bufferedUs = 0, message = "Wait for a complete 10-second local buffer")
            return
        }
        val savedFormats = formats.filterNotNull()
        val capturedAt = System.currentTimeMillis()
        _state.value = _state.value.copy(saving = true, message = "Saving last 10 seconds", error = null)
        io.execute {
            var file: File? = null
            var committed = false
            var snapshotHeld = true
            var exported = false
            try {
                diskTask("Could not save local replay") {
                    refreshLibrary()
                    cleanupOrphans()
                    file = mux(snapshot, savedFormats)
                    ring.releaseSnapshot()
                    snapshotHeld = false
                    repository.put(ReplayRecord(
                        captureId = UUID.randomUUID().toString(), capturedAtMs = capturedAt,
                        durationUs = snapshot.durationUs, location = ReplayLocation.THIS_DEVICE,
                        locationId = storageLocation, localUri = Uri.fromFile(requireNotNull(file)).toString(),
                        playbackOffsetUs = snapshot.playbackOffsetUs, saveStatus = ReplaySaveStatus.READY,
                        available = true
                    ))
                    committed = true
                    diskTask("Replay saved locally, but Gallery export failed") {
                        refreshLibrary()
                        val captured = LocalDateTime.ofInstant(Instant.ofEpochMilli(capturedAt), ZoneId.systemDefault())
                        val session = storageSession ?: StreamStorageSession.create(null, captured)
                        val clip = ReplayClip(requireNotNull(file), snapshot.playbackOffsetUs, snapshot.durationUs)
                        val name = session.replayName(captured)
                        val path = session.mediaPath("Replays")
                        _lastGalleryUri.value = exportOverride?.invoke(clip, name, path)
                            ?: clipSaver.export(clip, name, path)
                        exported = true
                    }
                }
                if (exported) {
                    synchronized(gate) {
                        _state.value = _state.value.copy(message = "Replay saved")
                    }
                }
            } finally {
                if (snapshotHeld) ring.releaseSnapshot()
                if (!committed) file?.let { ReplayRuntime.delete(it) }
                synchronized(gate) { _state.value = _state.value.copy(saving = false) }
            }
        }
    }

    /** A playback-owned copy prevents library rotation from deleting an active decoder input. */
    fun prepare(captureId: String, cacheDir: File, onClip: (ReplayClip?) -> Unit): Unit = synchronized(gate) {
        if (closed || _state.value.preparing) return
        _state.value = _state.value.copy(preparing = true, error = null)
        io.execute {
            var copy: File? = null
            var delivered = false
            try {
                diskTask("Could not prepare local replay") {
                    val record = _clips.value.firstOrNull { it.captureId == captureId }
                        ?: throw IOException("That replay is no longer in the last three saved clips")
                    val input = File.createTempFile("local-replay-playback-", ".mp4", cacheDir)
                    copy = input
                    copyReplay(Uri.parse(record.localUri), input)
                    onClip(ReplayClip(input, record.playbackOffsetUs, record.durationUs))
                    copy = null
                    delivered = true
                }
            } finally {
                copy?.let(ReplayRuntime::delete)
                synchronized(gate) { _state.value = _state.value.copy(preparing = false) }
                if (!delivered) onClip(null)
            }
        }
    }

    private fun refreshLibrary() {
        val valid = repository.localCopies(storageLocation).filter { record ->
            val uri = record.localUri?.let(Uri::parse)
            val ready = record.saveStatus == ReplaySaveStatus.READY && uri != null && replayExists(uri)
            if (!ready) repository.removeLocalCopy(record.captureId, storageLocation)
            ready
        }
        _clips.value = valid.take(3)
        valid.drop(3).forEach { record ->
            val uri = Uri.parse(record.localUri)
            if (uri.scheme != "content") {
                val path = File(uri.path ?: throw IOException("Invalid saved replay path")).canonicalFile
                val references = repository.localUris().count { value ->
                    val candidate = Uri.parse(value)
                    candidate.scheme != "content" && candidate.path?.let { File(it).canonicalFile } == path
                }
                if (references <= 1) delete(uri)
            }
            repository.removeLocalCopy(record.captureId, storageLocation)
        }
    }

    private fun cleanupOrphans() {
        val files = directory.listFiles() ?: throw IOException("Cannot read replay storage")
        val owned = repository.localUris().mapNotNull { value ->
            val uri = Uri.parse(value)
            if (uri.scheme == "content") null else uri.path?.let { File(it).canonicalFile }
        }.toSet()
        files.filter { (it.extension == "partial" || it.extension == "mp4") && it.canonicalFile !in owned }
            .forEach(::delete)
    }

    private fun copyReplay(source: Uri, target: File) {
        if (source.scheme == "content") {
            resolver.openInputStream(source)?.use { input ->
                target.outputStream().use { input.copyTo(it) }
            } ?: throw IOException("Could not open saved replay")
        } else {
            File(source.path ?: throw IOException("Invalid saved replay path"))
                .copyTo(target, overwrite = true)
        }
    }

    private fun replayExists(uri: Uri): Boolean = try {
        if (uri.scheme == "content") {
            resolver.openFileDescriptor(uri, "r")?.use { it.statSize > 0 } == true
        } else {
            File(uri.path ?: return false).let {
                it.parentFile?.canonicalFile == directory.canonicalFile && it.isFile && it.length() > 0
            }
        }
    } catch (_: IOException) {
        false
    } catch (_: SecurityException) {
        false
    }

    private fun mux(snapshot: ReplayBuffer.Snapshot, formats: List<ReplayWire.Format>): File {
        val allocatableBytes = storageManager.getAllocatableBytes(storageManager.getUuidForPath(directory))
        if (allocatableBytes < ReplayWire.MAX_CLIP + 16 * 1024 * 1024) {
            throw IOException("Not enough free storage for a replay")
        }
        val partial = File.createTempFile("replay-", ".partial", directory)
        val complete = File(directory, partial.name.removeSuffix(".partial") + ".mp4")
        try {
            val muxer = MediaMuxer(partial.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var started = false
            try {
                val tracks = IntArray(2)
                formats.forEach { tracks[it.track] = muxer.addTrack(ReplayRuntime.toMediaFormat(it)) }
                muxer.start()
                started = true
                val info = MediaCodec.BufferInfo()
                snapshot.samples.forEach { sample ->
                    info.set(0, sample.bytes.size, sample.ptsUs - snapshot.originUs, sample.flags)
                    muxer.writeSampleData(tracks[sample.track], ByteBuffer.wrap(sample.bytes), info)
                    ReplayWire.check(partial.length() <= ReplayWire.MAX_CLIP, "Replay exceeds storage limit")
                }
                muxer.stop()
                started = false
            } finally {
                if (started) {
                    try { muxer.stop() }
                    catch (e: IllegalStateException) { Log.w(TAG, "Incomplete replay mux stop failed", e) }
                }
                muxer.release()
            }
            ReplayWire.check(partial.length() in 1..ReplayWire.MAX_CLIP, "Replay file is empty or too large")
            RandomAccessFile(partial, "rw").use { it.fd.sync() }
            if (!partial.renameTo(complete)) throw IOException("Could not finalize replay")
            return complete
        } finally {
            if (partial.exists()) delete(partial)
        }
    }

    private fun failCapture(error: Exception) {
        ring.clear()
        _state.value = _state.value.copy(bufferedUs = 0)
        report("Local buffer restarted after invalid encoded data", error)
    }

    private fun report(message: String, error: Exception) = synchronized(gate) {
        Log.e(TAG, message, error)
        _state.value = _state.value.copy(error = "$message: ${error.message}")
    }

    private inline fun captureTask(action: () -> Unit) {
        try { action() }
        catch (e: IOException) { failCapture(e) }
        catch (e: IllegalArgumentException) { failCapture(e) }
        catch (e: IllegalStateException) { failCapture(e) }
        catch (e: ClassCastException) { failCapture(e) }
    }

    private inline fun diskTask(message: String, action: () -> Unit) {
        try { action() }
        catch (e: IOException) { report(message, e) }
        catch (e: SQLiteException) { report(message, e) }
        catch (e: IllegalArgumentException) { report(message, e) }
        catch (e: IllegalStateException) { report(message, e) }
        catch (e: SecurityException) { report(message, e) }
    }

    private fun delete(file: File) {
        if (file.exists() && !file.delete()) throw IOException("Could not delete old replay ${file.name}")
    }

    private fun delete(uri: Uri) {
        if (uri.scheme == "content") {
            if (resolver.delete(uri, null, null) != 1) throw IOException("Could not delete old replay")
        } else {
            delete(File(uri.path ?: throw IOException("Invalid saved replay path")))
        }
    }

    override fun close(): Unit = synchronized(gate) {
        if (closed) return
        stop()
        closed = true
        io.execute {
            clipSaver.close()
            repository.close()
        }
        io.shutdown()
    }

    private companion object {
        const val TAG = "LocalReplay"
        const val LOCATION = "local-buffer"
    }
}
