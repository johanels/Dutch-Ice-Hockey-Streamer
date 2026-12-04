package com.example.dutch_ice_hockey_streamer.pipeline

import android.os.Handler
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pedro.common.ConnectChecker
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AttemptConnectCheckerDeviceTest {
    @Test fun terminalCallbacksMarkAttemptEndedAndAreDeliveredOnlyOnce() {
        var current = true
        var ended = 0
        val events = mutableListOf<String>()
        val target = object : ConnectChecker {
            override fun onConnectionStarted(url: String) = Unit
            override fun onConnectionSuccess() = Unit
            override fun onConnectionFailed(reason: String) { events += reason }
            override fun onNewBitrate(bitrate: Long) = Unit
            override fun onDisconnect() { events += "disconnected" }
            override fun onAuthError() = Unit
            override fun onAuthSuccess() = Unit
        }
        val checker = RtmpPublisher.AttemptConnectChecker(Handler(Looper.getMainLooper()), target,
            isCurrent = { current }, onEnded = { current = false; ended++ })
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            checker.onConnectionFailed("failed")
            checker.onDisconnect()
        }
        instrumentation.waitForIdleSync()
        assertEquals(listOf("failed"), events)
        assertEquals(1, ended)
    }

    @Test fun queuedCallbacksFromAnOldAttemptAreIgnored() {
        var current = true
        val events = mutableListOf<String>()
        val target = object : ConnectChecker {
            override fun onConnectionStarted(url: String) = Unit
            override fun onConnectionSuccess() { events += "connected" }
            override fun onConnectionFailed(reason: String) { events += "failed" }
            override fun onNewBitrate(bitrate: Long) = Unit
            override fun onDisconnect() { events += "disconnected" }
            override fun onAuthError() = Unit
            override fun onAuthSuccess() = Unit
        }
        val checker = RtmpPublisher.AttemptConnectChecker(Handler(Looper.getMainLooper()), target,
            isCurrent = { current }, onEnded = {})
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            checker.onConnectionSuccess()
            checker.onConnectionFailed("old")
            checker.onDisconnect()
            current = false
        }
        instrumentation.waitForIdleSync()
        assertEquals(emptyList<String>(), events)
        instrumentation.runOnMainSync {
            current = true
            checker.onConnectionSuccess()
        }
        instrumentation.waitForIdleSync()
        assertEquals(listOf("connected"), events)
    }
}
