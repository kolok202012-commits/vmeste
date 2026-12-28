package ru.vmeste.app;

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
        State(boolean online, boolean room) {
            this.online = online;
            this.room = room;
        }
        /** Подпись под именем; пусто, если не в сети. */
        String text() { return room ? "в комнате" : online ? "в сети" : ""; }
    }

    private static final State OFFLINE = new State(false, false);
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
        c.put("presence/" + c.uid + "/" + device, new JSONObject().put("t", 0).put("room", false));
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
            changed |= old.online != next.online || old.room != next.room;
        }
        return changed;
    }

    static State parse(JSONObject devices, long now) {
        boolean online = false, room = false;
        if (devices != null) {
            for (Iterator<String> i = devices.keys(); i.hasNext(); ) {
                JSONObject d = devices.optJSONObject(i.next());
                if (d == null || now - d.optLong("t") > ONLINE_MS) continue;
                online = true;
                room |= d.optBoolean("room");
            }
        }
        return new State(online, room);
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
                    typingEvent("/" + uid, all.opt(uid));
                }
            }
            return;
        }
        String uid = path.substring(1);
        long t = value instanceof Number ? ((Number) value).longValue() : 0;
        if (now() - t < TYPING_MS) typing.put(uid, System.currentTimeMillis() + TYPING_MS);
        else typing.remove(uid);
    }

    static boolean isTyping(String uid) {
        Long until = typing.get(uid);
        return until != null && System.currentTimeMillis() < until;
    }
}
