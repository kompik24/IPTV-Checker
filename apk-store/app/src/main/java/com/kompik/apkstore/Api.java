package com.kompik.apkstore;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;

/** Запросы к серверу каталога. */
final class Api {
    interface Progress {
        void onProgress(long done, long total);
    }

    private Api() {}

    private static HttpURLConnection open(String url, String key) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(30000);
        c.setRequestProperty("User-Agent", "APKStore/1.0");
        if (key != null && !key.isEmpty()) c.setRequestProperty("X-Access-Key", key);
        int code = c.getResponseCode();
        if (code == 401) throw new IOException("неверный ключ доступа");
        if (code < 200 || code >= 300) throw new IOException("сервер ответил: HTTP " + code);
        return c;
    }

    static String catalog(String base, String key) throws IOException {
        HttpURLConnection c = open(base + "/api/catalog", key);
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(16 * 1024);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toString("UTF-8");
        } finally {
            c.disconnect();
        }
    }

    /** Скачивает APK в файл (через .part), проверяет sha256, если он известен. */
    static void download(String base, String path, String key, File dest, String sha256, Progress p) throws IOException {
        File part = new File(dest.getPath() + ".part");
        HttpURLConnection c = open(base + path, key);
        try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(part)) {
            long total = c.getContentLength();
            long done = 0;
            byte[] buf = new byte[32 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                done += n;
                if (p != null) p.onProgress(done, total);
            }
        } catch (IOException e) {
            part.delete();
            throw e;
        } finally {
            c.disconnect();
        }
        if (sha256 != null && !sha256.isEmpty() && !sha256.equalsIgnoreCase(sha256(part))) {
            part.delete();
            throw new IOException("файл повреждён при загрузке (не совпала контрольная сумма)");
        }
        dest.delete();
        if (!part.renameTo(dest)) throw new IOException("не удалось сохранить файл");
    }

    static String sha256(File f) throws IOException {
        try (InputStream in = new java.io.FileInputStream(f)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[32 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest()) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }
}
