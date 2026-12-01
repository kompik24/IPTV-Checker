package com.kompik.iptvplayer;

import java.io.ByteArrayOutputStream;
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
