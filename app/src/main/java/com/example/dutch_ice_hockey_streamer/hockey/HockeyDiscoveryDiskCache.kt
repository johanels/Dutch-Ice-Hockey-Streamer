package com.example.dutch_ice_hockey_streamer.hockey

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

class HockeyDiscoveryDiskCache(context: Context) : HockeyDiscoveryCache {
    private val directory = File(context.filesDir, "hockey_discovery")

    override suspend fun read(key: String): String? = withContext(Dispatchers.IO) {
        val file = entry(key)
        if (!file.baseFile.exists()) return@withContext null
        val bytes = file.openRead().use { it.readNBytes(MAX_ENTRY_BYTES + 1) }
        if (bytes.size > MAX_ENTRY_BYTES) throw IOException("HockeyData cache entry is too large")
        bytes.toString(Charsets.UTF_8)
    }

    override suspend fun write(key: String, value: String) = withContext(Dispatchers.IO) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_ENTRY_BYTES) throw IOException("HockeyData cache entry is too large")
        if (!directory.exists() && !directory.mkdirs()) throw IOException("Could not create HockeyData cache")
        val file = entry(key)
        val output = file.startWrite()
        try {
            output.write(bytes)
            file.finishWrite(output)
        } catch (e: Exception) {
            file.failWrite(output)
            throw e
        }

        val entries = directory.listFiles()?.filter { it.isFile && it.name.endsWith(".json") }
            ?: throw IOException("Could not list HockeyData cache")
        entries.sortedByDescending { it.lastModified() }.drop(MAX_ENTRIES).forEach {
            if (!it.delete()) throw IOException("Could not remove old HockeyData cache entry")
        }
    }

    override suspend fun delete(key: String) = withContext(Dispatchers.IO) {
        val file = entry(key)
        file.delete()
        if (file.baseFile.exists() || File(file.baseFile.path + ".bak").exists() ||
            File(file.baseFile.path + ".new").exists()) {
            throw IOException("Could not remove HockeyData cache entry")
        }
    }

    private fun entry(key: String): AtomicFile {
        require(key.matches(Regex("[a-f0-9]{64}")))
        return AtomicFile(File(directory, "$key.json"))
    }

    private companion object {
        const val MAX_ENTRY_BYTES = 4 * 1024 * 1024
        const val MAX_ENTRIES = 64
    }
}
