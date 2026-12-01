package com.kompik.iptvplayer;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Разбор M3U/M3U8. Без зависимостей от Android — проверяется обычными юнит-тестами. */
final class M3u {
    private static final Pattern GROUP = Pattern.compile("group-title=\"([^\"]*)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern TVG_NAME = Pattern.compile("tvg-name=\"([^\"]*)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern TVG_ID = Pattern.compile("tvg-id=\"([^\"]*)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern EPG_URL = Pattern.compile("(?:url-tvg|x-tvg-url)=\"([^\"]*)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern URL = Pattern.compile("https?://[^\\s\"'<>]+", Pattern.CASE_INSENSITIVE);

    private M3u() {}

    /** Воспроизводимые схемы: ExoPlayer без доп. модулей понимает http(s) и udp. */
    static boolean isPlayable(String line) {
        String l = line.toLowerCase();
        return l.startsWith("http://") || l.startsWith("https://") || l.startsWith("udp://")
                || Ace.contentId(line) != null;   // acestream://<40 hex> — через движок Ace Stream
    }

    static List<Channel> parse(String text) {
        ArrayList<Channel> out = new ArrayList<>();
        if (text == null) return out;
        if (text.startsWith("﻿")) text = text.substring(1);
        String name = "", group = "", extgrp = "", tvgId = "", ua = null, ref = null;
        int start = 0, len = text.length();
        while (start <= len) {
            int end = text.indexOf('\n', start);
            if (end < 0) end = len;
            String line = text.substring(start, end).trim();
            start = end + 1;
            if (line.isEmpty()) continue;
            if (line.regionMatches(true, 0, "#EXTINF", 0, 7)) {
                int q = line.lastIndexOf('"');
                int comma = line.indexOf(',', Math.max(q, 0));
                name = comma >= 0 ? line.substring(comma + 1).trim() : "";
                Matcher g = GROUP.matcher(line);
                group = g.find() ? g.group(1).trim() : "";
                if (group.isEmpty()) group = extgrp;   // #EXTGRP мог стоять перед #EXTINF
                Matcher id = TVG_ID.matcher(line);
                tvgId = id.find() ? id.group(1).trim() : "";
                if (name.isEmpty()) {
                    Matcher t = TVG_NAME.matcher(line);
                    if (t.find()) name = t.group(1).trim();
                }
            } else if (line.startsWith("#")) {
                String low = line.toLowerCase();
                if (low.startsWith("#extvlcopt:http-user-agent=")) {
                    ua = line.substring(line.indexOf('=') + 1).trim();
                } else if (low.startsWith("#extvlcopt:http-referrer=") || low.startsWith("#extvlcopt:http-referer=")) {
                    ref = line.substring(line.indexOf('=') + 1).trim();
                } else if (low.startsWith("#extgrp:")) {
                    extgrp = line.substring(8).trim();
                    if (group.isEmpty()) group = extgrp;   // или после #EXTINF
                }
            } else if (isPlayable(line)) {
                if (name.isEmpty()) {
                    String tail = line;
                    int cut = tail.indexOf('?');
                    if (cut > 0) tail = tail.substring(0, cut);
                    while (tail.endsWith("/")) tail = tail.substring(0, tail.length() - 1);
                    name = tail.substring(tail.lastIndexOf('/') + 1).replace("@", "");
                    if (Ace.isAce(line)) name = "Ace " + name.substring(0, Math.min(8, name.length()));
                    if (name.isEmpty()) name = "Без названия";
                }
                Channel ch = new Channel(name, line, group, ua, ref);
                ch.tvgId = tvgId;
                out.add(ch);
                tvgId = "";
                name = "";
                group = "";
                extgrp = "";
                ua = null;
                ref = null;
            }
        }
        return out;
    }

    /** Адрес телепрограммы из заголовка #EXTM3U (url-tvg / x-tvg-url) или null; берётся первый из списка. */
    static String epgUrl(String text) {
        if (text == null) return null;
        int nl = text.indexOf('\n');
        String head = nl < 0 ? text : text.substring(0, nl);
        Matcher m = EPG_URL.matcher(head);
        if (!m.find()) return null;
        String v = m.group(1).trim();
        int comma = v.indexOf(',');
        if (comma > 0) v = v.substring(0, comma).trim();
        return v.isEmpty() ? null : v;
    }

    /** UTF-8; если байты не UTF-8 — windows-1251 (частый случай для русских плейлистов). */
    static String decode(byte[] data) {
        int off = 0;
        if (data.length >= 3 && (data[0] & 0xFF) == 0xEF && (data[1] & 0xFF) == 0xBB && (data[2] & 0xFF) == 0xBF) off = 3;
        try {
            return Charset.forName("UTF-8").newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(data, off, data.length - off)).toString();
        } catch (CharacterCodingException e) {
            return new String(data, off, data.length - off, Charset.forName("windows-1251"));
        }
    }

    /** Первая http(s)-ссылка в тексте (для «Поделиться»). */
    static String firstUrl(String text) {
        if (text == null) return null;
        Matcher m = URL.matcher(text);
        return m.find() ? m.group() : null;
    }
}
