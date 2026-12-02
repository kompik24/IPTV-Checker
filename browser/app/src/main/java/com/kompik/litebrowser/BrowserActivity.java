package com.kompik.litebrowser;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.app.DownloadManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebViewDatabase;
import android.webkit.URLUtil;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Окно браузера: вкладки, адресная строка, табло, меню. Обычный и инкогнито-режим отличаются только incognito(). */
public abstract class BrowserActivity extends Activity {
    abstract boolean incognito();

    private static final int BG = 0xFF111318, FG = 0xFFE6E9EE, MUTED = 0xFF8A94A3, ACCENT = 0xFFFF8A24, CARD = 0xFF1B1F27;
    private static final int BG_INCOGNITO = 0xFF241A33, ACCENT_INCOGNITO = 0xFFB388FF;
    private static final String DESKTOP_UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";
    private static final int REQ_FILE = 11, REQ_STORAGE = 12;

    private static final class Tab {
        WebView web;
        boolean home = true;
        String title = "";
        String url = "";
    }

    private SharedPreferences prefs;                       // только в обычном режиме
    private List<SearchEngine> engines = new ArrayList<>();
    private SearchEngine engine;
    private List<Dial.Tile> dial = new ArrayList<>();
    private final ArrayList<Tab> tabs = new ArrayList<>();
    private int cur = -1;
    private boolean desktop;
    private File iconDir;
    private final Set<String> iconTried = new HashSet<>();
    private final Map<String, Bitmap> iconCache = new HashMap<>();
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private FrameLayout content;
    private EditText address;
    private ProgressBar progress;
    private TextView backBtn, fwdBtn, tabsBtn, engineChip;
    private LinearLayout homeView;
    private GridView grid;
    private TileAdapter tileAdapter;
    private View customView;
    private WebChromeClient.CustomViewCallback customCb;
    private ValueCallback<Uri[]> fileCallback;
    private String[] pendingDownload;
    private Dialog tabsDialog;

    // ---------------------------------------------------------------- жизненный цикл
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (incognito()) getWindow().setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE);
        iconDir = new File(getFilesDir(), "icons");
        Intent in = getIntent();
        engines = SearchEngine.defaults();
        if (incognito()) {
            // Общий файл настроек между процессами ненадёжен, поэтому всё нужное приходит в Intent.
            String name = in.getStringExtra("engine_name"), tpl = in.getStringExtra("engine_tpl");
            engine = name != null && SearchEngine.validTemplate(tpl) ? new SearchEngine(name, tpl) : engines.get(0);
            dial = orDefault(Dial.fromJson(in.getStringExtra("dial")));
        } else {
            prefs = getSharedPreferences("browser", MODE_PRIVATE);
            loadSettings();
        }
        buildUi();
        String url = incomingUrl(in);
        Tab t = addTab();
        if (url != null) load(url);
        else if (t.home) refreshChrome();
    }

    private static List<Dial.Tile> orDefault(List<Dial.Tile> l) {
        return l == null ? Dial.defaults() : l;
    }

    private String incomingUrl(Intent in) {
        String u = in.getDataString();
        return u != null ? u : in.getStringExtra("url");
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        String url = incomingUrl(intent);
        if (url != null) {
            addTab();
            load(url);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        CookieManager.getInstance().flush();
        Tab t = current();
        if (t != null && t.web != null) t.web.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        Tab t = current();
        if (t != null && t.web != null) t.web.onResume();
    }

    @Override
    protected void onDestroy() {
        if (tabsDialog != null) tabsDialog.dismiss();
        for (Tab t : tabs) destroyWeb(t);
        io.shutdown();
        super.onDestroy();
        if (incognito() && isFinishing()) wipeAndExit();
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        if (grid != null) grid.setNumColumns(columns());
    }

    // ------------------------------------------------------------------- настройки
    private void loadSettings() {
        String custom = prefs.getString("engine_custom", "");
        int tab = custom.indexOf('\t');
        if (tab > 0 && SearchEngine.validTemplate(custom.substring(tab + 1))) {
            engines.add(new SearchEngine(custom.substring(0, tab), custom.substring(tab + 1)));
        }
        String name = prefs.getString("engine", "");
        engine = engines.get(0);
        for (SearchEngine e : engines) if (e.name.equals(name)) engine = e;
        dial = orDefault(Dial.fromJson(prefs.getString("dial", "")));
    }

    private void saveDial() {
        if (prefs != null) prefs.edit().putString("dial", Dial.toJson(dial)).apply();
    }

    // ------------------------------------------------------------------ интерфейс
    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private int accent() {
        return incognito() ? ACCENT_INCOGNITO : ACCENT;
    }

    private static GradientDrawable shape(int fill, int stroke, float radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(radius);
        g.setStroke(2, stroke);
        return g;
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    private StateListDrawable pressable(int normal, int stroke, float r) {
        StateListDrawable st = new StateListDrawable();
        st.addState(new int[]{android.R.attr.state_pressed}, shape(accent(), accent(), r));
        st.addState(new int[]{android.R.attr.state_focused}, shape(0xFF3A4150, accent(), r));
        st.addState(new int[]{}, shape(normal, stroke, r));
        return st;
    }

    private TextView barButton(String text, View.OnClickListener l) {
        TextView b = new TextView(this);
        b.setText(text);
        b.setTextColor(FG);
        b.setTextSize(22);
        b.setGravity(Gravity.CENTER);
        b.setFocusable(true);
        b.setBackground(pressable(0x00000000, 0x00000000, dp(10)));
        b.setOnClickListener(l);
        return b;
    }

    private void buildUi() {
        final int bar = incognito() ? BG_INCOGNITO : BG;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(bar);
        // Android 15 рисует приложения под системными панелями — отступаем сами (учитывает и клавиатуру).
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });

        address = new EditText(this);
        address.setSingleLine(true);
        address.setTextColor(FG);
        address.setHintTextColor(MUTED);
        address.setTextSize(15);
        address.setSelectAllOnFocus(true);
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        address.setImeOptions(EditorInfo.IME_ACTION_GO | 0x1000000);   // 0x1000000 — не обучать клавиатуру (Android 8+)
        address.setBackground(shape(CARD, 0xFF2A2F3A, dp(20)));
        address.setPadding(dp(16), dp(8), dp(16), dp(8));
        address.setOnEditorActionListener((v, action, e) -> {
            if (action == EditorInfo.IME_ACTION_GO || (e != null && e.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                // Текст читаем до снятия фокуса: потеря фокуса перерисовывает строку и стирает ввод.
                String typed = address.getText().toString();
                hideKeyboard();
                address.clearFocus();
                load(typed);
                return true;
            }
            return false;
        });
        address.setOnFocusChangeListener((v, focus) -> {
            if (!focus) refreshChrome();
        });
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44));
        ap.setMargins(dp(10), dp(8), dp(10), dp(6));

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.getProgressDrawable().setColorFilter(accent(), android.graphics.PorterDuff.Mode.SRC_IN);
        progress.setVisibility(View.GONE);

        content = new FrameLayout(this);
        content.setBackgroundColor(BG);
        buildHome();

        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setBackgroundColor(bar);
        backBtn = barButton("‹", v -> toolbarBack());
        fwdBtn = barButton("›", v -> {
            Tab t = current();
            if (t != null && t.web != null && t.web.canGoForward()) t.web.goForward();
        });
        TextView homeBtn = barButton("⌂", v -> showHome());
        tabsBtn = barButton("1", v -> showTabs());
        tabsBtn.setTextSize(15);
        tabsBtn.setTypeface(Typeface.DEFAULT_BOLD);
        TextView menuBtn = barButton("⋮", v -> showMenu());
        for (TextView b : new TextView[]{backBtn, fwdBtn, homeBtn, tabsBtn, menuBtn}) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(52), 1f);
            lp.setMargins(dp(2), dp(2), dp(2), dp(2));
            nav.addView(b, lp);
        }

        root.addView(address, ap);
        root.addView(progress, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)));
        root.addView(content, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(nav, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(root);
        updateEngineUi();
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(address.getWindowToken(), 0);
    }

    // ------------------------------------------------------------------- табло
    private int columns() {
        float widthDp = getResources().getDisplayMetrics().widthPixels / getResources().getDisplayMetrics().density;
        return Math.max(2, (int) (widthDp / 110));
    }

    private void buildHome() {
        homeView = new LinearLayout(this);
        homeView.setOrientation(LinearLayout.VERTICAL);
        homeView.setBackgroundColor(incognito() ? BG_INCOGNITO : BG);

        TextView title = new TextView(this);
        title.setTextColor(FG);
        title.setTextSize(22);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setGravity(Gravity.CENTER);
        title.setText(incognito() ? "Режим инкогнито" : "Lite Browser");
        title.setPadding(dp(16), dp(18), dp(16), dp(4));
        homeView.addView(title);

        if (incognito()) {
            TextView note = new TextView(this);
            note.setTextColor(MUTED);
            note.setTextSize(13);
            note.setGravity(Gravity.CENTER);
            note.setText("История, куки и данные сайтов не сохраняются и удаляются при закрытии.\nСкачанные файлы остаются на устройстве.");
            note.setPadding(dp(24), 0, dp(24), dp(6));
            homeView.addView(note);
        }

        engineChip = new TextView(this);
        engineChip.setTextColor(FG);
        engineChip.setTextSize(14);
        engineChip.setGravity(Gravity.CENTER);
        engineChip.setPadding(dp(18), dp(9), dp(18), dp(9));
        engineChip.setFocusable(true);
        engineChip.setBackground(pressable(CARD, 0xFF3A4150, dp(20)));
        engineChip.setOnClickListener(v -> askEngine());
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cp.gravity = Gravity.CENTER_HORIZONTAL;
        cp.setMargins(0, dp(10), 0, dp(10));
        homeView.addView(engineChip, cp);

        grid = new GridView(this);
        grid.setNumColumns(columns());
        grid.setVerticalSpacing(dp(16));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setPadding(dp(8), dp(6), dp(8), dp(16));
        grid.setClipToPadding(false);
        tileAdapter = new TileAdapter();
        grid.setAdapter(tileAdapter);
        grid.setSelector(new android.graphics.drawable.ColorDrawable(0x00000000));
        grid.setOnItemClickListener((p, v, pos, id) -> {
            if (pos < dial.size()) load(dial.get(pos).url);
            else askTile(-1);
        });
        grid.setOnItemLongClickListener((p, v, pos, id) -> {
            if (pos < dial.size() && !incognito()) tileMenu(pos);
            return true;
        });
        homeView.addView(grid, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
    }

    private void updateEngineUi() {
        if (engineChip != null) engineChip.setText("Поиск: " + engine.name + "  ▾");
        if (address != null) address.setHint("Поиск в " + engine.name + " или адрес сайта");
    }

    private Bitmap iconFor(Dial.Tile t) {
        String host = Urls.host(t.url);
        if (iconCache.containsKey(host)) return iconCache.get(host);
        Bitmap b = Icons.load(iconDir, t.url);
        iconCache.put(host, b);
        return b;
    }

    /** Подгружает значки сайтов, которых ещё нет (в инкогнито сеть без нужды не трогаем). */
    private void fetchMissingIcons() {
        if (incognito()) return;
        for (final Dial.Tile t : dial) {
            final String host = Urls.host(t.url);
            if (host.isEmpty() || iconTried.contains(host) || Icons.file(iconDir, t.url).exists()) continue;
            iconTried.add(host);
            try {
                io.execute(() -> {
                    if (Icons.fetch(iconDir, t.url)) ui.post(() -> {
                        iconCache.remove(host);
                        tileAdapter.notifyDataSetChanged();
                    });
                });
            } catch (RuntimeException ignored) {
                // активность закрывается
            }
        }
    }

    private void refreshHome() {
        tileAdapter.notifyDataSetChanged();
        fetchMissingIcons();
    }

    private final class TileAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return dial.size() + (incognito() ? 0 : 1);
        }

        @Override
        public Object getItem(int position) {
            return position;
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convert, ViewGroup parent) {
            boolean add = position >= dial.size();
            Dial.Tile tile = add ? null : dial.get(position);
            LinearLayout col = new LinearLayout(BrowserActivity.this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(Gravity.CENTER_HORIZONTAL);

            int size = dp(80);
            FrameLayout box = new FrameLayout(BrowserActivity.this);
            Bitmap bmp = add ? null : iconFor(tile);
            int color = add ? CARD : Dial.color(Urls.host(tile.url));
            box.setBackground(shape(bmp != null ? Color.WHITE : color, add ? 0xFF3A4150 : color, dp(20)));
            if (bmp != null) {
                android.widget.ImageView img = new android.widget.ImageView(BrowserActivity.this);
                img.setImageBitmap(bmp);
                img.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
                img.setPadding(dp(12), dp(12), dp(12), dp(12));
                box.addView(img, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            } else {
                TextView letter = new TextView(BrowserActivity.this);
                letter.setText(add ? "+" : Dial.letter(tile.title));
                letter.setTextColor(add ? MUTED : Color.WHITE);
                letter.setTextSize(add ? 36 : 34);
                letter.setTypeface(Typeface.DEFAULT_BOLD);
                letter.setGravity(Gravity.CENTER);
                box.addView(letter, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }
            col.addView(box, new LinearLayout.LayoutParams(size, size));

            TextView name = new TextView(BrowserActivity.this);
            name.setText(add ? "Добавить" : tile.title);
            name.setTextColor(add ? MUTED : FG);
            name.setTextSize(12);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            name.setGravity(Gravity.CENTER);
            name.setPadding(dp(4), dp(6), dp(4), 0);
            col.addView(name, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return col;
        }
    }

    private void tileMenu(final int index) {
        new AlertDialog.Builder(this).setTitle(dial.get(index).title)
                .setItems(new String[]{"Изменить", "Удалить"}, (d, which) -> {
                    if (which == 0) {
                        askTile(index);
                    } else {
                        dial.remove(index);
                        saveDial();
                        refreshHome();
                    }
                }).show();
    }

    private void askTile(final int index) {
        Dial.Tile old = index >= 0 ? dial.get(index) : null;
        final EditText title = field("Название", old == null ? "" : old.title, InputType.TYPE_CLASS_TEXT);
        final EditText url = field("Адрес сайта", old == null ? "" : old.url, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        new AlertDialog.Builder(this).setTitle(old == null ? "Новая плитка" : "Изменить плитку")
                .setView(form(title, url))
                .setPositiveButton("Сохранить", (d, w) -> {
                    String u = Dial.normalizeUrl(url.getText().toString());
                    if (u.isEmpty()) return;
                    String t = title.getText().toString().trim();
                    if (t.isEmpty()) t = Urls.host(u);
                    Dial.Tile tile = new Dial.Tile(t, u);
                    if (index >= 0) dial.set(index, tile); else dial.add(tile);
                    saveDial();
                    refreshHome();
                })
                .setNegativeButton("Отмена", null).show();
    }

    private EditText field(String hint, String text, int type) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setText(text);
        e.setSingleLine(true);
        e.setInputType(type);
        return e;
    }

    private View form(View... views) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        for (View v : views) box.addView(v, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return box;
    }

    // ---------------------------------------------------------------- поисковик
    private void askEngine() {
        final List<String> names = new ArrayList<>();
        int checked = 0;
        for (int i = 0; i < engines.size(); i++) {
            names.add(engines.get(i).name);
            if (engines.get(i).name.equals(engine.name)) checked = i;
        }
        names.add("Своя…");
        new AlertDialog.Builder(this).setTitle("Поисковая система")
                .setSingleChoiceItems(names.toArray(new String[0]), checked, (d, which) -> {
                    d.dismiss();
                    if (which < engines.size()) {
                        engine = engines.get(which);
                        if (prefs != null) prefs.edit().putString("engine", engine.name).apply();
                        updateEngineUi();
                    } else {
                        askCustomEngine();
                    }
                }).setNegativeButton("Отмена", null).show();
    }

    private void askCustomEngine() {
        String custom = prefs == null ? "" : prefs.getString("engine_custom", "");
        int tab = custom.indexOf('\t');
        final EditText name = field("Название", tab > 0 ? custom.substring(0, tab) : "", InputType.TYPE_CLASS_TEXT);
        final EditText tpl = field("https://сайт/search?q=%s", tab > 0 ? custom.substring(tab + 1) : "",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        new AlertDialog.Builder(this).setTitle("Своя поисковая система")
                .setMessage("В адресе вместо запроса поставьте %s")
                .setView(form(name, tpl))
                .setPositiveButton("Сохранить", (d, w) -> {
                    String t = tpl.getText().toString().trim(), n = name.getText().toString().trim();
                    if (!SearchEngine.validTemplate(t)) {
                        toast("Адрес должен начинаться с http(s):// и содержать один %s");
                        return;
                    }
                    if (n.isEmpty()) n = Urls.host(t);
                    if (prefs != null) prefs.edit().putString("engine_custom", n + "\t" + t).putString("engine", n).apply();
                    // пользовательская система — всегда последняя в списке
                    while (engines.size() > SearchEngine.defaults().size()) engines.remove(engines.size() - 1);
                    engine = new SearchEngine(n, t);
                    engines.add(engine);
                    updateEngineUi();
                })
                .setNegativeButton("Отмена", null).show();
    }

    // ---------------------------------------------------------------- вкладки
    private Tab current() {
        return cur >= 0 && cur < tabs.size() ? tabs.get(cur) : null;
    }

    private Tab addTab() {
        Tab t = new Tab();
        tabs.add(t);
        select(tabs.size() - 1);
        return t;
    }

    private void select(int i) {
        Tab old = current();
        if (old != null && old.web != null) old.web.onPause();
        content.removeAllViews();
        cur = i;
        Tab t = tabs.get(i);
        if (t.home || t.web == null) {
            content.addView(homeView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            refreshHome();
        } else {
            content.addView(t.web, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            t.web.onResume();
        }
        refreshChrome();
    }

    private void ensureWeb(Tab t) {
        if (t.web == null) t.web = createWeb(t);
        if (t.home) {
            t.home = false;
            if (t == current()) select(cur);
        }
    }

    private void destroyWeb(Tab t) {
        if (t.web == null) return;
        ViewGroup parent = (ViewGroup) t.web.getParent();
        if (parent != null) parent.removeView(t.web);
        t.web.stopLoading();
        t.web.destroy();
        t.web = null;
    }

    private void closeTab(int i) {
        destroyWeb(tabs.get(i));
        tabs.remove(i);
        if (tabs.isEmpty()) {
            if (incognito()) {
                finish();
                return;
            }
            cur = -1;
            addTab();
            return;
        }
        int next = i < cur ? cur - 1 : Math.min(cur, tabs.size() - 1);
        if (i <= cur) {
            cur = -1;
            select(Math.max(0, Math.min(next, tabs.size() - 1)));
        } else {
            refreshChrome();
        }
    }

    private void showHome() {
        Tab t = current();
        if (t == null) return;
        destroyWeb(t);
        t.home = true;
        t.url = "";
        t.title = "";
        select(cur);
    }

    private void showTabs() {
        final ListView list = new ListView(this);
        final BaseAdapter adapter = new BaseAdapter() {
            @Override public int getCount() { return tabs.size(); }
            @Override public Object getItem(int p) { return p; }
            @Override public long getItemId(int p) { return p; }

            @Override
            public View getView(final int p, View convert, ViewGroup parent) {
                Tab t = tabs.get(p);
                LinearLayout row = new LinearLayout(BrowserActivity.this);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(16), dp(12), dp(8), dp(12));
                TextView title = new TextView(BrowserActivity.this);
                String name = t.home ? "Табло" : (t.title.isEmpty() ? t.url : t.title);
                title.setText((p == cur ? "● " : "") + name);
                title.setSingleLine(true);
                title.setEllipsize(TextUtils.TruncateAt.END);
                title.setTextSize(15);
                TextView close = new TextView(BrowserActivity.this);
                close.setText("✕");
                close.setTextSize(18);
                close.setPadding(dp(14), dp(4), dp(14), dp(4));
                close.setOnClickListener(v -> {
                    closeTab(p);
                    if (tabs.isEmpty() || isFinishing()) {
                        if (tabsDialog != null) tabsDialog.dismiss();
                        return;
                    }
                    notifyDataSetChanged();
                });
                row.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                row.addView(close);
                return row;
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> {
            tabsDialog.dismiss();
            select(pos);
        });
        tabsDialog = new AlertDialog.Builder(this).setTitle("Вкладки (" + tabs.size() + ")")
                .setView(list)
                .setPositiveButton("Новая вкладка", (d, w) -> addTab())
                .setNegativeButton("Закрыть", null).create();
        tabsDialog.show();
    }

    // -------------------------------------------------------------------- меню
    private void showMenu() {
        final List<String> items = new ArrayList<>();
        final List<Runnable> actions = new ArrayList<>();
        items.add("Новая вкладка");
        actions.add(this::addTab);
        if (!incognito()) {
            items.add("Новая вкладка инкогнито");
            actions.add(() -> openIncognito(null));
        }
        items.add("Поисковая система…");
        actions.add(this::askEngine);
        if (!incognito()) {
            items.add("Добавить на табло");
            actions.add(this::addCurrentToDial);
        }
        items.add(desktop ? "✓ Версия для ПК" : "Версия для ПК");
        actions.add(this::toggleDesktop);
        items.add("Поделиться ссылкой");
        actions.add(this::share);
        if (incognito()) {
            items.add("Закрыть инкогнито");
            actions.add(this::finish);
        } else {
            items.add("Очистить данные сайтов");
            actions.add(this::clearData);
        }
        new AlertDialog.Builder(this).setTitle(incognito() ? "Инкогнито" : "Меню")
                .setItems(items.toArray(new String[0]), (d, which) -> actions.get(which).run()).show();
    }

    private void addCurrentToDial() {
        Tab t = current();
        if (t == null || t.home || t.url.isEmpty() || !Urls.isWeb(t.url)) {
            toast("Сначала откройте сайт");
            return;
        }
        String title = t.title.isEmpty() ? Urls.host(t.url) : t.title;
        dial.add(new Dial.Tile(title, t.url));
        saveDial();
        toast("Добавлено на табло");
        if (t.web != null) maybeSaveIcon(t.url, t.web.getFavicon());
    }

    private void toggleDesktop() {
        desktop = !desktop;
        for (Tab t : tabs) {
            if (t.web != null) {
                applyAgent(t.web.getSettings());
                t.web.reload();
            }
        }
    }

    private void applyAgent(WebSettings s) {
        s.setUserAgentString(desktop ? DESKTOP_UA : null);
    }

    private void share() {
        Tab t = current();
        if (t == null || t.home || t.url.isEmpty()) {
            toast("Нечем делиться: откройте сайт");
            return;
        }
        Intent i = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, t.url);
        startActivity(Intent.createChooser(i, "Поделиться ссылкой"));
    }

    private void clearData() {
        new AlertDialog.Builder(this).setTitle("Очистить данные сайтов?")
                .setMessage("Будут удалены куки, кэш и данные сайтов. Придётся заново входить на сайты.")
                .setPositiveButton("Очистить", (d, w) -> {
                    CookieManager.getInstance().removeAllCookies(null);
                    WebStorage.getInstance().deleteAllData();
                    WebViewDatabase.getInstance(this).clearHttpAuthUsernamePassword();
                    for (Tab t : tabs) {
                        if (t.web != null) {
                            t.web.clearCache(true);
                            t.web.clearHistory();
                        }
                    }
                    toast("Данные сайтов удалены");
                })
                .setNegativeButton("Отмена", null).show();
    }

    // ---------------------------------------------------------------- инкогнито
    private void openIncognito(final String url) {
        final Runnable go = () -> {
            Intent i = new Intent(this, IncognitoActivity.class)
                    .putExtra("engine_name", engine.name).putExtra("engine_tpl", engine.template)
                    .putExtra("dial", Dial.toJson(dial));
            if (url != null) i.putExtra("url", url);
            startActivity(i);
        };
        if (Build.VERSION.SDK_INT < 28) {
            new AlertDialog.Builder(this).setTitle("Инкогнито на старом Android")
                    .setMessage("На Android 8 и старше хранилище нельзя полностью отделить от обычного. "
                            + "При закрытии инкогнито будут удалены куки и данные сайтов, в том числе обычных вкладок.")
                    .setPositiveButton("Продолжить", (d, w) -> go.run())
                    .setNegativeButton("Отмена", null).show();
        } else {
            go.run();
        }
    }

    /** Стирает данные процесса «Инкогнито» и завершает его: ничего не остаётся ни в памяти, ни на диске. */
    private void wipeAndExit() {
        final CookieManager cm = CookieManager.getInstance();
        try {
            WebStorage.getInstance().deleteAllData();
            WebViewDatabase.getInstance(getApplicationContext()).clearHttpAuthUsernamePassword();
            cm.removeAllCookies(ok -> {
                cm.flush();
                killSelf();
            });
        } catch (RuntimeException e) {
            killSelf();
            return;
        }
        ui.postDelayed(this::killSelf, 1500);   // страховка: колбэк мог не прийти
    }

    private void killSelf() {
        deleteTree(new File(getApplicationInfo().dataDir, "app_webview_incognito"));
        deleteTree(new File(getCacheDir(), "WebView"));
        android.os.Process.killProcess(android.os.Process.myPid());
    }

    private static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    // -------------------------------------------------------------- навигация
    private void load(String input) {
        String url = Urls.resolve(input, engine);
        if (url.isEmpty()) return;
        Tab t = current();
        if (t == null) return;
        ensureWeb(t);
        t.url = url;
        t.web.loadUrl(url);
        refreshChrome();
    }

    private void toolbarBack() {
        Tab t = current();
        if (t == null || t.web == null || t.home) return;
        if (t.web.canGoBack()) t.web.goBack(); else showHome();
    }

    @Override
    public void onBackPressed() {
        if (customView != null) {
            hideCustomView();
            return;
        }
        if (address.hasFocus()) {
            address.clearFocus();
            hideKeyboard();
            return;
        }
        Tab t = current();
        if (t != null && t.web != null && !t.home) {
            if (t.web.canGoBack()) {
                t.web.goBack();
            } else if (tabs.size() > 1) {
                closeTab(cur);
            } else {
                showHome();
            }
            return;
        }
        if (tabs.size() > 1) closeTab(cur); else finish();
    }

    private void refreshChrome() {
        Tab t = current();
        boolean web = t != null && t.web != null && !t.home;
        if (!address.hasFocus()) address.setText(web ? t.url : "");
        backBtn.setAlpha(web ? 1f : 0.35f);
        fwdBtn.setAlpha(web && t.web.canGoForward() ? 1f : 0.35f);
        tabsBtn.setText(String.valueOf(tabs.size()));
        if (!web) progress.setVisibility(View.GONE);
    }

    private void maybeSaveIcon(String pageUrl, Bitmap icon) {
        if (incognito() || icon == null || pageUrl == null) return;
        String host = Urls.host(pageUrl);
        for (Dial.Tile t : dial) {
            if (Urls.host(t.url).equals(host)) {
                File f = Icons.file(iconDir, t.url);
                if (f != null && !f.exists()) {
                    Icons.save(iconDir, t.url, icon);
                    iconCache.remove(host);
                    tileAdapter.notifyDataSetChanged();
                }
                return;
            }
        }
    }

    // ------------------------------------------------------------------- WebView
    private WebView createWeb(final Tab tab) {
        WebView w = new WebView(this);
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setSupportMultipleWindows(true);
        s.setJavaScriptCanOpenWindowsAutomatically(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        applyAgent(s);
        if (incognito()) {
            s.setCacheMode(WebSettings.LOAD_NO_CACHE);
            //noinspection deprecation
            s.setSaveFormData(false);
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, false);
        w.setWebViewClient(new Client(tab));
        w.setWebChromeClient(new Chrome(tab));
        w.setDownloadListener(new DownloadListener() {
            @Override
            public void onDownloadStart(String url, String ua, String cd, String mime, long len) {
                download(url, ua, cd, mime);
            }
        });
        return w;
    }

    private boolean handleExternal(String url) {
        if (Urls.isWeb(url)) return false;
        try {
            Intent i;
            if (url.startsWith("intent:")) {
                i = Intent.parseUri(url, Intent.URI_INTENT_SCHEME);
                i.addCategory(Intent.CATEGORY_BROWSABLE);
                i.setComponent(null);     // нельзя указывать чужие внутренние экраны
                i.setSelector(null);
            } else {
                i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            }
            startActivity(i);
        } catch (Exception e) {
            toast("Нет приложения для этой ссылки");
        }
        return true;
    }

    private final class Client extends WebViewClient {
        private final Tab tab;

        Client(Tab tab) {
            this.tab = tab;
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
            return handleExternal(r.getUrl().toString());
        }

        @SuppressWarnings("deprecation")
        @Override
        public boolean shouldOverrideUrlLoading(WebView v, String url) {
            return handleExternal(url);
        }

        @Override
        public void onPageStarted(WebView v, String url, Bitmap icon) {
            tab.url = url;
            if (tab == current()) {
                progress.setVisibility(View.VISIBLE);
                refreshChrome();
            }
        }

        @Override
        public void onPageFinished(WebView v, String url) {
            tab.url = url;
            tab.title = v.getTitle() == null ? "" : v.getTitle();
            if (tab == current()) refreshChrome();
        }

        @Override
        public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
            if (r.isForMainFrame()) showError(v, r.getUrl().toString(), String.valueOf(e.getDescription()));
        }

        @SuppressWarnings("deprecation")
        @Override
        public void onReceivedError(WebView v, int code, String description, String failingUrl) {
            if (Build.VERSION.SDK_INT < 23) showError(v, failingUrl, description);
        }
    }

    private void showError(WebView v, String url, String reason) {
        String safeUrl = TextUtils.htmlEncode(url == null ? "" : url);
        String html = "<html><head><meta name='viewport' content='width=device-width,initial-scale=1'></head>"
                + "<body style='font-family:sans-serif;padding:28px;color:#222'>"
                + "<h2>Не удалось открыть страницу</h2><p>" + TextUtils.htmlEncode(reason) + "</p>"
                + "<p style='color:#888;word-break:break-all'>" + safeUrl + "</p>"
                + "<p><a href=\"" + safeUrl + "\">Повторить</a></p></body></html>";
        v.loadDataWithBaseURL(url, html, "text/html", "UTF-8", url);
    }

    private final class Chrome extends WebChromeClient {
        private final Tab tab;

        Chrome(Tab tab) {
            this.tab = tab;
        }

        @Override
        public void onProgressChanged(WebView v, int p) {
            if (tab != current()) return;
            progress.setProgress(p);
            progress.setVisibility(p >= 100 ? View.GONE : View.VISIBLE);
        }

        @Override
        public void onReceivedTitle(WebView v, String title) {
            tab.title = title == null ? "" : title;
        }

        @Override
        public void onReceivedIcon(WebView v, Bitmap icon) {
            maybeSaveIcon(v.getUrl(), icon);
        }

        @Override
        public boolean onCreateWindow(WebView v, boolean isDialog, boolean isUserGesture, Message resultMsg) {
            if (!isUserGesture) return false;   // всплывающие окна без нажатия блокируем
            Tab nt = addTab();
            ensureWeb(nt);
            ((WebView.WebViewTransport) resultMsg.obj).setWebView(nt.web);
            resultMsg.sendToTarget();
            return true;
        }

        @Override
        public void onCloseWindow(WebView v) {
            int i = tabs.indexOf(tab);
            if (i >= 0) closeTab(i);
        }

        @Override
        public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams params) {
            if (fileCallback != null) fileCallback.onReceiveValue(null);
            fileCallback = cb;
            try {
                startActivityForResult(params.createIntent(), REQ_FILE);
            } catch (Exception e) {
                fileCallback = null;
                return false;
            }
            return true;
        }

        @Override
        public void onShowCustomView(View view, CustomViewCallback callback) {
            if (customView != null) {
                callback.onCustomViewHidden();
                return;
            }
            customView = view;
            customCb = callback;
            ((FrameLayout) getWindow().getDecorView()).addView(view, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        }

        @Override
        public void onHideCustomView() {
            hideCustomView();
        }
    }

    private void hideCustomView() {
        if (customView == null) return;
        ((FrameLayout) getWindow().getDecorView()).removeView(customView);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
        customView = null;
        if (customCb != null) customCb.onCustomViewHidden();
        customCb = null;
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        if (req == REQ_FILE && fileCallback != null) {
            fileCallback.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res, data));
            fileCallback = null;
            return;
        }
        super.onActivityResult(req, res, data);
    }

    // ---------------------------------------------------------------- загрузки
    private void download(String url, String ua, String cd, String mime) {
        if (Build.VERSION.SDK_INT >= 23 && Build.VERSION.SDK_INT <= 28
                && checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            pendingDownload = new String[]{url, ua, cd, mime};
            requestPermissions(new String[]{android.Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_STORAGE);
            return;
        }
        try {
            String name = URLUtil.guessFileName(url, cd, mime);
            DownloadManager.Request r = new DownloadManager.Request(Uri.parse(url));
            if (mime != null && !mime.isEmpty()) r.setMimeType(mime);
            r.addRequestHeader("User-Agent", ua);
            String cookie = CookieManager.getInstance().getCookie(url);
            if (cookie != null) r.addRequestHeader("Cookie", cookie);
            r.setTitle(name);
            r.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            r.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);
            ((DownloadManager) getSystemService(DOWNLOAD_SERVICE)).enqueue(r);
            toast("Загрузка: " + name);
        } catch (Exception e) {
            toast("Не удалось начать загрузку");
        }
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] results) {
        super.onRequestPermissionsResult(req, perms, results);
        if (req == REQ_STORAGE && pendingDownload != null) {
            String[] p = pendingDownload;
            pendingDownload = null;
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) download(p[0], p[1], p[2], p[3]);
            else toast("Без доступа к памяти файл сохранить нельзя");
        }
    }
}
