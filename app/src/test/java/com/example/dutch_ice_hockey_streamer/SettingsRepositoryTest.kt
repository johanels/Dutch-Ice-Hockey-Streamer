package com.example.dutch_ice_hockey_streamer

import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsRepositoryTest {
    @Test
    fun appSettingsUseRequestedFirstInstallDefaults() {
        val settings = AppSettings()

        assertEquals(emptyList<RtmpConnection>(), settings.connections)
        assertEquals("", settings.activeConnectionId)
        assertEquals("", settings.rtmpUrl)
        assertEquals(RtmpConnection("", "", "", ""), RtmpConnection())
        assertEquals("1080p", settings.videoSize)
        assertEquals(60, settings.framerate)
        assertEquals(1f, settings.cameraZoomRatio)
        assertEquals(false, settings.acousticEchoCanceler)
        assertEquals(false, settings.noiseSuppressor)
        assertEquals(false, settings.windRemover)
        assertEquals("Music/YouTube/", settings.musicFolderName)
        assertEquals(true, settings.splitStream)
        assertEquals(30, settings.sectionDurationMinutes)
        assertEquals("about:blank", settings.overlayUrl)
        assertEquals(
            listOf(OVERLAY_TYPE_URL, OVERLAY_TYPE_SOCIAL_STREAM_NINJA, OVERLAY_TYPE_BUILT_IN),
            settings.overlayItems.map { it.type }
        )
        assertEquals(listOf("", "", ""), settings.overlayItems.map { it.content })
        assertFalse(settings.overlayItems.first { it.type == OVERLAY_TYPE_URL }.enabled)
        assertFalse(settings.overlayItems.first { it.type == OVERLAY_TYPE_SOCIAL_STREAM_NINJA }.enabled)
        assertTrue(settings.overlayItems.first { it.type == OVERLAY_TYPE_BUILT_IN }.enabled)
        assertNull(settings.overlayItems[0].resolvedUrl())
        assertNull(settings.overlayItems[1].resolvedUrl())
        assertNull(settings.overlayItems[2].resolvedUrl())
    }

    @Test
    fun emptySavedConnectionsStayEmpty() {
        assertEquals(emptyList<RtmpConnection>(), parseConnections("[]"))
    }

    @Test
    fun savedConnectionsArePreserved() {
        val json = """[{"id":"custom","title":"My server","url":"rtmp://example.com/live","streamKey":"key"}]"""
        assertEquals(
            listOf(RtmpConnection("custom", "My server", "rtmp://example.com/live", "key")),
            parseConnections(json)
        )
    }

    @Test
    fun externalOverlayUsesTheUserProvidedUrl() {
        val overlay = OverlayItemConfig(OVERLAY_TYPE_URL, " https://example.test/anything?view=1 ")
        assertEquals("https://example.test/anything?view=1", overlay.resolvedUrl())
        assertNull(overlay.copy(enabled = false).resolvedUrl())
    }

    @Test
    fun migrationClearsLegacyOverlaysButPreservesOtherSettings() = runBlocking {
        val overlays = stringPreferencesKey("overlays_json")
        val url = stringPreferencesKey("overlay_url")
        val uid = stringPreferencesKey("overlay_uid")
        val connections = stringPreferencesKey("connections_json")
        val original = preferencesOf(
            overlays to "legacy", url to "legacy", uid to "legacy", connections to "saved"
        )
        val migration = IndependentOverlayMigration()
        assertTrue(migration.shouldMigrate(original))
        val migrated = migration.migrate(original)
        assertNull(migrated[overlays])
        assertNull(migrated[url])
        assertNull(migrated[uid])
        assertEquals("saved", migrated[connections])
        assertFalse(migration.shouldMigrate(migrated))
        val savedAfterMigration = migrated.toMutablePreferences().apply { this[overlays] = "new settings" }
        assertFalse(migration.shouldMigrate(savedAfterMigration))
        assertEquals("new settings", savedAfterMigration[overlays])
    }

    @Test
    fun socialStreamNinjaUrlBuildsConfiguredThemeUrl() {
        assertEquals(
            "https://socialstream.ninja/themes/horizontal.html?session=my-session" +
                "&alignbottom=true&alignright=true&autoshow=true&bubble=true&compact=true" +
                "&hidemenu=true&horizontal=true&largeavatar=true&nobadges=true&offset=100" +
                "&showtime=5000&scale=1.5&transparent=true&viewonly=true&server2",
            socialStreamNinjaUrl(" my-session ")
        )
    }
}
