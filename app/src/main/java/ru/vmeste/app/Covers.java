package ru.vmeste.app;

import android.graphics.*;
import android.os.*;
import android.util.LruCache;
import java.io.IOException;
import java.io.InputStream;
import java.net.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Загрузка обложек с серверов Яндекса с небольшим кэшем. */
final class Covers {
    interface Done { void set(Bitmap b); }

    /** Куда сообщить, что обложки не грузятся: причина нужна, чтобы это чинить. */
    static Consumer<String> report;
    private static boolean reported;

    private static final String[] HOSTS = {"avatars.yandex.net/", "avatars.mds.yandex.net/"};
    private static final LruCache<String, Bitmap> cache = new LruCache<>(60);
    private static final ExecutorService io = Executors.newFixedThreadPool(4);
    private static final Handler main = new Handler(Looper.getMainLooper());

    static void load(String uri, int size, Done done) {
        if (!uri.startsWith(HOSTS[0])) {
            done.set(null);
            return;
        }
        String path = uri.substring(HOSTS[0].length()).replace("%%", size + "x" + size);
        Bitmap ready = cache.get(path);
        if (ready != null) {
            done.set(ready);
            return;
        }
        io.execute(() -> {
            try {
                Bitmap b = fetch(path);
                cache.put(path, b);
                main.post(() -> done.set(b));
            } catch (Exception e) {
                main.post(() -> {
                    if (reported || report == null) return;
                    reported = true;
                    report.accept("Обложки не загружаются: " + e.getClass().getSimpleName()
                            + " " + e.getMessage());
                });
            }
        });
    }

    /** Сетевой вызов: сначала основной адрес, при неудаче запасной. */
    static Bitmap fetch(String path) throws IOException {
        IOException failed = null;
        for (String host : HOSTS) {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL("https://" + host + path).openConnection();
                // без ограничения одна зависшая картинка задерживает все остальные
                c.setConnectTimeout(7000);
                c.setReadTimeout(10000);
                try {
                    int code = c.getResponseCode();
                    if (code != 200) throw new IOException("ответ " + code);
                    try (InputStream in = c.getInputStream()) {
                        Bitmap b = BitmapFactory.decodeStream(in);
                        if (b == null) throw new IOException("пришла не картинка");
                        return b;
                    }
                } finally {
                    c.disconnect();
                }
            } catch (IOException e) {
                failed = e;
            }
        }
        throw failed;
    }
}
