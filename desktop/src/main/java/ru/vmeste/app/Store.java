package ru.vmeste.app;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

/**
 * Данные на компьютере и связь с аккаунтом: настройки, друзья, переписка, входящие.
 * Формат в облаке тот же, что у телефона, поэтому аккаунт общий.
 */
final class Store {
    interface Events {
        void changed();
        void incoming(JSONObject message);
    }

    private final Path file;
    private JSONObject data = new JSONObject();
    private final ScheduledExecutorService net = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "net");
        t.setDaemon(true);
        return t;
    });
    private final List<HttpURLConnection> streams = new ArrayList<>();
    private Cloud cloud;
    private Social me;
    private volatile int generation;
    private final Events events;

    Store(Path dir, Events events) {
        this.events = events;
        file = dir.resolve("data.json");
        try {
            Files.createDirectories(dir);
            if (Files.exists(file)) data = new JSONObject(new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
        } catch (Exception e) {
            data = new JSONObject();
        }
    }

    synchronized String get(String key) { return data.optString(key, ""); }

    synchronized void set(String key, String value) {
        try {
            data.put(key, value);
        } catch (JSONException ignored) { }
        save();
    }

    private synchronized void save() {
        try {
            Path tmp = file.resolveSibling("data.tmp");
            Files.write(tmp, data.toString().getBytes(StandardCharsets.UTF_8));
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ignored) { }
    }

    private synchronized JSONObject map(String key) {
        JSONObject o = data.optJSONObject(key);
        if (o == null) {
            o = new JSONObject();
            try {
                data.put(key, o);
            } catch (JSONException ignored) { }
        }
        return o;
    }

    boolean signedIn() { return !get("uid").isEmpty(); }

    synchronized JSONArray list(String key) {
        try {
            String s = get(key);
            return new JSONArray(s.isEmpty() ? "[]" : s);
        } catch (JSONException e) {
            return new JSONArray();
        }
    }

    static int indexOf(JSONArray list, String pub) {
        for (int i = 0; i < list.length(); i++) {
            if (pub.equals(list.optJSONObject(i).optString("pub"))) return i;
        }
        return -1;
    }

    synchronized void remember(String key, JSONObject from) {
        JSONArray old = list(key), out = new JSONArray();
        JSONObject f = new JSONObject();
        try {
            for (String k : new String[]{"name", "pub", "uid", "username", "push"}) f.put(k, from.optString(k));
        } catch (JSONException ignored) { }
        for (int i = 0; i < old.length(); i++) {
            if (!old.optJSONObject(i).optString("pub").equals(f.optString("pub"))) out.put(old.optJSONObject(i));
        }
        out.put(f);
        set(key, out.toString());
        run(this::backup);
    }

    synchronized void forget(String pub) {
        JSONArray old = list("friends"), out = new JSONArray();
        for (int i = 0; i < old.length(); i++) {
            if (!old.optJSONObject(i).optString("pub").equals(pub)) out.put(old.optJSONObject(i));
        }
        set("friends", out.toString());
        run(this::backup);
    }

    Social me() throws Exception {
        synchronized (this) {
            if (me == null) {
                if (get("pub").isEmpty()) {
                    String[] keys = Social.newKeys();
                    set("pub", keys[0]);
                    set("priv", keys[1]);
                }
                me = Social.load(get("pub"), get("priv"));
            }
            return me;
        }
    }

    synchronized Cloud cloud() {
        if (cloud == null && signedIn()) cloud = new Cloud(get("uid"), get("refresh"));
        return cloud;
    }

    void run(Callable<?> task) {
        net.execute(() -> {
            try {
                task.call();
            } catch (Exception ignored) { } // нет связи: повторим позже
        });
    }

    private void run(Runnable task) { net.execute(task); }

    // ---- вход ----

    /** Медленно: вызывать не в главном потоке. */
    void signIn(boolean create, String email, String login, String name, String password) throws Exception {
        Cloud.Entry entry = create ? Cloud.create(email, login, password) : Cloud.enterBy(login, password);
        Cloud session = entry.session;
        String username = entry.username;
        String vault = entry.vault, saved = session.string("private/" + session.uid + "/keys");
        String pub, priv;
        if (saved.isEmpty()) {
            me();
            pub = get("pub");
            priv = get("priv");
            session.put("private/" + session.uid + "/keys",
                    Cloud.seal(vault, new JSONObject().put("pub", pub).put("priv", priv).toString()));
        } else {
            JSONObject k = new JSONObject(Cloud.open(vault, saved));
            pub = k.getString("pub");
            priv = k.getString("priv");
        }
        JSONObject profile = session.object("profiles/" + session.uid);
        if (profile == null) {
            if (!session.string("usernames/" + username).equals(session.uid)) {
                session.put("usernames/" + username, session.uid);
            }
            profile = new JSONObject().put("username", username)
                    .put("name", name.isEmpty() ? username : name).put("pub", pub);
            session.put("profiles/" + session.uid, profile);
        }
        synchronized (this) {
            set("pub", pub);
            set("priv", priv);
            set("vault", vault);
            set("username", username);
            set("name", profile.optString("name", username));
            set("refresh", session.refresh);
            set("uid", session.uid);
            me = null;
            cloud = session;
        }
    }

    synchronized void signOut() {
        stop();
        Presence.forgetAll();
        String token = get("token");
        data = new JSONObject();
        set("token", token);
        cloud = null;
        me = null;
    }

    // ---- переписка ----

    /** Сообщения переписки по времени. */
    synchronized List<JSONObject> messages(String conv) {
        List<JSONObject> out = new ArrayList<>();
        JSONObject all = map("msg");
        for (Iterator<String> i = all.keys(); i.hasNext(); ) {
            JSONObject m = all.optJSONObject(i.next());
            if (m.optString("conv").equals(conv)) out.add(m);
        }
        out.sort(Comparator.comparingLong(m -> m.optLong("t")));
        return out;
    }

    /** false, если такое сообщение уже есть. */
    synchronized boolean add(String conv, String title, String id, boolean mine, String name, String sender,
                             String text, long t, int state, boolean saved) {
        try {
            String key = conv + "|" + id;
            if (map("msg").has(key)) return false;
            map("msg").put(key, new JSONObject().put("conv", conv).put("title", title).put("id", id)
                    .put("mine", mine).put("name", name).put("sender", sender).put("text", text)
                    .put("t", t).put("state", state).put("saved", saved));
            save();
            return true;
        } catch (JSONException e) {
            return false;
        }
    }

    /** Сообщение чата комнаты: в облако не уходит, пока пользователь не решит сохранить. */
    synchronized boolean addTemporary(String conv, String title, String id, boolean mine, String name,
                                      String sender, String text, long t) {
        if (!add(conv, title, id, mine, name, sender, text, t, 2, true)) return false;
        try {
            map("msg").getJSONObject(conv + "|" + id).put("temp", true);
        } catch (JSONException ignored) { }
        save();
        return true;
    }

    /** Комнаты, по чатам которых ещё не спрашивали. */
    synchronized List<String> temporary() {
        Set<String> out = new LinkedHashSet<>();
        JSONObject all = map("msg");
        for (Iterator<String> i = all.keys(); i.hasNext(); ) {
            JSONObject m = all.optJSONObject(i.next());
            if (m.optBoolean("temp")) out.add(m.optString("conv"));
        }
        return new ArrayList<>(out);
    }

    synchronized void keep(String conv, boolean keep) {
        JSONObject all = map("msg");
        List<String> keys = new ArrayList<>();
        for (Iterator<String> i = all.keys(); i.hasNext(); ) {
            String key = i.next();
            JSONObject m = all.optJSONObject(key);
            if (m.optBoolean("temp") && m.optString("conv").equals(conv)) keys.add(key);
        }
        for (String key : keys) {
            if (!keep) {
                all.remove(key);
                continue;
            }
            JSONObject m = all.optJSONObject(key);
            m.remove("temp");
            try {
                m.put("saved", false);
            } catch (JSONException ignored) { }
        }
        save();
        if (keep) flush();
    }

    // ---- статусы ----

    volatile boolean inRoom;
    private volatile boolean roomShown;
    private String allowed = "";
    private long beaten, polled;

    private List<String> friendUids() {
        JSONArray friends = list("friends");
        List<String> out = new ArrayList<>();
        for (int i = 0; i < friends.length(); i++) {
            String uid = friends.optJSONObject(i).optString("uid");
            if (!uid.isEmpty()) out.add(uid);
        }
        return out;
    }

    private void status(int mine) {
        if (mine != generation) return;
        try {
            List<String> friends = friendUids();
            String key = get("uid") + friends;
            if (!key.equals(allowed)) {
                Presence.allow(cloud(), friends);
                allowed = key;
            }
            long now = System.currentTimeMillis();
            if (inRoom != roomShown || now - beaten > Presence.BEAT_MS) {
                boolean room = inRoom;
                Presence.beat(cloud(), "pc", room);
                roomShown = room;
                beaten = now;
            }
            if (now - polled > 15000) {
                polled = now;
                if (Presence.refresh(cloud(), friends)) events.changed();
            }
        } catch (Exception ignored) { } // нет связи или не обновлены правила базы
        net.schedule(() -> status(mine), 3, TimeUnit.SECONDS);
    }

    /** При выходе из программы: ждём недолго, чтобы друзья не видели меня в сети. */
    void goodbye() {
        if (!signedIn()) return;
        try {
            net.submit(() -> {
                Presence.leave(cloud(), "pc");
                return null;
            }).get(3, TimeUnit.SECONDS);
        } catch (Exception ignored) { }
    }

    void typing(String uid, boolean on) {
        run((Callable<?>) () -> {
            if (on) Presence.typing(cloud(), uid);
            else Presence.stopTyping(cloud(), uid);
            return null;
        });
    }

    private synchronized void state(String conv, String id, int state) {
        JSONObject m = map("msg").optJSONObject(conv + "|" + id);
        if (m != null && m.optInt("state") < state) {
            try {
                m.put("state", state).put("saved", false);
            } catch (JSONException ignored) { }
            save();
        }
    }

    void write(JSONObject friend, String text) throws Exception {
        add("d:" + Social.idOf(friend.getString("pub")), friend.optString("name"), UUID.randomUUID().toString(),
                true, "", "", text, System.currentTimeMillis(), 0, false);
        events.changed();
        flush();
    }

    void flush() { run(this::flushNow); }

    private JSONObject friend(String conv) throws Exception {
        JSONArray friends = list("friends");
        for (int i = 0; i < friends.length(); i++) {
            JSONObject f = friends.getJSONObject(i);
            if (conv.equals("d:" + Social.idOf(f.getString("pub")))) return f;
        }
        return null;
    }

    private void flushNow() {
        try {
            if (cloud() == null) return;
            List<JSONObject> queued = new ArrayList<>();
            synchronized (this) {
                JSONObject all = map("msg");
                for (Iterator<String> i = all.keys(); i.hasNext(); ) {
                    JSONObject m = all.getJSONObject(i.next());
                    if (m.optBoolean("mine") && m.optInt("state") == 0 && m.optString("conv").startsWith("d:")) {
                        queued.add(m);
                    }
                }
            }
            queued.sort(Comparator.comparingLong(m -> m.optLong("t")));
            for (JSONObject m : queued) {
                JSONObject f = friend(m.getString("conv"));
                if (f == null || f.optString("uid").isEmpty()) continue;
                publish(f, new JSONObject().put("type", "dm").put("id", m.getString("id"))
                        .put("text", m.getString("text")).put("sent", m.getLong("t")).put("name", get("name")));
                state(m.getString("conv"), m.getString("id"), 1);
                events.changed();
            }
            backup();
        } catch (Exception ignored) { }
    }

    private void publish(JSONObject to, JSONObject message) throws Exception {
        message.put("uid", cloud().uid);
        cloud().send(to.getString("uid"), me().seal(to.getString("pub"), message));
    }

    /** Заявка или приглашение; бросает исключение, если не ушло. */
    void send(JSONObject to, String type, String code) throws Exception {
        publish(to, new JSONObject().put("type", type).put("code", code).put("name", get("name"))
                .put("username", get("username")).put("push", ""));
    }

    private void backup() {
        try {
            Cloud c = cloud();
            if (c == null) return;
            String vault = get("vault"), friends = list("friends").toString(), asked = list("asked").toString();
            if (!(friends + asked).equals(get("friendsSaved")) && !(friends + asked).equals("[][]")) {
                c.put("private/" + c.uid + "/friends",
                        Cloud.seal(vault, new JSONObject().put("friends", friends).put("asked", asked).toString()));
                set("friendsSaved", friends + asked);
            }
            JSONObject batch = new JSONObject();
            List<JSONObject> done = new ArrayList<>();
            synchronized (this) {
                JSONObject all = map("msg");
                for (Iterator<String> i = all.keys(); i.hasNext() && done.size() < 100; ) {
                    JSONObject m = all.getJSONObject(i.next());
                    if (m.optBoolean("saved")) continue;
                    JSONObject copy = new JSONObject(m.toString());
                    copy.remove("saved");
                    byte[] h = java.security.MessageDigest.getInstance("SHA-256")
                            .digest((m.getString("conv") + "|" + m.getString("id")).getBytes(StandardCharsets.UTF_8));
                    StringBuilder key = new StringBuilder();
                    for (int k = 0; k < 16; k++) key.append(String.format("%02x", h[k] & 0xff));
                    batch.put(key.toString(), Cloud.seal(vault, copy.toString()));
                    done.add(m);
                }
            }
            if (done.isEmpty()) return;
            c.patch("private/" + c.uid + "/history", batch);
            synchronized (this) {
                for (JSONObject m : done) m.put("saved", true);
                save();
            }
        } catch (Exception ignored) { }
    }

    // ---- приём ----

    /** Слушает входящие и копию переписки, которую пишет телефон. */
    void start() {
        stop();
        int mine = generation;
        if (!signedIn()) return;
        listen(mine, "inbox/" + get("uid"), (path, value) -> run(this::fetch));
        listen(mine, "private/" + get("uid"), this::merge);
        listen(mine, "typing/" + get("uid"), Presence::typingEvent);
        allowed = "";
        beaten = polled = 0;
        net.schedule(() -> status(mine), 2, TimeUnit.SECONDS);
        net.schedule(() -> tick(mine), 1, TimeUnit.SECONDS);
    }

    private void refreshFriends() {
        try {
            JSONArray friends = list("friends");
            String before = friends.toString();
            for (int i = 0; i < friends.length(); i++) {
                JSONObject f = friends.getJSONObject(i);
                JSONObject profile = f.optString("uid").isEmpty() ? null : cloud().object("profiles/" + f.optString("uid"));
                if (profile == null) continue;
                for (String k : new String[]{"name", "username"}) {
                    if (!profile.optString(k).isEmpty()) f.put(k, profile.optString(k));
                }
            }
            if (!friends.toString().equals(before) && before.equals(list("friends").toString())) {
                set("friends", friends.toString());
                events.changed();
            }
        } catch (Exception ignored) { }
    }

    private void tick(int mine) {
        if (mine != generation) return;
        refreshFriends();
        flushNow();
        net.schedule(() -> tick(mine), 60, TimeUnit.SECONDS);
    }

    synchronized void stop() {
        generation++;
        for (HttpURLConnection c : streams) new Thread(c::disconnect).start();
        streams.clear();
    }

    private interface Change { void apply(String path, Object value); }

    private void listen(int mine, String path, Change change) {
        Thread t = new Thread(() -> {
            long pause = 2000;
            while (mine == generation) {
                try {
                    HttpURLConnection c = cloud().stream(path);
                    synchronized (this) {
                        streams.add(c);
                    }
                    try (BufferedReader r = new BufferedReader(
                            new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
                        String line, event = "";
                        while (mine == generation && (line = r.readLine()) != null) {
                            if (line.startsWith("event: ")) {
                                event = line.substring(7);
                                if (event.equals("auth_revoked") || event.equals("cancel")) break;
                            } else if (line.startsWith("data: ") && (event.equals("put") || event.equals("patch"))) {
                                JSONObject d = new JSONObject(line.substring(6));
                                change.apply(d.getString("path"), d.opt("data"));
                                pause = 2000;
                            }
                        }
                    }
                } catch (Exception ignored) { }
                try {
                    Thread.sleep(pause);
                } catch (InterruptedException e) {
                    return;
                }
                pause = Math.min(pause * 2, 60000);
            }
        }, "stream");
        t.setDaemon(true);
        t.start();
    }

    /** Изменение в private/{uid}: целиком, ветка или одна запись. */
    private void merge(String path, Object value) {
        String[] parts = path.equals("/") ? new String[0] : path.substring(1).split("/");
        if (parts.length == 0 && value instanceof JSONObject) {
            JSONObject all = (JSONObject) value;
            for (Iterator<String> i = all.keys(); i.hasNext(); ) {
                String key = i.next();
                merge("/" + key, all.opt(key));
            }
            return;
        }
        if (parts.length == 0) return;
        String vault = get("vault");
        try {
            if (parts[0].equals("friends") && value instanceof String) {
                JSONObject f = new JSONObject(Cloud.open(vault, (String) value));
                String friends = f.optString("friends", "[]"), asked = f.optString("asked", "[]");
                if (!(friends + asked).equals(get("friendsSaved"))) {
                    set("friends", friends);
                    set("asked", asked);
                    set("friendsSaved", friends + asked);
                    events.changed();
                }
            } else if (parts[0].equals("history") && value instanceof JSONObject) {
                JSONObject all = (JSONObject) value;
                boolean news = false;
                for (Iterator<String> i = all.keys(); i.hasNext(); ) {
                    try {
                        JSONObject m = new JSONObject(Cloud.open(vault, all.getString(i.next())));
                        news |= add(m.getString("conv"), m.getString("title"), m.getString("id"),
                                m.getBoolean("mine"), m.getString("name"), m.getString("sender"),
                                m.getString("text"), m.getLong("t"), m.getInt("state"), true);
                    } catch (Exception ignored) { }
                }
                if (news) events.changed();
            } else if (parts[0].equals("history") && value instanceof String) {
                merge("/history", new JSONObject().put("one", value));
            }
        } catch (Exception ignored) { }
    }

    private Object fetch() {
        try {
            Cloud c = cloud();
            if (c == null) return null;
            JSONObject box = c.object("inbox/" + c.uid);
            if (box == null) return null;
            List<Object[]> in = new ArrayList<>();
            for (Iterator<String> i = box.keys(); i.hasNext(); ) {
                String key = i.next();
                try {
                    JSONObject entry = box.getJSONObject(key);
                    JSONObject msg = me().open(Base64.getDecoder().decode(entry.getString("data")));
                    if (!msg.getString("uid").equals(entry.getString("from"))) throw new SecurityException();
                    in.add(new Object[]{key, msg});
                } catch (Exception bad) {
                    c.delete("inbox/" + c.uid + "/" + key);
                }
            }
            in.sort(Comparator.comparingLong(a -> ((JSONObject) a[1]).optLong("t")));
            for (Object[] m : in) {
                if (handle((JSONObject) m[1])) c.delete("inbox/" + c.uid + "/" + m[0]);
            }
            backup();
        } catch (Exception ignored) { }
        return null;
    }

    private boolean handle(JSONObject msg) throws Exception {
        String type = msg.getString("type"), pub = msg.getString("pub"), conv = "d:" + Social.idOf(pub);
        if (!type.equals("dm") && !type.equals("ack")) {
            if (type.equals("accept") && indexOf(list("asked"), pub) >= 0) remember("friends", msg);
            events.incoming(msg);
            events.changed();
            return true;
        }
        JSONObject f = friend(conv);
        if (f == null) return System.currentTimeMillis() - msg.optLong("t") > 7L * 24 * 60 * 60 * 1000;
        String id = msg.getString("id");
        if (type.equals("ack")) {
            state(conv, id, 2);
        } else {
            if (add(conv, f.optString("name"), id, false, f.optString("name"), "", msg.getString("text"),
                    msg.getLong("sent"), 2, false)) {
                events.incoming(msg);
            }
            publish(f, new JSONObject().put("type", "ack").put("id", id));
        }
        events.changed();
        return true;
    }
}
