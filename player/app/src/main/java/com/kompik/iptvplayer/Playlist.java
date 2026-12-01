package com.kompik.iptvplayer;

import java.util.ArrayList;
import java.util.List;

/** Общее состояние: весь плейлист и очередь, по которой листает плеер. */
final class Playlist {
    static List<Channel> all = new ArrayList<>();
    /** Каналы, видимые в списке (с учётом поиска и группы); по ним переключается плеер. */
    static List<Channel> queue = new ArrayList<>();
    static int pos = 0;
    /** Телепрограмма (null, пока не загружена). */
    static volatile Epg epg;

    private Playlist() {}
}
