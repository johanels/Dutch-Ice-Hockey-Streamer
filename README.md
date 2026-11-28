# Dutch Ice Hockey Streamer Android

## Ultimate product goal

A reliable Android production studio for IRL and sports broadcasting: combine phone, USB and network cameras; compose scenes and graphics on the GPU; publish resilient live outputs; record locally; capture and play replays; and operate scoreboards with clear audio and simple controls.

Implement useful reference approaches independently. Do not copy APK code, native binaries, assets, branding or private API formats. The goal is a cohesive application, not a pixel-perfect clone. Reliability, security, accessible controls, and measured device support take priority over feature count.

See the [workspace overview](../README.md) for all project/reference folders and [AGENT.md](AGENT.md) for engineering requirements and preserved contracts.

## Project identity and toolchain

- Package: `com.example.dutch_ice_hockey_streamer`
- App name: Dutch Ice Hockey Streamer
- Developers: Who-Els Network and Johan Els
- First beta: `0.1.0-beta.1`
- Kotlin 2.x; Jetpack Compose / Material 3
- SDK: minSdk 36 (Android 16), targetSdk 37, compileSdk 37.1 (required by Compose dependencies)
- AGP 9.5.3; Gradle wrapper 9.9.3; JDK 21+; daemon toolchain 25 auto-provisioned through foojay
- Android SDK platform 37.1 and build tools 36.0.0; configure `local.properties` or `ANDROID_HOME`

These values follow the supplied Android README. Verify Gradle and the merged manifest before release; older AGENT analysis listed SDK 26/35 and is superseded as a documentation baseline, not by a build performed here.

## Documented functionality

The following is described in the supplied documentation, not independently verified during this update:

- **Video:** CameraX → SurfaceTexture → custom GL compositor → MediaCodec surface-input encoding → RTMP using RootEncoder `rtmplib`. Keep camera-frame pixel buffers out of the JVM; screenshot/overlay bitmap operations are separate paths. RTMP connections must be configured by the user; no connection is preconfigured.
- **Overlays:** pluggable WebView URL/image layers, z-order and shared preview/stream/record composition.
- **Audio:** microphone capture/routing, replacement music, and PPM metering.
- **Recording:** local MP4 and split sections; local creation-time names `yyyyMMddHHmmss.mp4`.
- **Local replay:** start/stop buffering on the camera phone, save the last 10 seconds without playing, and select any of the last three saved clips. Each save also exports a trimmed MP4 with audio to the phone Gallery for sharing; no second phone or network is required.
- **Screenshots:** PixelCopy of composited preview, saved to Pictures; upload immediately when an eligible enabled overlay URL is configured, even when not streaming.
- **Clock:** microphone-button changes drive the backend ice hockey clock; startup/restored state does not send clock commands.
- **Tests:** documented JVM and device suites for clock, screenshots and replay.

## Ultimate feature scope

All entries below are **planned or research**, unless explicitly listed above as documented functionality. Delivery status must change only after implementation and evidence-backed tests.

| Area | Goal | Release gate |
|---|---|---|
| Studio | Source library, scenes, separate preview/program, cut/transitions, PiP/layouts, transforms and safe editing | Preview edits cannot accidentally change program; source limits are capability-aware |
| Cameras | Phone/physical camera selection, supported concurrent capture, USB/UVC, RTSP/IP input and hot-plug recovery | Device/format/permission matrix, detach and reconnect tests; analyze additional camera references first |
| Graphics | Reusable logos, image/web/text layers, tickers/timers, scene placement, optional chroma key/color controls | Correct z-order, alpha/orientation, bounded memory and restricted WebView access |
| Encoding | Qualified H.264/HEVC, resolution/FPS/bitrate profiles, fallback and adaptive quality | Validate codec+destination compatibility; no blanket 4K60 or HEVC ingest promises |
| Streaming | RTMPS qualification, independent multiple outputs, health, bounded retries, standby/pause, background/PiP | Failed output must not unnecessarily stop healthy outputs or recording; Android lifecycle/permissions tested |
| Transport | Optional SRT/RIST and SRTLA-compatible multi-route bonding | Properly licensed components; measured route scheduling, loss, reconnection and failover behavior |
| Audio | Voice-safe processing, deliberate mono/stereo, per-source gain/mute, Bluetooth/device routing, optional talkback | A/V sync, route-loss recovery and no feedback loops |
| Recording | Storage safeguards, crash-safe finalization, split recording and destination-independent lifecycle | Playable completed files, clear rollover semantics and low-storage recovery |
| Replay | Preserve local/second-phone replay; expand the clip library, trim/export and optional multi-angle workflows | Decodable exact windows, continued live capture, bounded resources and no replay-of-replay |
| Operator tools | Validated presets, versioned import/export, optional macros, scheduling and remote control | Secrets excluded; authenticated authorization, validation, rollback and conflict policy |
| Sports integration | Preserve scoreboard, clock and screenshot contracts; improve operator feedback | Existing deployments and independence from streaming remain intact |
| Quality | Session health, accessible controls, actionable diagnostics, thermal/memory/storage monitoring | Unit/device/end-to-end tests and sustained device qualification |

QuickLive informs studio/replay candidates; Larix informs connectivity/audio/recording/settings candidates; IRL Pro informs service/network configuration research. All three supplied analyses are static and incomplete. The `com.shenyaocn.android.usbcamera-767/` and `pl.nextcamera-134/` folders need analysis before attributing features. The existing second-phone replay is project-specific, not established as a feature of any reference application.

## Roadmap

1. Establish a tested baseline and resolve stale review findings.
2. Build a service-owned session model and capability-aware scenes/source foundation.
3. Qualify external inputs, audio routing, recording recovery and independent outputs.
4. Expand replay, graphics, presets and operator diagnostics.
5. Research advanced transport, bonding and remote control behind explicit qualification gates.

## Architecture

```text
Compose UI / ViewModel → LiveStreamController / GpuPipeline
  CameraXFrameSource → FrameCompositor (+ overlay layers) → SurfaceVideoEncoder
  microphone/music → audio encoding → RtmpPublisher
  uninterrupted live composite → independent replay encoders → ReplaySender
  ReplayPlayer → program picture/audio, with live inset
  backend clients → clock and screenshot APIs
```

Current documented classes include `CameraXFrameSource`, `CameraOptions`, `VideoCaptureProbe`, `FrameCompositor`, `GpuPipeline`, GL/overlay modules, `SurfaceVideoEncoder`, `RtmpPublisher`, `MusicPlayer`, `AudioPpm`, microphone/audio routing, replay modules, `OverlayClockClient`, `ScreenshotClient`, `ScreenshotUploads`, `ClockSynchronizer`, launch activities, `StreamingViewModel`, settings screens, and `SettingsRepository` (DataStore + Room).

Target architecture moves long-running capture/outputs into one foreground-service-owned session; UI sends commands and observes typed state. This is a design goal, not a claim that the migration is complete. Add input/output adapters without replacing the GPU video path by default; review licenses and Android constraints for new dependencies.

## Build and development

```sh
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest
./gradlew :app:installDebug
```

Android Studio 2026.1.4, SDK emulators, ADB and the local Laravel server are listed in the supplied environment documentation. Physical devices are required for meaningful camera/USB/codec/thermal qualification.

## Replay setup and safety

### Local replay

On the main camera screen:

1. Tap the **history icon** to start local buffering. Amber indicates buffering; green means ready.
2. Tap **Save 10s** to capture the last complete ten seconds of live video and audio. Saving does not start playback.
3. Tap **1**, **2** or **3** to play that saved clip immediately, without a modal (1 is newest). Empty slots are disabled. During playback the history button becomes a red **Return to live** button; playback also returns automatically after ten seconds.

The bottom status strip sits below the preview and zoom area, leaving the right
action rail full-height. Buffer/Save use icons and state colors without duplicate
text labels or replay-status text; their accessibility descriptions remain.
Gray means off/unavailable, amber means buffering/saving/preparing, green means
ready/available and red means active replay or an error. Failures also show a toast.
Clock-sync feedback is not
displayed in the rail (clock synchronization itself is unchanged). The replay
section retains scrolling as a fallback on smaller screens.
Buffering continues during playback and always captures the live composite, not
the replayed program. Replay replaces preview/stream/record picture and audio,
with the live picture inset at 20% width and height. Saved clips remain available
when buffering is stopped and across app restarts. A fourth completed save
replaces the oldest in-app clip. Each save additionally exports the exact ten seconds
with audio to **Gallery / Movies/WhoElsStreamer** as a timestamped `_replay.mp4`,
ready to select in social apps. Gallery copies are not limited to three and are never
deleted by replay-list rotation. Wait for saving to finish before closing the app.
Gallery failures explicitly report **Saved locally; Gallery export failed** without
discarding the in-app replay. Uninstalling or clearing app data removes the private
replay library, not the published Gallery copies. Keep the same audio sample rate/channel settings
for playback; incompatible saved audio is reported rather than silently played incorrectly.

The rolling encoded-memory ring is capped at 96 MiB including one outstanding
save snapshot; each saved MP4 is capped at 128 MiB. Keyframe/AAC pre-roll is
stored with an exact ten-second playback window. Muxing, persistence, pruning
and playback-file preparation run off the main/encoder threads. The local and
remote paths share the independent live H.264/AAC encoders. Additional encoder
or decoder capacity is device-dependent; failures are reported without deliberately
stopping a healthy stream. Buffer enablement is session-only; the three saved
clips and their SQLite metadata persist.

`LocalReplayDeviceTest` passed on an SM-S928B with synthetic 720p30 H.264 and
48 kHz mono AAC: save-only capture, last-three rotation during active playback,
ten-second selected playback/live inset, automatic/manual return, continued
live-only buffering, playback with buffering off, library reopening and storage/
missing-selection failures. This is not a process-death, camera/thermal soak or
real two-phone qualification.

The separate disk-segment ring remains an unintegrated experimental primitive.

## Backend integration

### HockeyData hockey production (work in progress)

**Settings > HockeyData API** accepts a user-provided HockeyData API key and reference site.
The key is encrypted using Android Keystore and stored outside device backup;
it is never bundled with the app. A sufficiently privileged device owner may
still be able to extract credentials. Saved values are shown on the settings
page; the API key is masked until explicitly revealed.
The settings page uses two columns in landscape and one in portrait.

Browse league, season, division and scheduled games; upcoming games appear
first and past games remain accessible. Selecting a game fetches and caches its
game report and both team rosters. Previously fetched discovery and game data
can be revisited without a connection; use **Refresh** to request updated data,
with a warning if cached data is used after a failed refresh. An uncached game
cannot be prepared offline. Invalid or unreadable cache entries can be replaced
by fresh online responses; if both the cache and request fail, an error is
shown. Starting a game freezes its cached teams and
lineups; browsing is disabled while the initial game session is saved so the
selection cannot change mid-start. The app restores the local score, clock and
penalties after restart with the clock paused. An active game must be ended
before selecting another; the active-game card at the top of HockeyData API
settings provides an End game button with confirmation. Ending it clears the
saved score, clock, penalties and that game's cached images. Older saved games
may retain an image cache if their original credentials are no longer available.
The preview has separate controls for selecting one internal
graphic, adjusting score, correcting period/time, and managing 2/4/5-minute
penalties. HockeyData HTTP 401/403 responses are treated as credential rejection
and clear the in-memory credentials-ready state until valid credentials are saved.
Unmuting starts the clock and muting stops it while an internal
graphic is selected; hiding the graphic pauses it. Events refresh every 60
seconds while the preview is active and retain cached data on failure.
An **EVENTS STALE** indicator in preview explains refresh failures or missing
credentials. A refresh-failure warning clears after a successful refresh;
the missing-credentials warning clears when credentials are saved.
If saved session and game-state files are incomplete, unreadable, mismatched,
or contain a game report or roster that does not match the selected game,
restoration is refused and **GAME NOT RESTORED** appears in preview and
settings. Existing files are retained until a new game is started.
Prepared-session reads are bounded to 16 MiB and game-state reads to 4 MiB;
oversized files are rejected without loading them in full.
If saving an active game's changes fails, **NOT SAVED** appears in preview and
settings offer a retry. The warning remains until both the game and prepared
session are saved; restarting the app before then may lose recent changes.
Newly started sessions also carry an identity shared by both files, preventing
an interrupted replacement from mixing two sessions of the same game. Older
saved sessions without this identity remain readable but cannot provide that
same-game protection. The two files are not saved as a single transaction.
Selecting a different period in the clock dialog defaults it to 20:00;
applying the change pauses the clock and carries penalties into that period.
Active penalties show the selected cached player, original duration and
remaining time so the operator can identify which penalty to remove.
On the scoreboard, multiple active penalties wrap across rows below the
scoreboard instead of extending past the screen edges.
Leaving the preview stops event polling; if a refresh falls back to an older
discovery-cache report, the active session retains its current events instead.

The initial internal graphics use transparent HTML in the shared compositor,
so preview, stream and recording see the same output. The optional external URL
overlay and Social Stream Ninja layer remain active independently of the internal
graphic, which is drawn above them. External URL and Social Stream session settings
start empty; upgrading clears the previous overlay settings once. The Start graphic shows large home and away crests around the
matchup, with broadcaster branding above and the optional start message below.
The Standby and End graphics center a large logo–matchup–logo row at the bottom, with
the broadcaster logo on both outer sides and the broadcaster name above.
When logos are unavailable, team names remain visible.
HockeyData goal, penalty and goalie-change arrays are merged into
the Events graphic; upstream event fields remain intact and duplicate GUIDs are
collapsed. Events without a stable identity are retained separately, so the
same anonymous event supplied in multiple upstream arrays may appear twice.
Settings > HockeyData API also supports a broadcaster name, a locally
selected broadcaster logo, and configurable start/standby/end messages. The
selected logo is resized and stored in app-private storage for offline use.
The scoreboard places the broadcaster logo alongside the scores and displays
the optional **Scoreboard text** immediately underneath (for example, a website).
The Teams and Lineups graphics keep home and away rosters under their respective
headings, including when the roster sizes differ.
Teams and Lineups use player cards with a portrait, team crest, jersey number,
name and position when available. Events use the same card for player portraits
while retaining the event details; missing images remain optional.
Team logos and player portraits are cached during preparation when available and
reused throughout the active game; changing graphics does not download them again.
Preparation is limited to 72 distinct images, prioritizing team logos and the
shared ghost portrait; unavailable or over-limit images produce a warning.
Team logos appear on all seven graphics, with team names or labels when images
are unavailable. Missing or unavailable player portraits use HockeyData's cached
ghost-player image when available; otherwise the card remains without a photo.
The scoreboard labels each missing logo as HOME or AWAY in its corresponding
score row. Image downloads currently accept PNG, JPEG and WebP from the
HockeyData image host only. Validate live
report/roster shapes, image URLs and event behavior with an authorized game before
production use. Unknown HockeyData rate limits have not been qualified.

The external overlay accepts a user-entered URL. To use the optional OnScreenScoreboard clock and screenshot integration, configure an enabled URL overlay `https://<origin>/overlay/<profile-uuid>`. Its exact origin supplies:

- `/overlay/{uuid}`: scoreboard rendering.
- `POST /api/v1/overlay/{uid}/ice-hockey/clock`: JSON boolean `microphone_muted`; only server-eligible `scoreboardfull` ice hockey. Not `scoreboardfullevents`.
- `POST /api/v1/overlay/{uid}/screenshots`: multipart `capture_id` and `image`; independently eligible from clock/stream state.

No additional login/hostname is configured for these contracts. Existing TLS/VPN access applies; profile UUIDs are public identifiers and screenshot originals can be publicly accessible. Do not upload confidential content to a public deployment. See AGENT for retry, limits, statuses, and backend deployment requirements.

## Testing

### Device qualification (partial; not production qualified)

- Verified on the attached Samsung SM-S928B: cold launch, camera preview, and switching cameras away and back without a crash. This did not include recording or streaming.
- Isolated SM-S928B instrumentation exercised clock edits during ticks, invalid clock input, penalty team selection and scrolling; a synthetic offline game exercised cache, game-state/session restoration and penalty carryover. WebView DOM checks covered all seven graphics and cached media. These tests did not exercise the full preview/compositor or a real HockeyData game.
- Earlier synthetic SM-S928B compositor tests exercised the internal scoreboard on preview and encoder surfaces and H.264 encoding, MP4 muxing and decoding. The updated independent external-layer behavior has not yet been device-qualified. The short video-only test did not use the app's complete recording workflow or stream video.
- Synthetic unequal-roster Teams graphics were checked in both preview and encoder surfaces; WebView layout checks cover balanced, uneven and missing rosters.
- A separate short synthetic SM-S928B test used the app's recording controller with generated video and a 48 kHz mono tone. The finalized MP4 contained decodable H.264 scoreboard video and non-silent AAC audio; the track start and end timestamps were within 500 ms. This is not a measurement of in-program lip sync or a camera/microphone recording.
- The synthetic hockey application recorder passed three consecutive 5-second start/stop cycles on the SM-S928B. This checked repeat cleanup and recording-controller stability, not sustained broadcast soak or real audio/video hardware.
- HockeyMediaDeviceTest passed eight SM-S928B checks covering all seven graphics and bounded, missing or rejected media. HockeyOperatorDeviceTest passed nine Compose-dialog checks covering clock, period, penalties, warnings and save retry.
- Still required before production: verify stable YouTube delivery from the S24 Ultra's built-in camera with the intended overlays active; qualify real-game hockey controls, internal graphics and offline behavior end-to-end.
- [ ] Deferred: qualify the Canon LEGRIA HF G70 through the Elgato Cam Link 4K. The S24 Ultra does not expose the Cam Link through Camera2, so implement a USB-host UVC input first; then measure actual input and encoded/output frame rates, dropped frames, and sustained YouTube delivery at supported 1080p50/60 with overlays active.

```sh
./gradlew :app:testDebugUnitTest --tests '*ScreenshotUploadsTest' --tests '*ClockSynchronizerTest'

# Prefer this on a device holding real settings:
./gradlew :app:installDebug :app:installDebugAndroidTest
adb shell am instrument -w -e class com.example.dutch_ice_hockey_streamer.ScreenshotDeviceTest \
  com.example.dutch_ice_hockey_streamer.test/androidx.test.runner.AndroidJUnitRunner
```

Run the same instrumentation command separately for `OverlayClockClientDeviceTest`, `ScreenshotViewModelDeviceTest`, and `InstantReplayDeviceTest` where appropriate; confirm their existence in the checkout and inspect executed-class reports. Replay tests need Wi-Fi IPv4 and sufficient codec capacity; use two-device testing for real role interoperability.

`LocalReplayDeviceTest` uses isolated synthetic sources/storage and requires no LAN.
`ReplayPairingDeviceTest` covers remote disable/enable, retained pairing and reconnect
suppression, restoring the settings it changes. Both passed on the attached SM-S928B;
the existing instant-replay and metadata device regressions also passed.
Local replay Gallery checks additionally verify published MediaStore rows, exact
10,000 ms MP4 duration, recorded audio, trimmed first-frame content and preservation
of Gallery copies after in-app rotation. Tests delete only their own published URIs.

**Warning:** the documented `connectedDebugAndroidTest` task uninstalls the app afterwards and erases stored overlays, connections and pairing. Use only disposable devices/settings for that workflow. Live clock probes require explicit opt-in because they affect a backend clock.

Diagnostics:

```sh
adb logcat -s ClockSync:D ScreenshotUpload:I
```

Never log credentials, stream keys or image bytes. Documentation updates do not certify build/test success.

## Settings security

RTMP stream keys are encrypted with AES-GCM using an Android Keystore key before
they are persisted. Existing plaintext connection entries are encrypted on the
next app startup. The settings DataStore is excluded from Android cloud backup
and device transfer, so app settings do not migrate through those mechanisms.
Android backups created by older app versions cannot be revoked by this update;
rotate any stream keys that may already have been backed up.

## Source control

Use the configured repository remote and branch `main`. Commit meaningful changes with clear reasons, run relevant checks, and push to the appropriate origin. Backend changes belong in its separate repository. Keep the workspace README, this README and AGENT aligned with the actual implementation and tested status.
