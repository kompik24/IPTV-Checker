package com.kompik.iptvplayer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.charset.Charset;
import java.util.List;
import org.junit.Test;

public class M3uTest {
    private static final String PLAYLIST = "﻿#EXTM3U\n"
            + "#EXTINF:-1 tvg-id=\"a\" group-title=\"Новости, Россия\" tvg-logo=\"x.png\",Канал, Первый\n"
            + "#EXTVLCOPT:http-user-agent=TestAgent/1.0\n"
            + "#EXTVLCOPT:http-referrer=http://ref.example/\n"
            + "http://example.com/1.m3u8\n"
            + "\r\n"
            + "#EXTINF:-1 group-title=\"Кино\",Второй\r\n"
            + "rtsp://example.com/2\r\n"            // не поддерживается — пропускается
            + "#EXTINF:-1,\n"
            + "udp://@239.0.0.1:1234\n"
            + "#EXTGRP:Музыка\n"
            + "#EXTINF:-1,Радио\n"
            + "https://example.com/radio/live?token=abc\n"
            + "http://example.com/same.ts\n"
            + "http://example.com/same.ts\n";

    @Test
    public void parsesChannels() {
        List<Channel> ch = M3u.parse(PLAYLIST);
        assertEquals(5, ch.size());
        assertEquals("Канал, Первый", ch.get(0).name);          // запятая в названии
        assertEquals("Новости, Россия", ch.get(0).group);       // запятая в группе
        assertEquals("TestAgent/1.0", ch.get(0).userAgent);
        assertEquals("http://ref.example/", ch.get(0).referrer);
        assertEquals("http://example.com/1.m3u8", ch.get(0).url);
    }

    @Test
    public void skipsUnsupportedSchemes() {
        for (Channel c : M3u.parse(PLAYLIST)) assertFalse(c.url.startsWith("rtsp"));
        assertTrue(M3u.isPlayable("UDP://@239.0.0.1:1"));
        assertFalse(M3u.isPlayable("rtmp://x/y"));
    }

    @Test
    public void namesFromUrlAndExtgrp() {
        List<Channel> ch = M3u.parse(PLAYLIST);
        assertEquals("239.0.0.1:1234", ch.get(1).name);          // пустое имя -> из адреса, без «@»
        assertEquals("Радио", ch.get(2).name);
        assertEquals("Музыка", ch.get(2).group);                 // #EXTGRP
        assertNull(ch.get(2).userAgent);                         // параметры не «утекают» в следующий канал
        assertEquals("same.ts", ch.get(3).name);
    }

    @Test
    public void extgrpAfterExtinf() {
        List<Channel> ch = M3u.parse("#EXTINF:-1,Эфир\n#EXTGRP:Спорт\nhttp://a/1\n#EXTINF:-1,Другой\nhttp://a/2\n");
        assertEquals("Спорт", ch.get(0).group);
        assertEquals("", ch.get(1).group);                       // группа не переносится на следующий канал
    }

    @Test
    public void searchKeyIsLowercase() {
        Channel c = M3u.parse(PLAYLIST).get(0);
        assertTrue(c.searchKey.contains("первый"));
        assertTrue(c.searchKey.contains("новости"));
    }

    @Test
    public void emptyInputs() {
        assertEquals(0, M3u.parse("").size());
        assertEquals(0, M3u.parse(null).size());
        assertEquals(0, M3u.parse("#EXTM3U\n#EXTINF:-1,Без ссылки\n").size());
    }

    @Test
    public void decodesWindows1251() {
        byte[] cp1251 = "#EXTINF:-1,Первый канал".getBytes(Charset.forName("windows-1251"));
        assertEquals("#EXTINF:-1,Первый канал", M3u.decode(cp1251));
        byte[] utf8 = "#EXTINF:-1,Первый канал".getBytes(Charset.forName("UTF-8"));
        assertEquals("#EXTINF:-1,Первый канал", M3u.decode(utf8));
        byte[] bom = new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF, 'a'};
        assertEquals("a", M3u.decode(bom));
    }

    @Test
    public void extractsSharedUrl() {
        assertEquals("http://x.ru/list.m3u?u=1",
                M3u.firstUrl("Мой плейлист: http://x.ru/list.m3u?u=1 спасибо"));
        assertNull(M3u.firstUrl("нет ссылки"));
        assertNull(M3u.firstUrl(null));
    }
}
