package com.kompik.litebrowser;

import java.util.Locale;
import java.util.regex.Pattern;

/** Превращает то, что ввели в адресной строке, в адрес страницы или поисковый запрос. */
final class Urls {
    private static final Pattern DOMAIN = Pattern.compile("^[^\\s/?#:]+\\.[a-zA-Z\\u0400-\\u04FF-]{2,}([:/?#].*)?$");
    private static final Pattern IPV4 = Pattern.compile("^\\d{1,3}(\\.\\d{1,3}){3}([:/?#].*)?$");
    private static final Pattern LOCAL = Pattern.compile("^localhost([:/?#].*)?$", Pattern.CASE_INSENSITIVE);

    private Urls() {}

    /** Пустая строка — нечего открывать. */
    static String resolve(String input, SearchEngine engine) {
        String s = input == null ? "" : input.trim();
        if (s.isEmpty()) return "";
        String low = s.toLowerCase(Locale.ROOT);
        boolean spaces = s.indexOf(' ') >= 0;
        if (low.startsWith("http://") || low.startsWith("https://")) return spaces ? engine.url(s) : s;
        if (low.equals("about:blank")) return s;
        if (!spaces) {
            if (IPV4.matcher(s).matches() || LOCAL.matcher(s).matches()) return "http://" + s;
            if (DOMAIN.matcher(s).matches()) return "https://" + s;
        }
        return engine.url(s);
    }

    /** Хост из адреса в нижнем регистре или пустая строка. */
    static String host(String url) {
        if (url == null) return "";
        String s = url.trim();
        int i = s.indexOf("://");
        if (i >= 0) s = s.substring(i + 3);
        int cut = s.length();
        for (char c : new char[]{'/', '?', '#', ':'}) {
            int k = s.indexOf(c);
            if (k >= 0 && k < cut) cut = k;
        }
        s = s.substring(0, cut).toLowerCase(Locale.ROOT);
        return s.startsWith("www.") ? s.substring(4) : s;
    }

    /** Можно ли открывать адрес внутри браузера (остальное передаём другим приложениям). */
    static boolean isWeb(String url) {
        if (url == null) return false;
        String low = url.toLowerCase(Locale.ROOT);
        return low.startsWith("http://") || low.startsWith("https://") || low.startsWith("about:")
                || low.startsWith("data:") || low.startsWith("blob:") || low.startsWith("javascript:");
    }
}
