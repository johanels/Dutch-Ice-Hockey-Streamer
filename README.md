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

<div align="center">
  <img src="docs/images/Dutch Ice Hockey Streamer v0.1.0-beta.1 Start.jpg" alt="Overlay Start">
  <img src="docs/images/Dutch Ice Hockey Streamer v0.1.0-beta.1 Standby.jpg" alt="Overlay Standby">
  <img src="docs/images/Dutch Ice Hockey Streamer v0.1.0-beta.1 Standby.jpg" alt="Overlay Standby">
</div>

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

## First stream

1. Grant camera and microphone permissions when prompted. The app opens to the camera preview.
2. Open **Settings → Connections**, add the RTMP URL and stream key supplied by your streaming platform, and select the connection. The app does not include a preconfigured destination.
3. Return to the preview and check your camera and audio. Configure any website or social overlays under **Settings → Overlays**.
4. When ready, start streaming from the preview and confirm that your destination receives the broadcast.

For hockey features, open **Settings → HockeyData API** to configure your authorized API access, then browse and prepare a game. You can also use the app without configuring HockeyData.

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
Entries during a connected stream also include `stream=HH:MM:SS`.
That elapsed time starts at each successful connection; align it with the actual
YouTube video start (and account for reconnects) before using it as a chapter timestamp.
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
