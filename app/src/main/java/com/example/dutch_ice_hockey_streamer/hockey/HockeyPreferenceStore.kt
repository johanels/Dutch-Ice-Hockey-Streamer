package com.example.dutch_ice_hockey_streamer.hockey

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

data class HockeyPreference(val league: HockeyChoice, val season: HockeyChoice, val division: HockeyChoice)

internal fun HockeyPreference.toJson(): JSONObject {
    fun choice(value: HockeyChoice) = JSONObject().put("id", value.id).put("name", value.name)
    return JSONObject().put("version", 1).put("league", choice(league))
        .put("season", choice(season)).put("division", choice(division))
}

internal fun hockeyPreferenceFromJson(json: JSONObject): HockeyPreference {
    require(json.getInt("version") == 1)
    fun choice(key: String) = json.getJSONObject(key).let { HockeyChoice(it.getString("id"), it.getString("name")) }
    return HockeyPreference(choice("league"), choice("season"), choice("division"))
}

class HockeyPreferenceStore(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "hockey_preference.json"))

    suspend fun load(): HockeyPreference? = withContext(Dispatchers.IO) {
        if (!file.baseFile.exists()) return@withContext null
        val json = JSONObject(file.readFully().toString(Charsets.UTF_8))
        hockeyPreferenceFromJson(json)
    }

    suspend fun save(preference: HockeyPreference) = withContext(Dispatchers.IO) {
        val json = preference.toJson()
        val output = file.startWrite()
        try {
            output.write(json.toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(output)
        } catch (e: Exception) {
            file.failWrite(output)
            throw e
        }
    }
}
