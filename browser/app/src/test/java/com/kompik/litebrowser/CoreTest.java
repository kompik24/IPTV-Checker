package com.kompik.litebrowser;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.List;
import org.junit.Test;

public class CoreTest {
    private final SearchEngine ya = new SearchEngine("Яндекс", "https://yandex.ru/search/?text=%s");

    @Test
    public void urlsAreRecognised() {
        assertEquals("https://example.com", Urls.resolve("example.com", ya));
        assertEquals("https://sub.site.ru/a?b=1", Urls.resolve("  sub.site.ru/a?b=1 ", ya));
        assertEquals("https://пример.рф", Urls.resolve("пример.рф", ya));
        assertEquals("http://192.168.1.1:8080/x", Urls.resolve("192.168.1.1:8080/x", ya));
        assertEquals("http://localhost:3000", Urls.resolve("localhost:3000", ya));
        assertEquals("http://a.ru/p", Urls.resolve("http://a.ru/p", ya));
        assertEquals("about:blank", Urls.resolve("about:blank", ya));
        assertEquals("", Urls.resolve("   ", ya));
    }

    @Test
    public void everythingElseIsSearch() {
        assertEquals("https://yandex.ru/search/?text=погода+москва".replace("погода+москва", "%D0%BF%D0%BE%D0%B3%D0%BE%D0%B4%D0%B0+%D0%BC%D0%BE%D1%81%D0%BA%D0%B2%D0%B0"),
                Urls.resolve("погода москва", ya));
        assertEquals("https://yandex.ru/search/?text=3.14", Urls.resolve("3.14", ya));   // не домен: зона из цифр
        assertEquals("https://yandex.ru/search/?text=cats", Urls.resolve("cats", ya));
        assertEquals("https://yandex.ru/search/?text=a%26b%3Dc", Urls.resolve("a&b=c", ya));
        assertTrue(Urls.resolve("http://a b", ya).startsWith("https://yandex.ru/search/"));
    }

    @Test
    public void javascriptTypedInAddressBarIsSearchNotCode() {
        assertTrue(Urls.resolve("javascript:alert(1)", ya).startsWith("https://yandex.ru/search/"));
    }

    @Test
    public void hostAndSchemes() {
        assertEquals("vk.com", Urls.host("https://www.vk.com/feed?x=1"));
        assertEquals("a.ru", Urls.host("http://A.ru:8080/p"));
        assertEquals("", Urls.host(null));
        assertTrue(Urls.isWeb("HTTPS://x.ru"));
        assertFalse(Urls.isWeb("tel:+7999"));
        assertFalse(Urls.isWeb("intent://x#Intent;end"));
    }

    @Test
    public void searchEngines() {
        assertEquals(7, SearchEngine.defaults().size());
        for (SearchEngine e : SearchEngine.defaults()) assertTrue(e.name, SearchEngine.validTemplate(e.template));
        assertTrue(SearchEngine.validTemplate("https://s.example/?q=%s"));
        assertFalse(SearchEngine.validTemplate("https://s.example/?q="));
        assertFalse(SearchEngine.validTemplate("https://s.example/?q=%s&r=%s"));
        assertFalse(SearchEngine.validTemplate("ftp://s.example/?q=%s"));
        assertFalse(SearchEngine.validTemplate("%s"));
    }

    @Test
    public void dialJsonRoundTrip() {
        List<Dial.Tile> src = Dial.defaults();
        List<Dial.Tile> back = Dial.fromJson(Dial.toJson(src));
        assertNotNull(back);
        assertEquals(src.size(), back.size());
        assertEquals("Википедия", back.get(3).title);
        assertEquals("https://vk.com", back.get(4).url);
        assertNull(Dial.fromJson("{broken"));
        assertNull(Dial.fromJson(""));
        assertEquals(0, Dial.fromJson("[]").size());
    }

    @Test
    public void dialHelpers() {
        assertEquals("Я", Dial.letter("  яндекс"));
        assertEquals("1", Dial.letter("1С"));
        assertEquals("?", Dial.letter("---"));
        assertEquals(Dial.color("vk.com"), Dial.color("VK.com"));
        assertEquals("https://x.ru", Dial.normalizeUrl(" x.ru "));
        assertEquals("http://x.ru", Dial.normalizeUrl("http://x.ru"));
        assertEquals("", Dial.normalizeUrl(" "));
    }
}
