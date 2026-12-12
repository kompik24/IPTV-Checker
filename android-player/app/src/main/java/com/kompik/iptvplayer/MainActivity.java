package com.kompik.iptvplayer;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.AdapterView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.ui.PlayerView;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final int PICK_M3U = 42;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final List<Channel> channels = new ArrayList<>();
    private final List<Channel> visible = new ArrayList<>();
    private final Set<String> favorites = new HashSet<>();
    private ExoPlayer player;
    private PlayerView playerView;
    private ArrayAdapter<String> adapter;
    private EditText playlistInput, searchInput;
    private TextView status;
    private ListView channelList;
    private boolean favoritesOnly = false;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(Color.rgb(20, 23, 28));
        getWindow().setNavigationBarColor(Color.BLACK);
        favorites.addAll(getPreferences(0).getStringSet("favorites", new HashSet<>()));
        buildUi();
        player = new ExoPlayer.Builder(this).build();
        playerView.setPlayer(player);
        player.addListener(new Player.Listener() {
            @Override public void onPlayerError(androidx.media3.common.PlaybackException error) {
                setStatus("Ошибка воспроизведения: " + error.getErrorCodeName());
            }
        });
        String last = getPreferences(0).getString("playlist", "");
        if (!last.isEmpty()) { playlistInput.setText(last); loadRemote(last); }
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(12), dp(10), dp(12), dp(8));
        root.setBackgroundColor(Color.rgb(20, 23, 28));

        TextView title = new TextView(this);
        title.setText("TVON");
        title.setTextColor(Color.rgb(242, 138, 53));
        title.setTextSize(25);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.setPadding(dp(4), dp(4), 0, dp(8));
        root.addView(title, new LinearLayout.LayoutParams(-1, dp(42)));

        LinearLayout sourceRow = new LinearLayout(this);
        playlistInput = new EditText(this);
        playlistInput.setSingleLine(true);
        playlistInput.setTextColor(Color.WHITE);
        playlistInput.setHintTextColor(Color.LTGRAY);
        playlistInput.setHint("Ссылка на M3U / M3U8");
        sourceRow.addView(playlistInput, new LinearLayout.LayoutParams(0, dp(48), 1));
        Button load = button("Загрузить");
        load.setContentDescription("Загрузить плейлист по ссылке");
        load.setOnClickListener(v -> loadRemote(playlistInput.getText().toString().trim()));
        sourceRow.addView(load);
        root.addView(sourceRow);

        LinearLayout actionRow = new LinearLayout(this);
        Button file = button("Открыть файл");
        file.setOnClickListener(v -> {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.setType("*/*");
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            startActivityForResult(intent, PICK_M3U);
        });
        Button fav = button("Избранное");
        fav.setOnClickListener(v -> { favoritesOnly = !favoritesOnly; fav.setText(favoritesOnly ? "Все каналы" : "Избранное"); filter(); });
        actionRow.addView(file, new LinearLayout.LayoutParams(0, dp(44), 1));
        actionRow.addView(fav, new LinearLayout.LayoutParams(0, dp(44), 1));
        root.addView(actionRow);

        playerView = new PlayerView(this);
        playerView.setUseController(true);
        root.addView(playerView, new LinearLayout.LayoutParams(-1, dp(210)));

        status = new TextView(this);
        status.setTextColor(Color.LTGRAY);
        status.setText("Загрузите плейлист или откройте файл");
        status.setTextSize(12);
        status.setPadding(dp(4), dp(6), dp(4), dp(6));
        root.addView(status);

        searchInput = new EditText(this);
        searchInput.setSingleLine(true);
        searchInput.setTextColor(Color.WHITE);
        searchInput.setHintTextColor(Color.LTGRAY);
        searchInput.setHint("Поиск канала");
        root.addView(searchInput, new LinearLayout.LayoutParams(-1, dp(44)));
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { filter(); }
            @Override public void afterTextChanged(Editable s) {}
        });

        channelList = new ListView(this);
        channelList.setFocusable(true);
        channelList.setFocusableInTouchMode(true);
        channelList.setSelector(android.R.color.darker_gray);
        adapter = new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, new ArrayList<>()) {
            @Override public View getView(int position, View convertView, ViewGroup parent) {
                TextView row = (TextView) super.getView(position, convertView, parent);
                row.setTextColor(Color.WHITE);
                row.setTextSize(17);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(16), dp(8), dp(12), dp(8));
                row.setMinHeight(dp(54));
                row.setBackgroundColor(Color.TRANSPARENT);
                return row;
            }
        };
        channelList.setAdapter(adapter);
        channelList.setOnItemClickListener((parent, view, position, id) -> play(visible.get(position)));
        channelList.setOnItemLongClickListener((parent, view, position, id) -> {
            Channel selected = visible.get(position);
            if (favorites.contains(selected.url)) {
                favorites.remove(selected.url);
                toast("Удалено из избранного");
            } else {
                favorites.add(selected.url);
                toast("Добавлено в избранное");
            }
            getPreferences(0).edit().putStringSet("favorites", new HashSet<>(favorites)).apply();
            filter();
            return true;
        });
        root.addView(channelList, new LinearLayout.LayoutParams(-1, 0, 1));
        channelList.requestFocus();
        setContentView(root);
    }

    private Button button(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setTextSize(14);
        b.setFocusable(true);
        b.setFocusableInTouchMode(true);
        b.setAllCaps(false);
        b.setBackgroundTintList(android.content.res.ColorStateList.valueOf(Color.rgb(230, 112, 38)));
        return b;
    }

    private void loadRemote(String address) {
        if (address.isEmpty()) { toast("Вставьте ссылку на плейлист"); return; }
        setStatus("Загрузка плейлиста…");
        getPreferences(0).edit().putString("playlist", address).apply();
        io.execute(() -> {
            try {
                java.net.HttpURLConnection connection = (java.net.HttpURLConnection) new URL(address).openConnection();
                connection.setConnectTimeout(12000);
                connection.setReadTimeout(20000);
                connection.setRequestProperty("User-Agent", "TVON/0.1.0");
                BufferedReader reader = new BufferedReader(new InputStreamReader(connection.getInputStream(), "UTF-8"));
                List<Channel> parsed = M3uParser.parse(reader);
                reader.close();
                connection.disconnect();
                runOnUiThread(() -> showChannels(parsed));
            } catch (Exception e) { runOnUiThread(() -> setStatus("Не удалось загрузить: " + e.getMessage())); }
        });
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == PICK_M3U && resultCode == RESULT_OK && data != null && data.getData() != null) {
            Uri uri = data.getData();
            setStatus("Чтение файла…");
            io.execute(() -> {
                try {
                    BufferedReader reader = new BufferedReader(new InputStreamReader(getContentResolver().openInputStream(uri), "UTF-8"));
                    List<Channel> parsed = M3uParser.parse(reader);
                    reader.close();
                    runOnUiThread(() -> showChannels(parsed));
                } catch (Exception e) { runOnUiThread(() -> setStatus("Не удалось прочитать файл: " + e.getMessage())); }
            });
        }
    }

    private void showChannels(List<Channel> parsed) {
        channels.clear();
        channels.addAll(parsed);
        filter();
        setStatus("Загружено каналов: " + channels.size() + " • удерживайте OK/нажатие для избранного");
        if (channelList != null && !visible.isEmpty()) channelList.requestFocus();
    }

    private void filter() {
        if (adapter == null) return;
        String query = searchInput == null ? "" : searchInput.getText().toString().toLowerCase();
        visible.clear();
        List<String> labels = new ArrayList<>();
        for (Channel channel : channels) {
            boolean matches = channel.name.toLowerCase().contains(query) || channel.group.toLowerCase().contains(query);
            if (matches && (!favoritesOnly || favorites.contains(channel.url))) {
                visible.add(channel);
                labels.add((favorites.contains(channel.url) ? "★  " : "") + channel.toString());
            }
        }
        adapter.clear();
        adapter.addAll(labels);
        adapter.notifyDataSetChanged();
    }

    private void play(Channel channel) {
        setStatus("Открываем: " + channel.name);
        if (AceStreamBridge.isAceLink(channel.url)) {
            AceStreamBridge.resolve(this, channel.url, new AceStreamBridge.Callback() {
                @Override public void onReady(String url) { startPlayback(url, channel.name); }
                @Override public void onError(String message) { setStatus(message); }
            });
        } else {
            startPlayback(channel.url, channel.name);
        }
    }

    private void startPlayback(String url, String name) {
        try {
            player.setMediaItem(MediaItem.fromUri(url));
            player.prepare();
            player.play();
            setStatus("Воспроизведение: " + name);
        } catch (Exception e) { setStatus("Ошибка запуска: " + e.getMessage()); }
    }

    private void setStatus(String message) { runOnUiThread(() -> status.setText(message)); }
    private void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }
    private int dp(int value) { return (int) (value * getResources().getDisplayMetrics().density + 0.5f); }

    @Override protected void onPause() {
        super.onPause();
        getPreferences(0).edit().putStringSet("favorites", new HashSet<>(favorites)).apply();
    }

    @Override protected void onDestroy() {
        if (player != null) { player.release(); player = null; }
        io.shutdownNow();
        super.onDestroy();
    }
}
