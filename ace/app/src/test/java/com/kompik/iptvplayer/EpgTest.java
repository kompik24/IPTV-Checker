package com.kompik.iptvplayer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.zip.GZIPOutputStream;
import org.junit.Test;

public class EpgTest {
    private static final long NOW = Epg.parseTime("20261201120000 +0300");
    private static final String XML = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><tv>"
            + "<channel id=\"first.ru\"><display-name>Первый канал</display-name></channel>"
            + "<channel id=\"x2\"><display-name>Матч ТВ HD</display-name></channel>"
            + "<programme start=\"20261201110000 +0300\" stop=\"20261201130000 +0300\" channel=\"first.ru\"><title lang=\"ru\">Новости</title><desc>d</desc></programme>"
            + "<programme start=\"20261201130000 +0300\" stop=\"20261201140000 +0300\" channel=\"first.ru\"><title>Фильм</title></programme>"
            + "<programme start=\"20261201110000 +0300\" stop=\"20261201130000 +0300\" channel=\"x2\"><title>Футбол</title></programme>"
            + "<programme start=\"20251201110000 +0300\" stop=\"20251201130000 +0300\" channel=\"x2\"><title>Старое</title></programme>"
            + "</tv>";

    @Test
    public void parsesTime() {
        assertEquals(Epg.parseTime("20261201090000 +0000"), Epg.parseTime("20261201120000 +0300"));
        assertEquals(Epg.parseTime("20261201090000"), Epg.parseTime("20261201120000 +03:00"));
        assertEquals(-1, Epg.parseTime("bad"));
    }

    @Test
    public void matchesByIdAndByName() throws Exception {
        Epg e = Epg.parse(new ByteArrayInputStream(XML.getBytes("UTF-8")), NOW);
        Channel byId = new Channel("Любое имя", "http://a", "", null, null);
        byId.tvgId = "First.RU";
        assertEquals("Новости", e.current(byId, NOW).title);
        assertEquals("Фильм", e.next(byId, NOW).title);

        Channel byName = new Channel("Матч ТВ HD", "http://b", "", null, null);   // без tvg-id
        assertEquals("Футбол", e.current(byName, NOW).title);
        assertNull(e.next(byName, NOW));   // «Старое» отфильтровано как давнее

        assertNull(e.current(new Channel("Нет такого", "http://c", "", null, null), NOW));
    }

    @Test
    public void readsGzip() throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(bo)) {
            gz.write(XML.getBytes("UTF-8"));
        }
        Epg e = Epg.parse(new ByteArrayInputStream(bo.toByteArray()), NOW);
        Channel c = new Channel("Первый канал", "http://a", "", null, null);
        assertNotNull(e.current(c, NOW));
    }

    @Test
    public void headerEpgUrl() {
        assertEquals("http://e.com/x.xml.gz", M3u.epgUrl("#EXTM3U url-tvg=\"http://e.com/x.xml.gz,http://b\"\n#EXTINF:-1,A\nhttp://a\n"));
        assertEquals("http://e.com/y.xml", M3u.epgUrl("#EXTM3U x-tvg-url=\"http://e.com/y.xml\"\n"));
        assertNull(M3u.epgUrl("#EXTM3U\n"));
    }

    @Test
    public void parserReadsTvgId() {
        Channel c = M3u.parse("#EXTM3U\n#EXTINF:-1 tvg-id=\"abc\",Имя\nhttp://a/1\n#EXTINF:-1,Другой\nhttp://a/2\n").get(0);
        assertEquals("abc", c.tvgId);
        assertEquals("", M3u.parse("#EXTINF:-1,Z\nhttp://a/3\n").get(0).tvgId);
    }
}
