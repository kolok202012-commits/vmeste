package ru.vmeste.app;

import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.json.*;

/**
 * Кто в сети, кто в комнате и кто печатает. Статус видят только друзья: список тех,
 * кому можно, лежит в watchers. Код комнаты не публикуется, только отметка «в комнате».
 */
final class Presence {
    static final long ONLINE_MS = 75000, TYPING_MS = 6000, BEAT_MS = 25000;

    static final class State {
        final boolean online, room;
        final long seen; // когда был в сети последний раз; 0: неизвестно
        State(boolean online, boolean room, long seen) {
            this.online = online;
            this.room = room;
            this.seen = seen;
        }
        /** Подпись под именем; пусто, если ничего не известно. */
        String text() {
            return room ? "в комнате" : online ? "в сети" : seen > 0 ? "был(а) в сети " + when(seen, now()) : "";
        }
    }

    /** «сегодня в 14:05», «вчера в 09:30», «12 дек. в 18:00» по часам этого устройства. */
    static String when(long then, long now) {
        Calendar t = Calendar.getInstance(), n = Calendar.getInstance();
        t.setTimeInMillis(then);
        n.setTimeInMillis(now);
        String time = String.format(Locale.ROOT, "%02d:%02d", t.get(Calendar.HOUR_OF_DAY), t.get(Calendar.MINUTE));
        if (sameDay(t, n)) return "сегодня в " + time;
        n.add(Calendar.DAY_OF_MONTH, -1);
        if (sameDay(t, n)) return "вчера в " + time;
        n.add(Calendar.DAY_OF_MONTH, 1);
        String pattern = t.get(Calendar.YEAR) == n.get(Calendar.YEAR) ? "d MMM" : "d MMM yyyy";
        return new SimpleDateFormat(pattern, new Locale("ru")).format(t.getTime()) + " в " + time;
    }

    private static boolean sameDay(Calendar a, Calendar b) {
        return a.get(Calendar.YEAR) == b.get(Calendar.YEAR) && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR);
    }

    private static final State OFFLINE = new State(false, false, 0);
    private static final Map<String, State> states = new ConcurrentHashMap<>();
    private static final Map<String, Long> typing = new ConcurrentHashMap<>();
    private static volatile long offset; // часы сервера минус часы устройства

    static long now() { return System.currentTimeMillis() + offset; }

    static State of(String uid) {
        State s = states.get(uid);
        return s == null ? OFFLINE : s;
    }

    static void forgetAll() {
        states.clear();
        typing.clear();
    }

    /** Отметка «я здесь»; device различает телефон и компьютер одного аккаунта. */
    static void beat(Cloud c, String device, boolean inRoom) throws Exception {
        long start = System.currentTimeMillis();
        JSONObject stamp = new JSONObject().put("t", new JSONObject().put(".sv", "timestamp")).put("room", inRoom);
        String answer = c.put("presence/" + c.uid + "/" + device, stamp);
        long end = System.currentTimeMillis();
        long server = new JSONObject(answer).optLong("t");
        if (server > 0) offset = server - (start + end) / 2;
    }

    static void leave(Cloud c, String device) throws Exception {
        // время выхода остаётся: по нему видно, когда человек был в сети
        c.put("presence/" + c.uid + "/" + device, new JSONObject()
                .put("t", new JSONObject().put(".sv", "timestamp")).put("room", false).put("gone", true));
    }

    /** Разрешает видеть мой статус только этим людям. */
    static void allow(Cloud c, Collection<String> friends) throws Exception {
        JSONObject all = new JSONObject();
        for (String uid : friends) all.put(uid, true);
        c.put("watchers/" + c.uid, all);
    }

    /** Возвращает true, если чей-то статус изменился. */
    static boolean refresh(Cloud c, Collection<String> friends) {
        boolean changed = false;
        for (String uid : friends) {
            State next = OFFLINE;
            try {
                next = parse(c.object("presence/" + uid), now());
            } catch (Exception ignored) { } // не в друзьях у него или нет связи
            State old = of(uid);
            states.put(uid, next);
            changed |= old.online != next.online || old.room != next.room || !old.text().equals(next.text());
        }
        return changed;
    }

    static State parse(JSONObject devices, long now) {
        boolean online = false, room = false;
        long seen = 0;
        if (devices != null) {
            for (Iterator<String> i = devices.keys(); i.hasNext(); ) {
                JSONObject d = devices.optJSONObject(i.next());
                if (d == null) continue;
                seen = Math.max(seen, d.optLong("t"));
                if (d.optBoolean("gone") || now - d.optLong("t") > ONLINE_MS) continue;
                online = true;
                room |= d.optBoolean("room");
            }
        }
        return new State(online, room, seen);
    }

    // ---- «печатает» ----

    static void typing(Cloud c, String to) throws Exception {
        c.put("typing/" + to + "/" + c.uid, new JSONObject().put(".sv", "timestamp"));
    }

    static void stopTyping(Cloud c, String to) throws Exception {
        c.delete("typing/" + to + "/" + c.uid);
    }

    /** Событие из потока typing/{мой uid}: всё целиком или один человек. */
    static void typingEvent(String path, Object value) {
        if (path.equals("/")) {
            typing.clear();
            if (value instanceof JSONObject) {
                JSONObject all = (JSONObject) value;
                for (Iterator<String> i = all.keys(); i.hasNext(); ) {
                    String uid = i.next();
                    Object t = all.opt(uid);
                    // в снимке бывают старые отметки: их отсеиваем по времени
                    if (t instanceof Number && now() - ((Number) t).longValue() < TYPING_MS) mark(uid);
                }
            }
            return;
        }
        // отдельное событие приходит в момент набора: часы устройства тут не важны
        if (value instanceof Number) mark(path.substring(1));
        else typing.remove(path.substring(1));
    }

    private static void mark(String uid) {
        typing.put(uid, System.currentTimeMillis() + TYPING_MS);
    }

    static boolean isTyping(String uid) {
        Long until = typing.get(uid);
        return until != null && System.currentTimeMillis() < until;
    }
}
