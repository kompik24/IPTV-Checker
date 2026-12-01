package com.kompik.iptvplayer;

import java.util.Locale;

/** Один канал плейлиста. */
final class Channel {
    final String name;
    final String url;
    final String group;
    final String userAgent;   // из #EXTVLCOPT:http-user-agent, может быть null
    final String referrer;    // из #EXTVLCOPT:http-referrer, может быть null
    String tvgId = "";        // tvg-id для телепрограммы
    final String searchKey;   // имя + группа в нижнем регистре, для быстрого поиска

    Channel(String name, String url, String group, String userAgent, String referrer) {
        this.name = name;
        this.url = url;
        this.group = group;
        this.userAgent = userAgent;
        this.referrer = referrer;
        this.searchKey = (name + '\n' + group).toLowerCase(Locale.ROOT);
    }
}
