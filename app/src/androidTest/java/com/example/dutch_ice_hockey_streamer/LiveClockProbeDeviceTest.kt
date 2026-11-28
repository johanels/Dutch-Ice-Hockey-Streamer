package com.example.dutch_ice_hockey_streamer

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Opt-in live check of the native clock path against the configured overlay origin. It changes the
 * real game clock, so it only runs with `-e liveClockProbe stop` and only ever sends a stop.
 */
@RunWith(AndroidJUnit4::class)
class LiveClockProbeDeviceTest {
    @Test
    fun configuredOverlayAcceptsNativeStop() {
        // Checked outside runBlocking so the runner reports a skip, not a failure.
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveClockProbe") == "stop")
        runBlocking { sendStop() }
    }

    private suspend fun sendStop() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val overlays = SettingsRepository(context).settingsFlow.first().overlayItems
        val target = overlays.clockTarget { Log.d(TAG, it) }
        assertNotNull("No clock target in the stored overlay settings", target)
        val reply = OverlayClockClient(log = { message, error -> Log.d(TAG, message, error) })
            .send(target!!, microphoneMuted = true)
        Log.d(TAG, "Live reply: HTTP ${reply.code} running=${reply.clockRunning} ${reply.message}")
        assertEquals(reply.message, 200, reply.code)
        assertEquals(false, reply.clockRunning)
    }

    private companion object {
        const val TAG = "ClockSync"
    }
}
