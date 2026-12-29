package ru.vmeste.app;

import android.graphics.*;
import android.os.*;
import android.util.LruCache;
import java.io.IOException;
import java.io.InputStream;
import java.net.*;
import java.util.concurrent.*;

/** Загрузка обложек с серверов Яндекса с небольшим кэшем. */
final class Covers {
    interface Done { void set(Bitmap b); }

    /** Почему последняя обложка не показалась; "" если всё в порядке. Видно на экране комнаты. */
    static String problem = "";

    private static final LruCache<String, Bitmap> cache = new LruCache<>(60);
    private static final ExecutorService io = Executors.newFixedThreadPool(4);
    private static final Handler main = new Handler(Looper.getMainLooper());

    static void load(String uri, int size, Done done) {
        String path = Yandex.coverPath(uri).replace("%%", size + "x" + size);
        if (path.isEmpty()) {
            problem = uri.isEmpty() ? "Яндекс не прислал адрес обложки"
                    : "Незнакомый адрес обложки: " + uri.substring(0, Math.min(60, uri.length()));
            done.set(null);
            return;
        }
        Bitmap ready = cache.get(path);
        if (ready != null) {
            problem = "";
            done.set(ready);
            return;
        }
        io.execute(() -> {
            try {
                Bitmap b = fetch(path);
                cache.put(path, b);
                main.post(() -> {
                    problem = "";
                    done.set(b);
                });
            } catch (Exception e) {
                main.post(() -> problem = "Обложка не загрузилась: " + e.getClass().getSimpleName()
                        + " " + e.getMessage());
            }
        });
    }

    /** Сетевой вызов: сначала основной адрес, при неудаче запасной. */
    static Bitmap fetch(String path) throws IOException {
        IOException failed = null;
        String rest = path.substring(path.indexOf('/') + 1);
        for (String address : new String[]{path, "avatars.mds.yandex.net/" + rest}) {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL("https://" + address).openConnection();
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
