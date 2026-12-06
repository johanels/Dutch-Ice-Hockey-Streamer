# Dutch Ice Hockey Streamer

Dutch Ice Hockey Streamer is an Android app for live video production, with tools for streaming, recording, overlays and hockey broadcasts.

## What you can do

- Stream from your phone camera to an RTMP destination.
- Record locally and save a recent replay clip with audio.
- Add website and social overlays to your video.
- Prepare hockey games and show scoreboards, team lineups and match graphics.

## Screenshots

These example graphics use sample teams and players.

| Overlays | Overlays |
| --- | --- |
| ![Start Overlay](docs/images/Dutch%20Ice%20Hockey%20Streamer%20v0.1.0-beta.1%20Start.jpg) | ![Standby Overlay](docs/images/Dutch%20Ice%20Hockey%20Streamer%20v0.1.0-beta.1%20Standby.jpg) |
| ![Start End](docs/images/Dutch%20Ice%20Hockey%20Streamer%20v0.1.0-beta.1%20End.jpg) | ![Standby Teams](docs/images/Dutch%20Ice%20Hockey%20Streamer%20v0.1.0-beta.1%20Teams.jpg) |
| ![Start Overlay](docs/images/Dutch%20Ice%20Hockey%20Streamer%20v0.1.0-beta.1%20Scoreboard.jpg) | ![Standby Overlay](docs/images/Dutch%20Ice%20Hockey%20Streamer%20v0.1.0-beta.1%20Lineups.jpg) |
| ![Start Overlay](docs/images/Dutch%20Ice%20Hockey%20Streamer%20v0.1.0-beta.1%20Events.jpg) |  |

## Install

The app requires a phone or tablet running **Android 16 or newer**, with a working camera and microphone.

1. If an APK is attached to a published [GitHub release](https://github.com/johanels/Dutch-Ice-Hockey-Streamer/releases), download it to your Android device.
2. Open the APK and follow Android's installation prompts. If asked, allow the app you used to download the APK to install apps.
3. Open Dutch Ice Hockey Streamer and allow camera and microphone access. Music access is only needed if you want to use music from your device.

If no APK is available, build and install the app from source:

```sh
git clone https://github.com/johanels/Dutch-Ice-Hockey-Streamer.git
cd Dutch-Ice-Hockey-Streamer
./gradlew :app:installDebug
```

This requires Android Studio or the Android SDK, with a compatible JDK and an Android device connected with USB debugging enabled. To build an APK without installing it, run `./gradlew :app:assembleDebug`; the APK is saved at `app/build/outputs/apk/debug/app-debug.apk`.

## General notes

1. Make sure Google Photos is not backing up your files while you are trying to stream.
2. Music replacement to avoid copyright strikes. Download license free music from YouTube Studio.

## First stream

1. New installs open a setup wizard: **YouTube → HockeyData → Branding → Review**. Every step can be skipped. Saved steps survive a restart; unsaved credential edits are not retained. Existing installs continue to the preview without overwriting their settings. Open **Settings → Setup wizard** to run setup again.
2. For YouTube, authorize through Google and explicitly confirm the returned channel. Linking never starts broadcasting. Alternatively, open **Settings → Connections**, add your platform's RTMP URL and stream key, and select that connection to use manual RTMP.
3. Grant camera and microphone permissions when entering the preview. Check your camera and audio. Video, audio, website/social overlays, music, and recording controls remain in Settings.
4. With YouTube selected, **Start stream** opens a game picker for your registered divisions. Select a game card to prepare it. The app selects the Start graphic and waits for both API team logos to be decoded in that graphic before capturing the composited preview (overlays included). Review the responsive **YouTube Thumbnail** image, use **Capture Again** if needed, then **Use Thumbnail**. Missing logos block capture and display an error, not a logo-less thumbnail. The back arrow returns to game selection; the top X closes setup. To switch an active game, end it in HockeyData settings first.
5. In **YouTube Stream Confirmation**, the **Channel** button lets you explicitly select an authorized channel or open Google's account/Brand-channel chooser. Scheduled broadcasts reload after selection. Review the **Scheduled Broadcasts** and **New Broadcast:** cards, then choose a scheduled broadcast or **Create and start streaming**. New broadcasts default to **Unlisted** (anyone with the link can watch) and disable auto-start and auto-stop; use **Private** for confidential tests. Set the audience in YouTube Settings (default **Not made for kids**). Existing broadcasts must have auto-start disabled. The app enables YouTube's private monitor, waits for active ingest, and requests private testing. A centered **Preparing Preview** modal shows progress and recovery actions. When ready, it closes and the **📼** control pulses orange: check Studio, then tap it to **Go Live and Record** directly, without another confirmation. Preparation alone never goes live or starts recording. If preparation fails, check Stream health in Studio and use **Retry Preview**. A failed or interrupted request may still have succeeded; check Studio before retrying.
6. If the YouTube connection drops, the app keeps recording and retries while it remains open, with delays up to 30 seconds. YouTube may end a broadcast during a long interruption; verify its status in Studio. After an unexpected app closure, **Start stream** offers to resume the saved broadcast. The app checks its channel, lifecycle and stream binding, then starts a new recording if it is still live. The interrupted recording may be incomplete or unplayable. If Google requires consent, reconnect through YouTube Settings.
7. Tap the stop-stream control, then **Stop** in the small centered **Cancel / Stop** dialog to request completion on YouTube. **Cancel** leaves the stream and recording running. After completion, meaningful hockey events recorded with stream timestamps are appended to the existing description and local video/recording stop. The 5,000-character YouTube limit is enforced; excess events remain in the durable game log. If YouTube cannot be reached, an option stops locally but does not end the broadcast on YouTube; end it in Studio. Forgetting a saved broadcast only clears local recovery information; it does not end it on YouTube.

Recording can continue if the optional replay encoders are unavailable; the app
reports the replay failure separately. The three replay buttons rotate through the
latest saved entries without deleting previously saved Gallery videos. New Gallery
exports contain the selected ten seconds; if an export fails, the local replay is
kept and the app reports the failure.

With a hockey game prepared/selected, new broadcasts prefill an editable
`🏒Home Team vs Away Team🏒` title and description with teams, available competition,
scheduled local time/timezone, venue, and broadcaster. Review before creating.
Lineups, credentials, internal IDs and raw HockeyData responses are excluded.
Existing YouTube broadcasts are not renamed and their audience is not changed. Preparing a ready broadcast may enable its private monitor; other production settings are preserved.

Setup dialogs share the game picker's large rounded panel, header close
control, scrollable content, and consistent action layout. Broadcast creation
shows persistent progress messages for creation, preview preparation, stream
setup, thumbnail upload, and connection setup. Editing and dismissal are disabled
while those operations are running; preparation never makes the broadcast live.
The bottom status strip no longer shows the obsolete O1/O2 indicators.

The preview waits for camera and microphone permission before initializing capture.
If access is denied, use **Allow camera and microphone**, or **Open App settings**
if Android no longer offers the prompt. Approval opens the preview immediately;
returning from Android Settings refreshes permission state without restarting the app.
Music-library permission is optional and does not block the camera preview.

HockeyData setup validates an authorized API key, then lets you register up to three league, season, and division combinations after checking schedule access with the reference site. Manage them in **Settings → HockeyData API** and use their division-name buttons to browse games. Unavailable competitions must be registered again. Branding includes broadcaster name, optional logo, start/standby/end messages, and scoreboard text. You can use the app without either integration.

During a game, tap **Game controls** in the preview to open one grayscale modal.
Clock corrections (`+60`, `+10`, `+1`, `-1`, `-10`, `-60` seconds), period
selection (`P1`, `P2`, `P3`, `OT`, `PS`), both teams' score `+`/`-` buttons,
and penalty registration remain available together. Select the penalized team,
enter up to three jersey digits on the built-in keypad, choose 2, 4 or 5 minutes,
then tap **Add**. Tap an active penalty to clear it; long penalty lists scroll
inside their panel without displacing the controls. Changes apply immediately;
**Done** only closes the modal. Selecting a different regular period resets to
20:00 paused, OT to 5:00 paused, and PS to 00:00 with clock adjustments disabled.
Penalties carry over; clock corrections also adjust penalty time. The microphone
control still starts/pauses the local clock as before; opening the modal does not
pause the game or interrupt streaming. Graphic selection remains a separate
preview action.

### YouTube developer setup and privacy

The app developer needs a Google Cloud project with **YouTube Data API v3** enabled. Keep the existing **Android OAuth client** for silent native refreshes; it must match the application ID and installed signing SHA-1. Create a separate **Desktop app** OAuth client for interactive browser authorization, following the approach used by OBS Studio. Put its client ID and client secret in ignored `local.properties` as `youtube.oauth.clientId` and `youtube.oauth.clientSecret`; never commit them. In Google Auth Platform, configure consent, keep initial development in **Testing**, and add each intended Google login as a test user.

Interactive authorization uses Google's browser OAuth page with PKCE, a random localhost callback, and the Desktop OAuth client, matching OBS Studio's installed-app model. Desktop-client secrets cannot be confidential once distributed in an APK, but the source keeps them in ignored local build configuration rather than version control. Access tokens and fetched stream keys stay in memory; the refresh token is encrypted with Android Keystore in no-backup storage so an existing connection can be restored after restart. Saved channel metadata and setup progress also use no-backup storage. Google processes authorization and API requests. **Settings → YouTube** can change the destination or forget the local channel, which also removes the stored refresh token; revoke Google's grant separately at [Google Account connections](https://myaccount.google.com/connections).

The app refreshes browser access tokens before they expire and attempts silent
native reauthorization when needed. If refresh fails, reconnect in YouTube Settings.
Broadcasts resumed from older versions without a saved game-log association leave
the YouTube description unchanged rather than using another game's events.

Authorization failures do not include account details or raw provider messages. Status 10 from silent native refresh indicates a developer configuration problem. A cancelled or timed-out desktop-browser authorization is reported without exposing provider payloads. Setup and YouTube screens keep content clear of system bars and the keyboard.

The app links the single channel returned by Google for the selected OAuth identity. If Google returns multiple channels, start over and choose one identity in Google's page. Like OBS, the app calls `channels.list(mine=true)`; it does not receive an account-wide list of every YouTube channel. Choose the account/Brand Account identity in Google's page. A user delegated only under **YouTube Studio → Permissions** can go live in Studio but is not a selectable API identity, so Google proceeds directly to consent for that user's own channel. If the wanted channel remains missing, authorize with an owner/Brand Account login or use manual RTMP. Live streaming must be enabled for the channel (initial activation may take up to 24 hours). H.264 is required by this integration. Broadcast creation and stream binding change YouTube resources; after a failed request, check Studio before retrying to avoid duplicate broadcasts. Created resources remain on YouTube if setup is abandoned.

Google/Brand-channel authorization and live broadcasting still require qualification with an authorized account; fake-transport checks are not a live-service certification.

## Game logs

Logging is automatic. Starting a hockey game creates a durable text log; restarting
the app resumes that same log. The app retains only the **latest 10 game sessions**,
including the active game, deleting the oldest logs when a new game starts. Starting
the same scheduled game again after ending it creates a new session.

Open **Settings → Game logs → Export log** to save a copy for troubleshooting or
building a YouTube description. Entries include real date/time with timezone,
device uptime, operator actions, score and period/clock changes, penalties,
graphics, streaming/recording/replay/music actions, and application diagnostics
and errors. Backend event changes are logged when observed; their timestamps
are refresh/observation times, not the exact wall-clock times of those events.
When a recording or recording section is saved, the detailed game log is also
saved or refreshed as a `.txt` text file in
`Documents/Streams/<date> - <home> vs <away>/Recording`. Android does not
permit ordinary text files to be created in the corresponding Movies folder.
Entries during a connected stream also include `stream=HH:MM:SS`.
For manual RTMP this starts at each successful connection. For a managed YouTube
broadcast it starts when YouTube accepts the live-transition request, which is
an approximation rather than the actual video start. It continues during an
in-process reconnect but restarts after the app is reopened and a live broadcast
is resumed. Only entries explicitly classified as game events are used for the
YouTube description; device actions, streaming status, diagnostics, and other
operator activity remain in the complete log for review. Account for delays
and restarts before using the entries as chapter timestamps.
The phone's wall clock must be correct; logging does not synchronize it.

Logs are stored privately on the device, excluded from backup, and are not uploaded
automatically. Credentials, full URLs, overlay content and raw team/roster responses
are omitted or redacted. Review exported logs before sharing. Exported copies are
outside the app's retention policy. Actions outside a game go to a separate
application log with one rotated backup (approximately 2 MiB each). Storage or
logging failures display a warning; a new game cannot start without creating its log.
Uncaught exceptions receive a best-effort flush, but abrupt power loss or an OS
process kill can still lose queued entries.

Streaming and camera capabilities vary by device and destination. Test your setup before broadcasting live, and keep stream keys and API credentials private.
