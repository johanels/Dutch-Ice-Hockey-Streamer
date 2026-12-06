package com.example.dutch_ice_hockey_streamer.onboarding

import android.app.Application
import android.content.ContextWrapper
import android.graphics.Bitmap
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.platform.app.InstrumentationRegistry
import com.example.dutch_ice_hockey_streamer.OnboardingTestActivity
import com.example.dutch_ice_hockey_streamer.hockey.*
import com.example.dutch_ice_hockey_streamer.youtube.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SetupDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<OnboardingTestActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private lateinit var root: File
    private lateinit var context: ContextWrapper
    private val models = ViewModelStore()

    @Before fun isolateStorage() {
        root = File(instrumentation.targetContext.cacheDir, "setup-test-${UUID.randomUUID()}").apply {
            check(mkdirs())
        }
        context = object : ContextWrapper(instrumentation.targetContext) {
            override fun getFilesDir() = File(root, "files").apply { mkdirs() }
            override fun getNoBackupFilesDir() = File(root, "no-backup").apply { mkdirs() }
        }
    }

    @After fun cleanup() {
        compose.runOnUiThread { models.clear() }
        check(root.deleteRecursively())
    }

    private fun model(api: YouTubeClient = YouTubeClient()): SetupViewModel {
        lateinit var result: SetupViewModel
        compose.runOnUiThread {
            val factory = object : ViewModelProvider.Factory {
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return modelClass.cast(SetupViewModel(
                        instrumentation.targetContext.applicationContext as Application, SetupStore(context), api,
                        YouTubeRefreshTokenStore(context)
                    ))!!
                }
            }
            result = ViewModelProvider(models, factory)["model-${UUID.randomUUID()}", SetupViewModel::class.java]
        }
        runBlocking { withTimeout(5_000) { result.state.first { it.loaded && !it.busy } } }
        return result
    }

    @Test fun newInstallResumesAndAllStepsCanBeSkippedWithoutCredentials() = runBlocking {
        assertFalse(SetupStore(context).load().completed)
        val model = model()
        compose.runOnUiThread { model.navigate(2) }
        withTimeout(5_000) { model.state.first { it.progress.step == 2 && !it.busy } }
        assertEquals(2, SetupStore(context).load().step)
        val restored = model()
        assertEquals(2, restored.state.value.progress.step)
        compose.runOnUiThread { restored.finish {} }
        withTimeout(5_000) { restored.state.first { it.progress.completed && !it.busy } }
        val saved = SetupStore(context).load()
        assertTrue(saved.completed)
        assertFalse(saved.useYouTube)
        assertEquals(3, saved.step)
    }

    @Test fun upgradesBypassWizardAndPreserveExistingSettings() = runBlocking {
        val settings = File(context.filesDir, "datastore/settings_v2.preferences_pb")
        settings.parentFile!!.mkdirs()
        settings.writeText("existing-settings-sentinel")
        val store = SetupStore(context)
        assertTrue(store.load().completed)
        store.save(store.load())
        assertTrue(SetupStore(context).load().completed)
        assertEquals("existing-settings-sentinel", settings.readText())
    }

    @Test fun progressSnapshotIsTakenBeforeSettingsInitialization() = runBlocking {
        val store = SetupStore(context)
        val settings = File(context.filesDir, "datastore/settings_v2.preferences_pb")
        settings.parentFile!!.mkdirs()
        settings.writeText("created-after-launch")
        assertFalse(store.load().completed)
    }

    @Test fun corruptProgressIsRejectedAndCompetitionPersists() = runBlocking {
        File(context.noBackupFilesDir, "onboarding.json").writeText("broken")
        try {
            SetupStore(context).load()
            fail("Corrupt setup should fail explicitly")
        } catch (_: org.json.JSONException) { }
        val preference = HockeyPreference(HockeyChoice("l", "League"), HockeyChoice("s", "Season"), HockeyChoice("d", "Division"))
        HockeyPreferenceStore(context).save(preference)
        assertEquals(preference, HockeyPreferenceStore(context).load())
    }

    @Test fun upToThreeHockeyDivisionsPersist() = runBlocking {
        val store = HockeyPreferenceStore(context)
        val registered = (1..3).map { index ->
            HockeyPreference(
                HockeyChoice("league$index", "League $index"),
                HockeyChoice("season$index", "Season $index"),
                HockeyChoice("division$index", "Division $index")
            )
        }
        store.saveAll(registered)
        assertEquals(registered, store.loadAll())
        try {
            store.saveAll(registered + registered.first().copy(
                division = HockeyChoice("division4", "Division 4")
            ))
            fail("A fourth division should be rejected")
        } catch (_: IllegalArgumentException) { }
        assertEquals(registered, store.loadAll())
    }

    @Test fun channelIsLinkedAutomaticallyAndCancelledAuthorizationIsRecoverable() = runBlocking {
        val api = YouTubeClient(OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"items":[{"id":"channel","snippet":{"title":"Sample hockey channel"}}]}""".toResponseBody()).build()
        }.build())
        val model = model(api)
        compose.runOnUiThread { model.authorized("fake-token-not-a-credential") }
        withTimeout(5_000) { model.state.first { it.authorized && !it.busy } }
        assertEquals("channel", model.state.value.progress.channelId)
        assertEquals("Sample hockey channel", model.state.value.progress.channelName)
        assertTrue(model.state.value.progress.useYouTube)
        assertEquals("channel", SetupStore(context).load().channelId)
        val text = File(context.noBackupFilesDir, "onboarding.json").readText()
        assertFalse(text.contains("fake-token"))
        compose.runOnUiThread {
            model.authorizationStarted()
            model.authorizationFailed(cancelled = true,
                statusCode = com.google.android.gms.common.api.CommonStatusCodes.CANCELED)
        }
        assertFalse(model.state.value.authorized)
        assertFalse(model.state.value.busy)
        assertTrue(model.state.value.error.orEmpty().contains("cancelled"))
        compose.runOnUiThread {
            model.authorizationStarted()
            model.authorizationFailed(cancelled = true,
                statusCode = com.google.android.gms.common.api.CommonStatusCodes.DEVELOPER_ERROR)
        }
        assertTrue(model.state.value.error.orEmpty().contains("Google status 10"))
        assertFalse(model.state.value.error.orEmpty().contains("cancelled"))
        assertEquals("channel", model.state.value.progress.channelId)
        compose.runOnUiThread { model.disconnect {} }
        withTimeout(5_000) { model.state.first { it.progress.channelId.isBlank() && !it.busy } }
        assertFalse(model.state.value.progress.useYouTube)
    }

    @Test fun ambiguousChannelResponseDoesNotChangeSavedDestination() = runBlocking {
        var channelResponse = """{"items":[{"id":"channel","snippet":{"title":"Sample"}}]}"""
        val api = YouTubeClient(OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(channelResponse.toResponseBody()).build()
        }.build())
        val model = model(api)
        compose.runOnUiThread { model.authorized("fake-token") }
        withTimeout(5_000) { model.state.first { it.authorized && !it.busy } }
        compose.runOnUiThread { model.useYouTube(false) }
        withTimeout(5_000) { model.state.first { !it.busy && !it.progress.useYouTube } }
        compose.runOnUiThread { model.authorizationStarted(); model.authorized("fake-token") }
        withTimeout(5_000) { model.state.first { it.authorized && !it.busy } }
        assertFalse(model.state.value.progress.useYouTube)
        channelResponse = """{"items":[{"id":"first","snippet":{"title":"First"}},
            {"id":"second","snippet":{"title":"Second"}}]}"""
        compose.runOnUiThread { model.authorizationStarted(); model.authorized("fake-token") }
        withTimeout(5_000) { model.state.first { it.error != null && !it.busy } }
        assertFalse(model.state.value.authorized)
        assertEquals("channel", model.state.value.progress.channelId)
        assertTrue(model.state.value.error.orEmpty().contains("multiple YouTube channels"))
    }

    @Test fun onboardingShowsConnectedChannelAndStartOver() = runBlocking {
        val api = YouTubeClient(OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"items":[{"id":"channel","snippet":{"title":"Sample hockey channel"}}]}""".toResponseBody()).build()
        }.build())
        val model = model(api)
        lateinit var hockey: HockeyDiscoveryViewModel
        compose.runOnUiThread { hockey = HockeyDiscoveryViewModel(compose.activity.application) }
        var authorizeClicks = 0
        compose.setContent {
            MaterialTheme { SetupScreen(model, hockey, { authorizeClicks++ }, {}) }
        }
        compose.onNodeWithText("Onboarding").assertExists()
        compose.onNodeWithText("Step 1 of 3 - Google and YouTube").assertExists()
        compose.onNodeWithText("Connect Google").performClick()
        assertEquals(1, authorizeClicks)
        val image = compose.onAllNodes(isDialog())[0].captureToImage().asAndroidBitmap()
        val output = File(instrumentation.targetContext.cacheDir, "onboarding-dialog.png")
        output.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        compose.runOnUiThread { model.authorized("fake-token") }
        withTimeout(5_000) { model.state.first { it.authorized && !it.busy } }
        compose.onNodeWithText("Sample hockey channel").assertExists()
        compose.onNodeWithText("Connect Google").assertDoesNotExist()
        compose.onNodeWithText("Available channels").assertDoesNotExist()
        compose.onNodeWithText("Saved channel:", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Why don't I see every channel?").assertDoesNotExist()
        compose.onNodeWithText("Start over").performScrollTo().performClick()
        withTimeout(5_000) { model.state.first { it.progress.channelId.isBlank() && !it.busy } }
        compose.onNodeWithText("Connect Google").assertExists()
        Unit
    }

    @Test fun onboardingHockeyDataStepShowsApiHeadingAndSaveLabel() = runBlocking {
        val model = model()
        compose.runOnUiThread { model.navigate(1) }
        withTimeout(5_000) { model.state.first { it.progress.step == 1 && !it.busy } }
        lateinit var hockey: HockeyDiscoveryViewModel
        compose.runOnUiThread { hockey = HockeyDiscoveryViewModel(compose.activity.application) }
        compose.setContent {
            MaterialTheme { SetupScreen(model, hockey, {}, {}) }
        }
        compose.onNodeWithText("Welcome — HockeyData API").assertExists()
        compose.onNodeWithText("Step 2 of 3 - HockeyData API").assertExists()
        compose.onNodeWithText("HockeyData API access").assertExists()
        compose.onNodeWithText("Validate and save").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText("Validate and save credentials").assertDoesNotExist()
        val image = compose.onAllNodes(isDialog())[0].captureToImage().asAndroidBitmap()
        val output = File(instrumentation.targetContext.cacheDir, "onboarding-hockeydata-dialog.png")
        output.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    @Test fun onboardingCompetitionBrowserOrdersLeaguesAndShowsDivisionCounts() {
        val leagueA = HockeyChoice("a", "Alpha league")
        val leagueZ = HockeyChoice("z", "zeta league")
        val season = HockeyChoice("s", "2026/27")
        val division = HockeyChoice("d", "Premier")
        val empty = HockeyChoice("e", "Empty")
        val unavailable = HockeyChoice("u", "Unavailable")
        var state by mutableStateOf(HockeyDiscoveryState(credentialsReady = true))
        var registered: HockeyChoice? = null
        compose.setContent {
            MaterialTheme {
                Surface {
                    HockeySetupBrowser(
                        state = state,
                        onOpenLeagues = { state = state.copy(loaded = true, leagues = listOf(leagueZ, leagueA)) },
                        onOpenSeasons = { state = state.copy(level = 1, league = it, seasons = listOf(season)) },
                        onOpenDivisions = {
                            state = state.copy(level = 2, season = it, divisions = listOf(division, empty, unavailable),
                                divisionGameCounts = mapOf("d" to 1, "e" to 0),
                                divisionGameCountFailures = setOf("u"))
                        },
                        onRegisterDivision = { registered = it },
                        onBack = { state = state.browserBack() }
                    )
                }
            }
        }
        compose.onNodeWithText("Browse leagues").performClick()
        assertTrue(compose.onNodeWithText("Alpha league").fetchSemanticsNode().boundsInRoot.top <
            compose.onNodeWithText("zeta league").fetchSemanticsNode().boundsInRoot.top)
        compose.onNodeWithText("Streaming divisions").assertDoesNotExist()
        compose.onNodeWithText("Choose division").assertDoesNotExist()
        compose.onNodeWithText("Alpha league").performClick()
        compose.onNodeWithText("Back to league").assertExists()
        compose.onNodeWithText("2026/27").performClick()
        compose.onNodeWithText("Back to season").assertExists()
        compose.onNodeWithText("Premier · 1 game").assertExists()
        compose.onNodeWithText("Empty · 0 games").assertExists()
        compose.onNodeWithText("Unavailable · Game count unavailable").assertExists()
        compose.onNodeWithText("Streaming divisions").assertDoesNotExist()
        val image = compose.onRoot().captureToImage().asAndroidBitmap()
        val output = File(instrumentation.targetContext.cacheDir, "onboarding-division-counts.png")
        output.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        compose.onNodeWithText("Premier · 1 game").performClick()
        assertEquals(division, registered)
        compose.onNodeWithText("Back to season").performClick()
        compose.onNodeWithText("Back to league").performClick()
        compose.onNodeWithText("Choose league").assertExists()
    }

    @Test fun expiringNativeTokenRefreshesBeforeLoadingBroadcasts() = runBlocking {
        val requests = java.util.Collections.synchronizedList(mutableListOf<Request>())
        val api = YouTubeClient(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            val body = if (request.url.pathSegments.last() == "channels")
                """{"items":[{"id":"channel","snippet":{"title":"Sample"}}]}"""
            else """{"items":[]}"""
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody()).build()
        }.build())
        val model = model(api)
        var refreshCount = 0
        model.nativeTokenRefresher = {
            refreshCount++
            "synthetic-refreshed-access"
        }
        try {
            compose.runOnUiThread {
                model.authorized("synthetic-expiring-access", expiresInSeconds = 1)
            }
            withTimeout(5_000) { model.state.first { it.authorized && !it.busy } }
            compose.runOnUiThread { model.selectChannel(model.state.value.channels.single()) }
            withTimeout(5_000) { model.state.first { it.progress.useYouTube && !it.busy } }
            compose.runOnUiThread { model.loadBroadcasts() }
            withTimeout(5_000) { model.state.first { !it.busy } }
            assertEquals(1, refreshCount)
            assertEquals("Bearer synthetic-refreshed-access", requests.last().header("Authorization"))
        } finally {
            compose.runOnUiThread { model.disconnect {} }
            withTimeout(5_000) { model.state.first { !it.busy } }
        }
    }

    @Test fun browserConnectionRequiresReconnectAndMigratesOnlyAfterSuccess() = runBlocking {
        val saved = SetupProgress(channelId = "channel", channelName = "Sample", useYouTube = true,
            authorizationMode = SetupAuthorizationMode.BROWSER)
        SetupStore(context).save(saved)
        val oldToken = File(context.noBackupFilesDir, "youtube_refresh_token")
        oldToken.writeText("old-encrypted-token-placeholder")
        var channelResponse = """{"items":[]}"""
        val api = YouTubeClient(OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(channelResponse.toResponseBody()).build()
        }.build())
        val model = model(api)
        assertFalse(model.state.value.authorized)
        assertTrue(model.state.value.error.orEmpty().contains("reconnect"))
        assertEquals(saved, model.state.value.progress)
        assertTrue(oldToken.exists())
        compose.runOnUiThread { model.authorizationStarted(); model.authorized("fake-token") }
        withTimeout(5_000) { model.state.first { it.error != null && !it.busy } }
        assertEquals(saved, SetupStore(context).load())
        assertTrue(oldToken.exists())
        channelResponse = """{"items":[{"id":"channel","snippet":{"title":"Sample"}}]}"""
        compose.runOnUiThread { model.authorizationStarted(); model.authorized("fake-token") }
        withTimeout(5_000) { model.state.first { it.authorized && !it.busy } }
        assertEquals(SetupAuthorizationMode.NATIVE, SetupStore(context).load().authorizationMode)
        assertEquals("channel", model.state.value.progress.channelId)
        assertFalse(oldToken.exists())
    }

    @Test fun silentRecoveryRejectsDifferentChannelWithoutChangingSavedDestination() = runBlocking {
        SetupStore(context).save(SetupProgress(channelId = "saved", channelName = "Saved", useYouTube = true))
        val api = YouTubeClient(OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"items":[{"id":"other","snippet":{"title":"Other"}}]}""".toResponseBody()).build()
        }.build())
        val model = model(api)
        compose.runOnUiThread {
            model.authorizationStarted()
            model.authorized("fake-token", loadScheduled = false, requireSavedChannel = true)
        }
        withTimeout(5_000) { model.state.first { it.error != null && !it.busy } }
        assertFalse(model.state.value.authorized)
        assertEquals("saved", SetupStore(context).load().channelId)
        assertTrue(model.state.value.error.orEmpty().contains("does not match"))
    }

    @Test fun nativeTokenRefreshRejectsDifferentChannelBeforeLoadingBroadcasts() = runBlocking {
        var channelResponse = """{"items":[{"id":"saved","snippet":{"title":"Saved"}}]}"""
        val requests = java.util.Collections.synchronizedList(mutableListOf<Request>())
        val api = YouTubeClient(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(channelResponse.toResponseBody()).build()
        }.build())
        val model = model(api)
        model.nativeTokenRefresher = { "synthetic-refreshed-access" }
        compose.runOnUiThread { model.authorized("synthetic-expiring-access", expiresInSeconds = 1) }
        withTimeout(5_000) { model.state.first { it.authorized && !it.busy } }
        channelResponse = """{"items":[{"id":"other","snippet":{"title":"Other"}}]}"""
        compose.runOnUiThread { model.loadBroadcasts() }
        withTimeout(5_000) { model.state.first { it.error != null && !it.busy } }
        assertEquals("saved", SetupStore(context).load().channelId)
        assertTrue(model.state.value.error.orEmpty().contains("saved YouTube channel"))
        assertFalse(requests.any { it.url.pathSegments.last() == "liveBroadcasts" })
    }

    @Test fun failedBindingReusesPendingStreamAndNeverTransitionsLive() = runBlocking {
        val requests = mutableListOf<Request>()
        var bindingAttempts = 0
        val broadcast = """{"id":"broadcast","snippet":{"title":"Test"},"status":{"privacyStatus":"private","lifeCycleStatus":"ready"},
            "contentDetails":{"enableAutoStart":false,"monitorStream":{"enableMonitorStream":true}}}"""
        val api = YouTubeClient(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            var code = 200
            val body = when (request.url.pathSegments.last()) {
                "channels" -> """{"items":[{"id":"channel","snippet":{"title":"Sample"}}]}"""
                "liveBroadcasts" -> """{"items":[$broadcast]}"""
                "bind" -> {
                    if (bindingAttempts++ == 0) code = 500
                    """{"id":"broadcast"}"""
                }
                "liveStreams" -> if (request.method == "POST") """{"id":"pending-stream"}"""
                    else """{"items":[{"cdn":{"ingestionInfo":{"rtmpsIngestionAddress":"rtmps://example.test/live2","streamName":"fake-stream-key"}}}]}"""
                else -> error("Unexpected YouTube request")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("Test")
                .body(body.toResponseBody()).build()
        }.build())
        val model = model(api)
        compose.runOnUiThread { model.authorized("fake-token") }
        withTimeout(5_000) { model.state.first { it.authorized && !it.busy } }
        compose.runOnUiThread { model.selectChannel(model.state.value.channels.single()) }
        withTimeout(5_000) { model.state.first { it.progress.useYouTube && !it.busy } }
        compose.runOnUiThread { model.loadBroadcasts() }
        withTimeout(5_000) { model.state.first { it.broadcasts.isNotEmpty() && !it.busy } }
        compose.runOnUiThread { model.prepareBroadcast(model.state.value.broadcasts.single()) }
        withTimeout(5_000) { model.state.first { it.error != null && !it.busy } }
        assertNull(model.state.value.destination)
        compose.runOnUiThread { model.prepareBroadcast(model.state.value.broadcasts.single()) }
        withTimeout(5_000) { model.state.first { it.destination != null && !it.busy } }
        assertEquals(1, requests.count { it.url.pathSegments.last() == "liveStreams" && it.method == "POST" })
        assertEquals(2, bindingAttempts)
        assertFalse(requests.any { it.url.pathSegments.last() == "transition" })
        assertEquals("private", model.state.value.broadcast?.privacy)
        assertFalse(File(context.noBackupFilesDir, "onboarding.json").readText().contains("fake-stream-key"))
    }

    @Test fun broadcastCreationShowsPersistentFeedbackAndBlocksDuplicateSubmission() = runBlocking {
        val creating = CountDownLatch(1)
        val releaseCreation = CountDownLatch(1)
        val broadcast = """{"id":"broadcast","snippet":{"title":"Test"},
            "status":{"privacyStatus":"private","lifeCycleStatus":"ready"},
            "contentDetails":{"enableAutoStart":false,"monitorStream":{"enableMonitorStream":true}}}"""
        val api = YouTubeClient(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = when (request.url.pathSegments.last()) {
                "channels" -> """{"items":[{"id":"channel","snippet":{"title":"Sample"}}]}"""
                "liveBroadcasts" -> if (request.method == "POST") {
                    creating.countDown()
                    check(releaseCreation.await(10, TimeUnit.SECONDS))
                    broadcast
                } else """{"items":[$broadcast]}"""
                "liveStreams" -> if (request.method == "POST") """{"id":"stream"}"""
                    else """{"items":[{"cdn":{"ingestionInfo":{"rtmpsIngestionAddress":"rtmps://example.test/live2","streamName":"fake-key"}}}]}"""
                "bind" -> """{"id":"broadcast"}"""
                "set" -> """{"items":[]}"""
                else -> error("Unexpected YouTube request")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody()).build()
        }.build())
        val model = model(api)
        compose.runOnUiThread { model.authorized("fake-token") }
        withTimeout(5_000) { model.state.first { it.authorized && !it.busy } }
        compose.runOnUiThread { model.selectChannel(model.state.value.channels.single()) }
        withTimeout(5_000) { model.state.first { it.progress.useYouTube && !it.busy } }
        var started = 0
        compose.setContent {
            MaterialTheme {
                val state by model.state.collectAsState()
                com.example.dutch_ice_hockey_streamer.ui.StudioDialog(
                    onDismissRequest = {},
                    busy = state.busy,
                    heading = { Text("YouTube stream") }
                ) {
                    YouTubeBroadcastScreen(model, {}, {}, {}, { started++ },
                        thumbnail = byteArrayOf(1, 2, 3) to "image/jpeg",
                        gameDetails = HockeyBroadcastDetails("game", "Home vs Away", "Details"),
                        showHeader = false)
                }
            }
        }
        try {
            compose.onNodeWithText("Create and start streaming").performScrollTo().performClick()
            assertTrue(creating.await(5, TimeUnit.SECONDS))
            compose.onNodeWithText("Creating your YouTube broadcast...").assertExists()
            compose.onNodeWithText("Please wait. This can take a few seconds. You are not live.").assertExists()
            compose.onNodeWithText("Preparing stream...").assertIsNotEnabled()
            compose.onNodeWithText("Title").assertIsNotEnabled()
            compose.onNodeWithContentDescription("Close").assertIsNotEnabled()
            val image = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
            File(instrumentation.targetContext.cacheDir, "broadcast-creation-progress.png").outputStream().use {
                assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            releaseCreation.countDown()
        }
        compose.waitUntil(5_000) { started == 1 }
        assertNull(model.state.value.operationMessage)
        assertFalse(model.state.value.busy)
    }

    @Test fun silentRefreshChecksSavedChannelBeforeLoadingBroadcasts() = runBlocking {
        var channelId = "channel"
        var scans = 0
        val api = YouTubeClient(OkHttpClient.Builder().addInterceptor { chain ->
            val body = when (chain.request().url.pathSegments.last()) {
                "channels" -> """{"items":[{"id":"$channelId","snippet":{"title":"Sample"}}]}"""
                "liveBroadcasts" -> { scans++; """{"items":[]}""" }
                else -> error("Unexpected YouTube request")
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody()).build()
        }.build())
        val model = model(api)
        compose.runOnUiThread { model.authorized("fake-token") }
        withTimeout(5_000) { model.state.first { it.authorized && !it.busy } }
        compose.runOnUiThread { model.selectChannel(model.state.value.channels.single()) }
        withTimeout(5_000) { model.state.first { it.progress.useYouTube && !it.busy } }
        compose.runOnUiThread { model.authorizationStarted(); model.authorized("fake-token", loadScheduled = true) }
        withTimeout(5_000) { model.state.first { it.authorized && !it.busy } }
        assertEquals(1, scans)
        channelId = "different"
        compose.runOnUiThread { model.authorizationStarted(); model.authorized("fake-token", loadScheduled = true) }
        withTimeout(5_000) { model.state.first { it.error != null && !it.busy } }
        assertFalse(model.state.value.authorized)
        assertEquals(1, scans)
        assertTrue(model.state.value.error.orEmpty().contains("YouTube Settings"))
    }

    @Test fun confirmationChannelButtonRequiresExplicitSelectionAndReloadsSchedule() = runBlocking {
        var scans = 0
        var accountPicker = 0
        var channelRequests = 0
        val api = YouTubeClient(OkHttpClient.Builder().addInterceptor { chain ->
            val body = when (chain.request().url.pathSegments.last()) {
                "channels" -> {
                    channelRequests++
                    if (channelRequests == 1) """{"items":[{"id":"first","snippet":{"title":"First Channel"}}]}"""
                    else """{"items":[{"id":"first","snippet":{"title":"First Channel"}},
                        {"id":"second","snippet":{"title":"Second Channel"}}]}"""
                }
                "liveBroadcasts" -> { scans++; """{"items":[]}""" }
                else -> error("Channel selection must not create or start broadcasts")
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody()).build()
        }.build())
        val model = model(api)
        compose.runOnUiThread { model.authorized("fake-token") }
        withTimeout(5_000) { model.state.first { it.authorized && !it.busy } }
        compose.runOnUiThread { model.authorizationStarted(); model.authorized("fake-token", loadScheduled = true) }
        withTimeout(5_000) { model.state.first { it.authorized && !it.busy } }
        scans = 0
        compose.setContent {
            MaterialTheme {
                com.example.dutch_ice_hockey_streamer.ui.StudioDialog(
                    onDismissRequest = {}, title = "YouTube Stream Confirmation", onBack = {}) {
                    YouTubeBroadcastScreen(model, {}, {}, {}, {}, showHeader = false,
                        onChangeAccount = { accountPicker++ })
                }
            }
        }
        compose.onNodeWithText("YouTube Stream Confirmation").assertExists()
        compose.onNodeWithText("Scheduled Broadcasts").assertExists()
        compose.onNodeWithText("New Broadcast:").performScrollTo().assertExists()
        compose.onNodeWithText("Channel: First Channel").performScrollTo().performClick()
        assertEquals("first", model.state.value.progress.channelId)
        compose.onNodeWithText("Change Google Account / Channel").performClick()
        assertEquals(1, accountPicker)
        compose.onNodeWithText("Use Second Channel").performClick()
        withTimeout(5_000) { model.state.first { it.progress.channelId == "second" && !it.busy } }
        assertEquals(1, scans)
        compose.onNodeWithText("Channel: Second Channel").performScrollTo().assertExists()
        val image = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        File(instrumentation.targetContext.cacheDir, "youtube-stream-confirmation.png").outputStream().use {
            assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    @Test fun creationPreparesWithoutGoingLiveAndFailedBindingDoesNotCreateTwice() = runBlocking {
        val requests = mutableListOf<Request>()
        var bindingAttempts = 0
        val broadcast = """{"id":"broadcast","snippet":{"title":"Test","scheduledStartTime":"2026-12-02T18:30:00Z"},
            "status":{"privacyStatus":"private","lifeCycleStatus":"ready"},"contentDetails":{"enableAutoStart":false,"monitorStream":{"enableMonitorStream":true}}}"""
        val api = YouTubeClient(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            var code = 200
            val body = when (request.url.pathSegments.last()) {
                "channels" -> """{"items":[{"id":"channel","snippet":{"title":"Sample"}}]}"""
                "liveBroadcasts" -> if (request.method == "POST") broadcast else """{"items":[$broadcast]}"""
                "bind" -> { if (bindingAttempts++ == 0) code = 500; """{"id":"broadcast"}""" }
                "liveStreams" -> if (request.method == "POST") """{"id":"stream"}"""
                    else """{"items":[{"cdn":{"ingestionInfo":{"rtmpsIngestionAddress":"rtmps://example.test/live2","streamName":"fake-key"}}}]}"""
                "set" -> """{"items":[]}"""
                else -> error("Unexpected YouTube request")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("Test")
                .body(body.toResponseBody()).build()
        }.build())
        val model = model(api)
        compose.runOnUiThread { model.authorized("fake-token") }
        withTimeout(5_000) { model.state.first { it.authorized && !it.busy } }
        compose.runOnUiThread { model.selectChannel(model.state.value.channels.single()) }
        withTimeout(5_000) { model.state.first { it.progress.useYouTube && !it.busy } }
        compose.runOnUiThread { model.setMadeForKids(true) }
        withTimeout(5_000) { model.state.first { it.progress.madeForKids && !it.busy } }
        compose.runOnUiThread { model.createAndPrepareBroadcast(
            "Test", "private", "Details", byteArrayOf(1, 2, 3), "image/jpeg") }
        withTimeout(5_000) { model.state.first { it.error != null && !it.busy } }
        assertTrue(model.state.value.creationNeedsReview)
        val create = requests.single { it.url.pathSegments.last() == "liveBroadcasts" && it.method == "POST" }
        val body = org.json.JSONObject(Buffer().also { create.body!!.writeTo(it) }.readUtf8())
        assertTrue(body.getJSONObject("status").getBoolean("selfDeclaredMadeForKids"))
        assertFalse(body.getJSONObject("contentDetails").getBoolean("enableAutoStart"))
        compose.runOnUiThread { model.createAndPrepareBroadcast("Test", "private", "Details") }
        withTimeout(5_000) { model.state.first { it.error != null && !it.busy } }
        compose.runOnUiThread { model.prepareBroadcast(
            model.state.value.broadcasts.single(), byteArrayOf(1, 2, 3), "image/jpeg") }
        withTimeout(5_000) { model.state.first { it.destination != null && !it.busy } }
        assertArrayEquals(byteArrayOf(1, 2, 3),
            Buffer().also { requests.single { it.url.pathSegments.last() == "set" }.body!!.writeTo(it) }.readByteArray())
        assertEquals(1, requests.count { it.url.pathSegments.last() == "liveBroadcasts" && it.method == "POST" })
        assertEquals(1, requests.count { it.url.pathSegments.last() == "liveStreams" && it.method == "POST" })
        assertFalse(requests.any { it.url.pathSegments.last() == "transition" })
    }

    @Test fun modalScansAndSelectingScheduledCardStartsPreviewOnly() = runBlocking {
        val requests = mutableListOf<Request>()
        val broadcast = """{"id":"broadcast","snippet":{"title":"Scheduled hockey","scheduledStartTime":"2026-12-02T18:30:00Z"},
            "status":{"privacyStatus":"private","lifeCycleStatus":"ready"},"contentDetails":{"boundStreamId":"stream","enableAutoStart":false,"monitorStream":{"enableMonitorStream":true}}}"""
        val api = YouTubeClient(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            val body = when (request.url.pathSegments.last()) {
                "channels" -> """{"items":[{"id":"channel","snippet":{"title":"Sample"}}]}"""
                "liveBroadcasts" -> """{"items":[$broadcast]}"""
                "liveStreams" -> """{"items":[{"cdn":{"ingestionInfo":{"rtmpsIngestionAddress":"rtmps://example.test/live2","streamName":"fake-key"}}}]}"""
                "set" -> """{"items":[]}"""
                else -> error("Unexpected YouTube request")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody()).build()
        }.build())
        val model = model(api)
        compose.runOnUiThread { model.authorized("fake-token") }
        withTimeout(5_000) { model.state.first { it.authorized && !it.busy } }
        compose.runOnUiThread { model.selectChannel(model.state.value.channels.single()) }
        withTimeout(5_000) { model.state.first { it.progress.useYouTube && !it.busy } }
        var refreshes = 0
        var starts = 0
        compose.setContent {
            MaterialTheme {
                Surface {
                    YouTubeBroadcastScreen(model,
                        refreshAuthorization = {
                            refreshes++
                            model.authorizationStarted()
                            model.authorized("fake-token", loadScheduled = true)
                        },
                        onSettings = {}, onBack = {}, onStart = { starts++ },
                        thumbnail = byteArrayOf(1, 2, 3) to "image/jpeg",
                        gameDetails = HockeyBroadcastDetails("game", "Home vs Away", "Game details"))
                }
            }
        }
        withTimeout(5_000) { model.state.first { it.broadcasts.isNotEmpty() && !it.busy } }
        compose.waitForIdle()
        assertEquals(1, refreshes)
        val image = compose.onRoot().captureToImage().asAndroidBitmap()
        File(instrumentation.targetContext.cacheDir, "broadcast-scheduled-card.png").outputStream().use {
            assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        compose.onNodeWithText("Scheduled hockey").performClick()
        compose.waitUntil(5_000) { starts == 1 }
        assertNotNull(model.state.value.activeBroadcast)
        assertFalse(model.state.value.liveRequested)
        assertFalse(requests.any { it.url.pathSegments.last() == "transition" })
    }

    @Test fun recoverySurvivesRestartAndChecksRemoteStatusAndBinding() = runBlocking {
        val recovery = BroadcastRecovery("channel", "broadcast", "stream")
        SetupStore(context).save(SetupProgress(completed = true, channelId = "channel",
            channelName = "Sample", useYouTube = true, recovery = recovery))
        var status = "live"
        var streamId = "stream"
        val requests = mutableListOf<Request>()
        val api = YouTubeClient(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            val body = when (request.url.pathSegments.last()) {
                "channels" -> """{"items":[{"id":"channel","snippet":{"title":"Sample"}}]}"""
                "liveBroadcasts" -> """{"items":[{"id":"broadcast","snippet":{"title":"Game"},
                    "status":{"privacyStatus":"private","lifeCycleStatus":"$status"},
                    "contentDetails":{"boundStreamId":"$streamId","enableAutoStart":false,
                    "monitorStream":{"enableMonitorStream":false}}}]}"""
                "liveStreams" -> """{"items":[{"cdn":{"ingestionInfo":{"rtmpsIngestionAddress":"rtmps://example.test/live2","streamName":"fake-key"}}}]}"""
                else -> error("Unexpected YouTube request")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody()).build()
        }.build())
        val restored = model(api)
        assertEquals(recovery, restored.state.value.progress.recovery)
        compose.runOnUiThread { restored.authorized("fake-token") }
        withTimeout(5_000) { restored.state.first { it.authorized && !it.busy } }
        var starts = 0
        var liveOnResume = false
        compose.runOnUiThread {
            restored.resumeBroadcast { _, live -> starts++; liveOnResume = live; true }
        }
        withTimeout(5_000) { restored.state.first { it.activeBroadcast != null && !it.busy } }
        assertTrue(liveOnResume)
        assertTrue(restored.state.value.liveRequested)
        assertEquals("broadcast", requests.first { it.url.pathSegments.last() == "liveBroadcasts" }.url.queryParameter("id"))
        assertFalse(requests.any { it.url.pathSegments.last() == "transition" })
        assertFalse(File(context.noBackupFilesDir, "onboarding.json").readText().contains("fake-key"))
        status = "complete"
        compose.runOnUiThread { restored.resumeBroadcast { _, _ -> starts++; true } }
        withTimeout(5_000) { restored.state.first { it.error != null && !it.busy } }
        assertEquals(1, starts)
        status = "live"
        streamId = "other"
        compose.runOnUiThread { restored.resumeBroadcast { _, _ -> starts++; true } }
        withTimeout(5_000) { restored.state.first { it.error != null && !it.busy } }
        assertEquals(1, starts)
        assertEquals(recovery, SetupStore(context).load().recovery)
        compose.runOnUiThread { restored.forgetActiveBroadcast() }
        withTimeout(5_000) { restored.state.first { it.progress.recovery == null && !it.busy } }
        assertNull(SetupStore(context).load().recovery)
    }

    @Test fun goLiveWaitsForExplicitActionAndRecording() = runBlocking {
        val requests = mutableListOf<Request>()
        var lifecycle = "ready"
        var ingest = "inactive"
        fun broadcast() = """{"id":"broadcast","snippet":{"title":"Test"},"status":{"privacyStatus":"private","lifeCycleStatus":"$lifecycle"},
            "contentDetails":{"boundStreamId":"stream","enableAutoStart":false,"monitorStream":{"enableMonitorStream":true}}}"""
        val api = YouTubeClient(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            val body = when (request.url.pathSegments.last()) {
                "channels" -> """{"items":[{"id":"channel","snippet":{"title":"Sample"}}]}"""
                "liveBroadcasts" -> """{"items":[${broadcast()}]}"""
                "liveStreams" -> if (request.url.queryParameter("part") == "status") {
                    """{"items":[{"status":{"streamStatus":"$ingest"}}]}"""
                } else {
                    """{"items":[{"cdn":{"ingestionInfo":{"rtmpsIngestionAddress":"rtmps://example.test/live2","streamName":"fake-stream-key"}}}]}"""
                }
                "transition" -> {
                    lifecycle = request.url.queryParameter("broadcastStatus")!!
                    """{"id":"broadcast"}"""
                }
                "videos" -> if (request.method == "GET")
                    """{"items":[{"id":"broadcast","snippet":{"title":"Test","description":"","categoryId":"17"}}]}"""
                    else """{"id":"broadcast"}"""
                else -> error("Unexpected YouTube request")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody()).build()
        }.build())
        val model = model(api)
        compose.runOnUiThread { model.authorized("fake-token") }
        withTimeout(5_000) { model.state.first { it.authorized && !it.busy } }
        compose.runOnUiThread { model.selectChannel(model.state.value.channels.single()) }
        withTimeout(5_000) { model.state.first { it.progress.useYouTube && !it.busy } }
        compose.runOnUiThread { model.loadBroadcasts() }
        withTimeout(5_000) { model.state.first { it.broadcasts.isNotEmpty() && !it.busy } }
        compose.runOnUiThread { model.prepareBroadcast(model.state.value.broadcasts.single()) }
        withTimeout(5_000) { model.state.first { it.destination != null && !it.busy } }
        compose.runOnUiThread { model.activateBroadcast() }
        withTimeout(5_000) { model.state.first { it.activeBroadcast != null && !it.busy } }
        assertFalse(requests.any { it.url.pathSegments.last() == "transition" })
        compose.runOnUiThread { model.goLive({ fail("Recording must wait for preview"); null }) }
        withTimeout(5_000) { model.state.first { it.error != null && !it.busy } }
        assertFalse(model.state.value.liveRequested)
        compose.runOnUiThread { model.startYouTubePreview() }
        withTimeout(5_000) { model.state.first { it.busy } }
        assertFalse(requests.any { it.url.pathSegments.last() == "transition" })
        ingest = "active"
        withTimeout(8_000) { model.state.first { it.previewReady && !it.busy } }
        assertFalse(model.state.value.liveRequested)
        assertEquals("testing", requests.single {
            it.url.pathSegments.last() == "transition"
        }.url.queryParameter("broadcastStatus"))
        compose.runOnUiThread { model.goLive({ "Recording unavailable" }) }
        withTimeout(5_000) { model.state.first { it.error != null && !it.busy } }
        assertFalse(requests.any { it.url.queryParameter("broadcastStatus") == "live" })
        var recordings = 0
        compose.runOnUiThread { model.goLive({ recordings++; null }) }
        withTimeout(5_000) { model.state.first { it.liveRequested && !it.busy } }
        assertEquals(1, recordings)
        assertEquals("live", requests.last().url.queryParameter("broadcastStatus"))
        var stopped = 0
        compose.runOnUiThread { model.finishActiveBroadcast { stopped++ } }
        withTimeout(5_000) { model.state.first { it.activeBroadcast == null && !it.busy } }
        assertEquals(1, stopped)
        assertEquals("complete", requests.single {
            it.url.pathSegments.last() == "transition" &&
                it.url.queryParameter("broadcastStatus") == "complete"
        }.url.queryParameter("broadcastStatus"))
        assertTrue(requests.any {
            it.url.pathSegments.last() == "videos" && it.method == "PUT"
        })
    }

    @Test fun youtubeSetupDisplaysSafeEntryAndCapturesActualComponent() {
        val model = model()
        var authorizeClicks = 0
        compose.setContent {
            MaterialTheme {
                Surface {
                    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        YouTubeAccountFields(model, { authorizeClicks++ })
                    }
                }
            }
        }
        compose.onNodeWithText("Connect Google").performClick()
        assertEquals(1, authorizeClicks)
        val image = compose.onRoot().captureToImage().asAndroidBitmap()
        val output = File(instrumentation.targetContext.cacheDir, "onboarding-youtube-component.png")
        output.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    @Test fun broadcastContentStaysInsideSystemBarsAndScrollsAboveKeyboard() {
        val model = model()
        compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
        compose.setContent {
            MaterialTheme {
                Surface {
                    YouTubeBroadcastScreen(model, refreshAuthorization = {}, onSettings = {}, onBack = {}, onStart = {})
                }
            }
        }
        val heading = compose.onNodeWithText("YouTube Settings").fetchSemanticsNode().boundsInRoot
        var topInset = 0
        compose.runOnUiThread {
            topInset = androidx.core.view.ViewCompat.getRootWindowInsets(compose.activity.window.decorView)
                ?.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())?.top ?: 0
        }
        assertTrue("Heading must clear the status bar", heading.top >= topInset)
        compose.onNodeWithText("Title").performScrollTo().performClick().performTextInput("Sample broadcast")
        compose.waitUntil(5_000) {
            var visible = false
            compose.runOnUiThread {
                visible = androidx.core.view.ViewCompat.getRootWindowInsets(compose.activity.window.decorView)
                    ?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) == true
            }
            visible
        }
        compose.onNodeWithText("Create and start streaming").performScrollTo()
        val button = compose.onNodeWithText("Create and start streaming").fetchSemanticsNode().boundsInRoot
        val rootBounds = compose.onRoot().fetchSemanticsNode().boundsInRoot
        var imeInset = 0
        compose.runOnUiThread {
            imeInset = androidx.core.view.ViewCompat.getRootWindowInsets(compose.activity.window.decorView)
                ?.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime())?.bottom ?: 0
        }
        assertTrue("Keyboard must actually be visible for this check", imeInset > 0)
        assertTrue("Create button must remain above the keyboard", button.bottom <= rootBounds.bottom - imeInset)
    }

    @Test fun selectedGamePrefillsEditableDetailsAndPreservesEditsAcrossRestoration() {
        val model = model()
        val details = mutableStateOf(HockeyBroadcastDetails("game", "🏒Home vs Away🏒",
            "Home vs Away\n\nLeague: Sample league\nScheduled: 2026-12-02 19:30 CET +01:00\nVenue: Sample rink"))
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            MaterialTheme {
                Surface {
                    YouTubeBroadcastScreen(model, refreshAuthorization = {}, onSettings = {}, onBack = {}, onStart = {}, gameDetails = details.value)
                }
            }
        }
        compose.onNodeWithText("Title").assertTextContains("🏒Home vs Away🏒")
        compose.onNodeWithText("Description").performScrollTo().assertTextContains("Venue: Sample rink", substring = true)
        val image = compose.onRoot().captureToImage().asAndroidBitmap()
        File(instrumentation.targetContext.cacheDir, "broadcast-game-details.png").outputStream().use {
            assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        compose.onNodeWithText("Title").performScrollTo().performTextReplacement("Edited match title")
        compose.onNodeWithText("Description").performScrollTo().performTextReplacement("Edited match details")
        compose.runOnIdle { details.value = details.value.copy(description = "Refreshed data must not overwrite edits") }
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Title").assertTextContains("Edited match title")
        compose.onNodeWithText("Description").assertTextContains("Edited match details")
        compose.runOnIdle {
            details.value = HockeyBroadcastDetails("next-game", "🏒Next vs Opponent🏒", "Next game details")
        }
        compose.onNodeWithText("Title").assertTextContains("🏒Next vs Opponent🏒")
        compose.onNodeWithText("Description").assertTextContains("Next game details")
    }

    @Test fun preparedCompetitionSurvivesRestartWithoutUsingUnrelatedPreferences() = runBlocking {
        val competition = HockeyPreference(HockeyChoice("l", "League"), HockeyChoice("s", "Season"), HockeyChoice("d", "Division"))
        val game = HockeyScheduleGame("game", "d", "h", "a", "Home", "Away",
            null, null, null, null, true, true)
        val prepared = HockeyPreparedGame(game, org.json.JSONObject(), org.json.JSONObject(), org.json.JSONObject(),
            competition = competition)
        val store = HockeySessionStore(context)
        store.save(prepared, null)
        val restored = store.load()!!.prepared
        assertEquals(competition, restored.competition)
        val description = HockeyDiscoveryState(prepared = restored).broadcastDetails()!!.description
        assertTrue(description.contains("Season: Season"))
        assertTrue(description.contains("Division: Division"))
        store.save(prepared.copy(competition = null), null)
        assertNull(store.load()!!.prepared.competition)
    }
}
