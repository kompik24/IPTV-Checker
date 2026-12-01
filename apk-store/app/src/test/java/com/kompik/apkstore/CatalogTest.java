package com.kompik.apkstore;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;
import org.junit.Test;

public class CatalogTest {
    private static final String JSON = "{\"categories\":[{\"id\":\"tv\",\"name\":\"ТВ\"},{\"id\":\"ut\",\"name\":\"Утилиты\"}],"
            + "\"apps\":["
            + "{\"id\":\"a1\",\"name\":\"Лайт\",\"package\":\"p.lite\",\"version\":\"1.0\",\"version_code\":1,\"category\":\"tv\",\"size\":1048576,\"url\":\"/files/a1\",\"added\":10},"
            + "{\"id\":\"a2\",\"name\":\"Лайт\",\"package\":\"p.lite\",\"version\":\"1.1\",\"version_code\":2,\"category\":\"tv\",\"size\":2000,\"url\":\"/files/a2\",\"added\":20},"
            + "{\"id\":\"b1\",\"name\":\"Очиститель\",\"package\":\"p.clean\",\"version\":\"2\",\"version_code\":5,\"category\":\"ut\",\"notes\":\"чистит память\",\"url\":\"/files/b1\",\"added\":5},"
            + "{\"id\":\"c1\",\"name\":\"Сирота\",\"package\":\"p.orphan\",\"version\":\"1\",\"version_code\":1,\"category\":\"deleted-cat\",\"url\":\"/files/c1\",\"added\":1},"
            + "{\"id\":\"\",\"name\":\"Без id\",\"url\":\"\"}"
            + "]}";

    @Test
    public void parsesAndDropsBrokenItems() throws Exception {
        Catalog c = Catalog.parse(JSON);
        assertEquals(2, c.categories.size());
        assertEquals(4, c.items.size());
        assertEquals("p.lite", c.items.get(0).pkg);
        assertEquals(1048576L, c.items.get(0).size);
    }

    @Test
    public void latestOnlyKeepsNewestVersion() throws Exception {
        Catalog c = Catalog.parse(JSON).latestOnly();
        assertEquals(3, c.items.size());
        for (Catalog.Item it : c.items) assertFalse(it.id.equals("a1"));
    }

    @Test
    public void rowsGroupByCategoryWithOrphansLast() throws Exception {
        List<Catalog.Row> rows = Catalog.parse(JSON).latestOnly().rows(null, "");
        assertEquals(6, rows.size());
        assertTrue(rows.get(0).header);
        assertEquals("ТВ", rows.get(0).title);
        assertEquals("Лайт", rows.get(1).title);
        assertEquals("Утилиты", rows.get(2).title);
        assertEquals("Без категории", rows.get(4).title);   // категория удалена — в «Без категории»
        assertEquals("Сирота", rows.get(5).title);
    }

    @Test
    public void rowsFilterByCategoryAndQuery() throws Exception {
        Catalog c = Catalog.parse(JSON).latestOnly();
        assertEquals(2, c.rows("ut", "").size());
        assertEquals(2, c.rows("", "").size());
        assertEquals(2, c.rows(null, "ПАМЯТЬ").size());      // поиск без учёта регистра, в описании
        assertEquals(0, c.rows("tv", "память").size());
    }

    @Test
    public void statusByInstalledVersion() throws Exception {
        Catalog.Item it = Catalog.parse(JSON).items.get(1);   // versionCode 2
        assertEquals(Catalog.Status.NOT_INSTALLED, Catalog.status(it, -1));
        assertEquals(Catalog.Status.UPDATE, Catalog.status(it, 1));
        assertEquals(Catalog.Status.CURRENT, Catalog.status(it, 2));
        assertEquals(Catalog.Status.CURRENT, Catalog.status(it, 9));
    }

    @Test
    public void formatsSizeAndAddress() {
        assertEquals("1.0 МБ", Catalog.size(1048576));
        assertEquals("2 КБ", Catalog.size(2000));
        assertEquals("1 КБ", Catalog.size(10));
        assertEquals("http://192.168.1.5:8080", Catalog.normalizeBase("  192.168.1.5:8080/ "));
        assertEquals("https://x.ru", Catalog.normalizeBase("https://x.ru//"));
        assertEquals("", Catalog.normalizeBase("  "));
    }
}
