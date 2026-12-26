package ru.vmeste.app;

import android.graphics.*;
import android.os.*;
import android.util.LruCache;
import java.io.InputStream;
import java.net.URL;
import java.util.*;
import java.util.concurrent.*;

/** Загрузка обложек с серверов Яндекса с небольшим кэшем. */
final class Covers {
    interface Done { void set(Bitmap b); }

    private static final LruCache<String, Bitmap> cache = new LruCache<>(40);
    private static final ExecutorService io = Executors.newFixedThreadPool(2);
    private static final Handler main = new Handler(Looper.getMainLooper());

    static void load(String uri, int size, Done done) {
        if (!uri.startsWith("avatars.yandex.net/")) {
            done.set(null);
            return;
        }
        String url = "https://" + uri.replace("%%", size + "x" + size);
        Bitmap ready = cache.get(url);
        if (ready != null) {
            done.set(ready);
            return;
        }
        io.execute(() -> {
            try (InputStream in = new URL(url).openStream()) {
                Bitmap b = BitmapFactory.decodeStream(in);
                if (b == null) return;
                cache.put(url, b);
                main.post(() -> done.set(b));
            } catch (Exception ignored) { }
        });
    }
}
