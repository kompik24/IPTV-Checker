package com.kompik.litebrowser;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Табло: плитки быстрого доступа. */
final class Dial {
    static final class Tile {
        final String title, url;

        Tile(String title, String url) {
            this.title = title;
            this.url = url;
        }
    }

    private static final int[] PALETTE = {0xFFE8710A, 0xFF1E88E5, 0xFF43A047, 0xFF8E24AA,
            0xFFD81B60, 0xFF00897B, 0xFF5E35B1, 0xFFF4511E};

    private Dial() {}

    static List<Tile> defaults() {
        List<Tile> l = new ArrayList<>();
        l.add(new Tile("Яндекс", "https://yandex.ru"));
        l.add(new Tile("Google", "https://www.google.com"));
        l.add(new Tile("YouTube", "https://www.youtube.com"));
        l.add(new Tile("Википедия", "https://ru.wikipedia.org"));
        l.add(new Tile("ВКонтакте", "https://vk.com"));
        l.add(new Tile("Почта Mail.ru", "https://e.mail.ru"));
        return l;
    }

    static String toJson(List<Tile> tiles) {
        JSONArray a = new JSONArray();
        try {
            for (Tile t : tiles) a.put(new JSONObject().put("title", t.title).put("url", t.url));
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        return a.toString();
    }

    /** Пустой или повреждённый список — null (тогда берём плитки по умолчанию). */
    static List<Tile> fromJson(String json) {
        if (json == null || json.isEmpty()) return null;
        try {
            JSONArray a = new JSONArray(json);
            List<Tile> l = new ArrayList<>();
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                String url = o.optString("url");
                if (!url.isEmpty()) l.add(new Tile(o.optString("title", url), url));
            }
            return l;
        } catch (JSONException e) {
            return null;
        }
    }

    /** Буква для плитки без значка сайта. */
    static String letter(String title) {
        String t = title == null ? "" : title.trim();
        for (int i = 0; i < t.length(); i++) {
            if (Character.isLetterOrDigit(t.charAt(i))) return t.substring(i, i + 1).toUpperCase(Locale.ROOT);
        }
        return "?";
    }

    /** Цвет плитки: один и тот же для одного и того же сайта. */
    static int color(String seed) {
        int h = seed == null ? 0 : seed.toLowerCase(Locale.ROOT).hashCode();
        return PALETTE[Math.abs(h % PALETTE.length)];
    }

    /** Нормализует адрес плитки: добавляет https://, если схема не указана. */
    static String normalizeUrl(String s) {
        s = s == null ? "" : s.trim();
        if (s.isEmpty()) return "";
        return s.contains("://") ? s : "https://" + s;
    }
}
