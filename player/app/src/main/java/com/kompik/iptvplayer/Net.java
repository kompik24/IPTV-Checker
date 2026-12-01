package com.kompik.iptvplayer;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** Загрузка плейлиста: редиректы (в том числе http→https), разумные тайм-ауты. */
final class Net {
    static final String USER_AGENT = "Mozilla/5.0 (Linux; Android 13) IPTVLite/1.0";

    private Net() {}

    static String download(String address) throws IOException {
        return M3u.decode(downloadBytes(address));
    }

    /** Скачивает прямо в файл, не держа содержимое в памяти (телепрограммы бывают очень большими). */
    static void downloadToFile(String address, File dest, long maxBytes) throws IOException {
        File tmp = new File(dest.getPath() + ".tmp");
        try (OutputStream out = new FileOutputStream(tmp)) {
            open(address, in -> {
                byte[] buf = new byte[32 * 1024];
                long total = 0;
                int n;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > maxBytes) throw new IOException("файл слишком большой");
                    out.write(buf, 0, n);
                }
                return null;
            });
        } catch (IOException e) {
            tmp.delete();
            throw e;
        }
        if (!tmp.renameTo(dest)) {
            dest.delete();
            if (!tmp.renameTo(dest)) throw new IOException("не удалось сохранить файл");
        }
    }

    private interface Reader<T> {
        T read(InputStream in) throws IOException;
    }

    private static <T> T open(String address, Reader<T> reader) throws IOException {
        String current = address;
        for (int i = 0; i < 6; i++) {
            HttpURLConnection c = (HttpURLConnection) new URL(current).openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(30000);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent", USER_AGENT);
            try {
                int code = c.getResponseCode();
                if (code >= 300 && code < 400) {
                    String loc = c.getHeaderField("Location");
                    if (loc == null) throw new IOException("перенаправление без адреса");
                    current = new URL(new URL(current), loc).toString();
                    continue;
                }
                if (code < 200 || code >= 300) throw new IOException("HTTP " + code);
                return reader.read(c.getInputStream());
            } finally {
                c.disconnect();
            }
        }
        throw new IOException("слишком много перенаправлений");
    }

    static byte[] downloadBytes(String address) throws IOException {
        String current = address;
        for (int i = 0; i < 6; i++) {
            HttpURLConnection c = (HttpURLConnection) new URL(current).openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(30000);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent", USER_AGENT);
            try {
                int code = c.getResponseCode();
                if (code >= 300 && code < 400) {
                    String loc = c.getHeaderField("Location");
                    if (loc == null) throw new IOException("перенаправление без адреса");
                    current = new URL(new URL(current), loc).toString();
                    continue;
                }
                if (code < 200 || code >= 300) throw new IOException("HTTP " + code);
                return readAll(c.getInputStream());
            } finally {
                c.disconnect();
            }
        }
        throw new IOException("слишком много перенаправлений");
    }

    static byte[] readAll(InputStream in) throws IOException {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream(64 * 1024);
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        } finally {
            in.close();
        }
    }
}
