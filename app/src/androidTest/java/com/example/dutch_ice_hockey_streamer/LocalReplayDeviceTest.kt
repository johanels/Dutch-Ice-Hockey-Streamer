package com.example.dutch_ice_hockey_streamer

import android.graphics.PixelFormat
import android.media.ImageReader
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.dutch_ice_hockey_streamer.pipeline.GpuPipeline
import com.example.dutch_ice_hockey_streamer.pipeline.gl.GlCore
import com.example.dutch_ice_hockey_streamer.replay.LocalReplayBuffer
import com.example.dutch_ice_hockey_streamer.replay.ReplayClip
import com.example.dutch_ice_hockey_streamer.replay.ReplayClipSaver
import com.example.dutch_ice_hockey_streamer.replay.ReplayLocation
import com.example.dutch_ice_hockey_streamer.replay.ReplayMetadataRepository
import com.example.dutch_ice_hockey_streamer.replay.ReplayRecord
import com.example.dutch_ice_hockey_streamer.replay.ReplaySaveStatus
import com.pedro.common.TimeUtils
import com.pedro.encoder.Frame
import com.pedro.encoder.input.audio.GetMicrophoneData
import com.pedro.encoder.input.sources.audio.AudioSource
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.sin

/** Uses only synthetic pictures/audio and its own files/database; no LAN or camera permissions. */
@RunWith(AndroidJUnit4::class)
class LocalReplayDeviceTest {
    @Test fun startupPreservesReferencedLegacyFilesAcrossLocations() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = UUID.randomUUID().toString()
        val directory = File(context.cacheDir, "local-replay-test-$id").apply { check(mkdirs()) }
        val database = "local-replay-test-$id.db"
        val legacy = File(directory, "legacy.mp4").apply { writeBytes(byteArrayOf(1)) }
        val otherMatch = File(directory, "other.mp4").apply { writeBytes(byteArrayOf(2)) }
        val orphan = File(directory, "orphan.mp4").apply { writeBytes(byteArrayOf(3)) }
        try {
            ReplayMetadataRepository(context, database).use { repository ->
                listOf("local-buffer" to legacy, "another-match" to otherMatch).forEachIndexed { index, (location, file) ->
                    repository.put(ReplayRecord(
                        captureId = "legacy-$index", capturedAtMs = index.toLong(), durationUs = 10_000_000,
                        location = ReplayLocation.THIS_DEVICE, locationId = location,
                        localUri = Uri.fromFile(file).toString(), playbackOffsetUs = 0,
                        saveStatus = ReplaySaveStatus.READY, available = true
                    ))
                }
            }
            LocalReplayBuffer(context, directory, database).use { buffer ->
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
                while (!buffer.state.value.libraryReady && buffer.state.value.error == null &&
                    System.nanoTime() < deadline) Thread.sleep(25)
                assertNull(buffer.state.value.error)
                assertTrue(buffer.state.value.libraryReady)
                assertTrue(legacy.isFile)
                assertTrue(otherMatch.isFile)
                assertFalse(orphan.exists())
            }
        } finally {
            directory.listFiles()?.forEach { it.delete() }
            directory.delete()
            context.deleteDatabase(database)
        }
    }

    @Test fun savesLastThreePlaysSelectedTenSecondsAndKeepsBufferingLive() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val id = UUID.randomUUID().toString()
        val directory = File(context.cacheDir, "local-replay-test-$id")
        val db = "local-replay-test-$id.db"
        val executor = Executors.newSingleThreadExecutor()
        val failExport = AtomicBoolean()
        val exporter = ReplayClipSaver(context) { }
        val local = LocalReplayBuffer(context, directory, db, executor) { clip, name, path ->
            if (failExport.get()) throw IOException("Synthetic Gallery failure")
            exporter.export(clip, name, path)
        }
        val storageSession = StreamStorageSession(
            StreamMatch("Replay Test Home", "Replay Test Away"),
            LocalDateTime.of(2026, 12, 3, 9, 0)
        )
        local.configureStorage(storageSession)
        val galleryUris = LinkedHashSet<Uri>()
        fun verifyGallery(): Uri {
            val uri = requireNotNull(local.lastGalleryUri.value) { "Replay was not published to Gallery" }
            galleryUris += uri
            context.contentResolver.query(uri, arrayOf(
                MediaStore.Video.Media.IS_PENDING, MediaStore.Video.Media.RELATIVE_PATH
            ), null, null, null)!!.use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
                assertEquals(
                    "Movies/Streams/20261203 - Replay Test Home vs Replay Test Away/Replays/",
                    cursor.getString(1)
                )
            }
            val metadata = MediaMetadataRetriever()
            try {
                metadata.setDataSource(context, uri)
                val durationMs = requireNotNull(
                    metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ).toLong()
                assertEquals("Gallery replay must be exactly ten seconds", 10_000L, durationMs)
                assertEquals("yes", metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO))
            } finally { metadata.release() }
            return uri
        }
        val error = AtomicReference<String?>()
        val pipeline = GpuPipeline(context, ToneSource(), object : GpuPipeline.Listener {
            override fun onStreamConnected() = Unit
            override fun onStreamDisconnected() = Unit
            override fun onStreamFailed(reason: String) { error.set(reason) }
            override fun onRecordingError(reason: String) { error.set(reason) }
            override fun onEncoderError(reason: String) { error.set(reason) }
            override fun onOverlayFailed(id: String, reason: String) { error.set(reason) }
            override fun onReplayError(reason: String) { error.set(reason) }
        }, local)
        val settings = AppSettings(videoSize = "720p", framerate = 30,
            audioSampleRate = 48_000, audioChannels = "Mono")
        val preview = ImageReader.newInstance(1280, 720, PixelFormat.RGBA_8888, 3)
        val previewThread = HandlerThread("LocalReplay-test-preview").apply { start() }
        val goodReplayFrames = AtomicInteger()
        val badReplayFrames = AtomicInteger()
        val blueLiveFrames = AtomicInteger()
        val inspectReplay = AtomicBoolean()
        preview.setOnImageAvailableListener({ reader ->
            reader.acquireLatestImage()?.use { image ->
                val plane = image.planes[0]
                fun color(x: Int, y: Int, component: Int) =
                    plane.buffer.get(y * plane.rowStride + x * plane.pixelStride + component).toInt() and 255
                if (inspectReplay.get()) {
                    if (color(640, 360, 0) > 180 && color(640, 360, 2) < 60 &&
                        color(1216, 684, 2) > 180 && color(1216, 684, 0) < 60) {
                        goodReplayFrames.incrementAndGet()
                    } else badReplayFrames.incrementAndGet()
                } else if (!pipeline.replayPlaying.value && color(640, 360, 2) > 180) {
                    blueLiveFrames.incrementAndGet()
                }
            }
        }, Handler(previewThread.looper))
        val generating = AtomicBoolean(true)
        val blue = AtomicBoolean()
        var producer: Thread? = null
        fun onMain(action: () -> Unit) = instrumentation.runOnMainSync(action)
        fun waitFor(message: String, seconds: Long = 8, condition: () -> Boolean) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds)
            while (!condition() && error.get() == null && System.nanoTime() < deadline) Thread.sleep(25)
            assertNull(error.get())
            assertTrue("$message; state=${local.state.value}", condition())
        }
        fun save(): String {
            val previous = local.clips.value.firstOrNull()?.captureId
            waitFor("Local buffer did not become ready") { local.state.value.ready }
            onMain { pipeline.saveLocalReplay() }
            waitFor("Local save and Gallery export did not complete", 60) {
                !local.state.value.saving && local.clips.value.firstOrNull()?.captureId != previous
            }
            assertNull(local.state.value.error)
            verifyGallery()
            assertFalse("Saving must not start playback", pipeline.replayPlaying.value)
            return local.clips.value.first().captureId
        }
        try {
            onMain {
                pipeline.setPreviewSurface(preview.surface, 1280, 720)
                assertNull(pipeline.prepare(settings, 30))
                assertNull(pipeline.startLocalReplayBuffer())
            }
            producer = thread(name = "LocalReplay-test-video") {
                val gl = GlCore()
                try {
                    check(gl.initialize())
                    val target = requireNotNull(gl.createWindowSurface(requireNotNull(pipeline.compositor.cameraSurface), 1280, 720))
                    check(gl.makeCurrent(target))
                    var next = TimeUtils.getCurrentTimeNano()
                    while (generating.get()) {
                        GLES20.glViewport(0, 0, 1280, 720)
                        GLES20.glClearColor(if (blue.get()) 0f else 1f, 0f, if (blue.get()) 1f else 0f, 1f)
                        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                        gl.setPresentationTime(target, TimeUtils.getCurrentTimeNano())
                        gl.swapBuffers(target)
                        next += 1_000_000_000 / 30
                        LockSupport.parkNanos(maxOf(0, next - TimeUtils.getCurrentTimeNano()))
                    }
                } catch (e: RuntimeException) {
                    error.set(e.toString())
                } finally { gl.release() }
            }
            assertFalse(local.state.value.ready)
            waitFor("Ten-second local window never filled", 18) { local.state.value.ready }
            val oldest = save()
            val oldestGallery = requireNotNull(local.lastGalleryUri.value)
            val oldestFile = Uri.parse(requireNotNull(local.clips.value.first().localUri))
            val second = save()
            val third = save()
            assertEquals(listOf(third, second, oldest), local.clips.value.map { it.captureId })
            assertTrue(mediaExists(oldestFile))
            blue.set(true)
            val startedAt = System.nanoTime()
            onMain { pipeline.playSavedReplay(oldest) }
            waitFor("Selected local replay did not start") { pipeline.compositor.replayVisible }
            Thread.sleep(500)
            inspectReplay.set(true)
            val previousNewest = local.clips.value.first().captureId
            onMain { pipeline.saveLocalReplay() }
            waitFor("Fourth local save failed during playback") {
                local.clips.value.first().captureId != previousNewest
            }
            assertEquals(3, local.clips.value.size)
            assertFalse("Fourth save did not prune the oldest private replay", mediaExists(oldestFile))
            assertTrue("Saving interrupted playback", pipeline.replayPlaying.value)
            while (System.nanoTime() - startedAt < TimeUnit.MILLISECONDS.toNanos(9000)) Thread.sleep(25)
            inspectReplay.set(false)
            waitFor("Replay did not return to live", 5) { !pipeline.replayPlaying.value }
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)
            assertTrue("Replay did not play ten seconds: $elapsedMs ms", elapsedMs in 9_500..12_500)
            assertTrue("Selected picture/live inset missing", goodReplayFrames.get() > 150)
            assertEquals("Replay-of-replay or bad inset", 0, badReplayFrames.get())
            waitFor("Live preview did not resume") { blueLiveFrames.get() > 10 }
            waitFor("Fourth replay save failed", 60) { !local.state.value.saving }
            assertNull(local.state.value.error)
            verifyGallery()
            assertTrue("Rotated replay was deleted from MediaStore", mediaExists(oldestGallery))
            Thread.sleep(1200)
            var latest = save()
            val record = local.clips.value.first()
            val latestGallery = requireNotNull(local.lastGalleryUri.value)
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, Uri.parse(record.localUri))
                assertEquals("yes", retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO))
                for (secondOffset in 1..9) {
                    val frame = requireNotNull(retriever.getFrameAtTime(
                        record.playbackOffsetUs + secondOffset * 1_000_000L,
                        MediaMetadataRetriever.OPTION_CLOSEST
                    ))
                    try {
                        val color = frame.getPixel(frame.width / 2, frame.height / 2)
                        assertTrue("Next local replay contains replayed program", android.graphics.Color.blue(color) > 180 &&
                            android.graphics.Color.red(color) < 60)
                    } finally { frame.recycle() }
                }
            } finally { retriever.release() }
            val galleryMetadata = MediaMetadataRetriever()
            try {
                galleryMetadata.setDataSource(context, latestGallery)
                val frame = requireNotNull(galleryMetadata.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST))
                try {
                    val color = frame.getPixel(frame.width / 2, frame.height / 2)
                    assertTrue("Gallery export contains pre-roll or replayed program",
                        android.graphics.Color.blue(color) > 180 && android.graphics.Color.red(color) < 60)
                } finally { frame.recycle() }
            } finally { galleryMetadata.release() }
            val blocked = CountDownLatch(1)
            val release = CountDownLatch(1)
            val drained = CountDownLatch(1)
            val nextSession = StreamStorageSession(
                StreamMatch("Different Home", "Different Away"), LocalDateTime.of(2026, 12, 4, 9, 0)
            )
            executor.execute { blocked.countDown(); release.await(10, TimeUnit.SECONDS) }
            try {
                assertTrue(blocked.await(5, TimeUnit.SECONDS))
                val previous = local.lastGalleryUri.value
                val previousCapture = local.clips.value.first().captureId
                onMain {
                    pipeline.saveLocalReplay()
                    local.configureStorage(nextSession)
                }
                assertTrue(local.state.value.saving)
                executor.execute { drained.countDown() }
                release.countDown()
                assertTrue(drained.await(60, TimeUnit.SECONDS))
                assertNull(local.state.value.error)
                val saved = requireNotNull(local.lastGalleryUri.value)
                assertNotEquals(previous, saved)
                galleryUris += saved
                context.contentResolver.query(saved, arrayOf(MediaStore.Video.Media.RELATIVE_PATH),
                    null, null, null)!!.use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals(storageSession.mediaPath("Replays") + "/", cursor.getString(0))
                }
                ReplayMetadataRepository(context, db).use { repository ->
                    val records = repository.localCopies(storageSession.matchDirectory)
                    assertNotEquals(previousCapture, records.first().captureId)
                    assertEquals("file", Uri.parse(records.first().localUri).scheme)
                    assertTrue(repository.localCopies(nextSession.matchDirectory).isEmpty())
                }
            } finally {
                release.countDown()
            }
            local.configureStorage(storageSession)
            waitFor("Original match library did not reopen") { local.clips.value.isNotEmpty() }
            val previousCapture = local.clips.value.first().captureId
            val previousGallery = requireNotNull(local.lastGalleryUri.value)
            failExport.set(true)
            onMain { pipeline.saveLocalReplay() }
            waitFor("Failed export did not finish", 60) { !local.state.value.saving }
            assertTrue(local.state.value.error?.startsWith("Replay saved locally, but Gallery export failed") == true)
            assertNotEquals(previousCapture, local.clips.value.first().captureId)
            assertTrue(mediaExists(Uri.parse(local.clips.value.first().localUri)))
            assertTrue(mediaExists(previousGallery))
            failExport.set(false)
            latest = save()
            onMain {
                pipeline.stopLocalReplayBuffer()
                assertFalse(local.state.value.enabled)
                assertNull(pipeline.prepare(settings, 30))
                pipeline.playSavedReplay(latest)
            }
            waitFor("Saved clip could not play with local buffering off") { pipeline.compositor.replayVisible }
            onMain { pipeline.stopReplayPlayback() }
            assertFalse(pipeline.replayPlaying.value)
            assertFalse(pipeline.compositor.replayVisible)
            assertEquals(3, directory.listFiles()!!.count { it.extension == "mp4" })
            LocalReplayBuffer(context, directory, db).use { reopened ->
                reopened.configureStorage(storageSession)
                waitFor("Saved library did not survive reopening") { reopened.clips.value.size == 3 }
                assertEquals(local.clips.value.map { it.captureId }, reopened.clips.value.map { it.captureId })
                val clips = LinkedBlockingQueue<ReplayClip>()
                reopened.prepare(latest, context.cacheDir) { if (it != null) clips.offer(it) }
                val copy = requireNotNull(clips.poll(5, TimeUnit.SECONDS))
                assertEquals(10_000_000, copy.durationUs)
                assertTrue(copy.releaseFile())
            }

            assertNull(error.get())
        } finally {
            inspectReplay.set(false)
            generating.set(false)
            producer?.join(2000)
            onMain { pipeline.dispose() }
            exporter.close()
            local.lastGalleryUri.value?.let(galleryUris::add)
            galleryUris.forEach { runCatching { context.contentResolver.delete(it, null, null) } }
            preview.close()
            previewThread.quitSafely()
            previewThread.join(2000)
            directory.listFiles()?.forEach { it.delete() }
            directory.delete()
            context.deleteDatabase(db)
        }
    }

    @Test fun unavailableStorageAndMissingSelectionReportErrors() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("local-replay-unavailable-", ".tmp", context.cacheDir)
        val db = "local-replay-error-${UUID.randomUUID()}.db"
        try {
            LocalReplayBuffer(context, file, db).use { local ->
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                while (local.state.value.error == null && System.nanoTime() < deadline) Thread.sleep(10)
                assertTrue(local.state.value.error?.startsWith("Could not open saved replays") == true)
                assertTrue(local.clips.value.isEmpty())
                val done = java.util.concurrent.CountDownLatch(1)
                local.prepare("missing", context.cacheDir) {
                    assertNull(it)
                    done.countDown()
                }

                assertTrue(done.await(5, TimeUnit.SECONDS))
                assertTrue(local.state.value.error?.startsWith("Could not prepare local replay") == true)
                assertFalse(local.state.value.preparing)
            }
        } finally {
            file.delete()
            context.deleteDatabase(db)
        }
    }

    private fun mediaExists(uri: Uri): Boolean {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        return try {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize > 0 } == true
        } catch (_: Exception) {
            false
        }
    }

    private class ToneSource : AudioSource() {
        private val running = AtomicBoolean()
        private var producer: Thread? = null
        override fun create(sampleRate: Int, isStereo: Boolean, echoCanceler: Boolean,
                            noiseSuppressor: Boolean) = sampleRate == 48_000 && !isStereo
        override fun start(getMicrophoneData: GetMicrophoneData) {
            if (!running.compareAndSet(false, true)) return
            producer = thread(name = "LocalReplay-test-audio") {
                val origin = TimeUtils.getCurrentTimeNano()
                var samples = 0L
                while (running.get()) {
                    val pcm = ByteArray(2048)
                    for (i in 0 until 1024) {
                        val value = (sin(2 * PI * 440 * (samples + i) / 48_000) * 12_000).toInt()
                        pcm[2 * i] = value.toByte()
                        pcm[2 * i + 1] = (value shr 8).toByte()
                    }
                    getMicrophoneData.inputPCMData(Frame(pcm, 0, pcm.size, origin / 1000 + samples * 1_000_000 / 48_000))
                    samples += 1024
                    LockSupport.parkNanos(maxOf(0, origin + samples * 1_000_000_000 / 48_000 - TimeUtils.getCurrentTimeNano()))
                }
            }
        }
        override fun stop() {
            running.set(false)
            producer?.join(2000)
            producer = null
        }
        override fun isRunning() = running.get()
        override fun release() = stop()
    }
}
