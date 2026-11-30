# IPTV Player for Android

Standalone Android IPTV player (minimum Android 7.0 / API 24).

## Current first build scope
- Load an M3U/M3U8 playlist from URL or local file.
- Parse channel names and group-title values.
- Search channels and filter favourites.
- Play standard HTTP(S)/HLS streams inside the app with Media3.
- Ace Stream links are handed to the installed Ace Stream Engine/Media app; the player then requests an HLS manifest from the local engine HTTP API and plays it in-app.

## Ace Stream requirement
Ace Stream Engine or Ace Stream Media must be installed separately. The app does not bundle proprietary Ace Stream engine binaries. Official Android integration uses the Ace Stream service and its HTTP API. This initial bridge targets the default local HTTP API port (6878); service-client integration and device-specific testing are next steps.

## Build
Requires JDK 17, Android SDK 35 and Gradle 8.9:
`gradle --no-daemon :app:assembleDebug`

APK: `app/build/outputs/apk/debug/app-debug.apk`
