package ru.vmeste.app;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import org.json.*;

/** Новые версии берутся из релизов репозитория: build-N для телефона, pc-N для компьютера. */
final class Update {
    private static final String RELEASES = "https://api.github.com/repos/kolok202012-commits/vmeste/releases?per_page=30";
    private static final String DOWNLOADS = "https://github.com/kolok202012-commits/vmeste/releases/download/";

    final int build;
    final String url;

    private Update(int build, String url) {
        this.build = build;
        this.url = url;
    }

    /** null, если новее текущей сборки ничего нет. Сетевой вызов. */
    static Update find(String prefix, String file, int current) throws Exception {
        HttpURLConnection c = open(RELEASES);
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            copy(in, out);
            return pick(new JSONArray(new String(out.toByteArray(), StandardCharsets.UTF_8)), prefix, file, current);
        } finally {
            c.disconnect();
        }
    }

    static Update pick(JSONArray releases, String prefix, String file, int current) {
        int best = current;
        for (int i = 0; i < releases.length(); i++) {
            JSONObject r = releases.optJSONObject(i);
            String tag = r == null ? "" : r.optString("tag_name");
            if (!tag.matches(prefix + "-\\d{1,8}")) continue;
            best = Math.max(best, Integer.parseInt(tag.substring(prefix.length() + 1)));
        }
        // адрес собираем сами: качаем только из своих релизов
        return best > current ? new Update(best, DOWNLOADS + prefix + "-" + best + "/" + file) : null;
    }

    void download(File to) throws Exception {
        HttpURLConnection c = open(url);
        try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(to)) {
            copy(in, out);
        } finally {
            c.disconnect();
        }
    }

    private static HttpURLConnection open(String address) throws IOException {
        HttpURLConnection c = (HttpURLConnection) URI.create(address).toURL().openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setRequestProperty("User-Agent", "vmeste");
        if (c.getResponseCode() != 200) throw new IOException("GitHub: " + c.getResponseCode());
        return c;
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
    }
}
