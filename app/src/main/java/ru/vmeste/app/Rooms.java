package ru.vmeste.app;

import java.util.*;
import java.util.concurrent.*;
import org.json.*;

/**
 * Свои комнаты: остаются после выхода, не больше двух на аккаунт Яндекса.
 * Лежат в private/{uid}, поэтому видны и на телефоне, и на компьютере.
 */
final class Rooms {
    static final int LIMIT = 2;
    static final String FULL = "У вас уже " + LIMIT + " комнаты. Удалите одну, чтобы создать новую.";

    static final class Entry {
        final String code;
        final int tracks;
        final long created;
        Entry(String code, int tracks, long created) {
            this.code = code;
            this.tracks = tracks;
            this.created = created;
        }
        String text() { return "Комната " + code + " · песен: " + tracks; }
    }

    /** Записи и чтения идут по очереди, чтобы список не обгонял сохранение. */
    static final ExecutorService writer = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "rooms");
        t.setDaemon(true);
        return t;
    });

    /** Дожидается начатых записей перед выходом из программы. */
    static void flush() {
        try {
            writer.submit(() -> { }).get(3, TimeUnit.SECONDS);
        } catch (Exception ignored) { }
    }

    /** Следит за своей открытой комнатой и записывает изменения очереди. */
    static final class Keeper {
        private final Cloud cloud;
        private final String account;
        private final Room room;
        private volatile String key;
        private long next;

        /** Создавать после restore(). */
        Keeper(Cloud cloud, String account, Room room) {
            this.cloud = cloud;
            this.account = account;
            this.room = room;
            key = key();
        }

        private String key() { return room.index() + "|" + room.queue().toString(); }

        void tick() {
            long now = System.currentTimeMillis();
            if (now < next) return;
            next = now + 5000;
            if (!key.equals(key())) save();
        }

        /** Вызывать и при выходе: запоминает место в песне. */
        void save() {
            key = key();
            String state = room.snapshot();
            writer.execute(() -> {
                try {
                    Rooms.save(cloud, account, room.code, state);
                } catch (Exception ignored) {
                    key = ""; // нет связи: повторить
                }
            });
        }
    }

    private static String path(Cloud c, String account) { return "private/" + c.uid + "/rooms/" + account; }

    /** Старые сверху. */
    static List<Entry> list(Cloud c, String account) throws Exception {
        List<Entry> out = new ArrayList<>();
        JSONObject all = c.object(path(c, account));
        if (all == null) return out;
        for (Iterator<String> i = all.keys(); i.hasNext(); ) {
            String code = i.next();
            JSONObject r = all.optJSONObject(code);
            if (r == null) continue;
            int tracks = 0;
            String state = r.optString("state"); // пусто, пока комнату не заполняли
            if (state.startsWith("{")) {
                try {
                    tracks = new JSONObject(state).getJSONArray("queue").length();
                } catch (JSONException ignored) { }
            }
            out.add(new Entry(code, tracks, r.optLong("created")));
        }
        out.sort(Comparator.comparingLong(e -> e.created));
        return out;
    }

    /** Открывает свою комнату или занимает место под новую; возвращает сохранённое состояние. */
    static String open(Cloud c, String account, String code) throws Exception {
        JSONObject all = c.object(path(c, account));
        JSONObject mine = all == null ? null : all.optJSONObject(code);
        if (mine != null) return mine.optString("state");
        if (all != null && all.length() >= LIMIT) throw new IllegalStateException(FULL);
        c.put(path(c, account) + "/" + code, new JSONObject().put("created", System.currentTimeMillis()));
        return "";
    }

    /** Удалённую комнату запись не воскрешает. */
    static void save(Cloud c, String account, String code, String state) throws Exception {
        String at = path(c, account) + "/" + code;
        if (c.object(at) != null) c.put(at + "/state", state);
    }

    static void delete(Cloud c, String account, String code) throws Exception {
        c.delete(path(c, account) + "/" + code);
    }
}
