package com.example.dutch_ice_hockey_streamer

import android.content.Context
import androidx.camera.core.CameraSelector
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataMigration
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.Dispatchers
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

private val OVERLAY_SETTINGS_MIGRATED = booleanPreferencesKey("independent_overlay_settings_migrated")
private val RTMP_STREAM_KEYS_MIGRATED = booleanPreferencesKey("rtmp_stream_keys_migrated")

internal fun migrateOverlaySettings(prefs: Preferences): Preferences =
    prefs.toMutablePreferences().apply {
        remove(stringPreferencesKey("overlays_json"))
        remove(stringPreferencesKey("overlay_url"))
        remove(stringPreferencesKey("overlay_uid"))
        this[OVERLAY_SETTINGS_MIGRATED] = true
    }.toPreferences()

internal class IndependentOverlayMigration : DataMigration<Preferences> {
    override suspend fun shouldMigrate(currentData: Preferences) =
        currentData[OVERLAY_SETTINGS_MIGRATED] != true
    override suspend fun migrate(currentData: Preferences) = migrateOverlaySettings(currentData)
    override suspend fun cleanUp() = Unit
}

internal class RtmpStreamKeysMigration : DataMigration<Preferences> {
    override suspend fun shouldMigrate(currentData: Preferences) =
        currentData[RTMP_STREAM_KEYS_MIGRATED] != true

    override suspend fun migrate(currentData: Preferences): Preferences {
        val mutable = currentData.toMutablePreferences()
        val connectionsJson = currentData[SettingsRepository.CONNECTIONS_JSON]
        if (!connectionsJson.isNullOrEmpty()) {
            val connections = JSONArray(connectionsJson)
            for (index in 0 until connections.length()) {
                val connection = connections.getJSONObject(index)
                if (!connection.optBoolean("streamKeyEncrypted", false)) {
                    connection.put(
                        "streamKey",
                        RtmpStreamKeyCipher.encrypt(connection.optString("streamKey", ""))
                    )
                    connection.put("streamKeyEncrypted", true)
                }
            }
            mutable[SettingsRepository.CONNECTIONS_JSON] = connections.toString()
        }
        mutable[RTMP_STREAM_KEYS_MIGRATED] = true
        return mutable.toPreferences()
    }

    override suspend fun cleanUp() = Unit
}

val Context.dataStore: DataStore<Preferences> by preferencesDataStore(
    name = "settings_v2",
    produceMigrations = { listOf(IndependentOverlayMigration(), RtmpStreamKeysMigration()) }
)

data class RtmpConnection(
    val id: String = "",
    val title: String = "",
    val url: String = "",
    val streamKey: String = ""
)

data class OverlayItemConfig(
    val type: String, // URL or other supported overlay types
    val content: String = "",
    val level: Int = 0,
    val enabled: Boolean = true
)

const val OVERLAY_TYPE_URL = "URL"
const val OVERLAY_TYPE_SOCIAL_STREAM_NINJA = "Social Stream Ninja"
const val OVERLAY_TYPE_BUILT_IN = "Built-in Hockey Graphics"
private const val DISABLED_OVERLAY_URL = "about:blank"

// `server2` must stay valueless: the theme treats any value as the WebSocket URL to connect to,
// while a bare flag keeps its wss://io.socialstream.ninja default. This relay avoids the WebRTC
// TURN hosts, which fail to resolve on mobile networks that block them.
private const val SOCIAL_STREAM_THEME_URL =
    "https://socialstream.ninja/themes/horizontal.html?session=%s&alignbottom=true&alignright=true" +
        "&autoshow=true&bubble=true&compact=true&hidemenu=true&horizontal=true&largeavatar=true" +
        "&nobadges=true&offset=100&showtime=5000&scale=1.5&transparent=true&viewonly=true&server2"

fun socialStreamNinjaUrl(session: String): String =
    SOCIAL_STREAM_THEME_URL.format(
        URLEncoder.encode(session.trim(), StandardCharsets.UTF_8.toString())
    )

fun OverlayItemConfig.resolvedUrl(): String? = when {
    !enabled || content.isBlank() -> null
    type == OVERLAY_TYPE_SOCIAL_STREAM_NINJA -> socialStreamNinjaUrl(content)
    type == OVERLAY_TYPE_URL -> content.trim()
    else -> null
}

private fun defaultOverlayItems() = listOf(
    OverlayItemConfig(OVERLAY_TYPE_URL, "", 1, false),
    OverlayItemConfig(OVERLAY_TYPE_SOCIAL_STREAM_NINJA, "", 2, false),
    OverlayItemConfig(OVERLAY_TYPE_BUILT_IN, "", 3, true)
)

data class AppSettings(
    val overlayUrl: String = DISABLED_OVERLAY_URL,
    val rtmpUrl: String = "",
    val codec: String = "H264",
    val videoSize: String = "1080p",
    val framerate: Int = 60,
    val audioMuted: Boolean = false,
    val cameraLens: Int = CameraSelector.LENS_FACING_BACK,
    /** Selected camera key from [CameraOption.key]; empty selects the default camera for [cameraLens]. */
    val cameraId: String = "",
    val cameraZoomRatio: Float = 1f,

    // Connections
    val connections: List<RtmpConnection> = emptyList(),
    val activeConnectionId: String = "",
    // Video
    val focusMode: String = "Auto",
    val whiteBalance: String = "Auto",
    val antiFlicker: String = "50Hz",
    val exposureCompensation: Int = 0, // -5 to +5
    val encoderParameters: String = "High Profile",
    val electronicImageStabilization: Boolean = false,
    val opticalImageStabilization: Boolean = false,

    // Audio
    val audioSource: String = "Default Mic",
    val audioChannels: String = "Stereo",
    val audioBitrate: Int = 128, // kbps
    val audioSampleRate: Int = 44100, // Hz
    val inputGain: Float = 0f, // -40dB to +10dB
    val acousticEchoCanceler: Boolean = false,
    val noiseSuppressor: Boolean = false,
    val windRemover: Boolean = false,

    // Music player; an empty URI keeps the shared Music/YouTube folder.
    val musicFolderUri: String = "",
    val musicFolderName: String = MusicPlayer.MUSIC_RELATIVE_PATH,

    // Recording
    val splitStream: Boolean = true,
    val sectionDurationMinutes: Int = 30,
    val snapshotFormat: String = "JPEG", // JPEG or PNG
    val snapshotQuality: Int = 90, // %

    // Overlays
    /** Overlay content refreshes at the video frame rate divided by this value. */
    val overlayFpsDivisor: Int = 2,
    val overlayItems: List<OverlayItemConfig> = defaultOverlayItems()
)

internal fun parseConnections(jsonStr: String): List<RtmpConnection> {
    val list = mutableListOf<RtmpConnection>()
    try {
        val arr = JSONArray(jsonStr)
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            list.add(
                RtmpConnection(
                    id = obj.optString("id", "$i"),
                    title = obj.optString("title", "Server $i"),
                    url = obj.optString("url", ""),
                    streamKey = obj.optString("streamKey", "").let { streamKey ->
                        if (obj.optBoolean("streamKeyEncrypted", false)) {
                            RtmpStreamKeyCipher.decrypt(streamKey)
                        } else {
                            streamKey
                        }
                    }
                )
            )
        }
    } catch (e: org.json.JSONException) {
        com.example.dutch_ice_hockey_streamer.logging.AppLog.e("Settings", "Could not parse connections", e)
    }
    return list
}

class SettingsRepository(private val context: Context) {
    val videoCapabilities = VideoSettingsCapabilitiesProvider(context)
    companion object {
        val RTMP_URL = stringPreferencesKey("rtmp_url")
        val CODEC = stringPreferencesKey("codec")
        val VIDEO_SIZE = stringPreferencesKey("video_size")
        val FRAMERATE = intPreferencesKey("framerate")
        val VERIFIED_VIDEO_RATES = stringSetPreferencesKey("verified_video_rates")
        val AUDIO_MUTED = booleanPreferencesKey("audio_muted")
        val CAMERA_LENS = intPreferencesKey("camera_lens")
        val CAMERA_ID = stringPreferencesKey("camera_id")
        val CAMERA_ZOOM_RATIO = floatPreferencesKey("camera_zoom_ratio")

        val CONNECTIONS_JSON = stringPreferencesKey("connections_json")
        val ACTIVE_CONNECTION_ID = stringPreferencesKey("active_connection_id")
        val FOCUS_MODE = stringPreferencesKey("focus_mode")
        val WHITE_BALANCE = stringPreferencesKey("white_balance")
        val ANTI_FLICKER = stringPreferencesKey("anti_flicker")
        val EXPOSURE_COMPENSATION = intPreferencesKey("exposure_compensation")
        val ENCODER_PARAMETERS = stringPreferencesKey("encoder_parameters")
        val EIS_ENABLED = booleanPreferencesKey("eis_enabled")
        val OIS_ENABLED = booleanPreferencesKey("ois_enabled")

        val AUDIO_SOURCE = stringPreferencesKey("audio_source")
        val AUDIO_CHANNELS = stringPreferencesKey("audio_channels")
        val AUDIO_BITRATE = intPreferencesKey("audio_bitrate")
        val AUDIO_SAMPLE_RATE = intPreferencesKey("audio_sample_rate")
        val INPUT_GAIN = floatPreferencesKey("input_gain")
        val AEC_ENABLED = booleanPreferencesKey("aec_enabled")
        val NS_ENABLED = booleanPreferencesKey("ns_enabled")
        val WN_ENABLED = booleanPreferencesKey("wn_enabled")
        val MUSIC_FOLDER_URI = stringPreferencesKey("music_folder_uri")
        val MUSIC_FOLDER_NAME = stringPreferencesKey("music_folder_name")

        val SPLIT_STREAM = booleanPreferencesKey("split_stream")
        val SECTION_DURATION_MINUTES = intPreferencesKey("section_duration_minutes")
        val SNAPSHOT_FORMAT = stringPreferencesKey("snapshot_format")
        val SNAPSHOT_QUALITY = intPreferencesKey("snapshot_quality")

        val OVERLAYS_JSON = stringPreferencesKey("overlays_json")
        val OVERLAY_FPS_DIVISOR = intPreferencesKey("overlay_fps_divisor")
    }

    val settingsFlow: Flow<AppSettings> = context.dataStore.data.map { prefs ->
        val connJsonStr = prefs[CONNECTIONS_JSON]
        val connections = if (!connJsonStr.isNullOrEmpty()) {
            parseConnections(connJsonStr)
        } else {
            emptyList()
        }

        val overlayJsonStr = prefs[OVERLAYS_JSON]
        val overlays = if (!overlayJsonStr.isNullOrEmpty()) {
            parseOverlays(overlayJsonStr)
        } else {
            defaultOverlayItems()
        }

        val capabilities = capabilitiesFor(prefs)
        capabilities.normalize(AppSettings(
            overlayUrl = resolveOverlayUrl(overlays),
            rtmpUrl = prefs[RTMP_URL] ?: "",
            codec = prefs[CODEC] ?: "H264",
            videoSize = prefs[VIDEO_SIZE] ?: "1080p",
            framerate = prefs[FRAMERATE] ?: 60,
            audioMuted = prefs[AUDIO_MUTED] ?: false,
            cameraLens = prefs[CAMERA_LENS] ?: CameraSelector.LENS_FACING_BACK,
            cameraId = prefs[CAMERA_ID] ?: "",
            cameraZoomRatio = prefs[CAMERA_ZOOM_RATIO] ?: 1f,

            connections = connections,
            activeConnectionId = prefs[ACTIVE_CONNECTION_ID] ?: "",
            focusMode = prefs[FOCUS_MODE] ?: "Auto",
            whiteBalance = prefs[WHITE_BALANCE] ?: "Auto",
            antiFlicker = (prefs[ANTI_FLICKER] ?: "50Hz").let { if (it == "Disabled") "Disable" else it },
            exposureCompensation = prefs[EXPOSURE_COMPENSATION] ?: 0,
            encoderParameters = prefs[ENCODER_PARAMETERS] ?: "High Profile",
            electronicImageStabilization = prefs[EIS_ENABLED] ?: false,
            opticalImageStabilization = prefs[OIS_ENABLED] ?: false,

            audioSource = prefs[AUDIO_SOURCE] ?: "Default Mic",
            audioChannels = prefs[AUDIO_CHANNELS] ?: "Stereo",
            audioBitrate = prefs[AUDIO_BITRATE] ?: 128,
            audioSampleRate = prefs[AUDIO_SAMPLE_RATE] ?: 44100,
            inputGain = prefs[INPUT_GAIN] ?: 0f,
            acousticEchoCanceler = prefs[AEC_ENABLED] ?: false,
            noiseSuppressor = prefs[NS_ENABLED] ?: false,
            windRemover = prefs[WN_ENABLED] ?: false,
            musicFolderUri = prefs[MUSIC_FOLDER_URI] ?: "",
            musicFolderName = prefs[MUSIC_FOLDER_NAME] ?: MusicPlayer.MUSIC_RELATIVE_PATH,

            splitStream = prefs[SPLIT_STREAM] ?: true,
            sectionDurationMinutes = prefs[SECTION_DURATION_MINUTES] ?: 30,
            snapshotFormat = prefs[SNAPSHOT_FORMAT] ?: "JPEG",
            snapshotQuality = prefs[SNAPSHOT_QUALITY] ?: 90,

            overlayFpsDivisor = (prefs[OVERLAY_FPS_DIVISOR] ?: 2).coerceIn(1, 4),
            overlayItems = overlays
        ))
    }.flowOn(Dispatchers.IO)

    private fun capabilitiesFor(prefs: Preferences): VideoSettingsCapabilities {
        val codec = prefs[CODEC] ?: "H264"
        return videoCapabilities.forCamera(
            prefs[CAMERA_ID] ?: "", prefs[CAMERA_LENS] ?: CameraSelector.LENS_FACING_BACK, codec
        ).withVerifiedRates(codec, prefs[VERIFIED_VIDEO_RATES].orEmpty())
    }

    val videoCapabilitiesFlow: Flow<VideoSettingsCapabilities> =
        context.dataStore.data.map(::capabilitiesFor).flowOn(Dispatchers.IO)

    suspend fun saveVerifiedVideoRate(cameraKey: String, codec: String, size: String, fps: Int) {
        com.example.dutch_ice_hockey_streamer.logging.AppLog.i("Settings", "Verified video capture camera=$cameraKey codec=$codec size=$size fps=$fps")
        context.dataStore.edit {
            it[VERIFIED_VIDEO_RATES] = it[VERIFIED_VIDEO_RATES].orEmpty() + videoRateKey(cameraKey, codec, size, fps)
        }
    }

    private fun parseOverlays(jsonStr: String): List<OverlayItemConfig> {
        val list = mutableListOf<OverlayItemConfig>()
        try {
            val arr = JSONArray(jsonStr)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                list.add(
                    OverlayItemConfig(
                        type = obj.optString("type", "Text"),
                        content = obj.optString("content", ""),
                        level = obj.optInt("level", i),
                        enabled = obj.optBoolean("enabled", true)
                    )
                )
            }
        } catch (e: Exception) {
            com.example.dutch_ice_hockey_streamer.logging.AppLog.e("Settings", "Could not parse overlay settings", e)
        }
        val overlays = list.filter {
            it.type == OVERLAY_TYPE_URL ||
                it.type == OVERLAY_TYPE_SOCIAL_STREAM_NINJA ||
                it.type == OVERLAY_TYPE_BUILT_IN
        }
            .distinctBy { it.type }.toMutableList()
        if (overlays.none { it.type == OVERLAY_TYPE_URL }) {
            overlays.add(OverlayItemConfig(OVERLAY_TYPE_URL, "", 1, false))
        }
        if (overlays.none { it.type == OVERLAY_TYPE_SOCIAL_STREAM_NINJA }) {
            overlays.add(
                OverlayItemConfig(
                    OVERLAY_TYPE_SOCIAL_STREAM_NINJA,
                    "",
                    (overlays.maxOfOrNull { it.level } ?: 0) + 1,
                    false
                )
            )
        }
        if (overlays.none { it.type == OVERLAY_TYPE_BUILT_IN }) {
            overlays.add(
                OverlayItemConfig(
                    OVERLAY_TYPE_BUILT_IN,
                    "",
                    (overlays.maxOfOrNull { it.level } ?: 0) + 1,
                    true
                )
            )
        }
        return overlays
    }

    private fun resolveOverlayUrl(overlays: List<OverlayItemConfig>): String =
        overlays
            .asSequence()
            .sortedByDescending { it.level }.firstNotNullOfOrNull(OverlayItemConfig::resolvedUrl)
            ?: DISABLED_OVERLAY_URL

    suspend fun saveConnections(connections: List<RtmpConnection>) {
        com.example.dutch_ice_hockey_streamer.logging.AppLog.i("Settings", "Save connections count=${connections.size} (credentials and URLs omitted)")
        val arr = JSONArray()
        for ((id, title, url, streamKey) in connections) {
            val obj = JSONObject().apply {
                put("id", id)
                put("title", title)
                put("url", url)
                put("streamKey", RtmpStreamKeyCipher.encrypt(streamKey))
                put("streamKeyEncrypted", true)
            }
            arr.put(obj)
        }
        context.dataStore.edit { it[CONNECTIONS_JSON] = arr.toString() }
    }

    suspend fun updateOverlayFpsDivisor(divisor: Int) {
        com.example.dutch_ice_hockey_streamer.logging.AppLog.i("Settings", "Overlay FPS divisor=$divisor")
        context.dataStore.edit { it[OVERLAY_FPS_DIVISOR] = divisor.coerceIn(1, 4) }
    }

    suspend fun saveActiveConnectionId(id: String) {
        com.example.dutch_ice_hockey_streamer.logging.AppLog.i("Settings", "Select connection id=$id")
        context.dataStore.edit { it[ACTIVE_CONNECTION_ID] = id }
    }

    suspend fun saveOverlays(overlays: List<OverlayItemConfig>) {
        com.example.dutch_ice_hockey_streamer.logging.AppLog.i("Settings",
            "Save overlays ${overlays.map { "type=${it.type} level=${it.level} enabled=${it.enabled}" }} (content omitted)")
        val arr = JSONArray()
        for ((type, content, level, enabled) in overlays) {
            val obj = JSONObject().apply {
                put("type", type)
                put("content", content)
                put("level", level)
                put("enabled", enabled)
            }
            arr.put(obj)
        }
        context.dataStore.edit { it[OVERLAYS_JSON] = arr.toString() }
    }

    suspend fun updateRtmpUrl(url: String) {
        com.example.dutch_ice_hockey_streamer.logging.AppLog.i("Settings", "Update RTMP URL (omitted)")
        context.dataStore.edit { it[RTMP_URL] = url }
    }
    suspend fun updateMusicFolder(uri: String, name: String) {
        com.example.dutch_ice_hockey_streamer.logging.AppLog.i("Settings", "Update music folder (path omitted)")
        context.dataStore.edit {
            it[MUSIC_FOLDER_URI] = uri
            it[MUSIC_FOLDER_NAME] = name
        }
    }
    suspend fun updateCodec(codec: String) {
        com.example.dutch_ice_hockey_streamer.logging.AppLog.i("Settings", "Codec=$codec")
        context.dataStore.edit { it[CODEC] = codec }
    }
    suspend fun updateVideoSize(size: String) {
        com.example.dutch_ice_hockey_streamer.logging.AppLog.i("Settings", "Video size=$size")
        context.dataStore.edit { it[VIDEO_SIZE] = size }
    }
    suspend fun updateFramerate(fps: Int) {
        com.example.dutch_ice_hockey_streamer.logging.AppLog.i("Settings", "Frame rate=$fps")
        context.dataStore.edit { it[FRAMERATE] = fps }
    }
    suspend fun updateAudioMuted(muted: Boolean) {
        com.example.dutch_ice_hockey_streamer.logging.AppLog.i("Settings", "Microphone muted=$muted")
        context.dataStore.edit { it[AUDIO_MUTED] = muted }
    }
    suspend fun updateCameraLens(lens: Int) {
        com.example.dutch_ice_hockey_streamer.logging.AppLog.i("Settings", "Camera lens=$lens")
        context.dataStore.edit { it[CAMERA_LENS] = lens }
    }
    suspend fun updateCamera(cameraId: String, lens: Int) {
        com.example.dutch_ice_hockey_streamer.logging.AppLog.i("Settings", "Camera id=$cameraId lens=$lens")
        context.dataStore.edit {
            it[CAMERA_ID] = cameraId
            it[CAMERA_LENS] = lens
        }
    }
    suspend fun updateCameraZoomRatio(zoomRatio: Float) {
        com.example.dutch_ice_hockey_streamer.logging.AppLog.i("Settings", "Zoom=$zoomRatio")
        context.dataStore.edit { it[CAMERA_ZOOM_RATIO] = zoomRatio }
    }

    suspend fun updateVideoSettings(
        focusMode: String,
        whiteBalance: String,
        antiFlicker: String,
        exposure: Int,
        encoder: String,
        eis: Boolean,
        ois: Boolean
    ) {
        com.example.dutch_ice_hockey_streamer.logging.AppLog.i("Settings",
            "Video focus=$focusMode WB=$whiteBalance antiFlicker=$antiFlicker exposure=$exposure encoder=$encoder EIS=$eis OIS=$ois")
        context.dataStore.edit {
            it[FOCUS_MODE] = focusMode
            it[WHITE_BALANCE] = whiteBalance
            it[ANTI_FLICKER] = antiFlicker
            it[EXPOSURE_COMPENSATION] = exposure
            it[ENCODER_PARAMETERS] = encoder
            it[EIS_ENABLED] = eis
            it[OIS_ENABLED] = ois
        }
    }

    suspend fun updateAudioSettings(
        source: String,
        channels: String,
        bitrate: Int,
        sampleRate: Int,
        gain: Float,
        aec: Boolean,
        ns: Boolean,
        wn: Boolean
    ) {
        com.example.dutch_ice_hockey_streamer.logging.AppLog.i("Settings",
            "Audio source=$source channels=$channels bitrate=$bitrate sampleRate=$sampleRate gain=$gain AEC=$aec NS=$ns WN=$wn")
        context.dataStore.edit {
            it[AUDIO_SOURCE] = source
            it[AUDIO_CHANNELS] = channels
            it[AUDIO_BITRATE] = bitrate
            it[AUDIO_SAMPLE_RATE] = sampleRate
            it[INPUT_GAIN] = gain
            it[AEC_ENABLED] = aec
            it[NS_ENABLED] = ns
            it[WN_ENABLED] = wn
        }
    }

    suspend fun updateRecordingSettings(
        split: Boolean,
        duration: Int,
        format: String,
        quality: Int
    ) {
        com.example.dutch_ice_hockey_streamer.logging.AppLog.i("Settings",
            "Recording split=$split durationMinutes=$duration screenshotFormat=$format quality=$quality")
        context.dataStore.edit {
            it[SPLIT_STREAM] = split
            it[SECTION_DURATION_MINUTES] = duration
            it[SNAPSHOT_FORMAT] = format
            it[SNAPSHOT_QUALITY] = quality
        }
    }
}
