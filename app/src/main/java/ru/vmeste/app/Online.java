package ru.vmeste.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

/** Пока приложение открыто или телефон в комнате, сообщает «я в сети» и узнаёт статусы друзей. */
final class Online {
    static volatile Runnable listener; // открытый экран со статусами
    private static ScheduledExecutorService timer;
    private static long beaten, polled;
    private static boolean shown, wasRoom;
    private static String allowed = "";

    static synchronized void start(Context context) {
        if (timer != null) return;
        Context c = context.getApplicationContext();
        timer = Executors.newSingleThreadScheduledExecutor();
        timer.scheduleWithFixedDelay(() -> tick(c), 0, 3, TimeUnit.SECONDS);
    }

    /** Следующий тик перечитает статусы сразу. */
    static void now() { polled = 0; }

    static List<String> friends(Context c) {
        JSONArray all = Friends.list(c.getSharedPreferences("app", Context.MODE_PRIVATE), "friends");
        List<String> out = new ArrayList<>();
        for (int i = 0; i < all.length(); i++) {
            String uid = all.optJSONObject(i).optString("uid");
            if (!uid.isEmpty()) out.add(uid);
        }
        return out;
    }

    private static void tick(Context c) {
        try {
            Cloud cloud = Account.cloud(c);
            if (cloud == null) return;
            boolean visible = InboxService.visible > 0;
            boolean room = PlayerService.self != null && PlayerService.self.room != null;
            long time = System.currentTimeMillis();
            if (!visible && !room) {
                if (shown) {
                    Presence.leave(cloud, "phone");
                    shown = false;
                }
                return;
            }
            List<String> friends = friends(c);
            String key = cloud.uid + friends;
            if (!key.equals(allowed)) {
                Presence.allow(cloud, friends);
                allowed = key;
            }
            if (!shown || room != wasRoom || time - beaten > Presence.BEAT_MS) {
                Presence.beat(cloud, "phone", room);
                shown = true;
                wasRoom = room;
                beaten = time;
            }
            if (visible && time - polled > 15000) {
                polled = time;
                Runnable l = listener;
                if (Presence.refresh(cloud, friends) && l != null) new Handler(Looper.getMainLooper()).post(l);
            }
        } catch (Exception ignored) { } // нет связи или не обновлены правила базы
    }
}
