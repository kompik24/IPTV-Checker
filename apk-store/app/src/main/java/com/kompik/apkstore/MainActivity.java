package com.kompik.apkstore;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity implements Installer.Listener {
    private static final int BG = 0xFF111318, FG = 0xFFE6E9EE, MUTED = 0xFF8A94A3, ACCENT = 0xFFFF8A24, CARD = 0xFF1B1F27;

    private SharedPreferences prefs;
    private Catalog catalog = new Catalog();
    private List<Catalog.Row> rows = new ArrayList<>();
    private String filterCat = null;          // null — все, "" — без категории
    private String query = "";
    private final Map<String, String> states = new HashMap<>();     // id приложения → «Загрузка 40%», «Установка…»
    private final Map<String, Long> installed = new HashMap<>();    // пакет → versionCode (нет ключа — не установлено)
    private final ExecutorService io = Executors.newFixedThreadPool(2);
    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView statusView;
    private RowAdapter adapter;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("store", MODE_PRIVATE);
        Installer.listener = this;
        buildUi();
        String cached = prefs.getString("catalog", "");
        if (!cached.isEmpty()) {
            try {
                apply(Catalog.parse(cached));
            } catch (Exception ignored) {
                // повреждённый кэш — загрузим заново
            }
        }
        if (server().isEmpty()) askServer(); else refresh();
    }

    @Override
    protected void onResume() {
        super.onResume();
        rebuild();   // вернулись из установщика или настроек
    }

    @Override
    protected void onDestroy() {
        if (Installer.listener == this) Installer.listener = null;
        io.shutdown();
        super.onDestroy();
    }

    // ------------------------------------------------------------------ интерфейс
    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        // Android 15 рисует приложения под системными панелями — отступаем сами.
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
        name.setText("APK Store");
        name.setTextColor(FG);
        name.setTextSize(20);
        bar.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(button("☰  Меню", v -> showMenu()));

        statusView = new TextView(this);
        statusView.setTextColor(MUTED);
        statusView.setTextSize(12);
        statusView.setPadding(dp(14), dp(2), dp(14), dp(6));

        ListView list = new ListView(this);
        list.setDivider(null);
        list.setSelector(new ColorDrawable(0x33FF8A24));
        list.setClipToPadding(false);
        adapter = new RowAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> {
            Catalog.Row r = rows.get(pos);
            if (!r.header) onItem(r.item);
        });
        list.setOnItemLongClickListener((p, v, pos, id) -> {
            Catalog.Row r = rows.get(pos);
            if (!r.header) details(r.item);
            return true;
        });

        root.addView(bar);
        root.addView(statusView);
        root.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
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
        float r = dp(8);
        StateListDrawable st = new StateListDrawable();
        st.addState(new int[]{android.R.attr.state_pressed}, shape(ACCENT, ACCENT, r));
        st.addState(new int[]{android.R.attr.state_focused}, shape(0xFF3A4150, ACCENT, r));
        st.addState(new int[]{}, shape(0xFF2A2F3A, 0xFF2A2F3A, r));
        b.setBackground(st);
        b.setOnClickListener(l);
        return b;
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    private EditText edit(String hint, String text, int type) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setText(text);
        e.setSingleLine(true);
        e.setInputType(type);
        return e;
    }

    private View pad(View... views) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        for (View v : views) box.addView(v, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return box;
    }

    // --------------------------------------------------------------------- меню
    private String categoryTitle() {
        if (filterCat == null) return "все";
        if (filterCat.isEmpty()) return "без категории";
        for (Catalog.Cat c : catalog.categories) if (c.id.equals(filterCat)) return c.name;
        return "все";
    }

    private void showMenu() {
        String[] items = {
                "Обновить список",
                "Категория: " + categoryTitle() + "…",
                query.isEmpty() ? "Поиск…" : "Поиск: «" + query + "»…",
                "Сервер…"};
        new AlertDialog.Builder(this).setTitle("Меню").setItems(items, (d, which) -> {
            switch (which) {
                case 0: refresh(); break;
                case 1: askCategory(); break;
                case 2: askSearch(); break;
                default: askServer(); break;
            }
        }).show();
    }

    private void askCategory() {
        final List<String> ids = new ArrayList<>();
        List<String> names = new ArrayList<>();
        ids.add(null);
        names.add("Все");
        for (Catalog.Cat c : catalog.categories) {
            ids.add(c.id);
            names.add(c.name);
        }
        ids.add("");
        names.add("Без категории");
        new AlertDialog.Builder(this).setTitle("Категория")
                .setItems(names.toArray(new String[0]), (d, which) -> {
                    filterCat = ids.get(which);
                    rebuild();
                }).show();
    }

    private void askSearch() {
        final EditText box = edit("Название или описание", query, InputType.TYPE_CLASS_TEXT);
        new AlertDialog.Builder(this).setTitle("Поиск").setView(pad(box))
                .setPositiveButton("Найти", (d, w) -> {
                    query = box.getText().toString().trim();
                    rebuild();
                })
                .setNeutralButton("Сбросить", (d, w) -> {
                    query = "";
                    rebuild();
                })
                .setNegativeButton("Отмена", null).show();
    }

    private String server() {
        return prefs.getString("server", "");
    }

    private void askServer() {
        final EditText url = edit("http://адрес:8080", server(), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        final EditText key = edit("Ключ доступа (если задан на сервере)", prefs.getString("key", ""), InputType.TYPE_CLASS_TEXT);
        new AlertDialog.Builder(this).setTitle("Сервер каталога")
                .setView(pad(url, key))
                .setPositiveButton("Сохранить", (d, w) -> {
                    prefs.edit().putString("server", Catalog.normalizeBase(url.getText().toString()))
                            .putString("key", key.getText().toString().trim())
                            .remove("catalog").apply();
                    catalog = new Catalog();
                    rebuild();
                    refresh();
                })
                .setNegativeButton("Отмена", null).show();
    }

    // ------------------------------------------------------------------- данные
    private void refresh() {
        final String base = server(), key = prefs.getString("key", "");
        if (base.isEmpty()) {
            askServer();
            return;
        }
        statusView.setText("Загрузка списка…");
        io.execute(() -> {
            try {
                final String json = Api.catalog(base, key);
                final Catalog c = Catalog.parse(json);
                prefs.edit().putString("catalog", json).apply();
                ui.post(() -> apply(c));
            } catch (final Exception e) {
                ui.post(() -> {
                    rebuild();
                    statusView.setText("Нет связи с сервером: " + e.getMessage()
                            + (catalog.items.isEmpty() ? "" : " · показан сохранённый список"));
                });
            }
        });
    }

    private void apply(Catalog c) {
        catalog = c.latestOnly();
        rebuild();
    }

    private long installedCode(String pkg) {
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(pkg, 0);
            return Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
        } catch (PackageManager.NameNotFoundException e) {
            return -1;
        }
    }

    private long installedOf(Catalog.Item it) {
        Long v = installed.get(it.pkg);
        return v == null ? -1 : v;
    }

    private void rebuild() {
        installed.clear();
        int updates = 0;
        for (Catalog.Item it : catalog.items) {
            long code = it.pkg.isEmpty() ? -1 : installedCode(it.pkg);
            if (code >= 0) installed.put(it.pkg, code);
            if (Catalog.status(it, code) == Catalog.Status.UPDATE) updates++;
        }
        rows = catalog.rows(filterCat, query);
        adapter.notifyDataSetChanged();
        if (server().isEmpty()) {
            statusView.setText("Откройте меню и укажите сервер");
        } else {
            int shown = 0;
            for (Catalog.Row r : rows) if (!r.header) shown++;
            statusView.setText("Приложений: " + shown + (updates > 0 ? " · обновлений: " + updates : "")
                    + (filterCat == null ? "" : " · " + categoryTitle())
                    + (query.isEmpty() ? "" : " · поиск «" + query + "»"));
        }
    }

    // ------------------------------------------------------------ установка
    private void onItem(final Catalog.Item it) {
        if (states.containsKey(it.id)) return;
        if (Catalog.status(it, installedOf(it)) == Catalog.Status.CURRENT) {
            Intent launch = getPackageManager().getLaunchIntentForPackage(it.pkg);
            if (launch != null) startActivity(launch); else toast("У этого приложения нет окна для запуска");
            return;
        }
        if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
            new AlertDialog.Builder(this).setTitle("Нужно разрешение")
                    .setMessage("Разрешите APK Store устанавливать приложения, затем вернитесь и нажмите ещё раз.")
                    .setPositiveButton("Открыть настройки", (d, w) -> startActivity(new Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName()))))
                    .setNegativeButton("Отмена", null).show();
            return;
        }
        setState(it.id, "Загрузка…");
        final String base = server(), key = prefs.getString("key", "");
        io.execute(() -> {
            try {
                File dir = new File(getCacheDir(), "apk");
                //noinspection ResultOfMethodCallIgnored
                dir.mkdirs();
                File f = new File(dir, it.id + ".apk");
                boolean cached = f.exists() && !it.sha256.isEmpty() && it.sha256.equalsIgnoreCase(Api.sha256(f));
                if (!cached) {
                    final int[] last = {-1};
                    Api.download(base, it.url, key, f, it.sha256, (done, total) -> {
                        int pct = total > 0 ? (int) (done * 100 / total) : -1;
                        if (pct != last[0]) {
                            last[0] = pct;
                            setState(it.id, pct >= 0 ? "Загрузка " + pct + "%" : "Загрузка " + Catalog.size(done));
                        }
                    });
                }
                setState(it.id, "Установка…");
                Installer.install(getApplicationContext(), f, it.id);
            } catch (final Exception e) {
                ui.post(() -> {
                    states.remove(it.id);
                    adapter.notifyDataSetChanged();
                    toast("Ошибка: " + e.getMessage());
                });
            }
        });
    }

    private void setState(final String id, final String text) {
        ui.post(() -> {
            states.put(id, text);
            adapter.notifyDataSetChanged();
        });
    }

    /** Итог установки от системного установщика. */
    @Override
    public void onResult(String itemId, boolean ok, String message) {
        if (itemId != null) {
            states.remove(itemId);
            if (ok) //noinspection ResultOfMethodCallIgnored
                new File(getCacheDir(), "apk/" + itemId + ".apk").delete();
        }
        toast(message);
        rebuild();
    }

    private void details(Catalog.Item it) {
        long code = installedOf(it);
        String text = it.pkg + "\nВерсия " + it.version + " (код " + it.versionCode + ")"
                + "\nРазмер " + Catalog.size(it.size)
                + "\nДобавлено " + new SimpleDateFormat("dd.MM.yyyy", Locale.ROOT).format(new Date(it.added * 1000))
                + (code >= 0 ? "\nУстановлена версия с кодом " + code : "\nНе установлена")
                + (it.notes.isEmpty() ? "" : "\n\n" + it.notes);
        new AlertDialog.Builder(this).setTitle(it.name).setMessage(text).setPositiveButton("OK", null).show();
    }

    // ------------------------------------------------------------------ список
    private final class RowAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return rows.size();
        }

        @Override
        public Object getItem(int position) {
            return rows.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public int getViewTypeCount() {
            return 2;
        }

        @Override
        public int getItemViewType(int position) {
            return rows.get(position).header ? 0 : 1;
        }

        @Override
        public boolean isEnabled(int position) {
            return !rows.get(position).header;
        }

        @Override
        public View getView(int position, View convert, ViewGroup parent) {
            Catalog.Row r = rows.get(position);
            if (r.header) return headerView(r, convert);
            return itemView(r.item, convert);
        }

        private View headerView(Catalog.Row r, View convert) {
            TextView t = convert instanceof TextView ? (TextView) convert : new TextView(MainActivity.this);
            t.setTextColor(ACCENT);
            t.setTextSize(13);
            t.setTypeface(Typeface.DEFAULT_BOLD);
            t.setPadding(dp(14), dp(14), dp(14), dp(4));
            t.setText(r.title.toUpperCase(Locale.ROOT) + "  ·  " + r.count);
            return t;
        }

        private View itemView(Catalog.Item it, View convert) {
            LinearLayout row;
            TextView title, sub, action;
            if (convert instanceof LinearLayout && convert.getTag() != null) {
                row = (LinearLayout) convert;
                TextView[] tv = (TextView[]) row.getTag();
                title = tv[0];
                sub = tv[1];
                action = tv[2];
            } else {
                row = new LinearLayout(MainActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(14), dp(10), dp(14), dp(10));
                LinearLayout col = new LinearLayout(MainActivity.this);
                col.setOrientation(LinearLayout.VERTICAL);
                title = new TextView(MainActivity.this);
                title.setTextColor(FG);
                title.setTextSize(16);
                title.setSingleLine(true);
                sub = new TextView(MainActivity.this);
                sub.setTextColor(MUTED);
                sub.setTextSize(12);
                sub.setMaxLines(2);
                col.addView(title);
                col.addView(sub);
                action = new TextView(MainActivity.this);
                action.setTextSize(13);
                action.setGravity(Gravity.CENTER);
                action.setPadding(dp(12), dp(7), dp(12), dp(7));
                row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                row.addView(action, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                row.setTag(new TextView[]{title, sub, action});
            }
            long code = installedOf(it);
            Catalog.Status st = Catalog.status(it, code);
            String state = states.get(it.id);
            title.setText(it.name + (it.version.isEmpty() ? "" : "  " + it.version));
            String info = Catalog.size(it.size);
            if (st == Catalog.Status.UPDATE) info += " · есть обновление";
            else if (st == Catalog.Status.CURRENT) info += " · установлено";
            if (!it.notes.isEmpty()) info += "\n" + it.notes;
            sub.setText(state != null ? state : info);
            String label;
            boolean filled = false;
            if (state != null) label = "…";
            else if (st == Catalog.Status.NOT_INSTALLED) { label = "Установить"; filled = true; }
            else if (st == Catalog.Status.UPDATE) { label = "Обновить"; filled = true; }
            else label = "Открыть";
            action.setText(label);
            action.setTextColor(filled ? BG : FG);
            action.setBackground(filled ? shape(ACCENT, ACCENT, dp(8)) : shape(CARD, 0xFF3A4150, dp(8)));
            return row;
        }
    }
}
