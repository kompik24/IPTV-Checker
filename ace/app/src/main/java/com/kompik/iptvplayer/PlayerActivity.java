package com.kompik.iptvplayer;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.widget.Button;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.GestureDetector;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.hls.HlsMediaSource;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;

import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.Locale;
import java.util.List;

/**
 * Полноэкранный плеер. Переключение каналов: свайп вверх/вниз, кнопки «Назад/Далее»,
 * на пульте — стрелки вверх/вниз или CH+/CH−. Тап показывает/прячет панель.
 */
public class PlayerActivity extends Activity {
    private static final int MAX_RETRIES = 3;
    private static final long RETRY_DELAY_MS = 3000;
    private static final long OVERLAY_MS = 4000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private ExoPlayer player;
    private VideoFrame frame;
    private SurfaceView surface;
    private View overlay;
    private TextView title, info, status, epgView;
    private GestureDetector gestures;

    private final SimpleDateFormat hm = new SimpleDateFormat("HH:mm", Locale.ROOT);
    private int retries;
    private int gen;               // номер запуска: отсекает устаревшие ответы проверки движка
    private int aceWaits;
    private Button aceButton;
    private static final int MAX_ACE_WAITS = 10;
    private boolean altTried;      // уже пробовали другой тип источника (HLS <-> прямой поток)
    private boolean usingHls;
    private String videoInfo = "";

    private final Runnable hideOverlay = () -> overlay.setVisibility(View.GONE);
    private final Runnable retry = () -> {
        if (player != null && !Playlist.queue.isEmpty()) startPlayback(current(), usingHls);
    };

    // ------------------------------------------------------------- жизненный цикл
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (Playlist.queue.isEmpty()) {   // процесс был убит системой — список потерян
            finish();
            return;
        }
        Window w = getWindow();
        w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        w.setBackgroundDrawable(new ColorDrawable(Color.BLACK));
        if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            w.setAttributes(lp);
        }
        buildUi();
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (Playlist.queue.isEmpty()) return;
        initPlayer();
        play(Playlist.pos);
    }

    @Override
    protected void onStop() {
        handler.removeCallbacksAndMessages(null);
        releasePlayer();
        super.onStop();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) immersive();
    }

    // ---------------------------------------------------------------- интерфейс
    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        frame = new VideoFrame(this);
        surface = new SurfaceView(this);
        frame.addView(surface);
        root.addView(frame, new FrameLayout.LayoutParams(-1, -1));

        status = new TextView(this);
        status.setTextColor(Color.WHITE);
        status.setTextSize(16);
        status.setGravity(Gravity.CENTER);
        status.setShadowLayer(6, 0, 0, Color.BLACK);
        status.setPadding(dp(24), dp(24), dp(24), dp(24));
        FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER);
        root.addView(status, sp);

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(0x99000000);
        panel.setPadding(dp(16), dp(12), dp(16), dp(12));
        title = new TextView(this);
        title.setTextColor(Color.WHITE);
        title.setTextSize(18);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        info = new TextView(this);
        info.setTextColor(0xFFB8C0CC);
        info.setTextSize(12);
        info.setSingleLine(true);
        epgView = new TextView(this);
        epgView.setTextColor(0xFFFFD9B0);
        epgView.setTextSize(13);
        epgView.setPadding(0, dp(4), 0, 0);
        panel.addView(title);
        panel.addView(info);
        panel.addView(epgView);
        aceButton = new Button(this);
        aceButton.setText("Открыть в Ace Stream");
        aceButton.setAllCaps(false);
        aceButton.setFocusable(false);
        aceButton.setVisibility(View.GONE);
        aceButton.setOnClickListener(v -> openInAceStream());
        panel.addView(aceButton);
        overlay = panel;
        FrameLayout.LayoutParams op = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        root.addView(overlay, op);
        // Панель не должна уезжать под вырез и системные панели.
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            overlay.setPadding(dp(16) + insets.getSystemWindowInsetLeft(), dp(12) + insets.getSystemWindowInsetTop(),
                    dp(16) + insets.getSystemWindowInsetRight(), dp(12));
            return insets;
        });

        gestures = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }

            @Override public boolean onSingleTapUp(MotionEvent e) {
                toggleOverlay();
                return true;
            }

            @Override public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
                if (Math.abs(vy) > Math.abs(vx) && Math.abs(vy) > 900) {
                    step(vy < 0 ? 1 : -1);   // свайп вверх — следующий канал
                    return true;
                }
                return false;
            }
        });
        root.setOnTouchListener((v, e) -> gestures.onTouchEvent(e));
        setContentView(root);
    }

    private void toggleOverlay() {
        if (overlay.getVisibility() == View.VISIBLE) {
            handler.removeCallbacks(hideOverlay);
            overlay.setVisibility(View.GONE);
        } else {
            showOverlay();
        }
    }

    private void showOverlay() {
        overlay.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hideOverlay);
        handler.postDelayed(hideOverlay, OVERLAY_MS);
    }

    @SuppressWarnings("deprecation")
    private void immersive() {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                c.hide(WindowInsets.Type.systemBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
    }

    // --------------------------------------------------------------------- пульт
    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_CHANNEL_UP:
            case KeyEvent.KEYCODE_PAGE_UP:
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                step(-1);
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_CHANNEL_DOWN:
            case KeyEvent.KEYCODE_PAGE_DOWN:
            case KeyEvent.KEYCODE_MEDIA_NEXT:
                step(1);
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                toggleOverlay();
                return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_SPACE:
                if (player != null) player.setPlayWhenReady(!player.getPlayWhenReady());
                return true;
            default:
                return super.onKeyDown(keyCode, event);
        }
    }

    // ------------------------------------------------------------------- плеер
    private void initPlayer() {
        if (player != null) return;
        // Небольшие буферы: быстрый старт, быстрое переключение и мало памяти.
        DefaultLoadControl load = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(4000, 20000, 1000, 2000).build();
        player = new ExoPlayer.Builder(this).setLoadControl(load).build();
        player.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true);
        player.setVideoSurfaceView(surface);
        player.addListener(new Player.Listener() {
            @Override
            public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_BUFFERING) {
                    showStatus("Буферизация…");
                } else if (state == Player.STATE_READY) {
                    retries = 0;
                    aceWaits = 0;
                    showStatus(null);
                } else if (state == Player.STATE_ENDED) {
                    showStatus("Передача завершилась");
                }
            }

            @Override
            public void onVideoSizeChanged(VideoSize size) {
                if (size.width > 0 && size.height > 0) {
                    frame.setAspect(size.width * size.pixelWidthHeightRatio / size.height);
                    videoInfo = size.width + "×" + size.height;
                    refreshInfo();
                }
            }

            @Override
            public void onPlayerError(PlaybackException e) {
                handleError(e);
            }
        });
    }

    private void releasePlayer() {
        if (player != null) {
            player.release();
            player = null;
        }
    }

    private Channel current() {
        List<Channel> q = Playlist.queue;
        return q.get(Math.max(0, Math.min(Playlist.pos, q.size() - 1)));
    }

    private void step(int dir) {
        int n = Playlist.queue.size();
        if (n == 0) return;
        play((Playlist.pos + dir + n) % n);
    }

    private void play(int pos) {
        if (Playlist.queue.isEmpty() || player == null) return;
        Playlist.pos = pos;
        retries = 0;
        aceWaits = 0;
        gen++;
        altTried = false;
        handler.removeCallbacks(retry);
        Channel c = current();
        startPlayback(c, Ace.isAce(c.url) || c.url.toLowerCase().contains(".m3u8"));
    }

    private void startPlayback(Channel c, boolean hls) {
        usingHls = hls;
        videoInfo = "";
        title.setText(c.name);
        refreshInfo();
        boolean ace = Ace.isAce(c.url);
        aceButton.setVisibility(ace ? View.VISIBLE : View.GONE);
        showOverlay();
        if (ace) {
            startAce(c, hls);
            return;
        }
        showStatus("Подключение…");
        begin(c, c.url, hls, 10000);
    }

    /** Ace Stream: сначала проверяем, что движок запущен, затем играем адрес движка. */
    private void startAce(final Channel c, final boolean hls) {
        final String id = Ace.contentId(c.url);
        if (id == null) {
            showStatus("Некорректная ссылка acestream://");
            return;
        }
        showStatus("Проверка движка Ace Stream…");
        final int my = ++gen;
        new Thread(() -> {
            final boolean alive = Ace.isEngineAlive();
            handler.post(() -> {
                if (my != gen || player == null) return;   // канал уже сменили или плеер закрыт
                if (alive) {
                    showStatus("Запуск трансляции (может занять до 30 с)…");
                    begin(c, Ace.playbackUrl(id, hls), hls, 30000);
                } else if (aceWaits < MAX_ACE_WAITS) {
                    aceWaits++;
                    showStatus("Движок Ace Stream не запущен.\nОткройте приложение Ace Stream и вернитесь сюда.\nПовтор " + aceWaits + " из " + MAX_ACE_WAITS + "…");
                    showOverlay();
                    handler.postDelayed(retry, RETRY_DELAY_MS);
                } else {
                    showStatus("Движок Ace Stream недоступен.\nУстановите и запустите Ace Stream,\nлибо нажмите «Открыть в Ace Stream».");
                    showOverlay();
                }
            });
        }, "ace-check").start();
    }

    private void openInAceStream() {
        String id = Ace.contentId(current().url);
        if (id == null) return;
        try {
            startActivity(new Intent(Ace.ACTION_START_CONTENT, Uri.parse("acestream:?content_id=" + id)));
        } catch (Exception e) {
            showStatus("Приложение Ace Stream не установлено");
        }
    }

    private void begin(Channel c, String url, boolean hls, int timeoutMs) {
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setUserAgent(c.userAgent != null ? c.userAgent : Net.USER_AGENT)
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(timeoutMs)
                .setReadTimeoutMs(timeoutMs);
        if (c.referrer != null) {
            http.setDefaultRequestProperties(Collections.singletonMap("Referer", c.referrer));
        }
        DataSource.Factory ds = new DefaultDataSource.Factory(this, http);
        MediaItem item = MediaItem.fromUri(url);
        MediaSource source = hls
                ? new HlsMediaSource.Factory(ds).createMediaSource(item)
                : new ProgressiveMediaSource.Factory(ds).createMediaSource(item);
        player.setMediaSource(source);
        player.prepare();
        player.play();
    }

    private void handleError(PlaybackException e) {
        int code = e.errorCode;
        boolean format = code == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED
                || code == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED
                || code == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED
                || code == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED;
        if (format && !altTried) {
            // Адрес без «.m3u8», но это HLS (или наоборот): один раз пробуем другой тип источника.
            altTried = true;
            startPlayback(current(), !usingHls);
            return;
        }
        if (code == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
            player.seekToDefaultPosition();
            player.prepare();
            return;
        }
        if (retries < MAX_RETRIES) {
            retries++;
            showStatus("Нет сигнала. Повтор " + retries + " из " + MAX_RETRIES + "…");
            handler.postDelayed(retry, RETRY_DELAY_MS);
        } else {
            showStatus("Канал недоступен\nСвайп вверх или вниз — другой канал");
            showOverlay();
        }
    }

    private void showStatus(String text) {
        if (text == null) {
            status.setVisibility(View.GONE);
        } else {
            status.setText(text);
            status.setVisibility(View.VISIBLE);
        }
    }

    private void refreshInfo() {
        String pos = (Playlist.pos + 1) + " / " + Playlist.queue.size();
        info.setText(videoInfo.isEmpty() ? pos : pos + " · " + videoInfo);
        Epg epg = Playlist.epg;
        StringBuilder sb = new StringBuilder();
        if (epg != null && !Playlist.queue.isEmpty()) {
            long now = System.currentTimeMillis();
            Channel c = current();
            Epg.Prog p = epg.current(c, now);
            if (p != null) {
                sb.append("Сейчас: ").append(hm.format(new Date(p.start))).append('–')
                        .append(hm.format(new Date(p.stop))).append("  ").append(p.title);
            }
            Epg.Prog n = epg.next(c, now);
            if (n != null) {
                if (sb.length() > 0) sb.append('\n');
                sb.append("Далее: ").append(hm.format(new Date(n.start))).append("  ").append(n.title);
            }
        }
        epgView.setText(sb);
        epgView.setVisibility(sb.length() == 0 ? View.GONE : View.VISIBLE);
    }
}
