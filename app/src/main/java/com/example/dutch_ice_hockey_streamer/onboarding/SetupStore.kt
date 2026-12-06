package com.example.dutch_ice_hockey_streamer.onboarding

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

data class BroadcastRecovery(
    val channelId: String,
    val broadcastId: String,
    val streamId: String,
    val gameLogName: String? = null
) {
    init { require(channelId.isNotBlank() && broadcastId.isNotBlank() && streamId.isNotBlank()) }
    fun toJson() = JSONObject().put("channelId", channelId).put("broadcastId", broadcastId)
        .put("streamId", streamId).put("gameLogName", gameLogName ?: JSONObject.NULL)
    companion object {
        fun fromJson(json: JSONObject) = BroadcastRecovery(
            json.getString("channelId"), json.getString("broadcastId"), json.getString("streamId"),
            json.optString("gameLogName").takeUnless { it.isBlank() || it == "null" })
    }
}

enum class SetupAuthorizationMode(val serialized: String) {
    NATIVE("native"),
    BROWSER("browser");

    companion object {
        fun fromSerialized(value: String) = entries.firstOrNull { it.serialized == value } ?: NATIVE
    }
}

data class SetupProgress(
    val step: Int = 0,
    val completed: Boolean = false,
    val channelId: String = "",
    val channelName: String = "",
    val useYouTube: Boolean = false,
    val madeForKids: Boolean = false,
    val recovery: BroadcastRecovery? = null,
    val authorizationMode: SetupAuthorizationMode = SetupAuthorizationMode.NATIVE
) {
    init {
        require(step in 0..3)
        require(!useYouTube || channelId.isNotBlank())
    }

    fun toJson(): JSONObject = JSONObject()
        .put("version", 1).put("step", step).put("completed", completed)
        .put("channelId", channelId).put("channelName", channelName).put("useYouTube", useYouTube)
        .put("madeForKids", madeForKids)
        .put("recovery", recovery?.toJson() ?: JSONObject.NULL)
        .put("authorizationMode", authorizationMode.serialized)

    companion object {
        fun fromJson(json: JSONObject): SetupProgress {
            require(json.getInt("version") == 1) { "Unsupported setup version" }
            return SetupProgress(json.getInt("step"), json.getBoolean("completed"),
                json.getString("channelId"), json.getString("channelName"), json.getBoolean("useYouTube"),
                if (json.has("madeForKids")) json.getBoolean("madeForKids") else false,
                json.optJSONObject("recovery")?.let(BroadcastRecovery::fromJson),
                SetupAuthorizationMode.fromSerialized(json.optString("authorizationMode", "native")))
        }
    }
}

class SetupStore(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "onboarding.json"))
    // Capture before the streaming ViewModel initializes or migrates the settings DataStore.
    private val existingInstall = File(context.filesDir, "datastore/settings_v2.preferences_pb").exists() ||
        File(context.noBackupFilesDir, "hockey_credentials").exists() ||
        File(context.filesDir, "hockey_branding.json").exists()

    suspend fun load(): SetupProgress = withContext(Dispatchers.IO) {
        if (file.baseFile.exists()) SetupProgress.fromJson(JSONObject(file.readFully().toString(Charsets.UTF_8)))
        else SetupProgress(completed = existingInstall)
    }

    suspend fun save(progress: SetupProgress) = withContext(Dispatchers.IO) {
        val output = file.startWrite()
        try {
            output.write(progress.toJson().toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(output)
        } catch (e: Exception) {
            file.failWrite(output)
            throw e
        }
    }
}
