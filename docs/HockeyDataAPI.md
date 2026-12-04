# HockeyData API Calls

This document describes the HockeyData integration in
`app/Providers/HockeyDataProvider.php` and the shared HTTP request helper in
`app/Providers/CurlServiceProvider.php`.

The provider calls the HockeyData EBEL API at:

```text
https://api.hockeydata.net/data/ebel/{endpoint}
```

All methods use HTTP `GET` requests. Credentials and optional tuning values are
read from `config/services.php`:

```text
HOCKEYDATA_API_KEY
HOCKEYDATA_REFERER
HOCKEYDATA_SEASON_SOURCE
HOCKEYDATA_HISTORICAL_START_YEAR
HOCKEYDATA_BACKFILL_BATCH_SIZE
```

`HOCKEYDATA_API_KEY` and `HOCKEYDATA_REFERER` are required for schedule, roster,
player, standings, and live game calls. The API key must not be exposed to
browser-side code or committed to source control.

## HTTP Request Helper

`CurlServiceProvider::curlJSONrequest()` sends a Laravel HTTP client request with:

- `Accept: application/json`
- A 30-second timeout
- Automatic HTTP error handling through `$response->throw()`
- JSON decoding to an `object`

Connection and HTTP errors are exceptions. The application logs or handles them
at the caller, live-sync, or collection-run level.

## Implemented Endpoints

| Provider method | Endpoint | Important parameters | Return handling |
| --- | --- | --- | --- |
| `leagues($apiKey)` | `GetLeagues` | `apiKey`, `sport=icehockey` | Returns `$response->data` |
| `seasons($apiKey, $leagueId)` | `GetSeasons` | `apiKey`, `leagueId`, `sport=icehockey` | Returns `$response->data` |
| `divisions($apiKey, $leagueId, $seasonId, $divisionId = null)` | `GetDivisionInfo` | `apiKey`, `leagueId`, `id`, `seasonId`, optional `divisionId` | Returns `$response->data`; sorts `teams` by `shortname` |
| `schedules($apiKey, $referer, $divisionId)` | `Schedule` | `apiKey`, `lang=en`, URL-encoded referer, `divisionId` | Returns the complete response object |
| `standings($apiKey, $referer, $divisionId)` | `Standings` | `apiKey`, `lang=en`, URL-encoded referer, `divisionId` | Returns the complete response object |
| `teamdetails($apiKey, $referer, $divisionId, $teamId)` | `GetTeamDetails` | `apiKey`, `lang=en`, URL-encoded referer, `divisionId`, `teamId` | Returns the complete response object |
| `playerdetails($apiKey, $referer, $divisionId, $playerId)` | `GetPlayerDetails` | `apiKey`, `lang=en`, URL-encoded referer, `divisionId`, `playerId` | Returns the complete response object |
| `game()` / `gamereport()` | `GetGameReport` | `apiKey`, `referer`, `divisionId`, `gameId` | Returns a processed/cached response object |

### GetLeagues

```text
GET https://api.hockeydata.net/data/ebel/GetLeagues
    ?apiKey={apiKey}
    &sport=icehockey
```

Used by the data collection runner to report the available leagues. The method
returns only `response.data`.

### GetSeasons

```text
GET https://api.hockeydata.net/data/ebel/GetSeasons
    ?apiKey={apiKey}
    &leagueId={leagueId}
    &sport=icehockey
```

`historicalSeasons()` calls this endpoint with the default credentials and
filters the result to seasons starting at or after
`HOCKEYDATA_HISTORICAL_START_YEAR`, which defaults to `2021`.

### GetDivisionInfo

```text
GET https://api.hockeydata.net/data/ebel/GetDivisionInfo
    ?apiKey={apiKey}
    &leagueId={leagueId}
    &id={seasonId}
    &seasonId={seasonId}
    &divisionId={divisionId}  // optional
```

The response is expected to contain `data.teams`. When present, the teams array
is sorted by `shortname`. `HockeyDataApiService::syncMapping()` uses this call
to obtain division teams and then requests details for each team.

### Schedule

```text
GET https://api.hockeydata.net/data/ebel/Schedule
    ?apiKey={apiKey}
    &lang=en
    &referer={urlEncodedReferer}
    &divisionId={divisionId}
```

The provider builds the referer as `https://{HOCKEYDATA_REFERER}/` and passes it
through `urlencode()`.

Schedule rows are normalized by `scheduleRowsForDivision()` and are commonly
shape-checked through these fields:

- `id` or `gameId`
- `scheduledGameStart`
- `homeTeamId` and `homeTeamLongName`
- `awayTeamId` and `awayTeamLongName`

`backfillDivisionGamesChunk()` uses the schedule endpoint to implement bounded
backfills. The default batch size is configured by
`HOCKEYDATA_BACKFILL_BATCH_SIZE`, with a fallback of `25`. It returns the processed
count, total available rows, next offset, game IDs, sync summary, and individual
game results.

### Standings

```text
GET https://api.hockeydata.net/data/ebel/Standings
    ?apiKey={apiKey}
    &lang=en
    &referer={urlEncodedReferer}
    &divisionId={divisionId}
```

This endpoint is available through `HockeyDataProvider::standings()`, although
it is not currently part of the data collection orchestration.

### GetTeamDetails

```text
GET https://api.hockeydata.net/data/ebel/GetTeamDetails
    ?apiKey={apiKey}
    &lang=en
    &referer={urlEncodedReferer}
    &divisionId={divisionId}
    &teamId={teamId}
```

This endpoint supplies the team and roster used by the hockey importer:

- `data.teamData.teamLongname`
- `data.teamData.images.teamLogo`
- `data.teamRoster[]`

Each roster row is expected to provide an upstream player ID and names. It may
also provide `playerJerseyNr` and `images.playerSmallPortrait`.

The same endpoint is used to locate rosters for registration photo imports:
the provider tries active and historical import-setting division IDs until it
finds a roster containing the requested team.

### GetPlayerDetails

```text
GET https://api.hockeydata.net/data/ebel/GetPlayerDetails
    ?apiKey={apiKey}
    &lang=en
    &referer={urlEncodedReferer}
    &divisionId={divisionId}
    &playerId={playerId}
```

This endpoint is implemented and returns the complete response object. It is
currently a lower-level provider call and is not used by the main roster
importer.

### GetGameReport

```text
GET https://api.hockeydata.net/data/ebel/GetGameReport
    ?apiKey={apiKey}
    &referer={referer}
    &divisionId={divisionId}
    &gameId={gameId}
```

This is the live and detailed game endpoint used by `game()` and
`gamereport()`. The provider reads an upstream report and merges goals,
penalties, goalie changes, and other report events into a sorted
`data.events` array.

Published game lineups are provided by `data.homeFieldPlayers`,
`data.homeGoalKeepers`, `data.awayFieldPlayers`, and
`data.awayGoalKeepers`. The Android overlay waits for a positive
`data.gameData.gameStatus` and does not fall back to `GetTeamDetails` rosters
before the game report publishes lineup players. Team details remain available
for matching published player IDs to cached portrait images. If a published
player is absent from the selected team's roster, the app fetches
`GetPlayerDetails` for that player and caches the returned portrait for the
lineup overlay.

Event sorting uses `gameTime`, then falls back to `gametime`, and puts each
event in ascending game time order.

#### Cache and fallback behavior

`GetGameReport` uses these sources in order:

1. Laravel cache key `hockeydata_game_{divisionId}_{gameId}`, for 30 seconds.
2. A local `HockeyDataGameReport` record for historical games older than seven
   days.
3. A JSON fallback file at `hockeydata/{divisionId}/{gameId}.json` when the
   database lookup fails.
4. A fresh HockeyData API request.

Recent games are not returned directly from the database in the provider; the
code makes a fresh API call so it can update live or recently completed games.

Valid fresh reports with `statusId = 1` and `data` are inserted or updated in
`HockeyDataGameReport`. Invalid responses are logged and are not stored.

When `refreshLive = true`, `validateLiveReport()` requires:

- `statusId = 1`
- `data.gameData`
- `data.gameData.id` matching the requested game ID

Invalid live reports throw `RuntimeException`.

## Convenience and Bulk Methods

These methods combine credentials and provider endpoints:

| Method | Purpose |
| --- | --- |
| `getGameData($divisionId, $gameId)` | Calls `game()` with `config('services.hockeydata.*')` credentials |
| `getMultipleGames($divisionId, $gameIds)` | Calls `game()` for each ID; failed games return `null` in the keyed results array |
| `scheduleRowsForDivision($divisionId)` | Calls `schedules()` and normalizes schedule payload variants into objects |
| `backfillDivisionGamesChunk($divisionId, $offset, $limit)` | Fetches a schedule, imports a bounded game slice, and fetches each game report |
| `historicalSeasons($leagueId)` | Fetches seasons and filters the result to the configured historical start year |

## Live Synchronization

`HockeyDataLiveSync` refreshes game reports under these conditions:

- The local game is ice hockey.
- A local `HockeyDataGameReport` exists.
- The report indicates a live game, or the scheduled time is within three hours
  ahead to six hours behind.

For live refreshes it:

1. Resolves the division from the stored report or active import mappings.
2. Acquires `hockeydata_live_lock_{gameId}`.
3. Uses `hockeydata_live_attempt_{gameId}` to limit attempts to once per 30
   seconds.
4. Calls `HockeyDataProvider::game(..., refreshLive: true)`.
5. Reloads the stored report and updates the local game score and clock when
   overlay API-following is enabled.

The live scheduler runs through `hockeydata:sync-live-games` and is scheduled
every minute in `routes/console.php`.

## Referer and URL Behavior

For `Schedule`, `Standings`, `GetTeamDetails`, and `GetPlayerDetails`, the
provider constructs:

```php
$refererUrl = urlencode('https://' . $referer . '/');
```

For example, if `HOCKEYDATA_REFERER=example.com`, the query value becomes:

```text
https%3A%2F%2Fexample.com%2F
```

The `schedulesUrl()` and `teamdetailsUrl()` methods only construct URLs for
testing or test-mode displays. They do not include `lang=en` or the encoded
referer and therefore should not be treated as the full production request
builders.

## Endpoint Templates in Comments

The provider also contains commented URL templates for these leaderboard
endpoints:

- `LeaderFieldPlayers`
- `LeaderGoalkeepers`
- `LeaderBadBoys`

Their expected parameters are `apiKey`, `divisionId`, `lang=en`, and `referer`.
These endpoints have no implemented PHP methods in the current provider and
should not be called until a return shape and consumer are defined.

## Android Implementation Guide

An Android application should treat HockeyData as an upstream JSON API, not as
a server-side PHP library. Implement its network, cache, mapping, and refresh
logic in Kotlin/OkHttp/Retrofit while preserving the identifiers and field
names described below.

Use the API through a protected backend whenever possible. The API key and
referer are credentials and must not be shipped inside an APK. If Android
must call HockeyData directly, store credentials in a server-managed or
platform-protected delivery mechanism; do not expose them as a public API
endpoint or plain resource.

Recommended Android layers:

1. Retrofit/OkHttp service with the endpoint templates below.
2. Data-source repository that handles 30-second and offline cache policies.
3. DTO models preserving IDs as strings, not integers.
4. Room models for teams, games, reports, rosters, and lineups.
5. A WorkManager or polling worker for live refreshes.
6. UI models that derive periods and clocks from event timestamps.

HockeyData IDs can be numeric or UUID-like strings. Store all upstream team,
player, game, and external identifiers as `String` values and prefix local
references consistently:

```text
hockeydata:team:{teamId}
hockeydata:game:{gameId}
```

## Complete PHP Call Surface

The following PHP methods are the full HockeyData call and synchronization
surface currently used in this application.

| PHP file | Function | Android equivalent |
| --- | --- | --- |
| `HockeyDataProvider` | `leagues()` | Fetch and display/import leagues |
| `HockeyDataProvider` | `seasons()` / `historicalSeasons()` | Fetch seasons and apply the configured historical-year filter |
| `HockeyDataProvider` | `divisions()` | Fetch division teams and roster setup data |
| `HockeyDataProvider` | `schedules()` / `scheduleRowsForDivision()` | Fetch and normalize one division schedule |
| `HockeyDataProvider` | `schedulesUrl()` | Generate a test/display URL only; do not use it as the production request |
| `HockeyDataProvider` | `standings()` | Fetch standings |
| `HockeyDataProvider` | `teamdetails()` / `teamdetailsUrl()` | Fetch team and roster details |
| `HockeyDataProvider` | `playerdetails()` | Fetch one player's upstream details |
| `HockeyDataProvider` | `game()` / `gamereport()` | Fetch, cache, normalize, and store a game report |
| `HockeyDataProvider` | `getGameData()` | Convenience call using configured credentials |
| `HockeyDataProvider` | `getMultipleGames()` | Sequentially fetch multiple game reports |
| `HockeyDataProvider` | `backfillDivisionGamesChunk()` | Fetch a paged schedule slice and fetch/import its games |
| `HockeyDataProvider` | `convertStoredGameToApiFormat()` | Convert local report rows back to API-like JSON |
| `HockeyDataProvider` | `validateLiveReport()` | Validate a live report before accepting it |
| `HockeyDataApiService` | `syncDivisionsWithoutLocalGames()` | Find mappings with no local schedule games and import them |
| `HockeyDataApiService` | `sync()` | Upsert schedule rows |
| `HockeyDataApiService` | `syncMapping()` | Import teams and rosters for one league/season/division mapping |
| `HockeyDataApiService` | `syncDivisionRosters()` | Process all teams in a division |
| `HockeyDataApiService` | `syncTeamRoster()` | Upsert team players and jersey registrations |
| `HockeyDataLiveSync` | `refreshGame()` | Refresh a game and synchronize live UI/game fields |
| `HockeyDataLiveSync` | `syncGameFromReport()` | Apply report scores and clock to local game state |
| `HockeyDataLiveSync` | `findDivision()` | Search active schedules for a game's division |
| `FetchTeamApiPhotos` | `handle()` | Get current portrait URLs for a team |
| `HockeyDataGameReport` | `rawEvents()` | Recreate event arrays from goal and penalty fields |
| `HockeyDataGameReport` | `clockFromEvents()` | Derive period and seconds remainder from event timestamps |
| `HockeyDataGameReport` | `displayEventsForGame()` | Convert upstream events into Android-ready UI events |
| `HockeyDataGameReport` | `playerName()` | Format a player name from upstream fields |
| `HockeyDataGameReport` | `lineupCardsForGame()` | Build home/away lineup cards with photos and positions |
| `SyncPlayerRegistrationPhoto` | `handle()` | Download and validate a portrait, if implemented on Android |
| `CheckHockeyDataNewGames` | `handle()` | Scheduled/manual check for newly available games |
| `SyncHockeyDataLiveGames` | `handle()` | Scheduled live refresh selection |
| `DataCollectionRunner` | `hockeyDataLeagues()` | Execute the leagues collection task |
| `DataCollectionRunner` | `hockeyDataMappings()` | Execute batched or full mapping collection |

The private PHP helpers (`resolveClub`, `resolveTeam`, `findPlayer`,
`normalize`, `findDivision`, and schedule/ID extractors) are intentionally
included in the implementation behavior sections below.

## Configuration

Android or its backend should configure:

```text
api_key
referer
historical_start_year = 2021
backfill_batch_size = 25
season_source = hockeydata
```

On Android:

- `referer` is only a hostname or domain in the PHP implementation. The request
  builder creates `https://{referer}/` and URL-encodes it.
- A server or Android backend should return only required public data.
- Cache configuration can be stored as Retrofit cache policies rather than
  environment variables.
- Historical collection should use a configurable start year; the PHP default
  is `2021`.

## Schedule and Mapping Data

### Schedule row shape

Normalize each schedule row to at least:

```json
{
  "id": "game-id",
  "scheduledGameStart": "2026-09-10T18:30:00",
  "homeTeamId": "team-id",
  "homeTeamLongName": "Home Team",
  "homeTeamLogoUrl": "https://...",
  "awayTeamId": "team-id",
  "awayTeamLongName": "Away Team",
  "awayTeamLogoUrl": "https://...",
  "location": {
    "longname": "Venue name"
  },
  "homeTeamScore": 0,
  "awayTeamScore": 0
}
```

The actual payload may place rows under `data`, `data.rows`, `data.games`,
`data.schedule`, or as a top-level array. Android should accept all of these
shapes by writing a flexible response parser:

```text
top-level array
response.data as array
response.data.rows as array
response.data.games as array
response.data.schedule as array
```

Use `id`, then fall back to `gameId`, for the game ID. Ignore rows missing both
an ID and `scheduledGameStart`.

Use these team fields:

```text
homeTeamId / homeTeamLongName / homeTeamLogoUrl
awayTeamId / awayTeamLongName / awayTeamLogoUrl
```

Fallback logo field names may include `homeTeamLogoUrl` and `awayTeamLogoUrl`,
or nested values returned by the upstream API.

### Schedule import algorithm

For every schedule row:

1. Parse `scheduledGameStart` and require a timezone-safe ISO representation.
2. Resolve the season from the date.
3. Resolve or create the home team.
4. Resolve or create the away team.
5. Upsert a game with upstream game ID `hockeydata:game:{gameId}`.
6. Store date/time, venue, team IDs, home score, away score, sport
   `ice_hockey`, and season.
7. Create or ensure the game has an ice-hockey detail row.

Score fields should default to `0` when absent. An update should replace the
previous schedule scores.

### Team and club resolution

The PHP importer uses a manual override table for team-to-club matching. Android
should maintain an equivalent map keyed by exact upstream team long name.

The current override examples include:

```text
Antwerpen -> Phantoms Antwerp
Bulldogs Liège -> Bulldogs de Liège
Leiden Blues -> Leiden Lions
Zoetermeer Panters -> Zoetermeer Panters
```

An empty override means "do not associate this team with a club".

If no override exists:

1. Compare normalized club names with normalized team names.
2. Normalize with ASCII transliteration, lowercase, replacement of punctuation
   with spaces, and whitespace collapsing.
3. Split team names on `/`.
4. Sort clubs by name length descending.
5. Match when all club name tokens are contained in a team-name token set.

This is a heuristic only. Preserve exact upstream names and exact upstream team
IDs in addition to any resolved local club/team.

## Division and Roster Import

### Division request

`GetDivisionInfo` is used with league, season, and optional division IDs.
Teams are sorted by `shortname` before processing.

Android mapping:

```text
mapping.league_id
mapping.season_id
mapping.season_name
mapping.division_id
mapping.division_name
mapping.team_id
mapping.team_name
mapping.is_active
mapping.is_historical
mapping.historical_collected_at
```

A season name must contain a four-digit year beginning with `19` or `20`.
The PHP importer resolves the season using September 1 of that year.

### Team details shape

For each team ID, call `GetTeamDetails` and read:

```text
data.teamData.teamLongname
data.teamData.images.teamLogo
data.teamRoster[]
```

Normalize the team with:

```text
external_id = "hockeydata:team:{teamId}"
name = resolved teamLongname or upstream team name
sport = ice_hockey
logo_url = data.teamData.images.teamLogo
club_id = resolved club
```

### Roster row shape

Each `data.teamRoster[]` row can contain:

```json
{
  "id": "player-id",
  "playerFirstname": "First",
  "playerMiddlename": "Middle",
  "playerLastname": "Last",
  "playerJerseyNr": 17,
  "images": {
    "playerSmallPortrait": "https://..."
  }
}
```

Import rules:

1. Skip rows with missing player ID, first name, or last name.
2. Resolve a player first by `source=hockeydata` plus external player ID.
3. If no identifier match exists, resolve an exact local name match, including
   optional middle name.
4. Create a player if no match exists.
5. Store `source=hockeydata` and the external player ID.
6. Upsert the player-team-season registration.
7. Store jersey number only if greater than zero.
8. Store the source as `hockeydata`.
9. Process the portrait URL after the database transaction completes.

The Android implementation should add an external identifier table or equivalent
local mapping. Never rely only on a player's display name.

## Player Portrait URLs

Given a team external ID beginning with `hockeydata:team:`, extract the team ID
and call `GetTeamDetails` for the team.

Because team records do not normally retain a division ID, the PHP photo
resolver tries all active, recently updated HockeyData division mappings until
one returns a non-empty `data.teamRoster`.

Algorithm:

1. Sort active division mappings by `updated_at` descending.
2. Remove duplicate division IDs.
3. For each division, call `GetTeamDetails`.
4. Ignore connection, HTTP, and parsing exceptions for that division.
5. If `data.teamRoster` is a non-empty array, use it.
6. Filter roster rows to non-empty `id` and
   `images.playerSmallPortrait`.
7. Match upstream player IDs to local player IDs.
8. Return `Map<localPlayerId, {url, source="hockeydata"}>`.

For direct Android portrait downloads, require an image content type
(`image/jpeg`, `image/png`, `image/svg+xml`, etc.), download with a 30-second
timeout, validate the response, and cache it locally. Avoid replacing an
existing local photo unless the source URL or content changes.

## Game Report Response Shape

The report response must be normalized to this shape:

```json
{
  "statusId": 1,
  "statusMsg": "Ok",
  "data": {
    "gameData": {},
    "homeGoals": [],
    "homePenalties": [],
    "homeFieldPlayers": [],
    "homeGoalKeepers": [],
    "homeTeamStats": [],
    "awayGoals": [],
    "awayPenalties": [],
    "awayFieldPlayers": [],
    "awayGoalKeepers": [],
    "awayTeamStats": [],
    "periodStats": [],
    "gameOfficials": [],
    "teamOfficials": [],
    "events": [],
    "gameSituations": []
  },
  "calcTime": 0,
  "lastUpdate": {
    "timestamp": 0,
    "formattedShort": "",
    "formattedLong": "",
    "value": "2026-09-10 18:30:00"
  },
  "servedByServer": ""
}
```

Convert upstream objects or arrays recursively to Android data structures.
Preserve unknown fields and don't discard the complete `gameData` object.

Important `gameData` fields include:

```text
id
scheduledDate.value
gameStatus
homeTeamScore
awayTeamScore
```

`gameStatus = 1` is used to identify a live report.

## Event Normalization

After fetching a report, convert and merge these arrays:

```text
homeGoals -> event = homeGoal
awayGoals -> event = awayGoal
homePenalties -> event = homePenalty
awayPenalties -> event = awayPenalty
homeGoalKeeperChanges -> event = homeGoalieChange
awayGoalKeeperChanges -> event = awayGoalieChange
```

Goalie-change synthetic IDs use:

```text
home_goalie_change_{index}_{gametime}
away_goalie_change_{index}_{gametime}
```

Set each synthetic goalie change ID and `gameTime = gametime`.

Sort all events ascending by `gameTime`, falling back to `gametime`, then `0`.
Deduplicate by upstream `guid` where a guid exists. Synthetic goalie changes
are keyed separately.

If `data.events` is already present, Android must also be able to merge goal,
penalty, and goalie arrays into it without losing upstream event fields.

## Event-to-UI Mapping

Map event types into Android UI types:

| Upstream `event` | UI `type` | Team |
| --- | --- | --- |
| `homeGoal` | `goal` | `home` |
| `awayGoal` | `goal` | `away` |
| `homePenalty` | `penalty` | `home` |
| `awayPenalty` | `penalty` | `away` |
| `homeGoalieChange` | `goalie_change` | `home` |
| `awayGoalieChange` | `goalie_change` | `away` |
| `homeTimeout` / `awayTimeout` | `timeout` | side |
| `periodStart` / `periodEnd` | `period_start` / `period_end` | side |

For a display event, derive:

```text
player = scoredBy / offender / player
teamName = local home or away team name
seconds = gameTime or gametime or 0
timeFormatted = upstream gameTimeFormatted, otherwise MM:SS
period = upstream gameTimePeriod if positive
otherwise max(1, floor((seconds - 1) / 1200) + 1)
newScore
details = gameStrength or offence or action
assist1 / assist2 = upstream assistBy / assist2By names
penaltyLength = penaltyLength / 60
isEmptyNet
isPenaltyShot
isGameWinning
```

Player names should be:

1. A resolved local player name when an upstream HockeyData external ID matches.
2. Otherwise, `playerFirstname + playerMiddlename + playerLastname`.
3. If no player object exists, use the team name.

Unknown event types should be ignored or rendered as an unknown event, rather
than crashing the application.

## Clock Derivation

Derive a period and countdown from events by:

1. Ignore events with `type = goalie_change`.
2. Ignore `homeGoalieChange` and `awayGoalieChange`.
3. Read `gameTime`, then `gametime`.
4. Keep numeric, non-negative values.
5. Use the maximum timestamp.
6. `period = min(4, floor(max(0, seconds - 1) / 1200) + 1)`.
7. `seconds_remainder = max(0, 1200 - (seconds - (period - 1) * 1200))`.

For Android, represent the period as `1` to `4` and seconds remainder as
`0..1200`. The PHP implementation also sets a fixed 20-minute period duration.

## Game Report Caching

Android should implement the same source priority as the PHP provider:

1. In-memory/disk cache for 30 seconds.
2. Local historical report older than seven days.
3. A bundled or local JSON fallback file for `divisionId/gameId`.
4. Fresh upstream `GetGameReport`.

Recommended cache key:

```text
hockeydata_game_{divisionId}_{gameId}
```

The cached DTO should include the complete normalized response and event array.
Do not use the 30-second cache for persisted historical reports; it is only a
network-throttle and live-refresh cache.

## Live Refresh Behavior

Android should refresh a game when:

- It is ice hockey.
- The local report has `gameStatus = 1`, or
- The scheduled start is no more than six hours in the past and no more than
  three hours in the future.

The PHP live refresh process uses:

```text
lock: hockeydata_live_lock_{gameId}
attempt throttle: hockeydata_live_attempt_{gameId}, 30 seconds
cached/live schedule: hockeydata_live_schedule_{divisionId}, 300 seconds
last 30-second error: hockeydata_live_error_{gameId}
```

Android equivalents are:

- A coroutine/mutex or WorkManager unique work key.
- A 30-second minimum refresh interval.
- A five-minute schedule cache.
- A transient failure state.

Before live refresh:

1. Resolve the division from the report's `division_id`.
2. If absent, search active, non-historical mappings.
3. For each division, fetch or read cached schedule rows.
4. Find the row whose `id` or `gameId` equals the requested game ID.

Live validation requires:

```text
statusId = 1
data.gameData exists
data.gameData.id = requested gameId
```

If invalid, fail with a clear parse/API error. Never accept a report for a
different game.

After a valid live report:

1. Update the local `homeTeamScore` if `data.gameData.homeTeamScore` is numeric
   and at least zero.
2. Update the local `visitTeamScore` if
   `data.gameData.awayTeamScore` is numeric and at least zero.
3. Derive the period and clock from events.
4. Set clock duration to 1200 seconds.
5. Set clock running false unless an independent UI state explicitly enables it.
6. Preserve the existing selected/active game; background updates must not
   change which game the app shows.

## Lineup Cards

Use `homeFieldPlayers` and `awayFieldPlayers` from the report.

For each row:

```text
id
playerFirstname
playerMiddlename
playerLastname
playerJerseyNr
position
```

Resolve an upstream HockeyData player ID to a local player. Prefer local
database names and photos. Otherwise use upstream names.

A row whose first and last names are both `Private` should display a localized
`Private` label rather than a person's name.

Build separate arrays for `home` and `away`, each with:

```text
id
name
number
position
photo
```

Photos should prefer local registration/team media and should fall back to a
valid upstream portrait URL.

## Local Report Persistence

Android Room or SQL models should persist:

```text
division_id
game_id
season_id
scheduled_date
complete_game_data
home_goals
home_penalties
home_field_players
home_goalkeepers
home_team_stats
away_goals
away_penalties
away_field_players
away_goalkeepers
away_team_stats
period_stats
game_officials
team_officials
events
game_situations
calc_time
last_update
served_by_server
```

Store arrays and nested objects as JSON strings or normalized tables.
`game_id` must omit the `hockeydata:game:` prefix in the report table. Game
rows use the prefixed form.

If `scheduledDate.value` exists, parse it to resolve the season. If
`response.lastUpdate.value` exists, store it separately as the upstream update
timestamp.

## Backfill and Collection Tasks

The PHP data collection runner supports:

- `hockeydata.leagues`: fetch and count leagues.
- `hockeydata.active-mappings.chunk`: process one batch per active mapping.
- `hockeydata.active-mappings.full`: process every schedule row for every active
  mapping.

Android should implement backfill with pagination or chunks:

1. Fetch active mappings ordered by ID.
2. Skip mappings already marked as fully collected historical mappings.
3. For each mapping, fetch the schedule.
4. Slice rows by offset and batch size.
5. Import schedule rows.
6. Import division roster/team details.
7. Advance the offset until no rows remain or the schedule is exhausted.
8. Store progress as `processed`, `total_available`, `next_offset`,
   `batches`, and failed counts.

The batch size should default to `25`. Chunked Android work should be resumable;
each call should return enough state to resume exactly at `next_offset`.

The "no local games" check should:

1. Fetch every unique active division mapping.
2. Fetch its schedule.
3. Build external IDs as `hockeydata:game:{id}`.
4. Count matching local games.
5. Skip a schedule if even one local game already exists.
6. Import only mappings that currently have no matching local games.

## Live Worker Selection

Android's periodic worker should select:

1. Live stored reports where `complete_game_data.gameStatus = 1`.
2. Ice-hockey games scheduled within six hours in the past through three hours
   in the future.

It should refresh each game at most once every 30 seconds. Do not run the worker
for every historical report.

On failure:

- Map connection and HTTP failures to a retryable refresh state.
- Cache a transient 30-second error.
- Use an exponential backoff or WorkManager retry.
- Continue processing other games rather than stopping the whole batch.

## Kotlin/Retrofit Request Examples

Example Retrofit declarations for the implemented endpoints:

```kotlin
interface HockeyDataApi {
    @GET("GetLeagues")
    suspend fun getLeagues(
        @Query("apiKey") apiKey: String,
        @Query("sport") sport: String = "icehockey",
    ): HockeyResponse

    @GET("GetSeasons")
    suspend fun getSeasons(
        @Query("apiKey") apiKey: String,
        @Query("leagueId") leagueId: String,
        @Query("sport") sport: String = "icehockey",
    ): HockeyResponse

    @GET("GetDivisionInfo")
    suspend fun getDivisionInfo(
        @Query("apiKey") apiKey: String,
        @Query("leagueId") leagueId: String,
        @Query("id") seasonId: String,
        @Query("seasonId") seasonIdDuplicate: String,
        @Query("divisionId") divisionId: String?,
    ): HockeyResponse

    @GET("Schedule")
    suspend fun getSchedule(
        @Query("apiKey") apiKey: String,
        @Query("lang") lang: String = "en",
        @Query("referer") referer: String,
        @Query("divisionId") divisionId: String,
    ): HockeyResponse

    @GET("Standings")
    suspend fun getStandings(
        @Query("apiKey") apiKey: String,
        @Query("lang") lang: String = "en",
        @Query("referer") referer: String,
        @Query("divisionId") divisionId: String,
    ): HockeyResponse

    @GET("GetTeamDetails")
    suspend fun getTeamDetails(
        @Query("apiKey") apiKey: String,
        @Query("lang") lang: String = "en",
        @Query("referer") referer: String,
        @Query("divisionId") divisionId: String,
        @Query("teamId") teamId: String,
    ): HockeyResponse

    @GET("GetPlayerDetails")
    suspend fun getPlayerDetails(
        @Query("apiKey") apiKey: String,
        @Query("lang") lang: String = "en",
        @Query("referer") referer: String,
        @Query("divisionId") divisionId: String,
        @Query("playerId") playerId: String,
    ): HockeyResponse

    @GET("GetGameReport")
    suspend fun getGameReport(
        @Query("apiKey") apiKey: String,
        @Query("referer") referer: String,
        @Query("divisionId") divisionId: String,
        @Query("gameId") gameId: String,
    ): HockeyResponse
}
```

Configure Retrofit's base URL as:

```text
https://api.hockeydata.net/data/ebel/
```

Create the referer query value exactly as:

```kotlin
val refererQuery = URLEncoder.encode("https://$referer/", StandardCharsets.UTF_8.name())
```

The PHP `GetGameReport` call sends `referer` without URL encoding; Android
Retrofit normally applies query encoding automatically. To match PHP behavior,
send the configured referer value through the HTTP library rather than
pre-encoding it for `GetGameReport`.

Set an OkHttp timeout of at least 30 seconds for JSON and portrait requests.

## Error Handling and Security

Android should:

- Throw or surface HTTP 4xx/5xx errors.
- Retry network/timeout failures with bounded backoff.
- Preserve local cached data when a live refresh fails.
- Log game, team, player, and division IDs but not the API key.
- Use `Result`, sealed error types, or repository exceptions.
- Avoid silently replacing data after an invalid response.
- Reject live reports for mismatched game IDs.
- Never generate a success state for an HTTP error.
- Keep upstream IDs as strings.
- Show a stale-data indicator when fallback/cache data is returned.

## PHP Source Files for Verification

Use these files as the canonical implementation reference:

- `app/Providers/HockeyDataProvider.php`
- `app/Providers/CurlServiceProvider.php`
- `app/Services/HockeyDataApiService.php`
- `app/Services/HockeyDataLiveSync.php`
- `app/Actions/FetchTeamApiPhotos.php`
- `app/Actions/SyncPlayerRegistrationPhoto.php`
- `app/Models/HockeyDataGameReport.php`
- `app/Models/HockeyDataImportSetting.php`
- `app/Data/External/HockeyDataTeamOverrides.php`
- `app/Console/Commands/CheckHockeyDataNewGames.php`
- `app/Console/Commands/SyncHockeyDataLiveGames.php`
- `app/Services/DataCollectionRunner.php`
- `routes/console.php`
