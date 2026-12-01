package com.kompik.iptvplayer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Список каналов: загрузка плейлиста, поиск, группы, избранное. Весь интерфейс собран в коде — без XML и библиотек. */
public class MainActivity extends Activity {
    private static final int REQ_FILE = 1;
    private static final int BG = 0xFF111318, FG = 0xFFFFFFFF, MUTED = 0xFF8A94A3, ACCENT = 0xFFFF8A24;
    private static final String CACHE = "playlist.m3u";
    private static final String EPG_CACHE = "epg.xml";

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private SharedPreferences prefs;
    private Set<String> favs = new HashSet<>();

    private TextView statusView;
    private ListView listView;
    private ChannelAdapter adapter;
    private String query = "";          // поиск (вводится из меню)
    private String headerEpg;           // адрес телепрограммы из заголовка плейлиста
    private boolean autoResume;         // при запуске открыть последний канал
    private final SimpleDateFormat hm = new SimpleDateFormat("HH:mm", Locale.ROOT);

    private List<Channel> shown = new ArrayList<>();
    private String group = null;        // null — все группы
    private boolean favOnly = false;
    private boolean opened = false;     // после возврата из плеера прокрутить к последнему каналу

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("p", MODE_PRIVATE);
        favs = new HashSet<>(prefs.getStringSet("fav", new HashSet<String>()));
        installCrashLog();
        buildUi();
        showLastCrash();
        boolean fromIntent = handleIntent(getIntent());
        if (!fromIntent) {
            autoResume = state == null;   // не повторять после поворота экрана
            loadCache();
        }
        String epgUrl = prefs.getString("epg", "");
        if (!epgUrl.isEmpty()) loadEpg(epgUrl, false);
    }

    /** Записывает причину падения в файл, чтобы показать её при следующем запуске. */
    private void installCrashLog() {
        final File f = new File(getFilesDir(), "crash.txt");
        final Thread.UncaughtExceptionHandler old = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try (java.io.PrintWriter w = new java.io.PrintWriter(f, "UTF-8")) {
                w.println(new Date() + "  поток: " + t.getName());
                e.printStackTrace(w);
            } catch (Throwable ignored) {
                // не удалось записать — падаем как обычно
            }
            if (old != null) old.uncaughtException(t, e);
        });
    }

    private void showLastCrash() {
        File f = new File(getFilesDir(), "crash.txt");
        if (!f.exists()) return;
        String text;
        try (InputStream in = new FileInputStream(f)) {
            text = M3u.decode(Net.readAll(in));
        } catch (IOException e) {
            text = "не удалось прочитать";
        }
        f.delete();
        if (text.length() > 1800) text = text.substring(0, 1800);
        new AlertDialog.Builder(this)
                .setTitle("Прошлый запуск завершился ошибкой")
                .setMessage(text)
                .setPositiveButton("OK", null)
                .show();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (opened) {
            opened = false;
            if (!shown.isEmpty()) listView.setSelection(Math.min(Playlist.pos, shown.size() - 1));
        }
    }

    @Override
    protected void onDestroy() {
        io.shutdown();
        super.onDestroy();
    }

    // ---------------------------------------------------------------- интерфейс
    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(0, 0, 0, 0);
        // Android 15 рисует приложения под системными панелями — отступаем сами (учитывает и клавиатуру).
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(14), dp(8), dp(10), dp(4));
        TextView name = new TextView(this);
        name.setText("IPTV Lite Ace");
        name.setTextColor(FG);
        name.setTextSize(20);
        bar.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(button("☰  Меню", v -> showMenu()));

        statusView = new TextView(this);
        statusView.setTextColor(MUTED);
        statusView.setTextSize(12);
        statusView.setPadding(dp(14), dp(2), dp(14), dp(4));
        statusView.setText("Откройте меню и добавьте плейлист");

        listView = new ListView(this);
        listView.setDivider(null);
        listView.setSelector(new ColorDrawable(0x33FF8A24));
        listView.setClipToPadding(false);
        adapter = new ChannelAdapter();
        listView.setAdapter(adapter);
        listView.setOnItemClickListener((p, v, position, id) -> play(position));
        listView.setOnItemLongClickListener((p, v, position, id) -> {
            toggleFavorite(shown.get(position));
            return true;
        });

        root.addView(bar);
        root.addView(statusView);
        root.addView(listView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
    }

    private EditText edit(String hint, String text, int inputType) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setText(text);
        e.setSingleLine(true);
        e.setInputType(inputType);
        e.setSelectAllOnFocus(true);
        return e;
    }

    private static GradientDrawable shape(int fill, int stroke, float radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(radius);
        g.setStroke(2, stroke);
        return g;
    }

    /** Кнопка с реакцией на нажатие и на фокус пульта. */
    private Button button(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(FG);
        b.setFocusable(true);
        float r = dp(8);
        StateListDrawable st = new StateListDrawable();
        st.addState(new int[]{android.R.attr.state_pressed}, shape(ACCENT, ACCENT, r));
        st.addState(new int[]{android.R.attr.state_focused}, shape(0xFF3A4150, ACCENT, r));
        st.addState(new int[]{}, shape(0xFF2A2F3A, 0xFF2A2F3A, r));
        b.setBackground(st);
        b.setOnClickListener(l);
        return b;
    }

    // ------------------------------------------------------------------- меню
    private void showMenu() {
        ArrayList<String> items = new ArrayList<>();
        items.add("Плейлист по ссылке…");
        items.add("Открыть файл…");
        items.add("Группы и избранное…");
        items.add(query.isEmpty() ? "Поиск…" : "Поиск: «" + query + "»…");
        items.add("Телепрограмма (XMLTV)…");
        new AlertDialog.Builder(this)
                .setTitle("Меню")
                .setItems(items.toArray(new String[0]), (d, which) -> {
                    switch (which) {
                        case 0: askUrl(); break;
                        case 1: pickFile(); break;
                        case 2: chooseGroup(); break;
                        case 3: askSearch(); break;
                        default: askEpg(); break;
                    }
                }).show();
    }

    private void askUrl() {
        final EditText box = edit("http://… .m3u / .m3u8", prefs.getString("url", ""),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        new AlertDialog.Builder(this)
                .setTitle("Ссылка на плейлист")
                .setView(pad(box))
                .setPositiveButton("Загрузить", (d, w) -> loadUrl(box.getText().toString()))
                .setNegativeButton("Отмена", null)
                .show();
    }

    private void askSearch() {
        final EditText box = edit("Название или группа", query, InputType.TYPE_CLASS_TEXT);
        box.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        new AlertDialog.Builder(this)
                .setTitle("Поиск")
                .setView(pad(box))
                .setPositiveButton("Найти", (d, w) -> {
                    query = box.getText().toString().trim();
                    refilter();
                    listView.setSelection(0);
                })
                .setNeutralButton("Сбросить", (d, w) -> {
                    query = "";
                    refilter();
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    private void askEpg() {
        String saved = prefs.getString("epg", "");
        if (saved.isEmpty() && headerEpg != null) saved = headerEpg;
        final EditText box = edit("http://… .xml / .xml.gz", saved,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        Epg e = Playlist.epg;
        String state = e == null ? "Не загружена." : "Загружена: каналов " + e.channels() + ".";
        new AlertDialog.Builder(this)
                .setTitle("Телепрограмма (XMLTV)")
                .setMessage(state + " Подходит ссылка на .xml или .xml.gz. Совпадение с каналами — по tvg-id или названию.")
                .setView(pad(box))
                .setPositiveButton("Загрузить", (d, w) -> {
                    String u = box.getText().toString().trim();
                    if (u.isEmpty()) return;
                    if (!u.contains("://")) u = "http://" + u;
                    prefs.edit().putString("epg", u).apply();
                    loadEpg(u, true);
                })
                .setNeutralButton("Убрать", (d, w) -> {
                    prefs.edit().remove("epg").apply();
                    new File(getFilesDir(), EPG_CACHE).delete();
                    Playlist.epg = null;
                    adapter.notifyDataSetChanged();
                    toast("Телепрограмма убрана");
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    private View pad(View v) {
        LinearLayout box = new LinearLayout(this);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(v, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return box;
    }

    // ------------------------------------------------------------------ загрузка
    private boolean handleIntent(Intent intent) {
        if (intent == null) return false;
        String action = intent.getAction();
        if (Intent.ACTION_VIEW.equals(action) && intent.getData() != null) {
            loadUri(intent.getData());
            return true;
        }
        if (Intent.ACTION_SEND.equals(action)) {
            String url = M3u.firstUrl(intent.getStringExtra(Intent.EXTRA_TEXT));
            if (url != null) {
                loadUrl(url);
                return true;
            }
            toast("В тексте нет ссылки");
        }
        return false;
    }

    private void loadUrl(String address) {
        String url = address.trim();
        if (url.isEmpty()) return;
        if (Ace.contentId(url) != null) {   // одиночная ссылка acestream://… — список из одного канала
            List<Channel> one = new ArrayList<>();
            one.add(new Channel("Ace " + Ace.contentId(url).substring(0, 8), url, "", null, null));
            loaded(one, "Ace Stream");
            return;
        }
        if (!url.contains("://")) url = "http://" + url;
        status("Загрузка…");
        final String target = url;
        io.execute(() -> {
            try {
                String text = Net.download(target);
                List<Channel> chs = parseText(text);
                if (!chs.isEmpty()) {
                    saveCache(text);
                    prefs.edit().putString("url", target).apply();
                }
                runOnUiThread(() -> loaded(chs, "Загружено"));
            } catch (Exception e) {
                runOnUiThread(() -> status("Не удалось загрузить: " + e.getMessage()));
            }
        });
    }

    private void loadUri(final Uri uri) {
        String scheme = uri.getScheme();
        if ("http".equals(scheme) || "https".equals(scheme)) {
            loadUrl(uri.toString());
            return;
        }
        status("Чтение файла…");
        io.execute(() -> {
            try {
                InputStream in = getContentResolver().openInputStream(uri);
                if (in == null) throw new IOException("файл недоступен");
                String text = M3u.decode(Net.readAll(in));
                List<Channel> chs = parseText(text);
                if (!chs.isEmpty()) saveCache(text);
                String label = uri.getLastPathSegment() == null ? "Файл" : uri.getLastPathSegment();
                runOnUiThread(() -> loaded(chs, label));
            } catch (Exception e) {
                runOnUiThread(() -> status("Не удалось прочитать файл: " + e.getMessage()));
            }
        });
    }

    private void loadCache() {
        io.execute(() -> {
            File f = new File(getFilesDir(), CACHE);
            if (!f.exists()) return;
            try {
                final List<Channel> chs = parseText(M3u.decode(Net.readAll(new FileInputStream(f))));
                runOnUiThread(() -> loaded(chs, "Из памяти"));
            } catch (IOException ignored) {
                // кэш повреждён — просто пустой список
            }
        });
    }

    private List<Channel> parseText(String text) {
        headerEpg = M3u.epgUrl(text);
        return M3u.parse(text);
    }

    private void saveCache(String text) {
        try (FileOutputStream out = new FileOutputStream(new File(getFilesDir(), CACHE))) {
            out.write(text.getBytes("UTF-8"));
        } catch (IOException ignored) {
            // не критично: список просто не сохранится между запусками
        }
    }

    private void loaded(List<Channel> chs, String label) {
        if (chs.isEmpty()) {
            status("Каналы не найдены (поддерживаются http, https, udp, acestream)");
            return;
        }
        Playlist.all = chs;
        group = null;
        favOnly = false;
        query = "";
        refilter();
        status(label + " · каналов: " + chs.size());
        if (prefs.getString("epg", "").isEmpty() && headerEpg != null) loadEpg(headerEpg, false);
        if (autoResume) {
            autoResume = false;
            resumeLast();
        }
    }

    /** При запуске сразу включаем канал, который смотрели последним. */
    private void resumeLast() {
        String last = prefs.getString("last", "");
        if (last.isEmpty()) return;
        for (int i = 0; i < shown.size(); i++) {
            if (shown.get(i).url.equals(last)) {
                play(i);
                return;
            }
        }
    }

    // ------------------------------------------------------------ телепрограмма
    private void loadEpg(final String url, final boolean force) {
        io.execute(() -> {
            File f = new File(getFilesDir(), EPG_CACHE);
            try {
                boolean fresh = f.exists() && System.currentTimeMillis() - f.lastModified() < 12 * 3600_000L;
                if (force || !fresh) Net.downloadToFile(url, f, 300L * 1024 * 1024);
                final Epg e;
                try (InputStream in = new FileInputStream(f)) {
                    e = Epg.parse(in, System.currentTimeMillis());
                }
                Playlist.epg = e;
                runOnUiThread(() -> {
                    adapter.notifyDataSetChanged();
                    toast("Телепрограмма: каналов " + e.channels());
                });
            } catch (Throwable ex) {   // в том числе OutOfMemoryError: телепрограмма не должна ронять приложение
                Playlist.epg = null;
                final String why = ex instanceof OutOfMemoryError ? "не хватает памяти" : String.valueOf(ex.getMessage());
                runOnUiThread(() -> toast("Телепрограмма не загружена: " + why));
            }
        });
    }

    private void pickFile() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        try {
            startActivityForResult(i, REQ_FILE);
        } catch (Exception e) {
            toast("Выбор файлов недоступен на этом устройстве");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_FILE && resultCode == RESULT_OK && data != null && data.getData() != null) {
            loadUri(data.getData());
        }
    }

    // ------------------------------------------------------- фильтры и избранное
    private void refilter() {
        String q = query.toLowerCase(Locale.ROOT);
        ArrayList<Channel> out = new ArrayList<>();
        for (Channel c : Playlist.all) {
            if (favOnly && !favs.contains(c.url)) continue;
            if (group != null && !group.equals(c.group)) continue;
            if (!q.isEmpty() && !c.searchKey.contains(q)) continue;
            out.add(c);
        }
        shown = out;
        adapter.notifyDataSetChanged();
        if (!Playlist.all.isEmpty()) {
            status("Показано " + out.size() + " из " + Playlist.all.size()
                    + (favOnly ? " · избранное" : group != null ? " · " + group : "")
                    + (q.isEmpty() ? "" : " · поиск «" + query + "»"));
        }
    }

    private void chooseGroup() {
        if (Playlist.all.isEmpty()) return;
        TreeSet<String> groups = new TreeSet<>();
        for (Channel c : Playlist.all) if (!c.group.isEmpty()) groups.add(c.group);
        final ArrayList<String> items = new ArrayList<>();
        items.add("Все группы");
        items.add("★ Избранное");
        items.addAll(groups);
        new AlertDialog.Builder(this)
                .setTitle("Группа")
                .setItems(items.toArray(new String[0]), (d, which) -> {
                    favOnly = which == 1;
                    group = which >= 2 ? items.get(which) : null;
                    refilter();
                    listView.setSelection(0);
                }).show();
    }

    private void toggleFavorite(Channel c) {
        HashSet<String> copy = new HashSet<>(favs);
        if (!copy.remove(c.url)) copy.add(c.url);
        favs = copy;
        prefs.edit().putStringSet("fav", copy).apply();
        toast(copy.contains(c.url) ? "★ В избранном" : "Убрано из избранного");
        if (favOnly) refilter(); else adapter.notifyDataSetChanged();
    }

    // ------------------------------------------------------------------ плеер
    private void play(int position) {
        if (position < 0 || position >= shown.size()) return;
        Playlist.queue = shown;
        Playlist.pos = position;
        prefs.edit().putString("last", shown.get(position).url).apply();
        opened = true;
        startActivity(new Intent(this, PlayerActivity.class));
    }

    // -------------------------------------------------------------- мелочи
    private void status(String text) {
        statusView.setText(text);
    }

    private void toast(String text) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null && getCurrentFocus() != null) {
            imm.hideSoftInputFromWindow(getCurrentFocus().getWindowToken(), 0);
        }
    }

    private final class ChannelAdapter extends BaseAdapter {
        @Override public int getCount() { return shown.size(); }
        @Override public Object getItem(int i) { return shown.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int i, View convert, ViewGroup parent) {
            TextView[] tv;
            LinearLayout row;
            if (convert == null) {
                row = new LinearLayout(MainActivity.this);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(dp(14), dp(10), dp(14), dp(10));
                TextView title = new TextView(MainActivity.this);
                title.setTextColor(FG);
                title.setTextSize(16);
                title.setSingleLine(true);
                title.setEllipsize(TextUtils.TruncateAt.END);
                TextView sub = new TextView(MainActivity.this);
                sub.setTextColor(MUTED);
                sub.setTextSize(12);
                sub.setSingleLine(true);
                row.addView(title);
                row.addView(sub);
                tv = new TextView[]{title, sub};
                row.setTag(tv);
            } else {
                row = (LinearLayout) convert;
                tv = (TextView[]) row.getTag();
            }
            Channel c = shown.get(i);
            tv[0].setText((favs.contains(c.url) ? "★ " : "") + c.name);
            tv[0].setTextColor(favs.contains(c.url) ? ACCENT : FG);
            String sub = c.group;
            Epg epg = Playlist.epg;
            if (epg != null) {
                Epg.Prog p = epg.current(c, System.currentTimeMillis());
                if (p != null) sub = hm.format(new Date(p.start)) + " " + p.title + (sub.isEmpty() ? "" : "  ·  " + sub);
            }
            tv[1].setText(sub);
            tv[1].setVisibility(sub.isEmpty() ? View.GONE : View.VISIBLE);
            return row;
        }
    }
}
