# Dutch Ice Hockey Streamer

Dutch Ice Hockey Streamer is an Android app for live video production, with tools for streaming, recording, overlays and hockey broadcasts.

## What you can do

- Stream from your phone camera to an RTMP destination.
- Record locally and save a recent replay clip with audio.
- Add website and social overlays to your video.
- Prepare hockey games and show scoreboards, team lineups and match graphics.

## Screenshots

These example graphics use sample teams and players.

<p align="center">
  <img src="docs/images/hockey-start-graphic.png" alt="Hockey game opening graphic with home and away teams" width="48%">
  <img src="docs/images/hockey-lineup-graphic.png" alt="Hockey player lineup graphic" width="48%">
</p>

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

Streaming and camera capabilities vary by device and destination. Test your setup before broadcasting live, and keep stream keys and API credentials private.
