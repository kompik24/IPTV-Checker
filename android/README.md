# IPTV scan for Android

Android app for phones and Android TV, Android 7.0+ (API 24).

## Build
Requires JDK 17 and Gradle 8.9:
`gradle --no-daemon assembleDebug`

APK: `app/build/outputs/apk/debug/app-debug.apk`

## MVP included
- Load M3U/M3U8 from a URL or local file.
- Parse channel names and group titles.
- Basic HTTP reachability checks with connection/read timeouts.
- Dark interface with orange accents; Android TV launcher category is enabled.

## Next
- Media3/ExoPlayer real playback verification.
- Bounded parallel checks, cancellation, and protocol-aware timeouts.
- Result filters, CSV export, and Android TV remote-focus polish.
