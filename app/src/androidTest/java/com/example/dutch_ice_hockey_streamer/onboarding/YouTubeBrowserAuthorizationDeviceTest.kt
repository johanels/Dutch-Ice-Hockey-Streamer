package com.example.dutch_ice_hockey_streamer.onboarding

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException

@RunWith(AndroidJUnit4::class)
class YouTubeBrowserAuthorizationDeviceTest {
    @Test fun incompleteCallbackTimesOutAndClosesListener() = runBlocking {
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val result = async { runCatching { awaitOAuthCode(server, "state", 150) } }
        Socket("127.0.0.1", server.localPort).use {
            assertTrue(result.await().exceptionOrNull() is SocketTimeoutException)
            assertTrue(server.isClosed)
        }
    }
}
