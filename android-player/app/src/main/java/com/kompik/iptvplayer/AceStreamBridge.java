package com.kompik.iptvplayer;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class AceStreamBridge {
    public interface Callback { void onReady(String playbackUrl); void onError(String message); }
    private static final String[] PACKAGES = {
        "org.acestream.media", "org.acestream.core",
        "org.acestream.media.atv", "org.acestream.core.atv"
    };
    private AceStreamBridge() {}

    public static boolean isAceLink(String value) {
        return value != null && value.toLowerCase().startsWith("acestream:");
    }

    public static void resolve(Context context, String source, Callback callback) {
        String id = extractId(source);
        if (id.isEmpty()) { callback.onError("Не удалось определить ID Ace Stream в ссылке"); return; }

        Intent launch = null;
        Uri streamUri = Uri.parse(source);
        for (String packageName : PACKAGES) {
            Intent viewIntent = new Intent(Intent.ACTION_VIEW, streamUri);
            viewIntent.setPackage(packageName);
            if (viewIntent.resolveActivity(context.getPackageManager()) != null) {
                launch = viewIntent;
                break;
            }
            Intent packageLaunch = context.getPackageManager().getLaunchIntentForPackage(packageName);
            if (launch == null && packageLaunch != null) launch = packageLaunch;
        }
        if (launch == null) {
            callback.onError("Не найден Ace Stream Engine. Установите Ace Stream Engine или Ace Stream Media и повторите.");
            return;
        }
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            context.startActivity(launch);
        } catch (Exception e) {
            callback.onError("Не удалось запустить Ace Stream: " + e.getMessage());
            return;
        }

        final String contentId = id;
        ExecutorService executor = Executors.newSingleThreadExecutor();
        executor.execute(() -> {
            String api = "http://127.0.0.1:6878/ace/manifest.m3u8?id=";
            String candidate = api + Uri.encode(contentId);
            String error = "Ace Stream Engine не ответил. Проверьте, что движок запущен.";
            for (int attempt = 0; attempt < 18; attempt++) {
                HttpURLConnection connection = null;
                try {
                    connection = (HttpURLConnection) new URL(candidate).openConnection();
                    connection.setConnectTimeout(1800);
                    connection.setReadTimeout(1800);
                    connection.setRequestMethod("GET");
                    int code = connection.getResponseCode();
                    if (code >= 200 && code < 300) {
                        String finalUrl = candidate;
                        new Handler(Looper.getMainLooper()).post(() -> callback.onReady(finalUrl));
                        executor.shutdown();
                        return;
                    }
                    error = "Ace Stream Engine вернул HTTP " + code;
                } catch (Exception ex) {
                    error = "Ожидание Ace Stream Engine: " + ex.getMessage();
                } finally {
                    if (connection != null) connection.disconnect();
                }
                try { Thread.sleep(1000); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); break; }
            }
            String finalError = error;
            new Handler(Looper.getMainLooper()).post(() -> callback.onError(finalError));
            executor.shutdown();
        });
    }

    private static String extractId(String source) {
        Uri uri = Uri.parse(source);
        String id = uri.getQueryParameter("id");
        if (id == null) id = uri.getQueryParameter("infohash");
        if (id != null && !id.isEmpty()) return id;
        String host = uri.getHost();
        String path = uri.getPath();
        if (host != null && !host.isEmpty() && !host.equalsIgnoreCase("play")) return host;
        if (path != null) return path.replace("/", "").trim();
        return "";
    }
}
