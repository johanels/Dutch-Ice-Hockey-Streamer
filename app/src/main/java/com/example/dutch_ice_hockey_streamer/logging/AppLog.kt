package com.example.dutch_ice_hockey_streamer.logging

import android.app.Application
import android.content.ContentValues
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.CountDownLatch
import kotlin.coroutines.suspendCoroutine

object AppLog {
    private val worker = ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
        ArrayBlockingQueue(2048), { runnable -> Thread(runnable, "ApplicationLog") })
    private var store: GameLogStore? = null
    private var directory: File? = null
    private val _warning = MutableStateFlow<String?>(null)
    val warning = _warning.asStateFlow()
    @Volatile private var initialized = false
    @Volatile private var streamSince: Long? = null
    @Volatile private var activeGameLogName: String? = null

    fun initialize(application: Application) {
        directory = File(application.noBackupFilesDir, "logs")
        initialized = true
        enqueue {
            val logs = requireStore()
            logs.write("INFO", "Application",
                "PROCESS START build=${com.example.dutch_ice_hockey_streamer.BuildConfig.VERSION_NAME}",
                SystemClock.elapsedRealtime())
        }
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            if (thread.name == "ApplicationLog") {
                try {
                    requireStore().write("ERROR", "Crash", error.stackTraceToString(), SystemClock.elapsedRealtime())
                } catch (e: IOException) {
                    fail("Log worker crash could not be saved")
                } catch (e: SecurityException) {
                    fail("Log worker crash storage access denied")
                }
                previous?.uncaughtException(thread, error)
                return@setDefaultUncaughtExceptionHandler
            }
            e("Crash", "Uncaught exception on ${thread.name}", error)
            val drained = CountDownLatch(1)
            enqueue { drained.countDown() }
            try {
                if (!drained.await(3, TimeUnit.SECONDS)) fail("Crash log flush timed out")
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                fail("Crash log flush interrupted")
            }
            previous?.uncaughtException(thread, error)
        }
    }

    suspend fun beginGame(sessionId: String, description: String) = onWorker {
        try {
            requireStore().beginGame(sessionId, description, SystemClock.elapsedRealtime())
            activeGameLogName = requireStore().activeFile()?.name
        } catch (e: IOException) {
            fail("Could not create or resume game log")
            throw e
        } catch (e: SecurityException) {
            fail("Game log storage access denied")
            throw e
        }
    }

    suspend fun endGame(reason: String = "GAME END") = onWorker {
        try {
            requireStore().endGame(SystemClock.elapsedRealtime(), reason)
            activeGameLogName = null
        } catch (e: IOException) {
            fail("Could not finish game log")
            throw e
        } catch (e: SecurityException) {
            fail("Game log storage access denied")
            throw e
        }
    }

    suspend fun files(): List<LogFileInfo> = onWorker { requireStore().list() }

    suspend fun streamEventTimings(gameLogName: String?): List<String> = onWorker {
        gameLogName?.let { requireStore().streamEvents(it) } ?: emptyList()
    }

    fun currentActiveGameLogName(): String? = activeGameLogName

    suspend fun publishGameToDocuments(application: Application, session: com.example.dutch_ice_hockey_streamer.StreamStorageSession): Boolean =
        onWorker {
            val source = session.gameLogName?.let(requireStore()::file) ?: return@onWorker false
            val resolver = application.contentResolver
            val name = session.logName()
            val relativePath = session.documentPath("Recording").trimEnd('/') + "/"
            val existing = resolver.query(
                MediaStore.Files.getContentUri("external"),
                arrayOf(MediaStore.Files.FileColumns._ID),
                "${MediaStore.Files.FileColumns.DISPLAY_NAME}=? AND ${MediaStore.Files.FileColumns.RELATIVE_PATH}=?",
                arrayOf(name, relativePath),
                null
            ) ?: throw IOException("Cannot query recording logs")
            var uri: Uri? = existing.use { cursor ->
                if (cursor.moveToFirst()) {
                    Uri.withAppendedPath(
                        MediaStore.Files.getContentUri("external"),
                        cursor.getLong(0).toString()
                    )
                } else null
            }
            var inserted = false
            if (uri == null) {
                uri = resolver.insert(MediaStore.Files.getContentUri("external"), ContentValues().apply {
                    put(MediaStore.Files.FileColumns.DISPLAY_NAME, name)
                    put(MediaStore.Files.FileColumns.MIME_TYPE, "text/plain")
                    put(MediaStore.Files.FileColumns.RELATIVE_PATH, relativePath)
                    put(MediaStore.Files.FileColumns.IS_PENDING, 1)
                })
                inserted = uri != null
            }
            val destination = uri ?: throw IOException("Cannot create stream log")
            try {
                resolver.openOutputStream(destination, "wt")?.use { output ->
                    source.inputStream().use { it.copyTo(output) }
                } ?: throw IOException("Cannot open stream log")
                if (resolver.update(destination, ContentValues().apply {
                        put(MediaStore.Files.FileColumns.IS_PENDING, 0)
                    }, null, null) != 1) throw IOException("Cannot publish stream log")
                true
            } catch (e: Exception) {
                if (inserted) resolver.delete(destination, null, null)
                throw e
            }
        }

    suspend fun export(application: Application, name: String, destination: Uri) = onWorker {
        val file = requireStore().file(name)
        application.contentResolver.openOutputStream(destination, "wt")?.use { output ->
            file.inputStream().use { it.copyTo(output) }
        } ?: throw IOException("Cannot open log export destination")
    }

    fun streamConnected() {
        streamSince = SystemClock.elapsedRealtime()
        i("Stream", "STREAM CONNECTED; elapsed time starts at this connection, not necessarily YouTube's video start")
    }

    fun streamStopped() {
        i("Stream", "STREAM STOPPED")
        streamSince = null
    }

    fun d(tag: String, message: String, error: Throwable? = null): Int = record("DEBUG", tag, message, error)
    fun i(tag: String, message: String, error: Throwable? = null): Int = record("INFO", tag, message, error)
    fun w(tag: String, message: String, error: Throwable? = null): Int = record("WARN", tag, message, error)
    fun e(tag: String, message: String, error: Throwable? = null): Int = record("ERROR", tag, message, error)
    fun gameEvent(message: String): Int = record("INFO", "GameEvent", message, null)

    private fun record(level: String, tag: String, message: String, error: Throwable?): Int {
        if (!initialized) return 0
        val now = SystemClock.elapsedRealtime()
        val instant = Instant.now()
        val zone = ZoneId.systemDefault()
        val stream = streamSince?.let { (now - it).coerceAtLeast(0) }
        val safe = redactLogText(message + (error?.let { "\n${it.stackTraceToString()}" } ?: ""))
        Log.println(when (level) {
            "ERROR" -> Log.ERROR
            "WARN" -> Log.WARN
            "DEBUG" -> Log.DEBUG
            else -> Log.INFO
        }, tag, safe)
        enqueue { requireStore().write(level, tag, safe, now, stream, instant, zone) }
        return 0
    }

    private fun requireStore(): GameLogStore = store ?: GameLogStore(
        directory ?: throw IOException("Log storage is unavailable")
    ).also {
        it.open()
        store = it
    }

    private suspend fun <T> onWorker(block: () -> T): T = suspendCoroutine { continuation ->
        try {
            worker.execute {
                val result = try {
                    Result.success(block())
                } catch (e: Exception) {
                    Result.failure(e)
                }
                continuation.resumeWith(result)
            }
        } catch (e: RejectedExecutionException) {
            fail("Log queue is full")
            continuation.resumeWith(Result.failure(IOException("Log queue is full", e)))
        }
    }

    private fun enqueue(block: () -> Unit) {
        try {
            worker.execute {
                try {
                    block()
                } catch (e: IOException) {
                    fail("Log write failed; check device storage")
                } catch (e: SecurityException) {
                    fail("Log storage access denied")
                }
            }
        } catch (e: RejectedExecutionException) {
            fail("Log queue is full; some events could not be saved")
        }
    }

    private fun fail(message: String) {
        _warning.value = "$message. Game diagnostics may be incomplete."
        Log.e("AppLog", message)
    }
}

class StreamerApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        AppLog.initialize(this)
    }
}
