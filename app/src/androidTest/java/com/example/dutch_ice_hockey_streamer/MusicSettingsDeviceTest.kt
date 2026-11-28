package com.example.dutch_ice_hockey_streamer

import androidx.datastore.preferences.core.edit
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.time.Duration.Companion.milliseconds

@RunWith(AndroidJUnit4::class)
class MusicSettingsDeviceTest {
    @Test
    fun folderSelectionPersistsAndCanResetToDefault() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = context.dataStore.data.first()
        val repository = SettingsRepository(context)
        try {
            repository.updateMusicFolder("content://music-test/tree/library", "Test library")
            val restored = SettingsRepository(context).settingsFlow.first()
            assertEquals("content://music-test/tree/library", restored.musicFolderUri)
            assertEquals("Test library", restored.musicFolderName)

            repository.updateMusicFolder("", MusicPlayer.MUSIC_RELATIVE_PATH)
            val reset = repository.settingsFlow.first()
            assertEquals("", reset.musicFolderUri)
            assertEquals(MusicPlayer.MUSIC_RELATIVE_PATH, reset.musicFolderName)
        } finally {
            context.dataStore.edit { prefs ->
                for (key in listOf(SettingsRepository.MUSIC_FOLDER_URI, SettingsRepository.MUSIC_FOLDER_NAME)) {
                    val value = original[key]
                    if (value == null) prefs.remove(key) else prefs[key] = value
                }
            }
        }
    }

    @Test
    fun unavailableFolderReportsErrorAndChangingFolderClearsIt() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val player = MusicPlayer(context)
        try {
            player.setFolder("content://com.example.unavailable.music/tree/missing")
            player.setActive(true)
            val failed = withTimeout(5_000.milliseconds) {
                player.state.first { it.error != null }
            }
            assertEquals(0, failed.trackCount)
            assertFalse(failed.playing)
            assertNotNull(failed.error)

            player.setActive(false)
            player.setFolder("")
            assertNull(player.state.value.error)
            assertNull(player.state.value.title)
            assertFalse(player.state.value.active)
            delay(50.milliseconds)
            assertNull(player.state.value.error)
        } finally {
            player.release()
        }
    }
}
