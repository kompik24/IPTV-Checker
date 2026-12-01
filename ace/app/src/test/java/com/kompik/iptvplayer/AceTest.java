package com.kompik.iptvplayer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.List;
import org.junit.Test;

public class AceTest {
    private static final String ID = "0123456789abcdef0123456789ABCDEF01234567";

    @Test
    public void extractsContentId() {
        assertEquals(ID.toLowerCase(), Ace.contentId("acestream://" + ID));
        assertEquals(ID.toLowerCase(), Ace.contentId("ACESTREAM://" + ID + "?x=1"));
        assertNull(Ace.contentId("acestream://short"));
        assertNull(Ace.contentId("http://example.com/" + ID));
        assertNull(Ace.contentId(null));
    }

    @Test
    public void buildsEngineUrls() {
        assertEquals("http://127.0.0.1:6878/ace/manifest.m3u8?content_id=abc", Ace.playbackUrl("abc", true));
        assertEquals("http://127.0.0.1:6878/ace/getstream?content_id=abc", Ace.playbackUrl("abc", false));
    }

    @Test
    public void parserKeepsAceChannels() {
        String text = "#EXTM3U\n#EXTINF:-1 group-title=\"Спорт\",Матч ТВ\nacestream://" + ID + "\n"
                + "#EXTINF:-1,Битый\nacestream://zzz\n"
                + "#EXTINF:-1,Обычный\nhttp://example.com/a.m3u8\n"
                + "acestream://" + ID.replace('0', '1') + "\n";
        List<Channel> chs = M3u.parse(text);
        assertEquals(3, chs.size());
        assertEquals("Матч ТВ", chs.get(0).name);
        assertEquals("Спорт", chs.get(0).group);
        assertTrue(Ace.isAce(chs.get(0).url));
        assertFalse(Ace.isAce(chs.get(1).url));
        assertTrue(chs.get(2).name.startsWith("Ace "));
    }
}
