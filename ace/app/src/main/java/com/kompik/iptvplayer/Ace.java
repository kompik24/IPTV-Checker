package com.kompik.iptvplayer;

import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Работа с Ace Stream. Сам движок не встроен (он закрытый): используется движок из приложения
 * Ace Stream, установленного на устройстве. Он слушает http://127.0.0.1:6878.
 * Без Android-зависимостей в этой части — проверяется юнит-тестами.
 */
final class Ace {
    static final String HOST = "http://127.0.0.1:6878";
    /** Действие из документации Ace Stream (версии 3.1.43.0 и новее). */
    static final String ACTION_START_CONTENT = "org.acestream.action.start_content";

    private static final Pattern ID = Pattern.compile("^[0-9a-fA-F]{40}$");

    private Ace() {}

    static boolean isAce(String url) {
        return url != null && url.regionMatches(true, 0, "acestream://", 0, 12);
    }

    /** Идентификатор контента (40 hex-символов) или null, если ссылка некорректна. */
    static String contentId(String url) {
        if (!isAce(url)) return null;
        String id = url.substring(12);
        int cut = indexOfAny(id, "/?#& ");
        if (cut >= 0) id = id.substring(0, cut);
        id = id.trim();
        return ID.matcher(id).matches() ? id.toLowerCase(Locale.ROOT) : null;
    }

    /** Адрес, который понимает ExoPlayer: HLS-манифест или прямой MPEG-TS поток. */
    static String playbackUrl(String contentId, boolean hls) {
        return HOST + (hls ? "/ace/manifest.m3u8" : "/ace/getstream") + "?content_id=" + contentId;
    }

    static final String VERSION_URL = HOST + "/webui/api/service?method=get_version";

    /** true, если движок отвечает. Вызывать не в основном потоке. */
    static boolean isEngineAlive() {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(VERSION_URL).openConnection();
            c.setConnectTimeout(1500);
            c.setReadTimeout(2500);
            return c.getResponseCode() == 200;
        } catch (Exception e) {
            return false;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static int indexOfAny(String s, String chars) {
        for (int i = 0; i < s.length(); i++) {
            if (chars.indexOf(s.charAt(i)) >= 0) return i;
        }
        return -1;
    }
}
