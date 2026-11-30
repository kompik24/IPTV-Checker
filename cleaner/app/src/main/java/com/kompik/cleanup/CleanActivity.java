package com.kompik.cleanup;

import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

/** Один экран: показывает занятую память, по нажатию (или сразу при запуске) закрывает фоновые приложения. */
public class CleanActivity extends Activity {
    private static final int BG = 0xFF111318, ACCENT = 0xFFFF8A24, MUTED = 0xFF8A94A3;
    private static final long SETTLE_MS = 1500;   // процессы завершаются не мгновенно — ждём перед замером

    private final Handler handler = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;
    private RocketView rocket;
    private TextView memText, status, hint, storageText;
    private ProgressBar bar;
    private Button clean;
    private CheckBox auto;
    private boolean busy;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("p", MODE_PRIVATE);
        buildUi();
        refreshMemory();
        clean.requestFocus();
        if (state == null && auto.isChecked()) {
            handler.postDelayed(new Runnable() {
                @Override public void run() { startClean(); }
            }, 400);
        }
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private TextView text(int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        if (bold) t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        return t;
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setPadding(dp(24), dp(16), dp(24), dp(16));
        // Android 15 рисует приложения под системными панелями — отступаем сами.
        if (Build.VERSION.SDK_INT >= 20) {
            root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
                @Override
                public WindowInsets onApplyWindowInsets(View v, WindowInsets in) {
                    v.setPadding(dp(24) + in.getSystemWindowInsetLeft(), dp(16) + in.getSystemWindowInsetTop(),
                            dp(24) + in.getSystemWindowInsetRight(), dp(16) + in.getSystemWindowInsetBottom());
                    return in;
                }
            });
        }

        rocket = new RocketView(this);
        root.addView(rocket, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        TextView title = text(26, ACCENT, true);
        title.setText("CleanUp");
        root.addView(title);

        memText = text(16, Color.WHITE, false);
        memText.setPadding(0, dp(6), 0, dp(6));
        root.addView(memText);

        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        root.addView(bar, new LinearLayout.LayoutParams(dp(320), dp(12)));

        status = text(18, Color.WHITE, true);
        status.setPadding(0, dp(12), 0, dp(2));
        root.addView(status);

        hint = text(12, MUTED, false);
        root.addView(hint);

        clean = new Button(this);
        clean.setText("Очистить");
        clean.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { startClean(); }
        });
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(dp(260), LinearLayout.LayoutParams.WRAP_CONTENT);
        bp.topMargin = dp(10);
        root.addView(clean, bp);

        auto = new CheckBox(this);
        auto.setText("Очищать при запуске");
        auto.setTextColor(MUTED);
        auto.setChecked(prefs.getBoolean("auto", true));
        auto.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean checked) {
                prefs.edit().putBoolean("auto", checked).commit();
            }
        });
        root.addView(auto);

        storageText = text(12, MUTED, false);
        storageText.setPadding(0, dp(6), 0, 0);
        root.addView(storageText);

        setContentView(root);
    }

    private void refreshMemory() {
        long total = Cleaner.totalRam(this);
        long avail = Cleaner.availableRam(this);
        if (total > 0) {
            memText.setText("Занято " + Fmt.size(total - avail) + " из " + Fmt.size(total)
                    + " · свободно " + Fmt.size(avail));
            bar.setProgress(Fmt.usedPercent(total, avail));
        } else {
            memText.setText("Свободно " + Fmt.size(avail));
        }
        long[] s = Cleaner.storage();
        storageText.setText(s[1] > 0 ? "Накопитель: свободно " + Fmt.size(s[0]) + " из " + Fmt.size(s[1]) : "");
    }

    private void startClean() {
        if (busy) return;
        busy = true;
        clean.setEnabled(false);
        status.setText("Очищаю…");
        hint.setText("");
        rocket.launch();
        final long before = Cleaner.availableRam(this);
        final int[] closed = new int[1];
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    closed[0] = Cleaner.cleanBackground(CleanActivity.this);
                } catch (Exception ignored) {
                    // не смогли — покажем результат по факту
                }
            }
        }).start();
        handler.postDelayed(new Runnable() {
            @Override public void run() { finishClean(before, closed[0]); }
        }, SETTLE_MS);
    }

    private void finishClean(long before, int closed) {
        busy = false;
        clean.setEnabled(true);
        clean.setText("Очистить ещё раз");
        clean.requestFocus();
        refreshMemory();
        long freed = Cleaner.availableRam(this) - before;
        if (freed > (8L << 20)) {
            status.setText("Освобождено ≈ " + Fmt.size(freed));
        } else {
            status.setText("Память уже в порядке");
        }
        StringBuilder h = new StringBuilder();
        if (closed > 0) h.append("Закрыто приложений: ").append(closed);
        if (Build.VERSION.SDK_INT >= 26) {
            if (h.length() > 0) h.append("\n");
            h.append("На Android 8+ система сама ограничивает фоновые приложения, эффект может быть небольшим");
        }
        hint.setText(h.toString());
    }
}
