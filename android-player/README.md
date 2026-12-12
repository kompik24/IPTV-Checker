# TVON for Android

TVON is a standalone IPTV player for Android phones and Android TV.
Minimum supported version: Android 7.0 (API 24).

## Current implementation baseline
- Import M3U/M3U8 playlists from a URL or local file.
- Parse channel names and group titles.
- Search channels and filter favourites.
- Play HTTP(S) and HLS streams in-app using AndroidX Media3 / ExoPlayer.
- Hand off Ace Stream links to an installed Ace Stream app and resolve playback through its local HTTP API.

## Important limitation
The original `test+0.24.2.apk` is not currently available in the working files. This project is therefore a TVON-branded IPTV player foundation, not a verified one-to-one clone. Exact feature parity requires the original APK or a feature list/screenshots.

## Ace Stream requirement
Ace Stream Engine or Ace Stream Media must be installed separately. Proprietary Ace Stream binaries are not bundled. The bridge currently targets the default local HTTP API port (6878); device-specific testing remains necessary.

## Build
Requires JDK 17, Android SDK 35 and Gradle 8.9:

`gradle --no-daemon :app:assembleDebug`

APK output: `app/build/outputs/apk/debug/app-debug.apk`.
