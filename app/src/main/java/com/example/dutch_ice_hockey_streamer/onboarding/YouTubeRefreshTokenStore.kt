package com.example.dutch_ice_hockey_streamer.onboarding

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class YouTubeRefreshTokenStore(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "youtube_refresh_token"))
    private val lock = Any()

    suspend fun clear() = withContext(Dispatchers.IO) {
        synchronized(lock) {
            file.delete()
            val base = file.baseFile
            check(listOf(base, File("${base.path}.bak"), File("${base.path}.new")).none(File::exists)) {
                "Could not remove the previous YouTube refresh token"
            }
        }
    }
}
