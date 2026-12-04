package com.example.dutch_ice_hockey_streamer.youtube

import android.webkit.WebView
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.IOException
import kotlin.coroutines.resume

internal suspend fun awaitHockeyThumbnail(gameId: String, overlay: () -> WebView?) {
    val rendered = withTimeoutOrNull(15_000) {
        var renderedView: WebView? = null
        while (renderedView == null) {
            val view = overlay()
            val ready = view != null && suspendCancellableCoroutine { continuation ->
                view.evaluateJavascript(
                    "window.hockeyThumbnailReady && window.hockeyThumbnailReady(${JSONObject.quote(gameId)})"
                ) { if (continuation.isActive) continuation.resume(it == "true") }
            }
            if (ready && view != null) {
                renderedView = view
            } else delay(100)
        }
        suspendCancellableCoroutine { continuation ->
            renderedView.postVisualStateCallback(0, object : WebView.VisualStateCallback() {
                override fun onComplete(requestId: Long) {
                    if (continuation.isActive) continuation.resume(Unit)
                }
            })
        }
        // Allow the offscreen WebView texture to reach the next composited preview frame.
        delay(150)
        true
    } ?: false
    if (!rendered) throw IOException("Team logos or the Start graphic are not ready. Check HockeyData images and the built-in overlay, then capture again.")
}
