# Media3 создаёт HLS/RTSP-источники через рефлексию — не даём R8 их удалить.
-keep class androidx.media3.exoplayer.hls.** { *; }
-keep class androidx.media3.exoplayer.rtsp.** { *; }
-dontwarn androidx.media3.**
