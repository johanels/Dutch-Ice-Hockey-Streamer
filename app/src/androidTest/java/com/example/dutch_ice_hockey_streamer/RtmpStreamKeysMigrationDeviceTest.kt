package com.example.dutch_ice_hockey_streamer

import androidx.datastore.preferences.core.preferencesOf
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RtmpStreamKeysMigrationDeviceTest {
    @Test
    fun legacyStreamKeysAreEncryptedAndRemainReadable() = runBlocking {
        val streamKey = "device-test-stream-key"
        val legacyConnections =
            """[{"id":"test","title":"Test","url":"rtmp://example.test/live","streamKey":"$streamKey"}]"""
        val original = preferencesOf(SettingsRepository.CONNECTIONS_JSON to legacyConnections)
        val migration = RtmpStreamKeysMigration()

        assertTrue(migration.shouldMigrate(original))
        val migrated = migration.migrate(original)
        val encryptedConnections = migrated[SettingsRepository.CONNECTIONS_JSON]!!

        assertFalse(encryptedConnections.contains(streamKey))
        assertEquals(
            listOf(RtmpConnection("test", "Test", "rtmp://example.test/live", streamKey)),
            parseConnections(encryptedConnections)
        )
        assertFalse(migration.shouldMigrate(migrated))
    }

    @Test
    fun keystoreEncryptionRoundTripsStreamKeys() {
        val streamKey = "device-test-stream-key"
        val encrypted = RtmpStreamKeyCipher.encrypt(streamKey)

        assertFalse(encrypted.contains(streamKey))
        assertEquals(streamKey, RtmpStreamKeyCipher.decrypt(encrypted))
    }
}
