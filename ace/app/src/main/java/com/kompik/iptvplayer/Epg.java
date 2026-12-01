package com.kompik.iptvplayer;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserFactory;

import java.io.BufferedInputStream;
import java.io.InputStream;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Locale;
import java.util.zip.GZIPInputStream;

/** Телепрограмма XMLTV (.xml или .xml.gz). Хранит только ближайшие передачи, чтобы не занимать память. */
final class Epg {
    static final class Prog {
        final long start, stop;
        final String title;

        Prog(long start, long stop, String title) {
            this.start = start;
            this.stop = stop;
            this.title = title;
        }
    }

    private static final long KEEP_PAST_MS = 2 * 3600_000L;
    private static final long KEEP_AHEAD_MS = 36 * 3600_000L;

    private final HashMap<String, ArrayList<Prog>> byId = new HashMap<>();
    private final HashMap<String, String> nameToId = new HashMap<>();

    int channels() {
        return byId.size();
    }

    /** Ключ для сравнения имён: только буквы и цифры в нижнем регистре. */
    static String norm(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (Character.isLetterOrDigit(ch)) b.append(Character.toLowerCase(ch));
        }
        return b.toString();
    }

    private ArrayList<Prog> listFor(Channel c) {
        if (!c.tvgId.isEmpty()) {
            ArrayList<Prog> l = byId.get(c.tvgId.toLowerCase(Locale.ROOT));
            if (l != null) return l;
        }
        String key = norm(c.name);
        String id = nameToId.get(key);
        if (id != null) return byId.get(id);
        return byId.get(key);
    }

    /** Идущая сейчас передача или null. */
    Prog current(Channel c, long now) {
        ArrayList<Prog> l = listFor(c);
        if (l == null) return null;
        for (Prog p : l) if (p.start <= now && now < p.stop) return p;
        return null;
    }

    /** Следующая после текущего момента передача или null. */
    Prog next(Channel c, long now) {
        ArrayList<Prog> l = listFor(c);
        if (l == null) return null;
        for (Prog p : l) if (p.start > now) return p;
        return null;
    }

    /** Время XMLTV: «20261201101500 +0300»; без пояса считается UTC. */
    static long parseTime(String s) {
        if (s == null) return -1;
        s = s.trim();
        if (s.length() < 14) return -1;
        String zone = s.length() > 14 ? s.substring(14).trim().replace(":", "") : "";
        if (zone.isEmpty()) zone = "+0000";
        try {
            SimpleDateFormat f = new SimpleDateFormat("yyyyMMddHHmmss Z", Locale.ROOT);
            f.setLenient(false);
            return f.parse(s.substring(0, 14) + " " + zone).getTime();
        } catch (ParseException e) {
            return -1;
        }
    }

    static Epg parse(InputStream raw, long now) throws Exception {
        BufferedInputStream in = new BufferedInputStream(raw, 64 * 1024);
        in.mark(2);
        int b1 = in.read(), b2 = in.read();
        in.reset();
        InputStream src = (b1 == 0x1f && b2 == 0x8b) ? new GZIPInputStream(in, 64 * 1024) : in;

        XmlPullParser xp = XmlPullParserFactory.newInstance().newPullParser();
        xp.setInput(src, null);
        Epg epg = new Epg();
        String chanId = null;
        long start = -1, stop = -1;
        String progChannel = null, title = null;
        boolean inProg = false;
        int ev = xp.getEventType();
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                String tag = xp.getName();
                if ("channel".equals(tag)) {
                    chanId = lower(xp.getAttributeValue(null, "id"));
                } else if ("display-name".equals(tag) && chanId != null) {
                    String name = xp.nextText();
                    if (name != null && !epg.nameToId.containsKey(norm(name))) epg.nameToId.put(norm(name), chanId);
                } else if ("programme".equals(tag)) {
                    inProg = true;
                    start = parseTime(xp.getAttributeValue(null, "start"));
                    stop = parseTime(xp.getAttributeValue(null, "stop"));
                    progChannel = lower(xp.getAttributeValue(null, "channel"));
                    title = null;
                } else if ("title".equals(tag) && inProg && title == null) {
                    title = xp.nextText();
                }
            } else if (ev == XmlPullParser.END_TAG) {
                String tag = xp.getName();
                if ("channel".equals(tag)) chanId = null;
                if ("programme".equals(tag)) {
                    inProg = false;
                    if (progChannel != null && title != null && start > 0 && stop > start
                            && stop > now - KEEP_PAST_MS && start < now + KEEP_AHEAD_MS) {
                        ArrayList<Prog> l = epg.byId.get(progChannel);
                        if (l == null) {
                            l = new ArrayList<>();
                            epg.byId.put(progChannel, l);
                        }
                        l.add(new Prog(start, stop, title.trim()));
                    }
                }
            }
            ev = xp.next();
        }
        Comparator<Prog> byStart = (a, b) -> Long.compare(a.start, b.start);
        for (ArrayList<Prog> l : epg.byId.values()) Collections.sort(l, byStart);
        return epg;
    }

    private static String lower(String s) {
        return s == null ? null : s.trim().toLowerCase(Locale.ROOT);
    }
}
