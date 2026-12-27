package ru.vmeste.app;

import android.content.Context;
import android.graphics.*;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.LruCache;
import android.widget.FrameLayout;
import android.widget.ImageView;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.JSONObject;

/** Картинки на телефоне: уменьшение перед отправкой, кэш фото, аватарки друзей. */
final class Pictures {
    private static final ExecutorService io = Executors.newFixedThreadPool(3);
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final Map<String, Bitmap> avatars = new ConcurrentHashMap<>();
    private static final Set<String> loading = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private static final LruCache<String, Bitmap> photos = new LruCache<String, Bitmap>(24 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap b) { return b.getByteCount(); }
    };

    static byte[] read(Context c, Uri uri, int limit) throws Exception {
        try (InputStream in = c.getContentResolver().openInputStream(uri)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > limit) throw new Exception("Файл больше " + limit / 1024 / 1024 + " МБ");
            }
            return out.toByteArray();
        }
    }

    /** JPEG не больше side точек по длинной стороне, повёрнутый как надо. */
    static byte[] jpeg(Context c, Uri uri, int side, boolean square) throws Exception {
        byte[] data = read(c, uri, 40 * 1024 * 1024);
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, o);
        if (o.outWidth <= 0) throw new Exception("Это не картинка");
        o.inSampleSize = 1;
        while (Math.max(o.outWidth, o.outHeight) / (o.inSampleSize * 2) >= side) o.inSampleSize *= 2;
        o.inJustDecodeBounds = false;
        Bitmap b = BitmapFactory.decodeByteArray(data, 0, data.length, o);
        Matrix m = new Matrix();
        int turn = new ExifInterface(new ByteArrayInputStream(data))
                .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
        if (turn == ExifInterface.ORIENTATION_ROTATE_90) m.postRotate(90);
        else if (turn == ExifInterface.ORIENTATION_ROTATE_180) m.postRotate(180);
        else if (turn == ExifInterface.ORIENTATION_ROTATE_270) m.postRotate(270);
        int x = 0, y = 0, w = b.getWidth(), h = b.getHeight();
        if (square) {
            int edge = Math.min(w, h);
            x = (w - edge) / 2;
            y = (h - edge) / 2;
            w = h = edge;
        }
        float scale = Math.min(1f, side / (float) Math.max(w, h));
        m.postScale(scale, scale);
        Bitmap small = Bitmap.createBitmap(b, x, y, w, h, m, true);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        small.compress(Bitmap.CompressFormat.JPEG, 80, out);
        return out.toByteArray();
    }

    static Bitmap decode(String base64) {
        if (base64.isEmpty()) return null;
        try {
            byte[] d = Base64.decode(base64, Base64.DEFAULT);
            return BitmapFactory.decodeByteArray(d, 0, d.length);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    static File file(Context c, Media m) {
        return new File(c.getCacheDir(), "media-" + m.id + (m.kind == 'v' ? ".mp4" : ".jpg"));
    }

    /** Скачивает и расшифровывает файл, если его ещё нет. Вызывать не в главном потоке. */
    static File fetch(Context c, Media m) throws Exception {
        File f = file(c, m);
        if (f.exists()) return f;
        Cloud cloud = Account.cloud(c);
        if (cloud == null) throw new Exception("Сначала войдите в аккаунт");
        byte[] data = m.download(cloud);
        File tmp = new File(f.getPath() + ".part" + Thread.currentThread().getId());
        try (OutputStream o = new FileOutputStream(tmp)) {
            o.write(data);
        }
        if (!tmp.renameTo(f)) throw new IOException("Не удалось сохранить файл");
        return f;
    }

    /** Фото из переписки или null, пока оно грузится: тогда по готовности вызовется ready. */
    static Bitmap photo(Context c, Media m, Runnable ready) {
        Bitmap b = photos.get(m.id);
        if (b != null || !loading.add(m.id)) return b;
        Context app = c.getApplicationContext();
        io.execute(() -> {
            try {
                Bitmap loaded = BitmapFactory.decodeFile(fetch(app, m).getPath());
                if (loaded != null) {
                    photos.put(m.id, loaded);
                    main.post(ready);
                    loading.remove(m.id);
                }
            } catch (Exception e) {
                main.postDelayed(() -> loading.remove(m.id), 15000); // повторим позже
            }
        });
        return null;
    }

    private static final Map<String, Long> asked = new ConcurrentHashMap<>();

    /** Аватарка для переписки или null; ready вызовется, когда она подгрузится. */
    static Bitmap face(Context c, String uid, Runnable ready) {
        if (uid.isEmpty()) return null;
        Long last = asked.get(uid);
        if (last == null || System.currentTimeMillis() - last > 60000) {
            asked.put(uid, System.currentTimeMillis());
            Context app = c.getApplicationContext();
            io.execute(() -> {
                try {
                    Cloud cloud = Account.cloud(app);
                    JSONObject p = cloud == null ? null : cloud.object("profiles/" + uid);
                    if (p == null) return;
                    Bitmap b = decode(p.optString("avatar")), old = avatars.get(uid);
                    if (b == null) avatars.remove(uid);
                    else avatars.put(uid, b);
                    if (b == null ? old != null : !b.sameAs(old)) main.post(ready);
                } catch (Exception ignored) { }
            });
        }
        return avatars.get(uid);
    }

    /** Кладёт аватарку человека поверх буквы в квадратик списка. */
    static void avatar(FrameLayout art, String uid) {
        if (uid.isEmpty()) return;
        ImageView view = new ImageView(art.getContext());
        view.setScaleType(ImageView.ScaleType.CENTER_CROP);
        art.addView(view, new FrameLayout.LayoutParams(-1, -1));
        Bitmap known = avatars.get(uid);
        if (known != null) view.setImageBitmap(known);
        Context app = art.getContext().getApplicationContext();
        io.execute(() -> {
            try {
                Cloud cloud = Account.cloud(app);
                JSONObject p = cloud == null ? null : cloud.object("profiles/" + uid);
                if (p == null) return;
                Bitmap b = decode(p.optString("avatar"));
                if (b == null) avatars.remove(uid);
                else avatars.put(uid, b);
                main.post(() -> view.setImageBitmap(b));
            } catch (Exception ignored) { }
        });
    }
}
