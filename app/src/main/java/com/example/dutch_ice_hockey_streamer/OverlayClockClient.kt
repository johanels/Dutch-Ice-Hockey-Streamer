package com.example.dutch_ice_hockey_streamer

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeout
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.SocketTimeoutException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import kotlin.time.Duration.Companion.milliseconds

class OverlayClockClient(
    private val openConnection: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
    private val timeoutMillis: Int = 5_000,
    private val requestTimeoutMillis: Long = 15_000,
    private val log: (String, Throwable?) -> Unit = { _, _ -> }
) : ClockTransport {
    override suspend fun send(target: ClockTarget, microphoneMuted: Boolean): ClockReply {
        return try {
            withTimeout(requestTimeoutMillis.milliseconds) {
                performRequest(target, microphoneMuted)
            }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            log("POST ${target.path} exceeded ${requestTimeoutMillis}ms deadline", e)
            throw SocketTimeoutException("Clock request timed out").apply { initCause(e) }
        } catch (e: IOException) {
            log("POST ${target.endpoint} failed (${classify(e)}): ${causeChain(e)}", e)
            throw IOException("${classify(e)}: ${e.message ?: e.javaClass.simpleName}", e)
        }
    }

    private suspend fun performRequest(target: ClockTarget, microphoneMuted: Boolean): ClockReply =
        runInterruptible(Dispatchers.IO) {
            val url = URL(target.endpoint)
            log("POST ${target.endpoint} host=${url.host} body={\"microphone_muted\":$microphoneMuted}", null)
            val connection = openConnection(url)
            try {
                connection.requestMethod = "POST"
                connection.instanceFollowRedirects = false
                connection.connectTimeout = timeoutMillis
                connection.readTimeout = timeoutMillis
                connection.doOutput = true
                connection.setRequestProperty("Accept", "application/json")
                connection.setRequestProperty("Content-Type", "application/json")
                val payload = """{"microphone_muted":$microphoneMuted}""".toByteArray(Charsets.UTF_8)
                connection.setFixedLengthStreamingMode(payload.size)
                connection.outputStream.use { it.write(payload) }
                val code = connection.responseCode
                val retryAfter = parseRetryAfter(connection.getHeaderField("Retry-After"))
                val input = if (code in 200..299) connection.inputStream else connection.errorStream
                val body = input?.bufferedReader(Charsets.UTF_8)?.use { reader ->
                    val chars = CharArray(16_385)
                    var size = 0
                    while (size < chars.size) {
                        val count = reader.read(chars, size, chars.size - size)
                        if (count < 0) break
                        size += count
                    }
                    if (size == chars.size) throw IOException("Clock response is too large")
                    String(chars, 0, size)
                }.orEmpty()
                log("HTTP $code from ${target.path}" +
                    (if (code != 200) " body=${body.take(500)}" else "") +
                    (retryAfter?.let { " retryAfter=${it}ms" } ?: ""), null)
                parseReply(code, body, retryAfter)
            } finally {
                connection.disconnect()
            }
        }

    companion object {
        /** Separates name resolution, routing (VPN/firewall) and certificate trust failures. */
        internal fun classify(e: Throwable): String {
            var cause: Throwable? = e
            while (cause != null) {
                when (cause) {
                    is java.net.UnknownHostException -> return "DNS resolution failed"
                    is java.security.cert.CertPathValidatorException,
                    is javax.net.ssl.SSLPeerUnverifiedException -> return "TLS certificate not trusted"
                    is javax.net.ssl.SSLException -> return "TLS handshake failed"
                    is java.net.NoRouteToHostException -> return "No route to host (VPN/routing)"
                    is java.net.ConnectException -> return "Connection refused/unreachable (VPN/routing)"
                    is SocketTimeoutException -> return "Timed out (VPN/routing or server)"
                }
                cause = cause.cause
            }
            return "Network I/O error"
        }

        internal fun causeChain(e: Throwable): String =
            generateSequence(e) { it.cause }.take(8)
                .joinToString(" <- ") { "${it.javaClass.name}: ${it.message}" }
        internal fun parseRetryAfter(value: String?, nowMillis: Long = System.currentTimeMillis()): Long? {
            value ?: return null
            value.trim().toLongOrNull()?.let {
                return it.coerceIn(0, Long.MAX_VALUE / 1_000) * 1_000
            }
            return try {
                (ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME)
                    .toInstant().toEpochMilli() - nowMillis).coerceAtLeast(0)
            } catch (_: DateTimeParseException) {
                null
            }
        }

        internal fun parseReply(code: Int, body: String, retryAfter: Long?): ClockReply {
            try {
                val json = JSONObject(body)
                if (code != 200) {
                    val message = json.optString("message", "HTTP $code")
                    val validation = json.optJSONObject("errors")?.optJSONArray("microphone_muted")
                    return ClockReply(code, if (validation == null) message else "$message: $validation",
                        retryAfterMillis = retryAfter)
                }
                val data = json.getJSONObject("data")
                if (data.get("overlay") != "scoreboardfull") throw JSONException("Unexpected overlay")
                for (key in listOf("game_id", "clock_seconds_duration", "clock_seconds_remaining",
                    "clock_seconds_display")) {
                    if (data.get(key) !is Int && data.get(key) !is Long) {
                        throw JSONException("Invalid $key")
                    }
                }
                for (key in listOf("clock_running", "clock_runs_down")) {
                    if (data.get(key) !is Boolean) throw JSONException("Invalid $key")
                }
                for (key in listOf("clock_start", "clock_stop")) {
                    val value = data.get(key)
                    if (value != JSONObject.NULL) {
                        if (value !is String) throw JSONException("Invalid $key")
                        java.time.OffsetDateTime.parse(value)
                    }
                }
                return ClockReply(code, "Clock synchronized", data.getBoolean("clock_running"))
            } catch (e: JSONException) {
                return ClockReply(code, "Invalid server response: ${e.message}", retryAfterMillis = retryAfter)
            } catch (e: DateTimeParseException) {
                return ClockReply(code, "Invalid server timestamp: ${e.message}", retryAfterMillis = retryAfter)
            }
        }
    }
}
