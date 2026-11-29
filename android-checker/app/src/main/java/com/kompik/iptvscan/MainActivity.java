package com.kompik.iptvscan;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public class MainActivity extends Activity {
    private static final int PICK_PLAYLIST = 41;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private final List<Channel> channels = new ArrayList<>();
    private ExecutorService pool;
    private LinearLayout listBox;
    private TextView summary, fileName;
    private ProgressBar progress;
    private Button startButton, stopButton;
    private int finished = 0, working = 0, failed = 0, unknown = 0;

    private static class Channel {
        String name, url, status = "Ожидает проверки";
        TextView view;
        Channel(String n, String u) { name=n; url=u; }
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        buildUi();
    }

    private int dp(float v) { return (int)(v * getResources().getDisplayMetrics().density + 0.5f); }
    private TextView text(String value, int size) {
        TextView t = new TextView(this); t.setText(value); t.setTextSize(size);
        t.setTextColor(0xff333333); t.setPadding(dp(12), dp(8), dp(12), dp(8)); return t;
    }
    private Button button(String value) {
        Button b = new Button(this); b.setText(value); b.setAllCaps(false); return b;
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14),dp(12),dp(14),dp(8)); root.setBackgroundColor(0xfff4f5f6);
        TextView title = text("IPTV SCAN", 24); title.setTextColor(0xffe87519); title.setGravity(Gravity.CENTER);
        root.addView(title);
        fileName = text("Плейлист не выбран", 14); root.addView(fileName);
        Button choose = button("Выбрать M3U / M3U8"); root.addView(choose);
        choose.setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT); i.setType("*/*");
            i.addCategory(Intent.CATEGORY_OPENABLE); startActivityForResult(i, PICK_PLAYLIST);
        });
        LinearLayout actions = new LinearLayout(this); actions.setOrientation(LinearLayout.HORIZONTAL);
        startButton = button("Начать проверку"); stopButton = button("Остановить");
        actions.addView(startButton, new LinearLayout.LayoutParams(0, -2, 1));
        actions.addView(stopButton, new LinearLayout.LayoutParams(0, -2, 1)); root.addView(actions);
        startButton.setOnClickListener(v -> startCheck());
        stopButton.setEnabled(false); stopButton.setOnClickListener(v -> stopCheck());
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100); root.addView(progress);
        summary = text("Загрузите плейлист для начала", 14); root.addView(summary);
        ScrollView scroll = new ScrollView(this);
        listBox = new LinearLayout(this); listBox.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(listBox); root.addView(scroll, new LinearLayout.LayoutParams(-1,0,1));
        setContentView(root);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request,result,data);
        if (request != PICK_PLAYLIST || result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        try {
            List<Channel> loaded = parsePlaylist(uri);
            channels.clear(); channels.addAll(loaded); listBox.removeAllViews();
            for (Channel c : channels) addChannelRow(c);
            fileName.setText("Каналов загружено: " + channels.size());
            summary.setText(channels.isEmpty() ? "В плейлисте не найдены ссылки на потоки" : "Готово к проверке · " + channels.size() + " каналов");
            progress.setProgress(0);
        } catch (Exception e) { Toast.makeText(this, "Не удалось прочитать плейлист: " + e.getMessage(), Toast.LENGTH_LONG).show(); }
    }

    private List<Channel> parsePlaylist(Uri uri) throws Exception {
        List<Channel> out = new ArrayList<>(); String pending = null;
        try (InputStream in = getContentResolver().openInputStream(uri);
             BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line=br.readLine()) != null) {
                line=line.trim(); if (line.isEmpty()) continue;
                if (line.startsWith("#EXTINF")) {
                    int comma=line.lastIndexOf(','); pending = comma >= 0 ? line.substring(comma+1).trim() : "Канал " + (out.size()+1);
                    if (pending.isEmpty()) pending = "Канал " + (out.size()+1);
                } else if (!line.startsWith("#") && (line.startsWith("http://") || line.startsWith("https://"))) {
                    out.add(new Channel(pending == null ? "Канал " + (out.size()+1) : pending, line)); pending=null;
                }
            }
        }
        return out;
    }

    private void addChannelRow(Channel c) {
        c.view = text(c.name + "\n" + c.status, 14);
        c.view.setBackgroundColor(0xffffffff);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1,-2); p.bottomMargin=dp(5);
        listBox.addView(c.view,p);
    }
    private void setStatus(Channel c, String status, int color) {
        c.status=status; c.view.setText(c.name + "\n" + status); c.view.setTextColor(color);
    }
    private void startCheck() {
        if (channels.isEmpty()) { Toast.makeText(this,"Сначала выберите M3U-плейлист",Toast.LENGTH_SHORT).show(); return; }
        cancelled.set(false); finished=working=failed=unknown=0; progress.setProgress(0);
        startButton.setEnabled(false); stopButton.setEnabled(true);
        for (Channel c: channels) setStatus(c,"Проверяется…",0xff555555);
        pool=Executors.newFixedThreadPool(6);
        for (Channel c: channels) pool.submit(() -> {
            Probe result=probe(c.url);
            main.post(() -> {
                if (cancelled.get()) { setStatus(c,"Не проверен (остановлено)",0xff777777); }
                else if (result.kind==0) { working++; setStatus(c,"РАБОТАЕТ · " + result.detail,0xff16803c); }
                else if (result.kind==1) { failed++; setStatus(c,"НЕ РАБОТАЕТ · " + result.detail,0xffc62828); }
                else { unknown++; setStatus(c,"НЕ УДАЛОСЬ ПРОВЕРИТЬ · " + result.detail,0xffb26a00); }
                finished++; progress.setProgress((int)(finished*100f/channels.size()));
                summary.setText("Проверено: "+finished+"/"+channels.size()+"   Работает: "+working+"   Ошибка: "+failed+"   Неизвестно: "+unknown);
                if (finished==channels.size()) finishCheck();
            });
        });
    }
    private void stopCheck() {
        cancelled.set(true); if (pool != null) pool.shutdownNow();
        stopButton.setEnabled(false); startButton.setEnabled(true);
        summary.setText("Проверка остановлена. Уже полученные результаты сохранены.");
    }
    private void finishCheck() {
        if (pool != null) pool.shutdown(); startButton.setEnabled(true); stopButton.setEnabled(false);
        summary.setText("Готово · Работает: "+working+" · Не работает: "+failed+" · Не удалось проверить: "+unknown);
    }

    private static class Probe { int kind; String detail; Probe(int k,String d){kind=k;detail=d;} }
    private Probe probe(String address) {
        try {
            HttpURLConnection c=(HttpURLConnection)new URL(address).openConnection();
            c.setRequestMethod("GET"); c.setInstanceFollowRedirects(true);
            c.setConnectTimeout(9000); c.setReadTimeout(12000);
            c.setRequestProperty("User-Agent","VLC/3.0.20 LibVLC/3.0.20");
            c.setRequestProperty("Accept","*/*"); c.setRequestProperty("Connection","close");
            int code=c.getResponseCode();
            if (code==401 || code==403 || code==404 || code==410) { c.disconnect(); return new Probe(1,"HTTP "+code); }
            if (code<200 || code>=400) { c.disconnect(); return new Probe(2,"HTTP "+code); }
            String type=c.getContentType()==null ? "" : c.getContentType().toLowerCase();
            InputStream in=c.getInputStream(); byte[] data=readSome(in, 32768); in.close(); c.disconnect();
            if (data.length==0) return new Probe(2,"сервер не передал данные");
            String prefix=new String(data,0,Math.min(data.length,512),StandardCharsets.UTF_8).trim();
            if (type.contains("text/html") || prefix.toLowerCase().startsWith("<!doctype html") || prefix.toLowerCase().startsWith("<html")) {
                return new Probe(1,"вместо потока получена HTML-страница");
            }
            if (prefix.startsWith("#EXTM3U")) {
                String first=null;
                for (String line: prefix.split("\\r?\\n")) {
                    String s=line.trim(); if (!s.isEmpty() && !s.startsWith("#")) { first=s; break; }
                }
                if (first==null) return new Probe(2,"пустой HLS-манифест");
                String segment=first;
                if (!segment.startsWith("http://") && !segment.startsWith("https://")) segment=new URI(address).resolve(segment).toString();
                return probeSegment(segment);
            }
            return new Probe(0,"HTTP "+code+" · данные получены ("+data.length+" байт)");
        } catch (java.net.SocketTimeoutException e) { return new Probe(2,"тайм-аут ответа"); }
          catch (java.net.UnknownHostException e) { return new Probe(2,"не найден сервер"); }
          catch (Exception e) { return new Probe(2,e.getClass().getSimpleName()); }
    }
    private Probe probeSegment(String address) {
        HttpURLConnection c=null;
        try {
            c=(HttpURLConnection)new URL(address).openConnection(); c.setRequestMethod("GET");
            c.setInstanceFollowRedirects(true); c.setConnectTimeout(9000); c.setReadTimeout(12000);
            c.setRequestProperty("User-Agent","VLC/3.0.20"); c.setRequestProperty("Accept","*/*");
            int code=c.getResponseCode();
            if (code<200 || code>=400) return new Probe(code==401||code==403||code==404?1:2,"сегмент HTTP "+code);
            byte[] b=readSome(c.getInputStream(),4096);
            if (b.length==0) return new Probe(2,"HLS-сегмент пустой");
            return new Probe(0,"HLS-манифест и сегмент доступны");
        } catch (java.net.SocketTimeoutException e) { return new Probe(2,"тайм-аут HLS-сегмента"); }
          catch (Exception e) { return new Probe(2,"ошибка HLS-сегмента"); }
        finally { if(c!=null)c.disconnect(); }
    }
    private byte[] readSome(InputStream in,int max) throws Exception {
        byte[] b=new byte[max]; int total=0,n;
        while(total<max && (n=in.read(b,total,max-total))!=-1) { total+=n; if(total>=188) break; }
        byte[] out=new byte[total]; System.arraycopy(b,0,out,0,total); return out;
    }
}
