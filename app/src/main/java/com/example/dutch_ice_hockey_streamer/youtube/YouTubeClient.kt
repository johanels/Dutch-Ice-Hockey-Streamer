package com.example.dutch_ice_hockey_streamer.youtube

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.time.Instant
import java.util.concurrent.TimeUnit

const val YOUTUBE_SCOPE = "https://www.googleapis.com/auth/youtube"
internal const val YOUTUBE_EVENT_MARKER = "\n\nStream events\n"

data class YouTubeChannel(val id: String, val name: String)
data class YouTubeBroadcast(
    val id: String,
    val title: String,
    val privacy: String,
    val streamId: String,
    val autoStart: Boolean?,
    val monitorEnabled: Boolean? = null,
    val scheduledStartTime: String = "",
    val lifecycleStatus: String = "",
    val description: String = ""
)

fun YouTubeBroadcast.requireManualStart() {
    if (autoStart != false) {
        throw YouTubeException("This broadcast has auto-start enabled or its setting is unavailable. Disable auto-start in YouTube Studio or create a new broadcast before sending video.")
    }
}

enum class YouTubeTransition(val apiValue: String) {
    TESTING("testing"), LIVE("live"), COMPLETE("complete")
}

class YouTubeDestination(val url: String, val key: String) {
    override fun toString() = "YouTubeDestination(redacted)"
}

class YouTubeException(message: String) : IOException(message)

class YouTubeClient(
    private val http: Call.Factory = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false).build()
) {
    suspend fun channels(token: String): List<YouTubeChannel> {
        val result = request(token, "channels", mapOf("part" to "snippet", "mine" to "true", "maxResults" to "50"))
        val items = result.getJSONArray("items")
        return List(items.length()) { index ->
            items.getJSONObject(index).let {
                YouTubeChannel(it.getString("id"), it.getJSONObject("snippet").getString("title"))
            }
        }
    }

    suspend fun broadcasts(token: String): List<YouTubeBroadcast> {
        val result = mutableListOf<YouTubeBroadcast>()
        var page = ""
        do {
            val json = request(token, "liveBroadcasts", mapOf("part" to "snippet,status,contentDetails",
                "broadcastStatus" to "upcoming", "broadcastType" to "all", "maxResults" to "50",
                "pageToken" to page))
            val items = json.getJSONArray("items")
            repeat(items.length()) { result += parseBroadcast(items.getJSONObject(it)) }
            page = json.optString("nextPageToken")
            if (page.isNotBlank() && result.size >= 500) {
                throw YouTubeException("More than 500 broadcasts found. Manage older broadcasts in YouTube Studio.")
            }
        } while (page.isNotBlank())
        return result
    }

    suspend fun broadcast(token: String, id: String): YouTubeBroadcast {
        val items = request(token, "liveBroadcasts", mapOf("part" to "snippet,status,contentDetails", "id" to id))
            .getJSONArray("items")
        if (items.length() != 1) throw YouTubeException("The saved broadcast is unavailable. Check YouTube Studio.")
        return parseBroadcast(items.getJSONObject(0))
    }

    suspend fun preparePreview(token: String, id: String): YouTubeBroadcast {
        val items = request(token, "liveBroadcasts",
            mapOf("part" to "snippet,status,contentDetails", "id" to id)).getJSONArray("items")
        if (items.length() != 1) throw YouTubeException("The selected broadcast is unavailable. Check YouTube Studio.")
        val resource = items.getJSONObject(0)
        val broadcast = parseBroadcast(resource)
        broadcast.requireManualStart()
        if (broadcast.monitorEnabled == true) return broadcast
        if (broadcast.lifecycleStatus !in listOf("created", "ready")) {
            throw YouTubeException("YouTube preview is disabled and cannot be changed in this broadcast's current state. Create a new broadcast with the app.")
        }
        val current = resource.getJSONObject("contentDetails")
        val details = JSONObject()
        // Updating a part can reset omitted writable properties; keep the existing production
        // settings, but do not send read-only bindings, timestamps or monitor embed HTML.
        for (key in listOf("enableAutoStart", "enableAutoStop", "enableDvr", "recordFromStart",
            "enableEmbed", "enableClosedCaptions", "closedCaptionsType", "projection",
            "enableLowLatency", "latencyPreference", "enableContentEncryption", "stereoLayout")) {
            if (current.has(key)) details.put(key, current.get(key))
        }
        details.put("monitorStream", JSONObject().put("enableMonitorStream", true)
            .put("broadcastStreamDelayMs",
                current.optJSONObject("monitorStream")?.optInt("broadcastStreamDelayMs") ?: 0))
        request(token, "liveBroadcasts", mapOf("part" to "contentDetails"),
            JSONObject().put("id", id).put("contentDetails", details), method = "PUT")
        // Re-read rather than treating an accepted update as proof that preview is enabled.
        return broadcast(token, id).also {
            it.requireManualStart()
            if (it.monitorEnabled != true) throw YouTubeException("YouTube preview is still disabled. Check YouTube Studio before sending video.")
        }
    }

    suspend fun create(
        token: String,
        title: String,
        privacy: String,
        madeForKids: Boolean,
        description: String = "",
        previewBeforeLive: Boolean = false
    ): YouTubeBroadcast {
        require(title.isNotBlank() && title.length <= 100 && '<' !in title && '>' !in title) {
            "Use a title of 1–100 characters without angle brackets."
        }
        require(description.length <= 5000 && '<' !in description && '>' !in description) {
            "Use a description of at most 5,000 characters without angle brackets."
        }
        require(privacy in listOf("private", "unlisted", "public"))
        val json = JSONObject().put("snippet", JSONObject().put("title", title)
            .put("description", description)
            .put("scheduledStartTime", Instant.now().plusSeconds(60).toString()))
            .put("status", JSONObject().put("privacyStatus", privacy).put("selfDeclaredMadeForKids", madeForKids))
            .put("contentDetails", JSONObject().put("enableAutoStart", !previewBeforeLive)
                .put("enableAutoStop", !previewBeforeLive)
                .put("monitorStream", JSONObject().put("enableMonitorStream", previewBeforeLive)
                    .put("broadcastStreamDelayMs", 0)))
        return parseBroadcast(request(token, "liveBroadcasts",
            mapOf("part" to "snippet,status,contentDetails"), json))
    }

    suspend fun createStream(token: String): String = request(token, "liveStreams",
        mapOf("part" to "snippet,cdn,contentDetails"), JSONObject()
            .put("snippet", JSONObject().put("title", "Dutch Ice Hockey Streamer"))
            .put("cdn", JSONObject().put("ingestionType", "rtmp").put("resolution", "variable")
                .put("frameRate", "variable"))
            .put("contentDetails", JSONObject().put("isReusable", false))).getString("id")

    suspend fun bind(token: String, broadcastId: String, streamId: String) {
        request(token, "liveBroadcasts/bind", mapOf("part" to "id", "id" to broadcastId,
            "streamId" to streamId), JSONObject())
    }

    suspend fun destination(token: String, streamId: String): YouTubeDestination {
        val items = request(token, "liveStreams", mapOf("part" to "cdn", "id" to streamId)).getJSONArray("items")
        if (items.length() != 1) throw YouTubeException("The selected broadcast's stream is unavailable.")
        val info = items.getJSONObject(0).getJSONObject("cdn").getJSONObject("ingestionInfo")
        val url = info.optString("rtmpsIngestionAddress")
        if (!url.startsWith("rtmps://")) throw YouTubeException("YouTube did not provide a secure RTMPS endpoint.")
        val key = info.getString("streamName")
        if (key.isBlank()) throw YouTubeException("YouTube did not provide a stream key.")
        return YouTubeDestination(url, key)
    }

    suspend fun streamStatus(token: String, streamId: String): String {
        require(streamId.isNotBlank())
        val items = request(token, "liveStreams", mapOf("part" to "status", "id" to streamId))
            .getJSONArray("items")
        if (items.length() != 1) throw YouTubeException("The selected broadcast's stream is unavailable.")
        return items.getJSONObject(0).getJSONObject("status").getString("streamStatus")
    }

    suspend fun transition(token: String, broadcastId: String, streamId: String, target: YouTubeTransition) {
        require(broadcastId.isNotBlank())
        if (target != YouTubeTransition.COMPLETE && streamStatus(token, streamId) != "active") {
            throw YouTubeException("YouTube has not received an active stream yet. Wait and retry.")
        }
        request(token, "liveBroadcasts/transition",
            mapOf("part" to "id,status", "id" to broadcastId, "broadcastStatus" to target.apiValue),
            method = "POST")
    }

    suspend fun setThumbnail(token: String, broadcastId: String, image: ByteArray, mimeType: String) {
        require(broadcastId.isNotBlank())
        require(mimeType == "image/jpeg" || mimeType == "image/png")
        require(image.isNotEmpty() && image.size <= 50 * 1024 * 1024) {
            "The thumbnail must be a JPEG or PNG of at most 50 MB."
        }
        request(token, "thumbnails/set", mapOf("videoId" to broadcastId, "uploadType" to "media"),
            method = "POST", media = image, mediaType = mimeType)
    }

    suspend fun updateDescription(token: String, broadcast: YouTubeBroadcast, events: List<String>): String {
        val snippet = request(token, "videos",
            mapOf("part" to "snippet", "id" to broadcast.id))
            .getJSONArray("items").let {
                if (it.length() != 1) throw YouTubeException("The video description could not be reloaded.")
                it.getJSONObject(0).getJSONObject("snippet")
            }
        val description = descriptionWithEvents(snippet.optString("description"), events)
        val update = JSONObject().put("id", broadcast.id)
            .put("snippet", JSONObject().put("title", snippet.getString("title"))
                .put("description", description)
                .put("categoryId", snippet.getString("categoryId")))
        request(token, "videos", mapOf("part" to "snippet"), update, method = "PUT")
        return description
    }

    private suspend fun request(
        token: String,
        endpoint: String,
        parameters: Map<String, String>,
        body: JSONObject? = null,
        method: String = if (body == null) "GET" else "POST",
        media: ByteArray? = null,
        mediaType: String? = null
    ): JSONObject = withContext(Dispatchers.IO) {
        require(body == null || media == null)
        val base = if (media == null) "https://www.googleapis.com/youtube/v3/"
            else "https://www.googleapis.com/upload/youtube/v3/"
        val url = base.toHttpUrl().newBuilder()
        endpoint.split('/').forEach(url::addPathSegment)
        parameters.filterValues { it.isNotEmpty() }.forEach { (key, value) -> url.addQueryParameter(key, value) }
        val request = Request.Builder().url(url.build()).header("Authorization", "Bearer $token")
        when (method) {
            "GET" -> require(body == null)
            "POST", "PUT" -> {
                val bodyValue = if (media != null) {
                media.toRequestBody(checkNotNull(mediaType).toMediaType())
            } else {
                (body?.toString() ?: "").toRequestBody(
                    if (body == null) null else "application/json".toMediaType())
                }
                if (method == "POST") request.post(bodyValue) else request.put(bodyValue)
            }
            else -> throw IllegalArgumentException("Unsupported YouTube request method")
        }
        try {
            http.newCall(request.build()).execute().use { response ->
                val source = response.body.source()
                if (source.request(2 * 1024 * 1024 + 1L)) throw YouTubeException("YouTube response is too large.")
                val text = source.readUtf8()
                if (!response.isSuccessful) throw YouTubeException(errorMessage(response.code, text))
                JSONObject(text)
            }
        } catch (e: YouTubeException) {
            throw e
        } catch (_: JSONException) {
            throw YouTubeException("YouTube returned an invalid response.")
        } catch (_: IOException) {
            throw YouTubeException("Could not reach YouTube. Check your connection and retry. If creating a broadcast, check YouTube Studio before retrying.")
        }
    }

    companion object {
        fun parseBroadcast(json: JSONObject): YouTubeBroadcast = YouTubeBroadcast(
            json.getString("id"), json.getJSONObject("snippet").getString("title"),
            json.getJSONObject("status").getString("privacyStatus"),
            json.getJSONObject("contentDetails").optString("boundStreamId"),
            json.getJSONObject("contentDetails").takeIf { it.has("enableAutoStart") && !it.isNull("enableAutoStart") }
                ?.getBoolean("enableAutoStart"),
            json.getJSONObject("contentDetails").optJSONObject("monitorStream")
                ?.takeIf { it.has("enableMonitorStream") }
                ?.getBoolean("enableMonitorStream"),
            json.getJSONObject("snippet").optString("scheduledStartTime"),
            json.getJSONObject("status").optString("lifeCycleStatus"),
            json.getJSONObject("snippet").optString("description"))

        fun errorMessage(status: Int, body: String): String {
            val reason = try {
                JSONObject(body).optJSONObject("error")?.optJSONArray("errors")
                    ?.optJSONObject(0)?.optString("reason")
            } catch (_: JSONException) { null }
            return when {
                status == 401 -> "YouTube access expired or was revoked. Reconnect your Google account."
                reason == "liveStreamingNotEnabled" -> "Enable live streaming for this channel in YouTube Studio. First-time activation may take up to 24 hours."
                reason in listOf("quotaExceeded", "dailyLimitExceeded") -> "The app's YouTube API quota is exhausted. Try again later."
                reason == "insufficientPermissions" -> "YouTube permissions are missing. Reconnect and grant the requested access."
                status == 403 -> "YouTube denied access. Check channel permissions, live eligibility, API enablement, and the OAuth test-user list."
                status == 429 -> "YouTube is limiting requests. Wait before retrying."
                else -> "YouTube request failed (HTTP $status). Check YouTube Studio before retrying changes."
            }

        }
    }
}

internal fun descriptionWithEvents(base: String, events: List<String>): String {
    val cleanBase = base.substringBefore(YOUTUBE_EVENT_MARKER).trimEnd().take(4_900)
    if (events.isEmpty()) return cleanBase
    val prefix = if (cleanBase.isBlank()) "Stream events\n" else "$cleanBase$YOUTUBE_EVENT_MARKER"
    val notice = "[Additional events omitted: YouTube's 5,000 character limit.]\n"
    var result = prefix
    for (event in events) {
        val line = "$event\n"
        if (result.length + line.length + notice.length > 5_000) {
            if (result.length + notice.length <= 5_000) result += notice
            break
        }
        result += line
    }
    return result.trimEnd()
}
