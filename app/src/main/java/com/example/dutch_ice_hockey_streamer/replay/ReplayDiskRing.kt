package com.example.dutch_ice_hockey_streamer.replay

import android.media.MediaFormat
import android.os.storage.StorageManager
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException

/**
 * Stores finalized segments in an app-private cache. Calls perform disk I/O and belong on a
 * bounded worker, not a codec callback or the main thread. The caller supplies complete batches
 * ending immediately before the next video keyframe.
 */
internal class ReplayDiskRing(
    cacheDir: File,
    private val storageManager: StorageManager,
    private val videoFormat: MediaFormat,
    private val audioFormat: MediaFormat,
    windowUs: Long = 30_000_000L,
    durationUs: Long = 10_000_000L,
    private val maxBytes: Long = 128L * 1024 * 1024,
    private val maxSegmentBytes: Long = 16L * 1024 * 1024,
    private val minFreeBytes: Long = 32L * 1024 * 1024
) : AutoCloseable {
    private val directory = File(cacheDir, "replay_ring_v1")
    private val lockFile: RandomAccessFile
    private val lock: FileLock
    private val index: ReplaySegmentIndex
    private var closed = false
    private var failed = false
    private var lastEndUs: Long? = null
    private var activeLeases = 0

    inner class Lease internal constructor(private val lease: ReplaySegmentIndex.Lease) : AutoCloseable {
        val selection: ReplaySegmentIndex.Selection get() = lease.selection
        val files: List<File> = lease.selection.segments.map { File(directory, it.id) }
        private var released = false

        override fun close() = synchronized(this@ReplayDiskRing) {
            if (!released) {
                released = true
                lease.close()
                activeLeases--
            }
        }
    }

    init {
        require(durationUs in 1..windowUs)
        require(maxSegmentBytes > 0 && maxBytes / 2 >= maxSegmentBytes && minFreeBytes >= 0)
        require(cacheDir.isDirectory && (directory.isDirectory || directory.mkdir())) {
            "Cannot create replay ring directory"
        }
        lockFile = RandomAccessFile(File(directory, ".lock"), "rw")
        try {
            lock = try {
                lockFile.channel.tryLock() ?: throw IOException("Replay ring is already in use")
            } catch (e: OverlappingFileLockException) {
                throw IOException("Replay ring is already in use", e)
            }
        } catch (e: Exception) {
            lockFile.close()
            throw e
        }
        try {
            val entries = directory.listFiles() ?: throw IOException("Cannot list replay ring directory")
            entries.filter { it.name.startsWith("replay-segment-") &&
                (it.name.endsWith(".partial") || it.name.endsWith(".mp4"))
            }.forEach {
                if (!it.isFile || !it.delete()) throw IOException("Cannot remove stale replay segment ${it.name}")
            }
            index = ReplaySegmentIndex(windowUs, durationUs, maxBytes - maxSegmentBytes)
        } catch (e: Exception) {
            lock.release()
            lockFile.close()
            throw e
        }
    }

    @Synchronized fun append(samples: ReplaySegmentSamples) {
        check(!closed && !failed) { "Replay ring is closed or failed" }
        require(lastEndUs?.let { it == samples.videoStartUs } != false) {
            "Replay segments must meet at a video keyframe"
        }
        try {
            prune(samples.videoEndUs)
            val allocatableBytes = storageManager.getAllocatableBytes(storageManager.getUuidForPath(directory))
            if (index.storedBytes() > maxBytes - maxSegmentBytes ||
                allocatableBytes < minFreeBytes ||
                allocatableBytes - minFreeBytes < maxSegmentBytes) {
                throw IOException("Insufficient replay ring storage")
            }
            val written = ReplaySegmentMuxer.write(directory, videoFormat, audioFormat, samples, maxSegmentBytes)
            try {
                index.add(written.segment)
            } catch (e: Exception) {
                if (!written.file.delete()) {
                    e.addSuppressed(IOException("Could not remove rejected replay segment"))
                }
                throw e
            }
            lastEndUs = samples.videoEndUs
        } catch (e: Exception) {
            failed = true
            throw e
        }
    }

    /** Pins selected closed files against pruning until the returned lease is closed. */
    @Synchronized fun pinLatest(): Lease? {
        check(!closed && !failed) { "Replay ring is closed or failed" }
        val lease = lastEndUs?.let(index::pin) ?: return null
        activeLeases++
        return Lease(lease)
    }

    private fun prune(nowUs: Long) {
        index.reserveExpired(nowUs).forEach { segment ->
            val file = File(directory, segment.id)
            val deleted = !file.exists() || file.delete()
            index.finishEviction(segment.id, deleted)
            if (!deleted) throw IOException("Cannot prune replay segment ${segment.id}")
        }
    }

    @Synchronized override fun close() {
        if (closed) return
        check(activeLeases == 0) { "Release replay segment leases before closing the ring" }
        closed = true
        lockFile.use { lockFile ->
            lock.release()
        }
    }
}
