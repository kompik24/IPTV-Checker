package com.kompik.litebrowser;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;

/** Поисковая система: название и шаблон адреса, где %s заменяется запросом. */
final class SearchEngine {
    final String name, template;

    SearchEngine(String name, String template) {
        this.name = name;
        this.template = template;
    }

    String url(String query) {
        try {
            return template.replace("%s", URLEncoder.encode(query, "UTF-8"));
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException(e);   // UTF-8 есть всегда
        }
    }

    static List<SearchEngine> defaults() {
        List<SearchEngine> l = new ArrayList<>();
        l.add(new SearchEngine("Яндекс", "https://yandex.ru/search/?text=%s"));
        l.add(new SearchEngine("Google", "https://www.google.com/search?q=%s"));
        l.add(new SearchEngine("DuckDuckGo", "https://duckduckgo.com/?q=%s"));
        l.add(new SearchEngine("Bing", "https://www.bing.com/search?q=%s"));
        l.add(new SearchEngine("Brave", "https://search.brave.com/search?q=%s"));
        l.add(new SearchEngine("Ecosia", "https://www.ecosia.org/search?q=%s"));
        l.add(new SearchEngine("Startpage", "https://www.startpage.com/do/search?q=%s"));
        return l;
    }

    /** Свой шаблон: адрес http(s) и ровно один %s. */
    static boolean validTemplate(String t) {
        if (t == null) return false;
        t = t.trim();
        if (!(t.startsWith("http://") || t.startsWith("https://"))) return false;
        int i = t.indexOf("%s");
        return i > 0 && t.indexOf("%s", i + 2) < 0 && !t.contains(" ");
    }
}
