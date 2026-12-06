# Dutch Ice Hockey Streamer — Engineering and Product Goals

## 1. Purpose and evidence policy

Build one reliable Android IRL/sports production app combining useful approaches from all five reference applications with the existing OnScreenScoreboard integration. The desired scope is a cohesive production studio, not a copied UI or a promise of reference-app parity.

This guide distinguishes:

- **Documented baseline:** behavior described in supplied project documents, not independently tested by this update.
- **Planned:** intended implementation requirements.
- **Research / UNKNOWN:** evidence, runtime feasibility, protocol details or licensing unresolved.
- **Verified:** reserved for features with recorded build/test/device evidence.

Do not promote a static string, model field, manifest declaration or native method name into a working-feature claim. QuickLive/Larix/IRL Pro analysis is static and incomplete. The folders `com.shenyaocn.android.usbcamera-767/` and `pl.nextcamera-134/` have not been analyzed in the supplied material; establish identity and evidence before attributing functionality. Do not interpret suffixes as verified version numbers.

Reference folders are never build dependencies. Use independent code and properly licensed components; do not copy extracted source, native binaries, identifiers, UI copy, branding or assets. Record provenance and license review for every new dependency.

## 2. Identity and documentation authority

- Package: `com.example.dutch_ice_hockey_streamer`
- Kotlin 2.x / Jetpack Compose / Material 3
- Android baseline: minSdk 36 (Android 16), targetSdk 37, compileSdk 37.1 (required by Compose dependencies)
- Toolchain: Kotlin 2.4.21, AGP 9.5.3, Gradle wrapper 9.9.3; SDK platform 37.1 / build tools 36.0.0

The application build declares minSdk 36, targetSdk 37 and compileSdk 37.1. Gradle files and the merged manifest are authoritative for build configuration; actual test reports and device evidence are required for verification claims.

[Workspace README](../README.md) owns the folder map and cross-project scope. This repository's `README.md` is for app users and owns the product overview, installation and first-use guidance. This file owns engineering constraints, detailed behavior contracts and development guidance. Keep the documents consistent after meaningful changes.

## 3. Ultimate goals and acceptance gates

| Workstream | Target | Required acceptance evidence |
|---|---|---|
| Studio | Sources, scenes, independent preview/program, cut/transitions, PiP/layouts, transforms, safe editing | Preview changes isolated from program; explicit state transitions; deterministic scene restoration |
| Capture | Phone/physical cameras, capability-aware concurrent capture, USB/UVC and RTSP/IP adapters | Permission denial, unsupported format, detach/reconnect, rotation and device matrix |
| Graphics | Web/image/text/ticker/timer layers, reusable logos, scene placement and optional effects | Correct alpha/z-order/geometry, resource cleanup and secure WebView configuration |
| Encoding | Hardware H.264/HEVC profiles, bitrate/FPS/resolution controls, fallback/adaptation | Actual codec+destination negotiation, A/V sync, sustained thermal/resource tests; no blanket 4K60 guarantee |
| Outputs | Qualified RTMP/RTMPS, multiple independent destinations, standby/pause and background/PiP | Independent failure handling, bounded retries, typed errors, Android lifecycle validation |
| Advanced transport | Optional SRT/RIST and SRTLA-compatible network bonding | Independent licensed implementation, on-wire evidence and measured route health/failover/loss behavior |
| Audio | Voice-safe processing, gain/mute/mixing, declared mono/stereo modes, routing and optional talkback | Sync, route change recovery, accurate meters, no acoustic loops |
| Recording | Split MP4, storage checks and crash-safe completion | Playable final files, rollover/cleanup semantics and destination-independent operation |
| Replay | Preserve local replay/library/trim/export, optional multi-angle | Exact decodable windows, uninterrupted live feed, no recursive replay and bounded resources |
| Sports backend | Preserve scoreboard, microphone clock and screenshot APIs | Compatibility/regression tests; streaming-independent behavior and precise eligibility |
| Operator/settings | Presets, versioned import/export, optional macros/scheduling/remote control | Validation, rollback/conflicts, secrets excluded, authenticated authorization and safe migrations |
| Quality | Clear health/status, accessibility, diagnostics and hardware qualification | Unit/device/end-to-end tests, measured limits, screen-reader labels and actionable failures |

Source direction: QuickLive studio/local replay; Larix connectivity/audio/recording/settings; IRL Pro service/network configuration. USB camera and NextCamera folders are additional research inputs only.

## 4. Architecture direction — planned, not yet certified

Preserve the custom camera-to-GPU-to-MediaCodec video path. RootEncoder `rtmplib` is a transport dependency, not a replacement for the video compositor. GPU residency refers to video-frame pixels; screenshot and image-overlay bitmap operations are intentional separate paths.

```text
Compose UI / ViewModel
  commands + observable typed state
           ↓
Foreground-service-owned production session (target architecture)
  Source adapters → GPU compositor → surface encoders → independent output adapters
       overlay/scene model        ├─ local recording
                                  ├─ uninterrupted live replay feed
                                  └─ program output with optional replay
  audio capture/mix → synchronized encoders/output routing
  separate clock/screenshot clients → OnScreenScoreboard
```

Engineering rules:

1. One owner controls capture, codecs, connections, recording and foreground lifecycle. UI must not become the long-running resource owner. Implement a service migration incrementally; do not describe it as already complete.
2. Keep configuration/state separate for sources, scenes, overlays, encoding, audio, outputs, replay and network routes. Use explicit commands, typed results and bounded queues.
3. GL calls belong on the dedicated GL thread. Use capability-correct EGL/GLES APIs; the old description combined GLES 2.0 with `glBlitFramebuffer`, so inspect actual context/version/extension use before retaining that claim.
4. Keep event-driven camera compositing and backpressure. Do not add polling/render timers merely to simplify new features; define synchronization policy for asynchronous external sources.
5. Share encoded frames between outputs only when formats/profiles permit it. Additional encoders must be capacity-checked; isolate optional-feature failure from healthy live outputs.
6. Define separate preview and program targets. The local replay feed must always contain uninterrupted live composite, never replayed program content.
7. Keep timestamps monotonic and A/V clocks aligned. Release surfaces before encoders and make shutdown exception-safe and bounded; avoid main-thread blocking waits.
8. Each network route owns its callback/socket lifecycle, enable state, weight and health. Native API presence does not establish bonding behavior.
9. Background/PiP behavior must comply with Android foreground-service types, permissions and camera/microphone restrictions. A manifest declaration alone is not proof of execution.
10. Use properly licensed source/output/transport adapters. A new media dependency needs an explicit rationale; preserve the custom video path unless a reviewed design change requires otherwise.

Documented current classes: `LiveStreamController`, `GpuPipeline`, `CameraXFrameSource`, `FrameCompositor`, `SurfaceVideoEncoder`, `RtmpPublisher`, overlay/GL modules, `MusicPlayer`, `AudioPpm`, routing modules, replay modules, `StreamingViewModel`, `SettingsRepository` (DataStore + Room), clock/screenshot clients and launch activities. Exact ownership and methods require checkout inspection before changes.

## 5. Preserved behavioral contracts

The following detailed sections are retained from the supplied AGENT document. Treat them as regression requirements until an intentional, tested contract change is approved. Their inclusion does not certify runtime behavior on every device.

### Local replay

`LocalReplayBuffer` is integrated into the pipeline, controller, ViewModel and
camera controls. Its encoded-memory ring reuses `ReplayBuffer` with a 96 MiB bound
including one outstanding snapshot. Save-only capture stores a decodable MP4
plus the exact ten-second playback offset/duration in `ReplayMetadataRepository`.
Disk operations run on one worker; at most one save and one playback preparation
may be outstanding. Each MP4 is limited to 128 MiB. Keep three completed local
captures; prune the oldest only after committing a successful save, and clean
orphan/incomplete files when reopening. A failed prune must prevent further file
growth on the next save. Do not delete the previous good captures on a failed save.

The camera rail provides buffer start/stop, Save 10s and direct numbered replay
buttons 1-3 (newest first; empty slots disabled). Do not use a selection modal or
local replay status/count labels. During playback the history button becomes
Return to live so it remains visible without scrolling. Colors encode readiness,
busy, playing and failure; preserve descriptive accessibility labels and toast
failures rather than silently suppressing them. Saving never starts playback. Local clips persist
across restarts in app-private files; buffer enablement does not.

The bottom status strip belongs to the preview/zoom column, not beneath the
full-height right action rail. Do not duplicate Buffer/Save icon labels or show
clock-sync feedback in the rail; retain accessibility action descriptions and
the clock synchronization behavior.

Each new local save also uses `ReplayClipSaver` on the serial file worker to
publish an exact ten-second MP4 with audio to the match's
`Movies/Streams/<game>/Replays` folder.
This trims decoder pre-roll instead of copying an oversized private input.
Gallery copies are independent: never delete them during last-three pruning.
Keep local capture on export failure and report the partial outcome explicitly.
Hold save admission until export finishes, but release the memory snapshot before
transcoding; finishing queued saves on normal shutdown must not cancel their exports.
Preparing a temporary playback-owned copy prevents pruning from invalidating an
active decoder input. Playback remains possible with local buffering off.
Current playback requires saved audio to match the active sample rate/channels;
report incompatibility instead of silently substituting live audio. The live
encoder feed must never contain the on-air replay.

`LocalReplayDeviceTest` passed on SM-S928B using synthetic 720p30 H.264/48 kHz mono
AAC: exact ten-second selected playback, live inset, save-only behavior, last-three
rotation during playback, live-only subsequent captures, automatic/manual return,
playback with buffering off, persistence on reopen and explicit failure reporting.
This is not real process-death or a thermal soak.
`ReplaySegmentIndex` is an isolated selection/retention policy for finalized
segments; callers must supply verified video boundaries and continuous audio
coverage. It reserves eviction before file deletion and retains failed deletes
in its capacity accounting. An independent single-segment MP4 muxing primitive
validates shared timestamps, keyframe starts, AAC coverage and size bounds. A
synthetic A/V mux and interrupted-write cleanup were tested on an SM-S928B.
The primitive is not connected to an encoder and is not a segment rotation or
live-buffer implementation. `ReplayDiskRing` combines that muxer
and index for finalized batches, with bounded segment storage, exclusive access,
pin-protected pruning and stale ring-file cleanup on reopen. Its synthetic
device test checks reopening and retention, not actual process-death recovery.
It is not connected to encoder callbacks or an asynchronous rotation worker;
production local replay currently uses the bounded encoded-memory ring above.

The launcher is `MainActivity`. New installs enter the optional YouTube/HockeyData/
Branding wizard; an existing settings DataStore or hockey configuration bypasses
automatic setup. `SetupStore` snapshots this detection before the streaming owner
initializes settings. Persist setup before changing navigation, preserve existing
values, and expose rerun plus YouTube destination controls in Settings. Camera and
microphone permission requests wait until preview entry. Never start a broadcast
from account linking, onboarding completion, restoration, or a retry.

`MainActivity` observes camera/microphone permissions from the activity result and
on resume. `PreviewPermissionGate` withholds the entire capture UI until both are
granted, so neither CameraX binding nor microphone monitoring starts early. Granting
access composes preview immediately; denial displays retry and App settings actions.
Music-library permission remains optional and does not participate in this gate.

For a real first-install permission check without touching a configured app, use
`./gradlew :app:installPermissionTest`. This debug-derived build uses application ID
`com.example.dutch_ice_hockey_streamer.permissiontest` and independent app storage.
Skip Google/HockeyData setup: the test package has no production OAuth registration.
Exercise denial and subsequent approval, then uninstall only this test package.

YouTube uses Google's Android `AuthorizationClient` and explicit authorized-channel
confirmation. Reauthorize for broadcast selection; do not persist tokens or fetched
ingestion keys, log authorization results, or embed OAuth JSON/client secrets.
Setup/channel metadata and registered hockey divisions are stored in no-backup
files. Selecting a manual RTMP connection disables the YouTube destination without
deleting the saved channel. Keep the preview composed beneath broadcast selection
so confirming transmission does not recreate camera use cases.

Broadcast selection reads upcoming events; creation requires explicit title,
visibility (Unlisted default), audience selection, and confirmation. Managed creation
disables auto-start/auto-stop and enables the private monitor. Existing broadcasts
must disable auto-start; before ingestion, enable a disabled monitor only in created/
ready states, preserving other writable production settings and verifying the update.
Once RTMP connects, wait for active ingest, request `testing` (never `live`), and poll
for `testing` before enabling the explicit Go live and record action. Surface preview
timeouts/errors with a retry action; never treat RTMP connectivity as preview readiness.
Use `StudioDialog` / `StudioConfirmationDialog` for app-owned setup/operator modals so each
shares the game picker's panel, spacing, header and actions. Keep creation progress
outside scrolling form content and disable editing/dismissal during mutations.
Clear `operationMessage` on completion, failure and cancellation.
Thumbnail and confirmation headers have centered titles, back and close actions.
Gate thumbnail PixelCopy on `hockeyThumbnailReady(gameId)`: the current Start
graphic, matching media version, both decoded API team logos and any branding
image must be rendered. A timeout/missing logo is an explicit capture failure,
not permission to capture a placeholder. Keep recapture/use actions outside the
responsive image area. Channel switching requires explicit authorized selection
and reloading scheduled broadcasts; never silently accept a mismatched account.
Show private-preview preparation/errors in a centered modal, not a preview
banner. When connected preview is ready, pulse the record control orange and
start recording and request go-live directly on tap, without another confirmation.
Never auto-start recording or publishing merely because preview becomes ready.
Stop-stream confirmation is a small centered, content-sized panel with only
Cancel and Stop buttons, retaining the shared surface color and rounded shape.
Confirm channel/title/visibility before
sending any video; stopping ingestion is not proof of broadcast completion.
In-memory pending stream IDs prevent duplicate stream creation on bind retries
within that process. Ambiguous failures and process death require checking Studio;
do not blindly retry mutating requests or silently delete user-owned resources.
Google account/Brand-channel selection, channel eligibility and real RTMPS streaming
remain live-account qualification gates, not established by fake HTTP tests.

New-broadcast title/description may prefill from the prepared hockey game, but
remain editable and require confirmation. Only publish teams, captured competition,
scheduled time/timezone or explicit TBD, venue and broadcaster. Never serialize
raw API responses, internal IDs, credentials or rosters into public metadata.
Competition is captured with preparation and persisted in the session; legacy
snapshots omit unavailable competition rather than borrow unrelated preferences.
Preserve draft edits for the same game across recomposition/restoration; selecting
a different game resets the prefill. Existing YouTube events remain unchanged.

Dependency provenance: `com.google.android.gms:play-services-auth` from Google
Maven is retained for silent native authorization of existing connections.
Interactive browser OAuth follows OBS Studio's installed-app model: a separate
Desktop client, PKCE, and a loopback callback. The Desktop client secret is read
from ignored `local.properties` at build time; never add it to tracked files,
logs, or activity notes. Access tokens remain in memory. Browser authorization
stores its refresh token encrypted with Android Keystore in no-backup storage,
restores it on startup, and clears it when the user disconnects.

`GpuPipeline` starts independent H.264 and AAC encoders for the local connection. The
compositor draws the uninterrupted live composite to that encoder before applying any
replay to the preview, RTMP output, or local recording. This prevents the next replay
from containing the previous replay. Replay support is optional: a local connection or
additional-encoder failure reports an error without deliberately stopping the RTMP stream.
The extra encoding/decoding load depends on the device; reduce resolution/FPS if needed.

`ReplayPlayer` discards the keyframe pre-roll and plays the selected ten seconds at normal
speed. The replay replaces the main picture and outgoing audio. The current live
composite appears at the bottom-right at exactly 20% of the output width and height
(4% of its area). Preview, outgoing stream, and recording share this composition.
The recorded replay audio is decoded to PCM and fed to the existing broadcast AAC
encoder; uninterrupted live audio goes to the independent local AAC encoder. Playback
uses RootEncoder's elapsed-realtime clock so its PCM timestamps match the audio encoder.
Playback returns to live automatically, or immediately with **Return to live**.
Closing buffer mode or disconnecting the camera phone releases the local session.

JVM checks cover buffer-window selection, PCM boundary trimming, and the 20% inset.
Local replay device tests cover exact ten-second playback, the live inset, continued local
capture, automatic/manual return, and Gallery saving.

### HockeyData hockey production (partial)

Settings > Ice hockey accepts a user-provided API key and referer, encrypted
with Android Keystore and stored in no-backup storage. Browsing uses the
league, season, division and schedule request sequence documented in
`docs/HockeyDataAPI.md` and the supplied JSON examples. Successful responses
are cached by credential configuration and request parameters; refresh
failures report when cached data is shown. Selecting a game caches its report
and team rosters. Discovery caching is bounded to 64 responses and cached
entries may be evicted. Starting a game freezes the prepared team and roster
snapshots; match state restores paused after restart. The preview offers local
score, period/clock correction and penalty controls in one grayscale **Game controls**
modal, and seven transparent
graphics through the shared compositor. External URL and Social Stream Ninja
layers remain active independently beneath the internal graphic; hiding the
internal graphic pauses the local clock. The external URL and social session
start empty, and old overlay settings are cleared once on upgrade. Events refresh every 60 seconds
while preview is active, with cached report fallback. Broadcaster branding is
configurable; team logos and player portraits are cached during preparation
when available, with placeholders for unavailable or unsupported images.
HockeyData reports, team details and image URLs have not been verified against
an authorized live API. This is not yet qualified for production use.

The live operator modal adapts between three landscape panels and stacked portrait
controls, with a built-in jersey keypad and a separately scrolling active-penalty
list. Commands apply immediately without dismissing it. P1/P2/P3 reset to 20:00
paused on a period change; OT (stored period 4) resets to 5:00 paused; PS (stored
period 5) resets to 00:00 and cannot run. Selecting the current period is a no-op.
Penalty elapsed time carries over without treating the new period's initial
clock as time played. OT/PS labels also appear in the internal broadcast graphic.

### Persistent game diagnostics

`StreamerApplication` initializes `AppLog` before activity and pipeline creation.
Route application diagnostics through `AppLog` (aliased as `Log` at existing call
sites), never raw `android.util.Log`, except inside the logger's own failure path.
One bounded serial worker appends and syncs files under `noBackupFilesDir/logs`;
game creation and export use that same worker. Log write/queue failures surface
through `AppLog.warning`. Creating a log is a prerequisite for starting a game.

Each hockey session ID selects one log, with an atomic active-file marker for
startup/crash diagnostics and resumption. Retain at most ten game files including
the active game; fail admission if old files cannot be deleted. Filename sequence
numbers preserve start order even across wall-clock changes. Do not prune by
last-modified time, which changes whenever an active game receives an entry.
Outside-game diagnostics use a separate 2 MiB application log plus one backup.
Settings > Game logs exports copies through the document picker; those copies
are user-owned and are not pruned.
When a recording starts, bind its storage session to the active private game-log
filename. Each saved recording section refreshes one `.txt` copy in that
session's `Documents/Streams/<game>/Recording` directory; Android does not
permit an ordinary text file in Movies via the generic MediaStore collection.
Retain the binding after
the game ends so a later recording stop can still publish the correct log.

Capture wall time, timezone and device uptime at the event call, not when its
queued write executes. Connected-stream elapsed time resets on every connection;
it is an alignment aid, not a certified YouTube chapter offset. Hockey commands
include local period/clock/score; automatic period completion and penalty expiry
are logged without per-second clock spam. Backend event diffs use the existing
normalized graphics parser and are explicitly observation-time records. Omit
credentials, URLs, raw backend responses and graphic content. Redact URL/secret
fields in diagnostics and exception stacks. Crash flushing is best effort and
cannot guarantee pending writes survive an OS kill or power loss.
Only entries written with `AppLog.gameEvent` may be extracted for a YouTube
description. Camera, stream, device, navigation and diagnostic records remain
normal log entries even when they occur during a connected stream.

### Microphone-driven ice hockey clock

`LiveStreamController.setAudioMuted` remains the shared mute/replacement-music control.
`ClockSynchronizer` works independently of streaming and recording. It sends the current
microphone state on every mute-button press and whenever the enabled URL overlay changes. The
overlay loaded at launch and the restored mute state send nothing, so opening the app never
starts or stops the clock. The only eligibility gate is the server's check that the overlay
page shows `scoreboardfull`. It serializes requests,
coalesces transitions, rejects stale responses, and retries only the latest desired state
at most twice. Removing the overlay or a restored-state change discards pending retries; releasing
the controller cancels its coroutine scope. Clock status appears beside the existing audio controls.

Configure the enabled **URL** overlay as `https://<existing-web-origin>/overlay/<profile-uuid>`.
The endpoint is derived from that exact origin; no extra hostname, login, or dependency is
configured. Existing VPN/private-network access and certificate requirements still apply.
The public profile UUID is not a secret or an Android/Firebase/YouTube identifier. The app
knows only the URL, so the server verifies the current game is eligible `scoreboardfull`
ice hockey; `scoreboardfullevents` is not eligible.

`OverlayClockClient` POSTs a JSON boolean `microphone_muted` to
`/api/v1/overlay/{uid}/ice-hockey/clock`, with 5-second connect/read timeouts and a 15-second
request deadline. It does not follow login redirects or supply authentication. 404/409 show
unavailable status, 422 reports validation errors, and 429 respects `Retry-After`.
The returned remaining/display seconds are server snapshots, not local countdown baselines.
The web overlay's one-second polling introduces display latency; there is no per-frame or
periodic Android clock synchronization.

Diagnostics: `adb logcat -s ClockSync:D` shows microphone changes, skip reasons, streaming/recording state,
overlay/target parsing, request dispatch, HTTP status/error body, and classified network causes
(DNS, VPN/routing, TLS trust). Stream keys and credentials are never logged. A live native check
that sends only a stop is opt-in:
`adb shell am instrument -w -e liveClockProbe stop -e class com.example.dutch_ice_hockey_streamer.LiveClockProbeDeviceTest com.example.dutch_ice_hockey_streamer.test/androidx.test.runner.AndroidJUnitRunner`

---

Local video recordings, including split sections, use the device's local creation time as
`yyyyMMddHHmmss.mp4` (24-hour clock), with no prefix.
Instant replays saved by the buffer phone use local time as `yyyyMMddHHmmss_replay.mp4` in
Movies/WhoElsStreamer.

### Immediate screenshot uploads

The screenshot button still PixelCopies the composited preview (including overlays), scales it
to the configured output dimensions, and retains the selected PNG/JPEG quality in Pictures.
Screenshot filenames use the device's local time as `yyyyMMddHHmmss_screenshot` (24-hour
clock), followed by `.png` or `.jpg`, with no capture UUID. Uploads retain this basename,
including when an upload-only JPEG copy changes the extension; capture UUIDs remain separate.
`StreamingViewModel.saveScreenshot` owns background encoding and publishes the MediaStore row
before invoking the shared successful-save completion path. There are currently no service,
notification, or hardware screenshot controls. Future controls must reserve a capture with
`beginScreenshot`, then use `saveScreenshot` (or `screenshotCaptureFailed` on capture failure).

Whenever an enabled URL layer is configured as
`https://<configured-origin>/overlay/<web-profile-uuid>`, each saved image immediately POSTs
multipart `capture_id` and binary `image` to `/api/v1/overlay/{uid}/screenshots`, whether or
not a stream is live. Screenshots have no streaming, game, overlay-type, microphone, or
clock-eligibility gate. Without that URL, saving remains local only. No extra host, login,
cookies, or broad storage permission is configured. Existing Android TLS trust, network security, and VPN access apply.
The UID is public, and server originals are publicly accessible through their returned URLs.

`ScreenshotClient` uses OkHttp's multipart boundary generation (the one explicitly approved
new dependency), with 5-second connect/read/write timeouts and a 10-second call deadline.
`ScreenshotUploads` binds each capture to a fresh UUID, target and stream-session revision;
retries reuse the exact immutable upload-owned file. Up to three distinct uploads/preparations
run concurrently, with explicit capacity failures rather than coalescing or persistent queuing.
At most two immediate retries (1 and 3 seconds, or `Retry-After` for 429) may start within
30 seconds of completion. Changing UID/origin or removing the overlay invalidates retries;
starting or stopping a stream does not. Already-dispatched requests may finish; they cannot be undone.

`ScreenshotFiles` reads the saved content URI off-main-thread and preserves the original
camera-roll bytes. Valid images are copied byte-for-byte to an immutable temporary upload file.
Oversized images get an upload-only JPEG with bounded decode memory, quality and resizing:
actual bytes must be at most 5,242,880 and both dimensions at most 8192. Temporary copies
are deleted after requests/retries, including cancellation, never while HTTP is reading them.
Saving itself also has a three-capture capacity guard to bound bitmap memory.

Per-capture status distinguishes local save, "not uploaded" with its skip reason (no enabled
`/overlay/{uid}` URL overlay), pending upload, confirmed 201/200, and
`Saved locally; upload failed`. Late results cannot replace a newer capture's status.
There is no on-screen status text; the screenshot button background shows the phase:
amber = saving/uploading, green = uploaded (3 s), blue = saved locally only (3 s),
red = save or upload failed (until the next capture). Its content description names the phase.
Diagnostics: `adb logcat -s ScreenshotUpload:I` shows build version, capture start/save,
eligibility decision, prepared MIME/size/filename, request URL/attempt and HTTP result or
classified exception. Image bytes and credentials are never logged.
404 is unavailable and never replayed for a future game, 422 requires a corrected payload,
413 is explicitly too large, and malformed/non-JSON responses never count as confirmation.
Confirmation stores the original; server conversion jobs need not have finished.

`ScreenshotViewModelDeviceTest` drives the real ViewModel capture path with a fake transport and
only reads stored settings. Avoid `connectedDebugAndroidTest` on a device holding real settings:
the Gradle task uninstalls the app afterwards, erasing stored overlays and connections. Prefer
`./gradlew :app:installDebug :app:installDebugAndroidTest` followed by `adb shell am instrument -w
-e class <test> com.example.dutch_ice_hockey_streamer.test/androidx.test.runner.AndroidJUnitRunner`.

Run the targeted unit checks with
`./gradlew :app:testDebugUnitTest --tests '*ScreenshotUploadsTest' --tests '*ClockSynchronizerTest'`.
Device integration tests use the same injectable HTTP-fake approach as clock tests, adapted
to OkHttp `Call.Factory`, and run with
`./gradlew :app:connectedDebugAndroidTest --no-configuration-cache -Pandroid.testInstrumentationRunnerArguments.class=com.example.dutch_ice_hockey_streamer.ScreenshotDeviceTest`.
Run the same command separately with `com.example.dutch_ice_hockey_streamer.OverlayClockClientDeviceTest`
for clock regressions; verify the report's executed classes rather than relying on comma-separated
class arguments.

Web deployment (outside this Android repository): ensure the public storage link and existing
media conversion worker are available. No new database migration is required for the described
endpoint using the existing media table. PHP-FPM `upload_max_filesize` must be at least `5M`;
`post_max_size` and proxy body limits should be at least `6M` for multipart overhead.
CLI PHP settings do not establish PHP-FPM settings.

---

## 6. Security, privacy and dependency rules

- Persist RTMP stream keys only as AES-GCM ciphertext under a non-exportable Android Keystore key; migrate existing plaintext connection entries and exclude the settings DataStore from cloud backup/device transfer. Never log or export secrets. Room does not encrypt by default.
- Restrict WebView file/content access and unnecessary JavaScript bridges. Validate schemes/origins and navigation; arbitrary external content must not gain native privileges.
- Preserve Android TLS verification. Do not solve certificate failures by disabling trust checks.
- Overlay UUIDs and current screenshot originals are public in the documented contract. Display/retain that privacy boundary; a private authenticated workflow is a separate, versioned backend feature.
- Remote-control/macro/scheduling features require authorization and deliberate side-effect handling. Do not reuse undocumented private reference APIs.
- Upgrade or verify patched APK-analysis tooling before decoding untrusted inputs. Apktool 2.7.0/2.7.0-dirty predates the upstream CVE-2024-21633 fix; isolate analysis and record tool versions/patch status.

## 7. Historical findings to revalidate — not confirmed current defects

The previous AGENT analysis contained assumptions that conflict with newer sections. Inspect code and tests before making a fix or stating a defect. In particular, tests are documented and the old claim that no test files exist is obsolete.

| Historical concern | Revalidation / action |
|---|---|
| GL shutdown/main-thread stall | Inspect timed waits and exception paths; test dead/hung GL threads. A timed latch wait does not inherently become unbounded because a thread is alive; establish the actual failure before choosing a remedy. |
| RTMP connection exceptions/retries | Inspect current publisher/controller boundaries; expose typed failure and bounded, cancellable reconnect state. |
| Missing `INTERNET` permission | Inspect merged manifest rather than assuming absence or silent failure; add only if actually missing. |
| 1200 Hz low-pass processing | Inspect the actual microphone/music path; qualify speech clarity and make processing intentional/configurable. |
| Codec lookup every start | Measure cost before caching; invalidate capability caches appropriately. No unmeasured 50–200 ms claim. |
| Swallowed `updateTexImage` errors | Inspect drain/recovery path; log classified errors and prevent queue starvation during output changes. |
| WebView/VirtualDisplay cleanup | Verify all surfaces, displays, WebViews and GL textures release on success/failure/cancellation. |
| Rotation quantization | Test matrix transforms; do not classify near-zero snapping as a bug without failing cases. |
| HEVC over RTMP | Verify enhanced-RTMP/library/endpoint support; do not assume universal YouTube HEVC compatibility. Offer tested H.264 fallback. |
| Mono peak meter | Confirm intended channel layout and mixer format; stereo is not automatically required for sport streaming. |
| SDK/GLES/test documentation drift | Reconcile with Gradle, actual GL capability use and executed test reports; keep assumptions out of current-status sections. |

## 8. Delivery workflow

1. Inspect relevant source, Gradle, manifest and existing tests; establish current behavior.
2. Define feature scope, explicit states, resource limits and failure/recovery behavior.
3. For reference-derived candidates, record source evidence, unknowns and licensing; add evidence notes for the two uninspected camera references.
4. Implement in small coherent changes. Preserve backend contracts and local replay behavior unless migration is explicit.
5. Run targeted JVM checks, builds and device tests; inspect which tests actually executed.
6. Update status as documented/planned/research/verified with evidence. Record device, OS, codec, dimensions, FPS, bitrate, stream duration and failures for performance claims.
7. Update both READMEs and this guide. Commit descriptive changes and push to the appropriate Android/backend origin only in an environment with actual repository access.

Common local Android checks:

```sh
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest
./gradlew :app:installDebug
```

Run only the smallest checks that cover a change. Device tests may alter or erase app settings; inspect their setup and cleanup before running them on a device with user data.

Priorities: baseline hardening → session/source/scene foundation → input/output qualification → replay/operator tools → advanced transport and remote-production research.

## 9. Regression and qualification checklist

- Build and JVM tests pass; configuration and settings migrations preserve real user data.
- New installs show optional setup; existing installs retain direct preview entry.
  Back/rotation/resume and rerunning setup preserve completed settings and never
  start broadcasting. Authorization cancellation/revocation must be actionable.
- Current replay preserves the complete selected 10 seconds of A/V, 20%-width/height live inset, automatic/manual return and gallery saving.
- A second replay contains only live footage. Replay/extra-encoder/storage failure does not deliberately terminate healthy RTMP.
- Clock commands occur on microphone-button transitions/overlay changes, never startup restoration; server eligibility and latest-state retry rules remain intact.
- Screenshot saving/upload eligibility remains independent from stream and clock status; limits, immutable retries, cancellation and late-status protection remain intact.
- Recording handles split rollover, low space, cancellation and completed-file playability without corrupting healthy outputs.
- Camera/USB/IP/audio source denial, loss and recovery are tested; unsupported combinations are rejected clearly.
- Encoder/destination compatibility, route failure, bounded backoff, thermal load and memory limits are measured on physical devices.
- GL/surface/codec/coroutine resources release on error paths; no avoidable UI-thread stalls.
- Foreground/PiP operation and OS-specific permissions are verified on supported Android versions.
- Secrets/image bytes do not enter logs; public upload/privacy boundaries are clear.
- Accessibility labels describe state, errors and actions; status is not communicated by color alone.

Use the documented targeted installation/instrumentation workflow on devices holding real settings. The supplied documentation warns that `connectedDebugAndroidTest` uninstalls the app and erases settings. Live backend probes require explicit opt-in. Do not label a feature verified merely because test source exists.
