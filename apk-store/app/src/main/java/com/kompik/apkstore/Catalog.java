package com.kompik.apkstore;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Каталог с сервера: категории и приложения. Без Android-зависимостей, проверяется юнит-тестами. */
final class Catalog {
    static final class Cat {
        final String id, name;

        Cat(String id, String name) {
            this.id = id;
            this.name = name;
        }
    }

    static final class Item {
        String id = "", name = "", pkg = "", version = "", category = "", notes = "", url = "", sha256 = "";
        long versionCode, size, added;
    }

    /** Строка списка: заголовок категории или приложение. */
    static final class Row {
        final boolean header;
        final String title;
        final int count;
        final Item item;

        Row(String title, int count) {
            this.header = true;
            this.title = title;
            this.count = count;
            this.item = null;
        }

        Row(Item item) {
            this.header = false;
            this.title = item.name;
            this.count = 0;
            this.item = item;
        }
    }

    enum Status { NOT_INSTALLED, UPDATE, CURRENT }

    final List<Cat> categories = new ArrayList<>();
    final List<Item> items = new ArrayList<>();

    static Catalog parse(String json) throws JSONException {
        JSONObject root = new JSONObject(json);
        Catalog c = new Catalog();
        JSONArray cats = root.optJSONArray("categories");
        for (int i = 0; cats != null && i < cats.length(); i++) {
            JSONObject o = cats.getJSONObject(i);
            c.categories.add(new Cat(o.optString("id"), o.optString("name")));
        }
        JSONArray apps = root.optJSONArray("apps");
        for (int i = 0; apps != null && i < apps.length(); i++) {
            JSONObject o = apps.getJSONObject(i);
            Item it = new Item();
            it.id = o.optString("id");
            it.name = o.optString("name");
            it.pkg = o.optString("package");
            it.version = o.optString("version");
            it.category = o.optString("category");
            it.notes = o.optString("notes");
            it.url = o.optString("url");
            it.sha256 = o.optString("sha256");
            it.versionCode = o.optLong("version_code");
            it.size = o.optLong("size");
            it.added = o.optLong("added");
            if (!it.id.isEmpty() && !it.url.isEmpty()) c.items.add(it);
        }
        return c;
    }

    private static String key(Item it) {
        return (it.pkg.isEmpty() ? it.name : it.pkg).toLowerCase(Locale.ROOT);
    }

    /** Оставляет у каждого приложения только самую новую версию (на сервере могут лежать старые). */
    Catalog latestOnly() {
        Map<String, Item> best = new HashMap<>();
        for (Item it : items) {
            Item cur = best.get(key(it));
            if (cur == null || it.versionCode > cur.versionCode
                    || (it.versionCode == cur.versionCode && it.added > cur.added)) {
                best.put(key(it), it);
            }
        }
        Catalog out = new Catalog();
        out.categories.addAll(categories);
        for (Item it : items) if (best.get(key(it)) == it) out.items.add(it);
        return out;
    }

    private boolean knownCategory(String id) {
        for (Cat c : categories) if (c.id.equals(id)) return true;
        return false;
    }

    /**
     * Список для экрана. filterCat: null — все категории, "" — без категории, иначе id категории.
     * query — поиск по названию, пакету и описанию.
     */
    List<Row> rows(String filterCat, String query) {
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        List<Row> out = new ArrayList<>();
        List<Cat> order = new ArrayList<>(categories);
        order.add(new Cat("", "Без категории"));
        for (Cat cat : order) {
            if (filterCat != null && !filterCat.equals(cat.id)) continue;
            List<Item> group = new ArrayList<>();
            for (Item it : items) {
                String itemCat = knownCategory(it.category) ? it.category : "";
                if (!itemCat.equals(cat.id)) continue;
                if (!q.isEmpty() && !(it.name + "\n" + it.pkg + "\n" + it.notes).toLowerCase(Locale.ROOT).contains(q)) continue;
                group.add(it);
            }
            if (group.isEmpty()) continue;
            Collections.sort(group, (a, b) -> a.name.compareToIgnoreCase(b.name));
            out.add(new Row(cat.name, group.size()));
            for (Item it : group) out.add(new Row(it));
        }
        return out;
    }

    /** installedCode < 0 — приложение не установлено. */
    static Status status(Item it, long installedCode) {
        if (installedCode < 0) return Status.NOT_INSTALLED;
        return it.versionCode > installedCode ? Status.UPDATE : Status.CURRENT;
    }

    static String size(long bytes) {
        if (bytes >= 1024L * 1024) return String.format(Locale.ROOT, "%.1f МБ", bytes / 1048576.0);
        return Math.max(1, Math.round(bytes / 1024.0)) + " КБ";
    }

    /** Адрес сервера из поля ввода: добавляет http://, убирает пробелы и конечные «/». */
    static String normalizeBase(String s) {
        if (s == null) return "";
        s = s.trim();
        if (s.isEmpty()) return "";
        if (!s.contains("://")) s = "http://" + s;
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }
}
