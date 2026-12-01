package com.kompik.iptvplayer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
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

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private SharedPreferences prefs;
    private Set<String> favs = new HashSet<>();

    private EditText urlBox, searchBox;
    private TextView statusView;
    private ListView listView;
    private Button groupButton;
    private ChannelAdapter adapter;

    private List<Channel> shown = new ArrayList<>();
    private String group = null;        // null — все группы
    private boolean favOnly = false;
    private boolean opened = false;     // после возврата из плеера прокрутить к последнему каналу

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("p", MODE_PRIVATE);
        favs = new HashSet<>(prefs.getStringSet("fav", new HashSet<String>()));
        buildUi();
        urlBox.setText(prefs.getString("url", ""));
        if (!handleIntent(getIntent())) loadCache();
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

        LinearLayout row1 = row();
        urlBox = edit("Ссылка на плейлист M3U / M3U8");
        urlBox.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        urlBox.setImeOptions(EditorInfo.IME_ACTION_GO);
        urlBox.setOnEditorActionListener((v, action, e) -> {
            loadUrl(urlBox.getText().toString());
            return true;
        });
        Button load = button("Загрузить", v -> loadUrl(urlBox.getText().toString()));
        row1.addView(urlBox, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row1.addView(load);

        LinearLayout row2 = row();
        searchBox = edit("Поиск");
        searchBox.setInputType(InputType.TYPE_CLASS_TEXT);
        searchBox.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchBox.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) { refilter(); }
        });
        groupButton = button("Группы", v -> chooseGroup());
        Button file = button("Файл", v -> pickFile());
        row2.addView(searchBox, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row2.addView(groupButton);
        row2.addView(file);

        statusView = new TextView(this);
        statusView.setTextColor(MUTED);
        statusView.setTextSize(12);
        statusView.setPadding(dp(14), dp(2), dp(14), dp(4));
        statusView.setText("Вставьте ссылку на плейлист или откройте файл");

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

        root.addView(row1);
        root.addView(row2);
        root.addView(statusView);
        root.addView(listView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(8), dp(4), dp(8), 0);
        return r;
    }

    private EditText edit(String hint) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setHintTextColor(MUTED);
        e.setTextColor(FG);
        e.setSingleLine(true);
        e.setTextSize(15);
        return e;
    }

    private Button button(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        return b;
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
        if (Ace.contentId(url) != null) {   // одиночная ссылка acestream://… — сразу список из одного канала
            urlBox.setText(url);
            hideKeyboard();
            List<Channel> one = new java.util.ArrayList<>();
            one.add(new Channel("Ace " + Ace.contentId(url).substring(0, 8), url, "", null, null));
            loaded(one, "Ace Stream");
            return;
        }
        if (!url.contains("://")) url = "http://" + url;
        urlBox.setText(url);
        hideKeyboard();
        status("Загрузка…");
        final String target = url;
        io.execute(() -> {
            try {
                String text = Net.download(target);
                List<Channel> chs = M3u.parse(text);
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
                List<Channel> chs = M3u.parse(text);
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
                final List<Channel> chs = M3u.parse(M3u.decode(Net.readAll(new FileInputStream(f))));
                runOnUiThread(() -> loaded(chs, "Из памяти"));
            } catch (IOException ignored) {
                // кэш повреждён — просто пустой список
            }
        });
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
        groupButton.setText("Группы");
        refilter();
        status(label + " · каналов: " + chs.size());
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
        String q = searchBox.getText().toString().trim().toLowerCase(Locale.ROOT);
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
                    + (favOnly ? " · избранное" : group != null ? " · " + group : ""));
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
                    groupButton.setText(which == 0 ? "Группы" : TextUtils.ellipsize(items.get(which),
                            groupButton.getPaint(), dp(90), TextUtils.TruncateAt.END));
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
            tv[1].setText(c.group);
            tv[1].setVisibility(c.group.isEmpty() ? View.GONE : View.VISIBLE);
            return row;
        }
    }
}
