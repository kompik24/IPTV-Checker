package com.kompik.litebrowser;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** Значки сайтов для табло: хранятся файлами в filesDir/icons, по одному на хост. */
final class Icons {
    private Icons() {}

    static File file(File dir, String url) {
        String host = Urls.host(url);
        return host.isEmpty() ? null : new File(dir, host.replaceAll("[^a-z0-9.-]", "_") + ".png");
    }

    static Bitmap load(File dir, String url) {
        File f = file(dir, url);
        return f != null && f.exists() ? BitmapFactory.decodeFile(f.getPath()) : null;
    }

    static void save(File dir, String url, Bitmap icon) {
        File f = file(dir, url);
        if (f == null || icon == null || icon.getWidth() < 16) return;
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        try (FileOutputStream out = new FileOutputStream(f)) {
            icon.compress(Bitmap.CompressFormat.PNG, 100, out);
        } catch (IOException ignored) {
            // нет значка — будет буква
        }
    }

    /** Скачивает значок сайта (крупный apple-touch-icon, иначе favicon.ico). Вызывать не в основном потоке. */
    static boolean fetch(File dir, String siteUrl) {
        String host = Urls.host(siteUrl);
        if (host.isEmpty()) return false;
        String[] candidates = {"https://" + host + "/apple-touch-icon.png", "https://" + host + "/favicon.ico"};
        for (String u : candidates) {
            Bitmap b = download(u);
            if (b != null && b.getWidth() >= 16) {
                save(dir, siteUrl, b);
                return true;
            }
        }
        return false;
    }

    private static Bitmap download(String address) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(address).openConnection();
            c.setConnectTimeout(6000);
            c.setReadTimeout(8000);
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 10) LiteBrowser/1.0");
            if (c.getResponseCode() != 200) return null;
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n, total = 0;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > 1024 * 1024) return null;   // слишком большой для значка
                    out.write(buf, 0, n);
                }
                byte[] data = out.toByteArray();
                return BitmapFactory.decodeByteArray(data, 0, data.length);
            }
        } catch (IOException | RuntimeException e) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }
}
