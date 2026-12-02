package com.example.dutch_ice_hockey_streamer.hockey

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

data class HockeyPreference(val league: HockeyChoice, val season: HockeyChoice, val division: HockeyChoice)

class HockeyPreferenceStore(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "hockey_preference.json"))

    suspend fun load(): HockeyPreference? = withContext(Dispatchers.IO) {
        if (!file.baseFile.exists()) return@withContext null
        val json = JSONObject(file.readFully().toString(Charsets.UTF_8))
        require(json.getInt("version") == 1)
        fun choice(key: String) = json.getJSONObject(key).let { HockeyChoice(it.getString("id"), it.getString("name")) }
        HockeyPreference(choice("league"), choice("season"), choice("division"))
    }

    suspend fun save(preference: HockeyPreference) = withContext(Dispatchers.IO) {
        fun choice(value: HockeyChoice) = JSONObject().put("id", value.id).put("name", value.name)
        val json = JSONObject().put("version", 1).put("league", choice(preference.league))
            .put("season", choice(preference.season)).put("division", choice(preference.division))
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
