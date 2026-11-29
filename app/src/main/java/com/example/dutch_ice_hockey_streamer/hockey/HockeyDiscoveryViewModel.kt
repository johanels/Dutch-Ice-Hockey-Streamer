package com.example.dutch_ice_hockey_streamer.hockey

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import android.os.SystemClock
import android.net.Uri
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineScope
import java.io.IOException

data class HockeyDiscoveryState(
    val credentialsReady: Boolean = false,
    val loading: Boolean = false,
    val league: HockeyChoice? = null,
    val season: HockeyChoice? = null,
    val division: HockeyChoice? = null,
    val leagues: List<HockeyChoice> = emptyList(),
    val seasons: List<HockeyChoice> = emptyList(),
    val divisions: List<HockeyChoice> = emptyList(),
    val divisionGameCounts: Map<String, Int> = emptyMap(),
    val divisionGameCountFailures: Set<String> = emptySet(),
    val games: List<HockeyScheduleGame> = emptyList(),
    val prepared: HockeyPreparedGame? = null,
    val activeGame: HockeyGame? = null,
    val graphic: HockeyGraphic? = null,
    val branding: HockeyBranding = HockeyBranding(),
    val brandingLoading: Boolean = false,
    val level: Int = 0,
    val loaded: Boolean = false,
    val status: String? = null,
    val eventWarning: String? = null,
    val recoveryWarning: String? = null,
    val persistenceWarning: String? = null
)

internal const val EVENT_REFRESH_WARNING = "HockeyData events could not be refreshed; showing the last available events."
internal const val EVENT_CREDENTIALS_WARNING = "HockeyData credentials are unavailable; events cannot refresh."
internal const val SESSION_RECOVERY_WARNING = "The saved hockey session is incomplete, inconsistent or could not be read. It was not restored. Prepare and start a game to replace the saved session."
internal const val SESSION_SAVE_WARNING = "The latest hockey game changes could not be saved. If the app stops, recent score, clock, penalties or graphics may be lost. Check device storage and retry saving."

internal suspend fun saveHockeySnapshot(
    saveSession: Boolean,
    retryPending: Boolean,
    saveGame: suspend () -> Unit,
    savePrepared: suspend () -> Unit
) {
    saveGame()
    if (saveSession || retryPending) savePrepared()
}

internal fun startHockeyGame(
    scope: CoroutineScope,
    state: MutableStateFlow<HockeyDiscoveryState>,
    persistenceMutex: Mutex,
    onFailure: suspend () -> Unit = {},
    save: suspend (HockeyPreparedGame, HockeyGame) -> Unit
) {
    val current = state.value
    if (current.loading || current.activeGame != null) return
    val prepared = current.prepared ?: return
    val game = HockeyGame(prepared.game.id, sessionId = java.util.UUID.randomUUID().toString())
    state.update { it.copy(loading = true, status = null) }
    scope.launch {
        persistenceMutex.withLock {
            try {
                save(prepared, game)
                state.update { it.copy(activeGame = game, graphic = null, loading = false, status = "Game ready.",
                    eventWarning = null, recoveryWarning = null, persistenceWarning = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                try {
                    onFailure()
                } catch (_: Exception) {
                }
                state.update { it.copy(loading = false, status = "Could not save the game session.") }
            }
        }
    }
}

internal fun HockeyDiscoveryState.visibleEventWarning(): String? = when {
    activeGame == null -> null
    !loading && !credentialsReady -> EVENT_CREDENTIALS_WARNING
    else -> eventWarning
}

internal fun HockeyDiscoveryState.matchesEventRefresh(expected: HockeyPreparedGame): Boolean =
    prepared === expected && activeGame?.gameId == expected.game.id

internal fun HockeyDiscoveryState.applyEventRefresh(
    expected: HockeyPreparedGame,
    result: HockeyDiscoveryResult<org.json.JSONObject>
): HockeyDiscoveryState {
    if (!matchesEventRefresh(expected)) return this
    return copy(
        prepared = if (result.cached) expected else expected.copy(report = result.value),
        eventWarning = if (result.cached) EVENT_REFRESH_WARNING else null
    )
}

class HockeyDiscoveryViewModel(application: Application) : AndroidViewModel(application) {
    private val credentialsStore = HockeyCredentialStore(application)
    private val discoveryCache = HockeyDiscoveryDiskCache(application)
    private val media = HockeyMedia(discoveryCache, HockeyHttpMediaDownloader())
    private val discovery = HockeyDiscovery(discoveryCache, media = media)
    private val sessionStore = HockeySessionStore(application)
    private val gameStore = HockeyGameStore(application)
    private val brandingStore = HockeyBrandingStore(application)
    private var credentials: HockeyCredentials? = null
    @Volatile private var productionActive = false
    private var endingGame = false
    private val persistenceMutex = Mutex()
    private val _state = MutableStateFlow(HockeyDiscoveryState(loading = true))
    val state = _state.asStateFlow()
    private val _savedCredentials = MutableStateFlow<HockeyCredentials?>(null)
    val savedCredentials = _savedCredentials.asStateFlow()

    init {
        viewModelScope.launch {
            var status: String? = null
            try {
                credentials = credentialsStore.load()
                _savedCredentials.value = credentials
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                status = "Could not read HockeyData credentials. Enter them again."
            }
            _state.update { it.copy(credentialsReady = credentials != null) }
            try {
                val restored = restoreHockeyGame(sessionStore, gameStore)
                if (restored != null) {
                    _state.update {
                        it.copy(prepared = restored.session.prepared, activeGame = restored.game,
                            graphic = restored.session.graphic)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.update { it.copy(recoveryWarning = SESSION_RECOVERY_WARNING) }
            }
            try {
                brandingStore.load()?.let { branding ->
                    _state.update { it.copy(branding = branding) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                status = "Could not restore hockey branding settings."
            }
            _state.update { it.copy(loading = false, status = status) }
        }
    }

    fun saveBranding(branding: HockeyBranding) {
        if (_state.value.loading || _state.value.brandingLoading) return
        viewModelScope.launch {
            _state.update { it.copy(brandingLoading = true) }
            try {
                brandingStore.save(branding)
                _state.update { it.copy(branding = branding, brandingLoading = false, status = "Hockey branding saved.") }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.update { it.copy(brandingLoading = false, status = "Could not save hockey branding settings.") }
            }
        }
    }

    fun importBrandLogo(uri: Uri) {
        if (_state.value.brandingLoading) return
        viewModelScope.launch {
            _state.update { it.copy(brandingLoading = true, status = null) }
            try {
                val branding = _state.value.branding.copy(
                    broadcasterLogoDataUrl = brandingStore.importLogo(uri)
                )
                brandingStore.save(branding)
                _state.update { it.copy(branding = branding, brandingLoading = false, status = "Broadcaster logo saved.") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(brandingLoading = false, status = e.message ?: "Could not import broadcaster logo.")
                }
            }
        }
    }

    fun removeBrandLogo() {
        if (_state.value.brandingLoading) return
        saveBranding(_state.value.branding.copy(broadcasterLogoDataUrl = ""))
    }

    fun saveCredentials(apiKey: String, referer: String) {
        if (_state.value.loading) return
        if (apiKey.isBlank() || referer.isBlank()) {
            _state.update { it.copy(status = "Enter both the API key and referer.") }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(loading = true, status = null) }
            try {
                val value = HockeyCredentials(apiKey.trim(), referer.trim())
                credentialsStore.save(value)
                credentials = value
                _savedCredentials.value = value
                _state.update { it.copy(credentialsReady = true, loading = false, status = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.update { it.copy(loading = false, status = "Could not securely save HockeyData credentials.") }
            }
        }
    }

    fun openLeagues(refresh: Boolean = false) = load(0) { credentials ->
        discovery.leagues(credentials, refresh).also { result ->
            _state.update { it.copy(leagues = result.value, league = null, season = null, division = null) }
        }
    }

    fun openSeasons(league: HockeyChoice, refresh: Boolean = false) = load(1) { credentials ->
        discovery.seasons(credentials, league.id, refresh).also { result ->
            _state.update { it.copy(league = league, seasons = result.value, season = null, division = null) }
        }
    }

    fun openDivisions(season: HockeyChoice, refresh: Boolean = false) {
        val league = _state.value.league ?: return
        load(2) { credentials ->
            val result = discovery.divisions(credentials, league.id, season.id, refresh)
            val counts = mutableMapOf<String, Int>()
            val failures = mutableSetOf<String>()
            val warnings = mutableListOf<String>()
            for (division in result.value) {
                try {
                    val schedule = discovery.schedule(credentials, division.id, refresh)
                    counts[division.id] = schedule.value.size
                    schedule.warning?.let { warnings += "${division.name}: $it" }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    failures += division.id
                }
            }
            _state.update {
                it.copy(
                    season = season,
                    divisions = result.value,
                    division = null,
                    divisionGameCounts = counts,
                    divisionGameCountFailures = failures
                )
            }
            val countWarning = buildList {
                if (failures.isNotEmpty()) {
                    val names = result.value.filter { it.id in failures }.joinToString { it.name }
                    add("Could not load game counts for: $names.")
                }
                addAll(warnings)
            }.joinToString(" ")
            result.copy(warning = listOfNotNull(result.warning, countWarning.takeIf { it.isNotBlank() })
                .joinToString(" ").ifBlank { null })
        }
    }

    fun openSchedule(division: HockeyChoice, refresh: Boolean = false) = load(3) { credentials ->
        discovery.schedule(credentials, division.id, refresh).also { result ->
            _state.update {
                it.copy(division = division, games = result.value.upcomingFirst(System.currentTimeMillis()))
            }
        }
    }

    fun prepareGame(game: HockeyScheduleGame, refresh: Boolean = false) = load(4) { credentials ->
        val active = _state.value.activeGame
        if (active != null) {
            if (active.gameId != game.id) {
                throw HockeyDataException("End the active game before selecting another game.")
            }
            throw HockeyDataException("Team and lineup data are frozen for this game.")
        }
        discovery.prepareGame(credentials, game, refresh).also { result ->
            _state.update { it.copy(prepared = result.value) }
        }
    }

    fun startGame() {
        if (endingGame) return
        startHockeyGame(viewModelScope, _state, persistenceMutex,
            save = { prepared, game ->
                gameStore.save(game, SystemClock.elapsedRealtime())
                sessionStore.save(prepared, graphic = null, sessionId = game.sessionId)
            },
            onFailure = { gameStore.clear() })
    }

    fun selectGraphic(graphic: HockeyGraphic?) {
        val state = _state.value
        val active = state.activeGame ?: return
        val now = SystemClock.elapsedRealtime()
        val updated = if (graphic == null) active.pause(now) else active.at(now)
        _state.update { it.copy(graphic = graphic, activeGame = updated) }
        persist(saveSession = true)
    }

    fun operatorClockAction(muted: Boolean) {
        val state = _state.value
        val game = state.activeGame ?: return
        if (state.graphic == null) return
        val now = SystemClock.elapsedRealtime()
        val updated = if (muted) game.pause(now) else game.start(now)
        _state.update { it.copy(activeGame = updated) }
        persist()
    }

    fun adjustScore(side: HockeySide, delta: Int) = updateGame { it.changeScore(side, delta) }

    fun correctClock(period: Int, minutes: Int, seconds: Int) {
        if (period !in 1..3 || minutes !in 0..20 || seconds !in 0..59 || (minutes == 20 && seconds != 0)) return
        val current = _state.value.activeGame ?: return
        val now = SystemClock.elapsedRealtime()
        val corrected = current.correctPeriodClock(period, (minutes * 60L + seconds) * 1_000L, now)
        _state.update { it.copy(activeGame = corrected) }
        persist()
    }

    fun addPenalty(side: HockeySide, minutes: Int, playerId: String? = null) {
        val id = java.util.UUID.randomUUID().toString()
        updateGame { it.addPenalty(id, side, minutes, playerId, SystemClock.elapsedRealtime()) }
    }

    fun removePenalty(id: String) =
        updateGame { it.removePenalty(id, SystemClock.elapsedRealtime()) }

    fun endGame() {
        val state = _state.value
        if (state.activeGame == null || state.loading || endingGame) return
        eventRefreshJob?.cancel()
        eventRefreshJob = null
        endingGame = true
        _state.update { it.copy(loading = true) }
        viewModelScope.launch {
            persistenceMutex.withLock {
                try {
                    val cacheKey = state.prepared?.mediaCacheKey
                        ?: state.prepared?.game?.let { game -> credentials?.let { media.cacheKey(it, game) } }
                    if (cacheKey != null) discoveryCache.delete(cacheKey)
                    sessionStore.save(null, null)
                    gameStore.clear()
                    val status = if (state.prepared?.mediaCacheKey == null) {
                        "Game ended. The older image cache could not be verified and may remain on this device."
                    } else "Game ended."
                    _state.update { it.copy(prepared = null, activeGame = null, graphic = null, loading = false, status = status,
                        eventWarning = null, persistenceWarning = null) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    _state.update { it.copy(loading = false, status = "Could not end the saved game session.") }
                } finally {
                    endingGame = false
                }
            }
        }
    }

    fun setProductionActive(active: Boolean) {
        productionActive = active
        if (!active) {
            refreshCountdownSeconds = 0
            eventRefreshJob?.cancel()
            eventRefreshJob = null
        }
    }

    fun retrySaveGame() = persist(saveSession = true)

    private fun updateGame(transform: (HockeyGame) -> HockeyGame) {
        val state = _state.value
        val current = state.activeGame ?: return
        val updated = transform(current)
        _state.update { it.copy(activeGame = updated) }
        persist()
    }

    private fun persist(saveSession: Boolean = false) {
        viewModelScope.launch {
            persistenceMutex.withLock {
                if (endingGame) return@withLock
                val latest = _state.value
                val game = latest.activeGame ?: return@withLock
                try {
                    saveHockeySnapshot(saveSession, latest.persistenceWarning != null,
                        saveGame = { gameStore.save(game, SystemClock.elapsedRealtime()) },
                        savePrepared = {
                            sessionStore.save(checkNotNull(latest.prepared), latest.graphic, game.sessionId)
                        })
                    _state.update { it.copy(persistenceWarning = null) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    _state.update { it.copy(persistenceWarning = SESSION_SAVE_WARNING) }
                }
            }
        }
    }

    init {
        viewModelScope.launch {
            while (true) {
                delay(1_000)
                val state = _state.value
                val game = state.activeGame
                if (game == null) {
                    refreshCountdownSeconds = 0
                    continue
                }
                val now = SystemClock.elapsedRealtime()
                val current = game.at(now)
                if (current != game) {
                    _state.update { it.copy(activeGame = current) }
                    persist()
                }
                if (productionActive && state.prepared != null && credentials != null) {
                    refreshCountdownSeconds++
                    if (refreshCountdownSeconds >= 60) {
                        refreshCountdownSeconds = 0
                        refreshGameEvents(state.prepared, credentials!!)
                    }
                } else refreshCountdownSeconds = 0
            }
        }
    }

    private var refreshCountdownSeconds = 0
    private var eventRefreshJob: Job? = null

    private fun refreshGameEvents(prepared: HockeyPreparedGame, credentials: HockeyCredentials) {
        if (eventRefreshJob?.isActive == true) return
        eventRefreshJob = viewModelScope.launch {
            try {
                val result = discovery.refreshEvents(credentials, prepared.game)
                if (!productionActive || !_state.value.matchesEventRefresh(prepared)) return@launch
                _state.update { it.applyEventRefresh(prepared, result) }
                persist(saveSession = true)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (productionActive) {
                    _state.update {
                        if (it.matchesEventRefresh(prepared)) {
                            it.copy(eventWarning = EVENT_REFRESH_WARNING)
                        } else it
                    }
                }
            }
        }
    }

    fun back() {
        if (_state.value.loading) return
        _state.update { it.copy(level = (it.level - 1).coerceAtLeast(0), loaded = true, status = null) }
    }

    fun showActiveGame() {
        if (_state.value.activeGame == null || _state.value.loading) return
        _state.update { it.copy(level = 4, loaded = true, status = null) }
    }

    fun refresh() {
        val current = _state.value
        when (current.level) {
            0 -> openLeagues(true)
            1 -> current.league?.let { openSeasons(it, true) }
            2 -> current.season?.let { openDivisions(it, true) }
            3 -> current.division?.let { openSchedule(it, true) }
            4 -> current.prepared?.game?.let { prepareGame(it, true) }
        }
    }

    private fun <T> load(level: Int, block: suspend (HockeyCredentials) -> HockeyDiscoveryResult<T>) {
        if (_state.value.loading) return
        val currentCredentials = credentials ?: run {
            _state.update { it.copy(status = "Save your HockeyData credentials first.") }
            return
        }
        _state.update { it.copy(loading = true, status = null) }
        viewModelScope.launch {
            try {
                val result = block(currentCredentials)
                _state.update {
                    it.copy(level = level, loaded = true, loading = false,
                        status = result.warning ?: if (result.cached) "Showing cached data." else null)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: HockeyDataException) {
                val rejectedCredentials = e.message.orEmpty().contains("credentials")
                if (rejectedCredentials) {
                    credentials = null
                    _state.update {
                        it.copy(loading = false, credentialsReady = false,
                            status = e.message ?: "HockeyData credentials were rejected.")
                    }
                } else {
                    _state.update { it.copy(loading = false, status = e.message ?: "HockeyData request failed.") }
                }
            } catch (_: IOException) {
                _state.update { it.copy(loading = false,
                    status = "Could not save HockeyData cache. Check device storage and try again.") }
            } catch (_: Exception) {
                _state.update { it.copy(loading = false, status = "HockeyData cache or response could not be read.") }
            }
        }
    }
}
