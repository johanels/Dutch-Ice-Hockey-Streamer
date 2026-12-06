package com.example.dutch_ice_hockey_streamer.onboarding

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.example.dutch_ice_hockey_streamer.BuildConfig
import com.example.dutch_ice_hockey_streamer.MainActivity
import com.example.dutch_ice_hockey_streamer.logging.AppLog
import com.example.dutch_ice_hockey_streamer.youtube.YOUTUBE_SCOPE
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit

private const val GOOGLE_AUTH_ENDPOINT = "https://accounts.google.com/o/oauth2/v2/auth"
private const val GOOGLE_TOKEN_ENDPOINT = "https://www.googleapis.com/oauth2/v4/token"
private const val LOOPBACK_HOST = "127.0.0.1"
private val oauthHttp = OkHttpClient.Builder()
    .connectTimeout(15, TimeUnit.SECONDS)
    .readTimeout(20, TimeUnit.SECONDS)
    .callTimeout(30, TimeUnit.SECONDS)
    .followRedirects(false)
    .followSslRedirects(false)
    .build()

@Composable
fun rememberBrowserYouTubeAuthorization(model: SetupViewModel): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    return {
        if (!model.state.value.busy) {
            val clientId = BuildConfig.YOUTUBE_OAUTH_CLIENT_ID
            val clientSecret = BuildConfig.YOUTUBE_OAUTH_CLIENT_SECRET
            if (clientId.isBlank() || clientSecret.isBlank()) {
                model.browserAuthorizationFailed()
            } else {
                model.authorizationStarted()
                scope.launch {
                    try {
                        val verifier = oauthRandom(64)
                        val state = oauthRandom(32)
                        val server = withContext(Dispatchers.IO) {
                            ServerSocket(0, 1, InetAddress.getByName(LOOPBACK_HOST)).apply {
                                soTimeout = 120_000
                            }
                        }
                        val tokens = server.use {
                            val redirect = "http://$LOOPBACK_HOST:${server.localPort}/"
                            val authorizationUri = Uri.parse(GOOGLE_AUTH_ENDPOINT).buildUpon()
                                .appendQueryParameter("client_id", clientId)
                                .appendQueryParameter("redirect_uri", redirect)
                                .appendQueryParameter("response_type", "code")
                                .appendQueryParameter("scope", YOUTUBE_SCOPE)
                                .appendQueryParameter("state", state)
                                .appendQueryParameter("code_challenge", pkceChallenge(verifier))
                                .appendQueryParameter("code_challenge_method", "S256")
                                .appendQueryParameter("access_type", "offline")
                                .appendQueryParameter("prompt", "select_account consent")
                                .build()
                            context.startActivity(Intent(Intent.ACTION_VIEW, authorizationUri))
                            val code = awaitOAuthCode(server, state)
                            AppLog.i("YouTube", "Browser authorization callback accepted; exchanging code")
                            exchangeOAuthCode(clientId, clientSecret, redirect, code, verifier)
                        }
                        model.authorized(
                            tokens.accessToken,
                            authorizationMode = SetupAuthorizationMode.BROWSER,
                            refreshToken = tokens.refreshToken,
                            expiresInSeconds = tokens.expiresInSeconds
                        )
                        bringAppToFront(context)
                    } catch (exception: CancellationException) {
                        throw exception
                    } catch (exception: SocketTimeoutException) {
                        AppLog.w("YouTube", "Browser authorization timed out")
                        model.browserAuthorizationFailed()
                    } catch (exception: OAuthExchangeException) {
                        AppLog.w("YouTube", "Browser token exchange rejected reason=${exception.reason}")
                        model.browserAuthorizationFailed(exchangeReason = exception.reason)
                    } catch (exception: UnknownHostException) {
                        AppLog.w("YouTube", "Google token exchange DNS unavailable")
                        model.browserAuthorizationFailed(exchangeReason = "network_dns")
                    } catch (exception: Exception) {
                        AppLog.e(
                            "YouTube",
                            "Desktop browser authorization failed (${exception.javaClass.simpleName}); " +
                                "provider details omitted"
                        )
                        model.browserAuthorizationFailed()
                    }
                }
            }
        }
    }
}

internal suspend fun awaitOAuthCode(server: ServerSocket, expectedState: String, readTimeoutMillis: Int = 20_000): String =
    withContext(Dispatchers.IO) {
        server.use { listener ->
            listener.accept().use { socket ->
                socket.soTimeout = readTimeoutMillis
                val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                val requestLine = reader.readLine().orEmpty()
                require(requestLine.startsWith("GET /") && requestLine.contains(" HTTP/")) {
                    "Invalid OAuth callback request"
                }
                val target = requestLine.substringAfter(' ').substringBefore(' ')
                val uri = Uri.parse("http://$LOOPBACK_HOST$target")
                check(uri.getQueryParameter("state") == expectedState) {
                    "OAuth callback state did not match"
                }
                val code = uri.getQueryParameter("code")
                val error = uri.getQueryParameter("error")
                require(error == null) { "OAuth authorization was not completed" }
                require(!code.isNullOrBlank()) { "OAuth callback did not include a code" }
                val body = """
                    <!doctype html><html><body style="font-family:sans-serif;text-align:center;padding:3rem">
                    <h1>Authorization complete</h1><p>Return to Dutch Ice Hockey Streamer.</p>
                    </body></html>
                """.trimIndent().toByteArray()
                socket.getOutputStream().write(
                    ("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n" +
                        "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n").toByteArray() + body
                )
                code
            }
        }
    }

private suspend fun exchangeOAuthCode(
    clientId: String,
    clientSecret: String,
    redirect: String,
    code: String,
    verifier: String
): YouTubeOAuthTokens = withContext(Dispatchers.IO) {
    val body = FormBody.Builder()
        .add("client_id", clientId)
        .add("client_secret", clientSecret)
        .add("redirect_uri", redirect)
        .add("grant_type", "authorization_code")
        .add("code", code)
        .add("code_verifier", verifier)
        .build()
    var lastDnsError: UnknownHostException? = null
    repeat(4) { attempt ->
        try {
            oauthHttp.newCall(
                Request.Builder()
                    .url(GOOGLE_TOKEN_ENDPOINT)
                    .post(body)
                    .build()
            ).execute().use { response ->
                val json = JSONObject(response.body.string())
                if (!response.isSuccessful || !json.has("access_token")) {
                    val reason = json.optString("error").ifBlank { "http_${response.code}" }
                    throw OAuthExchangeException(reason)
                }
                return@withContext YouTubeOAuthTokens(
                    json.getString("access_token"),
                    json.optString("refresh_token").takeIf(String::isNotBlank),
                    json.getLong("expires_in").also { require(it > 0) }
                )
            }
        } catch (exception: UnknownHostException) {
            lastDnsError = exception
            if (attempt < 3) Thread.sleep((attempt + 1) * 1_000L)
        }
    }
    throw lastDnsError ?: UnknownHostException(GOOGLE_TOKEN_ENDPOINT)
}

internal suspend fun refreshYouTubeOAuthToken(refreshToken: String): YouTubeOAuthTokens =
    withContext(Dispatchers.IO) {
        val body = FormBody.Builder()
            .add("client_id", BuildConfig.YOUTUBE_OAUTH_CLIENT_ID)
            .add("client_secret", BuildConfig.YOUTUBE_OAUTH_CLIENT_SECRET)
            .add("grant_type", "refresh_token")
            .add("refresh_token", refreshToken)
            .build()
        oauthHttp.newCall(
            Request.Builder()
                .url(GOOGLE_TOKEN_ENDPOINT)
                .post(body)
                .build()
        ).execute().use { response ->
            val json = JSONObject(response.body.string())
            if (!response.isSuccessful || !json.has("access_token")) {
                throw OAuthExchangeException(json.optString("error").ifBlank { "http_${response.code}" })
            }
            YouTubeOAuthTokens(
                json.getString("access_token"),
                null,
                json.getLong("expires_in").also { require(it > 0) }
            )
        }
    }

internal data class YouTubeOAuthTokens(
    val accessToken: String,
    val refreshToken: String?,
    val expiresInSeconds: Long
)

private class OAuthExchangeException(val reason: String) : IllegalStateException()

private fun oauthRandom(length: Int): String {
    val bytes = ByteArray(length)
    SecureRandom().nextBytes(bytes)
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
}

private fun pkceChallenge(verifier: String): String =
    Base64.getUrlEncoder().withoutPadding().encodeToString(
        MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray())
    )

private fun bringAppToFront(context: Context) {
    context.startActivity(
        Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    )
}
