package com.example.dutch_ice_hockey_streamer.hockey

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class HockeyDataClientTest {
    @Test fun discoveryRequestsUseExactParameters() = runBlocking {
        val requests = mutableListOf<Request>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests.add(request)
            val body = when (request.url.pathSegments.last()) {
                "GetLeagues", "GetSeasons" -> """{"statusId":1,"data":[]}"""
                "GetDivisionInfo" -> """{"statusId":1,"data":{"divisions":[]}}"""
                "Schedule" -> """{"statusId":1,"data":{"rows":[]}}"""
                else -> error("Unexpected endpoint")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toResponseBody()).build()
        }.build()
        val service = HockeyDataClient(client)
        val credentials = HockeyCredentials("test+key", "https://example.test/a?x=1")
        service.leagues(credentials)
        service.seasons(credentials, "409")
        service.divisions(credentials, "409", "21810")
        service.schedule(credentials, "21813")

        assertEquals(listOf("GetLeagues", "GetSeasons", "GetDivisionInfo", "Schedule"),
            requests.map { it.url.pathSegments.last() })
        requests.forEach {
            assertEquals("test+key", it.url.queryParameter("apikey"))
            assertEquals("icehockey", it.url.queryParameter("sport"))
            assertEquals("application/json", it.header("Accept"))
        }
        assertEquals("409", requests[1].url.queryParameter("leagueId"))
        assertEquals("21810", requests[2].url.queryParameter("id"))
        assertEquals("21810", requests[2].url.queryParameter("seasonId"))
        assertEquals("21813", requests[3].url.queryParameter("divisionId"))
        assertEquals("https://example.test/a?x=1", requests[3].url.queryParameter("referer"))
        assertFalse(credentials.toString().contains("test+key"))
    }

    @Test fun networkErrorsDoNotExposeCredentialUrls() = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor {
            throw IOException("https://api.example/?apikey=secret")
        }.build()
        try {
            HockeyDataClient(client).leagues(HockeyCredentials("secret", "example.test"))
            fail("Expected failure")
        } catch (e: HockeyDataException) {
            assertFalse(e.message.orEmpty().contains("secret"))
        }
    }

    @Test fun unsuccessfulStatusIsRejected() = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body("""{"statusId":0,"data":[]}""".toResponseBody()).build()
        }.build()
        try {
            HockeyDataClient(client).leagues(HockeyCredentials("test", "example.test"))
            fail("Expected failure")
        } catch (e: HockeyDataException) {
            assertTrue(e.message.orEmpty().contains("unsuccessful"))
        }
    }

    @Test fun rejectedCredentialsHaveAProductSafeMessage() = runBlocking {
        for (code in listOf(401, 403)) {
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(code).message("Unauthorized").body("""{}""".toResponseBody()).build()
            }.build()
            try {
                HockeyDataClient(client).leagues(HockeyCredentials("secret-key", "example.test"))
                fail("Expected credential rejection")
            } catch (e: HockeyDataException) {
                assertTrue(e.message.orEmpty().contains("credentials"))
                assertFalse(e.message.orEmpty().contains("secret-key"))
            }
        }
    }
}
