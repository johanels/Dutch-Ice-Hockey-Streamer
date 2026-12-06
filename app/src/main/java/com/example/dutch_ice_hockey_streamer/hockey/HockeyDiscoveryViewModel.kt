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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import android.os.SystemClock
import android.net.Uri
import kotlinx.coroutines.Job
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import java.io.IOException
import com.example.dutch_ice_hockey_streamer.logging.AppLog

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
    val brandingLoaded: Boolean = false,
    val level: Int = 0,
    val loaded: Boolean = false,
    val status: String? = null,
    val eventWarning: String? = null,
    val recoveryWarning: String? = null,
    val persistenceWarning: String? = null,
    val preference: HockeyPreference? = null,
    val preferences: List<HockeyPreference> = emptyList()
) {
    val registeredPreferences: List<HockeyPreference>
        get() = preferences.ifEmpty { listOfNotNull(preference) }
}

internal fun HockeyDiscoveryState.divisionLabel(division: HockeyChoice): String {
    val count = divisionGameCounts[division.id]
    return when {
        count != null -> "${division.name} · $count ${if (count == 1) "game" else "games"}"
        division.id in divisionGameCountFailures -> "${division.name} · Game count unavailable"
        else -> "${division.name} · Counting games..."
    }
}

internal fun HockeyDiscoveryState.browserBack(): HockeyDiscoveryState = when {
    loading -> this
    level >= 3 && division == null -> copy(level = 0, loaded = false, status = null)
    else -> copy(level = (level - 1).coerceAtLeast(0), loaded = true, status = null)
}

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
            } catch (e: Exception) {
                AppLog.e("Hockey", "Could not start game session", e)
                try {
                    onFailure()
                } catch (cleanup: Exception) {
                    AppLog.e("Hockey", "Failed start cleanup failed", cleanup)
                }
                state.update { it.copy(loading = false, status = "Could not save the game session.") }
            }
        }
    }
}

internal suspend fun selectStreamGame(
    state: MutableStateFlow<HockeyDiscoveryState>,
    game: HockeyScheduleGame,
    prepare: suspend (HockeyScheduleGame) -> Boolean,
    start: () -> Unit
): Boolean {
    val current = state.value
    if (current.loading) return false
    val active = current.activeGame
    if (active != null) return active.gameId == game.id && current.prepared?.game?.id == game.id
    if (!prepare(game)) return false
    val prepared = state.first { !it.loading }
    if (prepared.prepared?.game?.id != game.id) return false
    start()
    return state.first { !it.loading }.activeGame?.gameId == game.id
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
    result: HockeyDiscoveryResult<HockeyGameRefresh>
): HockeyDiscoveryState {
    if (!matchesEventRefresh(expected)) return this
    return copy(
        prepared = if (result.cached) expected else expected.copy(
            report = result.value.report,
            media = result.value.media
        ),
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
    private val preferenceStore = HockeyPreferenceStore(application)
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
            } catch (e: Exception) {
                AppLog.e("Hockey", "Could not read credentials", e)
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
                    try {
                        AppLog.beginGame(logSessionId(restored.game), gameDescription(restored.session.prepared))
                        logGame("Restored paused game", restored.game)
                    } catch (e: IOException) {
                        AppLog.e("Hockey", "Restored game log unavailable", e)
                    } catch (e: SecurityException) {
                        AppLog.e("Hockey", "Restored game log access denied", e)
                    }
                } else {
                    try {
                        AppLog.endGame("No saved active game at startup")
                    } catch (e: IOException) {
                        AppLog.e("Hockey", "Could not close previous game log", e)
                    } catch (e: SecurityException) {
                        AppLog.e("Hockey", "Previous game log access denied", e)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.e("Hockey", "Could not restore game session", e)
                _state.update { it.copy(recoveryWarning = SESSION_RECOVERY_WARNING) }
            }
            try {
                val preferences = preferenceStore.loadAll()
                _state.update {
                    it.copy(preference = preferences.firstOrNull(), preferences = preferences)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.e("Hockey", "Could not read registered divisions", e)
                status = "Could not read the registered divisions. Register them again in HockeyData settings."
            }
            try {
                brandingStore.load()?.let { branding ->
                    _state.update { it.copy(branding = branding) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.e("Hockey", "Could not restore branding", e)
                status = "Could not restore hockey branding settings."
            }
            _state.update { it.copy(loading = false, brandingLoaded = true, status = status) }
        }
    }

    fun saveBranding(branding: HockeyBranding, onSaved: () -> Unit = {}) {
        AppLog.i("Hockey", "Save branding and messages (text and images omitted)")
        if (_state.value.loading || _state.value.brandingLoading) return
        viewModelScope.launch {
            _state.update { it.copy(brandingLoading = true) }
            try {
                brandingStore.save(branding)
                _state.update { it.copy(branding = branding, brandingLoading = false, status = "Hockey branding saved.") }
                onSaved()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.e("Hockey", "Could not save branding", e)
                _state.update { it.copy(brandingLoading = false, status = "Could not save hockey branding settings.") }
            }
        }
    }

    fun importBrandLogo(uri: Uri) {
        AppLog.i("Hockey", "Import broadcaster logo")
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
                AppLog.e("Hockey", "Could not import broadcaster logo", e)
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
        AppLog.i("Hockey", "Save credentials (values omitted)")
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
            } catch (e: Exception) {
                AppLog.e("Hockey", "Could not save credentials", e)
                _state.update { it.copy(loading = false, status = "Could not securely save HockeyData credentials.") }
            }
        }
    }

    fun openLeagues(refresh: Boolean = false) = load(0) { credentials ->
        discovery.leagues(credentials, refresh).also { result ->
            _state.update { it.copy(leagues = result.value, league = null, season = null, division = null) }
        }
    }

    fun validateCredentials(apiKey: String, referer: String) {
        if (_state.value.loading) return
        if (apiKey.isBlank() || referer.isBlank()) {
            _state.update { it.copy(status = "Enter both the API key and reference site.") }
            return
        }
        _state.update { it.copy(loading = true, status = null) }
        viewModelScope.launch {
            try {
                val value = HockeyCredentials(apiKey.trim(), referer.trim())
                val leagues = HockeyDataClient().leagues(value)
                check(leagues.isNotEmpty()) { "No authorized leagues were returned." }
                credentialsStore.save(value)
                credentials = value
                _savedCredentials.value = value
                _state.update { it.copy(loading = false, credentialsReady = true, leagues = leagues,
                    league = null, season = null, division = null, loaded = true, level = 0,
                    status = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.e("Hockey", "Setup credential validation failed", e)
                _state.update { it.copy(loading = false, status = e.message ?: "Could not validate HockeyData access.") }
            }
        }
    }

    fun registerDivision(division: HockeyChoice, onSaved: () -> Unit = {}) {
        val current = _state.value
        val league = current.league ?: return
        val season = current.season ?: return
        val credentials = credentials ?: return
        if (current.loading) return
        val registered = current.registeredPreferences
        if (registered.any { it.division.id == division.id }) {
            onSaved()
            return
        }
        if (registered.size >= MAX_REGISTERED_HOCKEY_DIVISIONS) {
            _state.update {
                it.copy(status = "Remove a registered division before adding another. " +
                    "A maximum of $MAX_REGISTERED_HOCKEY_DIVISIONS is allowed.")
            }
            return
        }
        _state.update { it.copy(loading = true, status = null) }
        viewModelScope.launch {
            try {
                // Unlike discovery's offline fallback, setup must confirm access with the reference site.
                HockeyDataClient().schedule(credentials, division.id)
                val preference = HockeyPreference(league, season, division)
                val preferences = registered + preference
                preferenceStore.saveAll(preferences)
                _state.update {
                    it.copy(
                        loading = false,
                        preference = preferences.firstOrNull(),
                        preferences = preferences,
                        status = "${division.name} registered for streaming."
                    )
                }
                onSaved()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.e("Hockey", "Could not register hockey division", e)
                _state.update { it.copy(loading = false, status = e.message ?: "Could not register hockey division.") }
            }
        }
    }

    fun savePreferredDivision(division: HockeyChoice, onSaved: () -> Unit) =
        registerDivision(division, onSaved)

    fun unregisterDivision(divisionId: String) {
        if (_state.value.loading) return
        viewModelScope.launch {
            _state.update { it.copy(loading = true, status = null) }
            try {
                val preferences = _state.value.registeredPreferences
                    .filterNot { it.division.id == divisionId }
                preferenceStore.saveAll(preferences)
                _state.update {
                    it.copy(
                        loading = false,
                        preference = preferences.firstOrNull(),
                        preferences = preferences,
                        division = it.division?.takeIf { division -> division.id != divisionId },
                        games = if (it.division?.id == divisionId) emptyList() else it.games,
                        status = "Division removed from streaming registration."
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.e("Hockey", "Could not remove registered hockey division", e)
                _state.update { it.copy(loading = false, status = "Could not remove registered hockey division.") }
            }
        }
    }

    fun openDivisionSchedule(preference: HockeyPreference) {
        load(3) { credentials ->
            val leagues = discovery.leagues(credentials, true)
            if (leagues.value.none { it.id == preference.league.id }) {
                throw HockeyDataException("${preference.division.name} is no longer available. Register its competition again.")
            }
            val seasons = discovery.seasons(credentials, preference.league.id, true)
            if (seasons.value.none { it.id == preference.season.id }) {
                throw HockeyDataException("${preference.division.name}'s season is no longer available. Register it again.")
            }
            val divisions = discovery.divisions(credentials, preference.league.id, preference.season.id, true)
            if (divisions.value.none { it.id == preference.division.id }) {
                throw HockeyDataException("${preference.division.name} is no longer available. Register it again.")
            }
            discovery.schedule(credentials, preference.division.id, true).also { result ->
                _state.update { it.copy(league = preference.league, season = preference.season,
                    division = preference.division, games = result.value.upcomingFirst(System.currentTimeMillis())) }
            }
        }
    }

    fun openPreferredSchedule() {
        openDivisionSchedule(_state.value.registeredPreferences.firstOrNull() ?: return)
    }

    fun openRegisteredSchedules() {
        val preferences = _state.value.registeredPreferences
        if (preferences.isEmpty()) return
        load(3) { credentials ->
            val failures = mutableListOf<String>()
            val results = preferences.mapNotNull { preference ->
                try {
                    val leagues = discovery.leagues(credentials, true)
                    if (leagues.value.none { it.id == preference.league.id }) {
                        throw HockeyDataException("${preference.division.name} is no longer available. Register its competition again.")
                    }
                    val seasons = discovery.seasons(credentials, preference.league.id, true)
                    if (seasons.value.none { it.id == preference.season.id }) {
                        throw HockeyDataException("${preference.division.name}'s season is no longer available. Register it again.")
                    }
                    val divisions = discovery.divisions(credentials, preference.league.id, preference.season.id, true)
                    if (divisions.value.none { it.id == preference.division.id }) {
                        throw HockeyDataException("${preference.division.name} is no longer available. Register it again.")
                    }
                    discovery.schedule(credentials, preference.division.id, true)
                } catch (e: HockeyDataException) {
                    if (e.message.orEmpty().contains("credentials", ignoreCase = true)) throw e
                    failures += e.message ?: "${preference.division.name} could not be loaded."
                    null
                }
            }
            val games = results.flatMap { it.value }
                .distinctBy { it.id }
                .upcomingFirst(System.currentTimeMillis())
            _state.update { it.copy(league = null, season = null, division = null, games = games) }
            HockeyDiscoveryResult(
                games,
                results.all { it.cached },
                (results.mapNotNull { it.warning } + failures).distinct().joinToString(" ").ifBlank { null }
            )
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
                } catch (e: Exception) {
                    AppLog.w("Hockey", "Division ${division.id} game count failed", e)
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

    fun prepareGame(game: HockeyScheduleGame, refresh: Boolean = false,
                    onComplete: (Boolean) -> Unit = {}) = load(4, onComplete) { credentials ->
        AppLog.i("Hockey", "Prepare game ${game.id}: ${game.homeName} vs ${game.awayName}; refresh=$refresh")
        val active = _state.value.activeGame
        if (active != null) {
            if (active.gameId != game.id) {
                throw HockeyDataException("End the active game before selecting another game.")
            }
            throw HockeyDataException("End the active game before preparing it again.")
        }
        val selected = _state.value
        val competition = if (selected.division?.id == game.divisionId && selected.league != null && selected.season != null)
            HockeyPreference(selected.league, selected.season, selected.division)
        else selected.registeredPreferences.firstOrNull { it.division.id == game.divisionId }
            ?: selected.prepared?.takeIf { it.game.id == game.id }?.competition
        discovery.prepareGame(credentials, game, refresh).also { result ->
            _state.update {
                it.copy(prepared = result.value.copy(competition = competition))
            }
        }
    }

    suspend fun selectStreamGame(game: HockeyScheduleGame): Boolean =
        selectStreamGame(_state, game, {
            val result = CompletableDeferred<Boolean>()
            prepareGame(it, onComplete = { success -> result.complete(success) })
            result.await()
        }, ::startGame)

    fun startGame() {
        if (endingGame) return
        startHockeyGame(viewModelScope, _state, persistenceMutex,
            save = { prepared, game ->
                AppLog.beginGame(logSessionId(game), gameDescription(prepared))
                gameStore.save(game, SystemClock.elapsedRealtime())
                sessionStore.save(prepared, graphic = null, sessionId = game.sessionId)
                logGame("Game ready", game)
                hockeyLogEvents(prepared).forEach {
                    AppLog.i("Hockey", "Prepared backend event (historical; not event wall time): $it")
                }
            },
            onFailure = {
                gameStore.clear()
                AppLog.endGame("GAME START FAILED")
            })
    }

    fun selectGraphic(graphic: HockeyGraphic?) {
        val state = _state.value
        val active = state.activeGame ?: return
        val now = SystemClock.elapsedRealtime()
        val updated = if (graphic == null) active.pause(now) else active.at(now)
        logGame("Graphic selected=${graphic?.name ?: "hidden"}", updated)
        _state.update { it.copy(graphic = graphic, activeGame = updated) }
        persist(saveSession = true)
    }

    fun operatorClockAction(muted: Boolean) {
        val state = _state.value
        val game = state.activeGame ?: return
        if (state.graphic == null) return
        val now = SystemClock.elapsedRealtime()
        val updated = if (muted) game.pause(now) else game.start(now)
        logGame(if (muted) "Clock paused by microphone mute" else "Clock started by microphone unmute", updated)
        _state.update { it.copy(activeGame = updated) }
        persist()
    }

    fun adjustScore(side: HockeySide, delta: Int) = updateGame("Score adjusted side=$side delta=$delta") {
        it.at(SystemClock.elapsedRealtime()).changeScore(side, delta)
    }

    fun correctClock(period: Int, minutes: Int, seconds: Int) {
        if (period !in 1..5 || minutes !in 0..20 || seconds !in 0..59 ||
            (minutes * 60L + seconds) * 1_000L > periodDurationMillis(period)) {
            AppLog.w("Hockey", "Rejected invalid clock correction period=$period minutes=$minutes seconds=$seconds")
            return
        }
        val current = _state.value.activeGame ?: return
        val now = SystemClock.elapsedRealtime()
        val corrected = current.correctPeriodClock(period, (minutes * 60L + seconds) * 1_000L, now)
        logGame("Clock corrected from ${hockeyPeriodLabel(current.period)} ${formatGameClock(current.at(now).remainingMillis)}", corrected)
        logGameEvent("Clock corrected from ${hockeyPeriodLabel(current.period)} ${formatGameClock(current.at(now).remainingMillis)}", corrected)
        _state.update { it.copy(activeGame = corrected) }
        persist()
    }

    fun selectPeriod(period: Int) = updateGame("Period selected ${hockeyPeriodLabel(period)}") {
        it.selectPeriod(period, SystemClock.elapsedRealtime())
    }

    fun adjustClock(deltaSeconds: Int) {
        require(deltaSeconds in listOf(60, 10, 1, -1, -10, -60))
        val current = _state.value.activeGame ?: return
        val now = SystemClock.elapsedRealtime()
        val atNow = current.at(now)
        val remaining = (atNow.remainingMillis + deltaSeconds * 1_000L)
            .coerceIn(0L, periodDurationMillis(atNow.period))
        val corrected = atNow.correctClock(remaining, now)
        logGame("Clock adjusted delta=$deltaSeconds", corrected)
        logGameEvent("Clock adjusted delta=$deltaSeconds", corrected)
        _state.update { it.copy(activeGame = corrected) }
        persist()
    }

    fun addPenalty(side: HockeySide, minutes: Int, jerseyNumber: String? = null) {
        val id = java.util.UUID.randomUUID().toString()
        updateGame("Penalty added id=$id side=$side minutes=$minutes jerseyNumber=$jerseyNumber") {
            it.addPenalty(id, side, minutes, null, SystemClock.elapsedRealtime(), jerseyNumber)
        }
    }

    fun removePenalty(id: String) =
        updateGame("Penalty removed id=$id") { it.removePenalty(id, SystemClock.elapsedRealtime()) }

    fun endGame() {
        val state = _state.value
        if (state.activeGame == null || state.loading || endingGame) return
        logGame("End game requested", state.activeGame.at(SystemClock.elapsedRealtime()))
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
                    try {
                        AppLog.endGame()
                    } catch (e: IOException) {
                        AppLog.e("Hockey", "Game ended but log could not be closed", e)
                    } catch (e: SecurityException) {
                        AppLog.e("Hockey", "Game ended but log storage access was denied", e)
                    }
                    val status = if (state.prepared?.mediaCacheKey == null) {
                        "Game ended. The older image cache could not be verified and may remain on this device."
                    } else "Game ended."
                    _state.update { it.copy(prepared = null, activeGame = null, graphic = null, loading = false, status = status,
                        eventWarning = null, persistenceWarning = null) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLog.e("Hockey", "Could not end game", e)
                    _state.update { it.copy(loading = false, status = "Could not end the saved game session.") }
                } finally {
                    endingGame = false
                }
            }
        }
    }

    fun setProductionActive(active: Boolean) {
        if (productionActive != active) AppLog.i("Hockey", "Production preview active=$active")
        productionActive = active
        if (!active) {
            refreshCountdownSeconds = 0
            eventRefreshJob?.cancel()
            eventRefreshJob = null
        }
    }

    fun retrySaveGame() {
        AppLog.i("Hockey", "Retry game persistence")
        persist(saveSession = true)
    }

    private fun updateGame(action: String, transform: (HockeyGame) -> HockeyGame) {
        val state = _state.value
        val current = state.activeGame ?: return
        val updated = transform(current)
        logGame(action, updated)
        logGameEvent(action, updated)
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
                } catch (e: Exception) {
                    AppLog.e("Hockey", "Could not persist game", e)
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
                    if (game.runningSinceMillis != null && current.runningSinceMillis == null) {
                        logGame("Period clock reached zero", current)
                        logGameEvent("Period clock reached zero", current)
                    }
                    game.penalties.filter { it.isActive(game.elapsedMillis) && !it.isActive(current.elapsedMillis) }
                        .forEach {
                            val event = "Penalty expired id=${it.id} side=${it.side} playerId=${it.playerId}"
                            logGame(event, current)
                            logGameEvent(event, current)
                        }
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
                val result = discovery.refreshGame(credentials, prepared)
                if (!productionActive || !_state.value.matchesEventRefresh(prepared)) return@launch
                _state.update { it.applyEventRefresh(prepared, result) }
                AppLog.i("Hockey", "Events refreshed cached=${result.cached} reportChanged=${result.value.report.toString() != prepared.report.toString()}")
                result.warning?.let { AppLog.w("Hockey", "Game report refresh warning (events remain current): $it") }
                if (!result.cached) {
                    hockeyLogEventChanges(prepared, prepared.copy(report = result.value.report))
                        .forEach {
                            AppLog.i("Hockey", it)
                            if (it.startsWith("Backend event first observed")) AppLog.gameEvent(it)
                        }
                }
                persist(saveSession = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.w("Hockey", "Event refresh failed", e)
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
        AppLog.i("Hockey", "Browse back")
        _state.update { it.browserBack() }
    }

    fun showActiveGame() {
        AppLog.i("Hockey", "Show active game")
        if (_state.value.activeGame == null || _state.value.loading) return
        _state.update { it.copy(level = 4, loaded = true, status = null) }
    }

    fun refresh() {
        val current = _state.value
        when (current.level) {
            0 -> openLeagues(true)
            1 -> current.league?.let { openSeasons(it, true) }
            2 -> current.season?.let { openDivisions(it, true) }
            3 -> if (current.division == null) openRegisteredSchedules()
                else openSchedule(current.division, true)
            4 -> current.prepared?.game?.let { prepareGame(it, true) }
        }
    }

    private fun <T> load(level: Int, onComplete: (Boolean) -> Unit = {},
                         block: suspend (HockeyCredentials) -> HockeyDiscoveryResult<T>) {
        AppLog.i("Hockey", "Discovery requested level=$level")
        if (_state.value.loading) {
            onComplete(false)
            return
        }
        val currentCredentials = credentials ?: run {
            _state.update { it.copy(status = "Save your HockeyData credentials first.") }
            onComplete(false)
            return
        }
        _state.update { it.copy(loading = true, status = null) }
        viewModelScope.launch {
            var completed = false
            try {
                val result = block(currentCredentials)
                AppLog.i("Hockey", "Discovery completed level=$level cached=${result.cached} warning=${result.warning}")
                _state.update {
                    it.copy(level = level, loaded = true, loading = false,
                        status = result.warning ?: if (result.cached) "Showing cached data." else null)
                }
                completed = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: HockeyDataException) {
                AppLog.w("Hockey", "Discovery rejected level=$level", e)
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
            } catch (e: IOException) {
                AppLog.e("Hockey", "Discovery storage failed level=$level", e)
                _state.update { it.copy(loading = false,
                    status = "Could not save HockeyData cache. Check device storage and try again.") }
            } catch (e: Exception) {
                AppLog.e("Hockey", "Discovery failed level=$level", e)
                _state.update { it.copy(loading = false, status = "HockeyData cache or response could not be read.") }
            } finally {
                onComplete(completed)
            }
        }

    }

    private fun logSessionId(game: HockeyGame) = game.sessionId ?: "legacy-${game.gameId}"

    private fun gameDescription(prepared: HockeyPreparedGame) =
        "id=${prepared.game.id}; ${prepared.game.homeName} vs ${prepared.game.awayName}"

    private fun logGame(action: String, game: HockeyGame) {
        AppLog.i("Hockey", gameLogMessage(action, game))
    }

    private fun logGameEvent(action: String, game: HockeyGame) {
        AppLog.gameEvent(gameLogMessage(action, game))
    }

    private fun gameLogMessage(action: String, game: HockeyGame) =
        "$action; game=${game.gameId} period=${game.period} " +
            "clock=${formatGameClock(game.remainingMillis)} running=${game.runningSinceMillis != null} " +
            "score=${game.homeScore}-${game.awayScore}"
}
