# IPTV scan for Android

Android app for phones and Android TV, Android 7.0+ (API 24).

## Build
Requires JDK 17 and Gradle 8.9:
`gradle --no-daemon assembleDebug assembleRelease`

APK: `app/build/outputs/apk/debug/app-debug.apk` and `app/build/outputs/apk/release/app-release.apk`

GitHub Actions builds both and uploads them as artifacts. The release build is minified (R8).
It is signed with a debug key unless the repository secrets `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`,
`KEY_ALIAS`, `KEY_PASSWORD` are set. Use your own keystore to be able to update the app in place.

## Features
- Load M3U/M3U8 from a URL (redirects are followed) or a local file.
- Parse channel names and group titles; all protocols are kept (http, https, rtsp, udp, rtmp…).
- Real playback check through Media3/ExoPlayer (silent), bounded parallelism, stop button.
- State survives screen rotation (ViewModel); the scan keeps running.
- Stream info for working channels: resolution, quality tag (SD/HD/FHD/4K), bitrate, video codec, fps.
- Quality filter (HD 720+ / FHD 1080+ / 4K).
- Result filter (all / working / errors / unclear) and search by name or group.
- Export working channels to an `.m3u` file; copy a channel URL.
- Built-in player with fullscreen mode.
