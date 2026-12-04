package com.example.dutch_ice_hockey_streamer.hockey

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

const val MAX_REGISTERED_HOCKEY_DIVISIONS = 3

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

internal fun List<HockeyPreference>.toRegistryJson(): JSONObject =
    JSONObject().put("version", 2).put(
        "preferences",
        org.json.JSONArray().apply {
            requireValidHockeyPreferences(this@toRegistryJson).forEach { put(it.toJson()) }
        }
    )

internal fun hockeyPreferencesFromJson(json: JSONObject): List<HockeyPreference> = when (
    val version = json.getInt("version")
) {
    1 -> listOf(hockeyPreferenceFromJson(json))
    2 -> json.getJSONArray("preferences").let { values ->
        buildList {
            for (index in 0 until values.length()) {
                add(hockeyPreferenceFromJson(values.getJSONObject(index)))
            }
        }
    }.also(::requireValidHockeyPreferences)
    else -> error("Unsupported hockey preference version $version")
}

private fun requireValidHockeyPreferences(preferences: List<HockeyPreference>): List<HockeyPreference> {
    require(preferences.size <= MAX_REGISTERED_HOCKEY_DIVISIONS) {
        "At most $MAX_REGISTERED_HOCKEY_DIVISIONS hockey divisions can be registered."
    }
    require(preferences.map { it.division.id }.distinct().size == preferences.size) {
        "A hockey division can only be registered once."
    }
    return preferences
}

class HockeyPreferenceStore(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "hockey_preference.json"))

    suspend fun loadAll(): List<HockeyPreference> = withContext(Dispatchers.IO) {
        if (!file.baseFile.exists()) return@withContext emptyList()
        val json = JSONObject(file.readFully().toString(Charsets.UTF_8))
        hockeyPreferencesFromJson(json)
    }

    suspend fun load(): HockeyPreference? = withContext(Dispatchers.IO) {
        loadAll().firstOrNull()
    }

    suspend fun saveAll(preferences: List<HockeyPreference>) = withContext(Dispatchers.IO) {
        val json = preferences.toRegistryJson()
        val output = file.startWrite()
        try {
            output.write(json.toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(output)
        } catch (e: Exception) {
            file.failWrite(output)
            throw e
        }
    }

    suspend fun save(preference: HockeyPreference) {
        saveAll(listOf(preference))
    }
}
