package com.example.dutch_ice_hockey_streamer.logging

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.dutch_ice_hockey_streamer.HockeyTestActivity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class GameLogsDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<HockeyTestActivity>()

    @Test fun durableGameLogsResumeAndRetainOnlyTenOnAndroidStorage() {
        val root = File(compose.activity.cacheDir, "game-logs-test-${UUID.randomUUID()}")
        try {
            var store = GameLogStore(root).also { it.open() }
            repeat(12) { index ->
                store.beginGame("session-$index", "Synthetic Home vs Away $index", index.toLong())
                store.write("INFO", "Operator", "Score adjusted; clock=12:34 score=1-0", index.toLong(), 62_000)
                if (index < 11) store.endGame(index.toLong())
                assertTrue(store.list().size <= 10)
            }
            val name = store.list().first().name
            store = GameLogStore(root).also { it.open() }
            store.beginGame("session-11", "Synthetic Home vs Away 11", 100)
            assertEquals(10, store.list().size)
            assertEquals(name, store.list().first().name)
            assertTrue(store.file(name).readText().contains("GAME RESUMED"))
            assertTrue(store.file(name).readText().contains("stream=00:01:02"))
            store.endGame(101)
            store.write("INFO", "App", "After game", 102)
            assertTrue(store.file("application.log").readText().contains("After game"))
        } finally {
            root.listFiles()?.forEach { assertTrue(it.delete()) }
            assertTrue(root.delete())
        }
    }

    @Test fun logScreenListsFilesAndExportsRealApplicationLog() = runBlocking {
        AppLog.i("DeviceTest", "Log screen and export verification")
        val files = AppLog.files()
        assertTrue(files.isNotEmpty())
        val export = File(compose.activity.cacheDir, "log-export-test-${UUID.randomUUID()}.txt")
        try {
            AppLog.export(compose.activity.application, files.first().name, Uri.fromFile(export))
            assertTrue(export.length() >= files.first().bytes)
            assertTrue(export.bufferedReader().use { it.readLine() }.matches(Regex("^\\d{4}-\\d{2}-\\d{2}T.+")))
        } finally {
            assertTrue(export.delete())
        }
        compose.setContent { MaterialTheme { LogsScreen(onBack = {}) } }
        compose.onNodeWithText("Game logs").assertExists()
        compose.onNodeWithText("Refresh logs").assertExists()
        compose.waitForIdle()
        val screenshot = File(compose.activity.cacheDir, "game-logs-screen.png")
        screenshot.outputStream().use {
            assertTrue(compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        assertTrue(screenshot.length() > 0)
    }
}
