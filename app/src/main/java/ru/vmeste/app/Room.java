package ru.vmeste.app;

import java.util.*;
import java.util.concurrent.Executor;
import org.json.*;

/**
 * Комната. Ведущий хранит состояние и применяет команды, остальные шлют ему команды
 * и повторяют полученное состояние. Сначала ведёт создатель; если он вышел или пропал,
 * ведущим становится следующий по порядку входа. Все методы вызываются в одном потоке (exec).
 */
public final class Room implements Mqtt.Listener {
    public interface Listener {
        void onRoomChanged();
        default void onChat(JSONArray messages) { }
        default JSONArray history() { return new JSONArray(); }
    }

    static final long LEAD_TRACK = 2500, LEAD_SHORT = 500;
    static final int MAX_QUEUE = 200, HISTORY_BATCH = 100;

    static final long SILENCE = 12000, NEXT_IN_LINE = 8000, CLAIM_WAIT = 4500;
    private boolean host; // веду ли комнату сейчас
    private boolean claiming; // возвращаюсь в свою комнату и смотрю, ведёт ли её кто-то
    private long term = 1, connectedAt; // term растёт с каждой передачей: старый ведущий уступает
    public final String code, name;
    public final String myId;
    String myUid = ""; // аккаунт: чтобы участники могли добавить меня в друзья
    private final String myPub;
    private final Executor exec;
    private final Crypto crypto;
    private final Mqtt mqtt;
    private final Clock clock;
    private final Listener listener;
    private final Map<String, JSONObject> people = new LinkedHashMap<>();
    private final Map<String, Long> seen = new HashMap<>();

    private JSONArray queue = new JSONArray();
    private int index = -1;
    private boolean playing;
    private long pos, at;
    private String sid = UUID.randomUUID().toString().substring(0, 8);
    private long seq, lastPublish, lastHello, lastFromHost;
    private JSONArray members = new JSONArray();
    private final Set<String> talking = new LinkedHashSet<>();
    private boolean connected, closed;
    private final Map<String, String> typerNames = new LinkedHashMap<>();
    private final Map<String, Long> typerUntil = new HashMap<>();

    public Room(boolean host, String code, String name, String myId, String myPub, Crypto crypto, Mqtt mqtt,
                Clock clock, Executor exec, Listener listener) {
        this.host = host;
        this.code = code;
        this.name = name;
        this.myId = myId;
        this.myPub = myPub;
        this.crypto = crypto;
        this.mqtt = mqtt;
        this.clock = clock;
        this.exec = exec;
        this.listener = listener;
        if (host) refreshMembers();
        else sid = "";
    }

    public void start() { mqtt.start(this, crypto.topic + "/cmd", crypto.topic + "/state"); }

    public void close() {
        if (!host && connected) command(msg("bye"));
        if (host && connected && !people.isEmpty()) handOver();
        closed = true;
        mqtt.close();
    }

    // ---- чтение состояния ----

    public boolean connected() { return connected; }
    public boolean leading() { return host; }
    public boolean claiming() { return claiming; }
    public boolean hostOnline() { return host || clock.now() - lastFromHost < 15000; }
    public JSONArray queue() { return queue; }
    public JSONArray members() { return members; }
    public int index() { return index; }
    public boolean playing() { return playing; }
    public long at() { return at; }
    public long pausedPos() { return pos; }
    public JSONObject current() { return index >= 0 ? queue.optJSONObject(index) : null; }

    /** Где сейчас должен быть трек, мс. */
    public long position() { return position(clock.now()); }

    public long position(long now) {
        return playing ? pos + Math.max(0, now - at) : pos;
    }

    public boolean talking(String id) { return talking.contains(id); }

    private String currentId() {
        JSONObject c = current();
        return c == null ? "" : c.optString("qid");
    }

    // ---- действия пользователя ----

    public void play() { command(msg("play")); }
    public void pause() { command(msg("pause")); }
    public void next() { command(msg("next", "qid", currentId())); }
    public void prev() { command(msg("prev", "qid", currentId())); }
    public void seek(long to) { command(msg("seek", "qid", currentId(), "pos", to)); }
    public void jump(String qid) { command(msg("jump", "qid", qid)); }
    public void remove(String qid) { command(msg("remove", "qid", qid)); }
    /** Ставит песню перед другой; пустое before означает в конец очереди. */
    public void move(String qid, String before) { command(msg("move", "qid", qid, "before", before)); }
    public void add(JSONArray tracks) { command(msg("add", "tracks", tracks)); }

    public void say(String text) {
        command(msg("chat", "text", text, "id", UUID.randomUUID().toString()));
    }
    public void mic(boolean on) { command(msg("mic", "on", on)); }
    public void typing(boolean on) { command(msg("typing", "on", on)); }

    /** «Аня печатает…» для чата комнаты; пусто, если никто не набирает. */
    public String typingText() {
        List<String> who = new ArrayList<>();
        for (Map.Entry<String, String> e : typerNames.entrySet()) {
            if (typerUntil.get(e.getKey()) > clock.now()) who.add(e.getValue());
        }
        if (who.isEmpty()) return "";
        return String.join(", ", who) + (who.size() == 1 ? " печатает…" : " печатают…");
    }

    private void noteTyping(String from, String who, boolean on) {
        if (from.equals(myId)) return;
        if (on) {
            typerNames.put(from, who);
            typerUntil.put(from, clock.now() + Presence.TYPING_MS);
        } else {
            typerNames.remove(from);
        }
    }

    /** Очередь и место в ней: чтобы комната пережила выход создателя. */
    public String snapshot() {
        try {
            return new JSONObject().put("queue", queue).put("index", index).put("pos", position()).toString();
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Вызывает создатель до start(). Если комнату уже ведут, он войдёт обычным участником. */
    public void restore(String saved) {
        if (!host || saved.isEmpty()) return;
        try {
            JSONObject o = new JSONObject(saved);
            queue = o.getJSONArray("queue");
            index = queue.length() == 0 ? -1 : Math.max(0, Math.min(o.getInt("index"), queue.length() - 1));
            pos = index < 0 ? 0 : Math.max(0, o.optLong("pos"));
            playing = false;
            host = false;
            claiming = true;
            sid = "";
            members = new JSONArray();
        } catch (JSONException ignored) { } // повреждённая запись: комната начнётся пустой
    }

    // ---- передача комнаты ----

    /** Беру комнату на себя; участники остаются в прежнем порядке. */
    private void lead(String gone) {
        host = true;
        claiming = false;
        sid = UUID.randomUUID().toString().substring(0, 8);
        seq = 0;
        people.clear();
        seen.clear();
        for (int i = 0; i < members.length(); i++) {
            JSONObject p = members.optJSONObject(i);
            String id = p.optString("id");
            if (id.equals(myId) || id.equals(gone)) continue;
            people.put(id, p);
            seen.put(id, clock.now());
        }
        talking.remove(gone);
        typerNames.remove(gone);
        refreshMembers();
        changed();
    }

    /** Уступаю другому ведущему: его передача новее. */
    private void follow() {
        host = false;
        people.clear();
        seen.clear();
        lastHello = 0;
    }

    /** Уходя, отдаю состояние без себя: первый в списке берёт комнату. */
    private void handOver() {
        JSONArray rest = new JSONArray();
        for (JSONObject p : people.values()) rest.put(p);
        talking.remove(myId);
        members = rest;
        seq++;
        try {
            publish("/state", state().put("left", true));
        } catch (JSONException ignored) { }
    }

    /** Моё место в очереди на ведущего: 0 у того, кто зашёл сразу после него. */
    private int place() {
        for (int i = 1; i < members.length(); i++) {
            if (myId.equals(members.optJSONObject(i).optString("id"))) return i - 1;
        }
        return members.length();
    }

    private JSONObject state() throws JSONException {
        return new JSONObject().put("sid", sid).put("seq", seq).put("term", term)
                .put("queue", queue).put("index", index).put("playing", playing)
                .put("pos", pos).put("at", at).put("members", members)
                .put("talking", talkingList());
    }

    private JSONObject msg(String type, Object... kv) {
        try {
            JSONObject o = new JSONObject().put("type", type).put("from", myId).put("name", name).put("pub", myPub).put("uid", myUid);
            for (int i = 0; i < kv.length; i += 2) o.put((String) kv[i], kv[i + 1]);
            return o;
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    private void command(JSONObject c) {
        if (host) apply(c);
        else publish("/cmd", c);
    }

    private void publish(String suffix, JSONObject o) {
        try {
            mqtt.publish(crypto.topic + suffix, crypto.seal(o.toString()));
        } catch (Exception ignored) { }
    }

    // ---- сторона создателя ----

    private void apply(JSONObject c) {
        try {
            String type = c.getString("type"), qid = c.optString("qid");
            long now = clock.now();
            switch (type) {
                case "hello":
                    String from = c.getString("from");
                    boolean isNew = !people.containsKey(from);
                    if (from.equals(myId) || (isNew && people.size() >= 20)) return;
                    people.put(from, person(from, c.optString("name", "Гость"), c.optString("pub"), c.optString("uid")));
                    seen.put(from, now);
                    refreshMembers();
                    if (isNew) {
                        changed();
                        sendHistory();
                    }
                    return;
                case "bye":
                    drop(c.optString("from"));
                    refreshMembers();
                    break;
                case "chat": {
                    String text = c.optString("text").trim();
                    if (text.isEmpty()) return;
                    if (text.length() > 1000) text = text.substring(0, 1000);
                    JSONArray one = new JSONArray().put(new JSONObject().put("id", c.getString("id"))
                            .put("from", c.optString("from")).put("uid", c.optString("uid")).put("name", c.optString("name"))
                            .put("text", text).put("t", now));
                    publish("/state", new JSONObject().put("messages", one));
                    listener.onChat(one);
                    return;
                }
                case "typing": {
                    String who = c.optString("from");
                    if (!who.equals(myId) && !people.containsKey(who)) return;
                    noteTyping(who, c.optString("name"), c.optBoolean("on"));
                    publish("/state", new JSONObject().put("typing", new JSONObject().put("from", who)
                            .put("name", c.optString("name")).put("on", c.optBoolean("on"))));
                    return;
                }
                case "mic": {
                    String who = c.optString("from");
                    if (c.optBoolean("on")) {
                        if ((!who.equals(myId) && !people.containsKey(who)) || !talking.add(who)) return;
                    } else if (!talking.remove(who)) {
                        return;
                    }
                    break;
                }
                case "play":
                    if (playing || index < 0) return;
                    if (pos >= current().optLong("dur") - 500) pos = 0;
                    playing = true;
                    at = now + LEAD_SHORT;
                    break;
                case "pause":
                    if (!playing) return;
                    pos = position();
                    playing = false;
                    break;
                case "seek":
                    if (index < 0 || !qid.equals(currentId())) return;
                    pos = Math.max(0, Math.min(c.getLong("pos"), current().optLong("dur")));
                    at = now + LEAD_SHORT;
                    break;
                case "next":
                    // qid защищает от двойного пропуска, если двое нажали одновременно
                    if (index < 0 || !qid.equals(currentId())) return;
                    if (index + 1 < queue.length()) {
                        switchTo(index + 1);
                    } else {
                        pos = current().optLong("dur");
                        playing = false;
                    }
                    break;
                case "prev":
                    if (index < 0 || !qid.equals(currentId())) return;
                    if (position() > 3000 || index == 0) switchTo(index);
                    else switchTo(index - 1);
                    break;
                case "jump": {
                    int i = find(qid);
                    if (i < 0) return;
                    switchTo(i);
                    break;
                }
                case "remove": {
                    int i = find(qid);
                    if (i < 0) return;
                    queue.remove(i);
                    if (i < index) {
                        index--;
                    } else if (i == index) {
                        if (index < queue.length()) {
                            boolean was = playing;
                            switchTo(index);
                            playing = was;
                        } else {
                            index = queue.length() - 1;
                            pos = index < 0 ? 0 : current().optLong("dur");
                            playing = false;
                        }
                    }
                    break;
                }
                case "move": {
                    int i = find(qid);
                    String before = c.optString("before");
                    if (i < 0 || before.equals(qid)) return;
                    String playingNow = index < 0 ? "" : currentId();
                    List<Object> order = new ArrayList<>();
                    for (int k = 0; k < queue.length(); k++) order.add(queue.get(k));
                    Object track = order.remove(i);
                    int place = order.size();
                    for (int k = 0; k < order.size(); k++) {
                        if (before.equals(((JSONObject) order.get(k)).optString("qid"))) place = k;
                    }
                    if (place == i) return;
                    order.add(place, track);
                    queue = new JSONArray();
                    for (Object o : order) queue.put(o);
                    // играющая песня не прерывается, меняется только её место
                    if (index >= 0) index = find(playingNow);
                    break;
                }
                case "add": {
                    JSONArray tracks = c.getJSONArray("tracks");
                    boolean idle = index < 0 || (!playing && index == queue.length() - 1
                            && pos >= current().optLong("dur") - 500);
                    // освобождаем место за счёт уже прослушанного
                    while (queue.length() + tracks.length() > MAX_QUEUE && index > 0) {
                        queue.remove(0);
                        index--;
                    }
                    int first = queue.length();
                    for (int i = 0; i < tracks.length() && queue.length() < MAX_QUEUE; i++) {
                        JSONObject t = tracks.getJSONObject(i);
                        queue.put(new JSONObject()
                                .put("qid", UUID.randomUUID().toString().substring(0, 8))
                                .put("id", t.getString("id"))
                                .put("title", t.optString("title"))
                                .put("artist", t.optString("artist"))
                                .put("dur", t.optLong("dur"))
                                .put("cover", t.optString("cover"))
                                .put("by", c.optString("name")));
                    }
                    if (idle && queue.length() > first) switchTo(first);
                    break;
                }
                default:
                    return;
            }
            changed();
        } catch (JSONException ignored) { }
    }

    private void switchTo(int i) {
        index = i;
        pos = 0;
        playing = true;
        at = clock.now() + LEAD_TRACK;
    }

    /** Новому участнику отдаём всю переписку комнаты порциями. */
    private void sendHistory() throws JSONException {
        JSONArray all = listener.history(), part = new JSONArray();
        for (int i = 0; i < all.length(); i++) {
            part.put(all.getJSONObject(i));
            if (part.length() == HISTORY_BATCH || i == all.length() - 1) {
                publish("/state", new JSONObject().put("messages", part));
                part = new JSONArray();
            }
        }
    }

    private int find(String qid) {
        for (int i = 0; i < queue.length(); i++)
            if (qid.equals(queue.optJSONObject(i).optString("qid"))) return i;
        return -1;
    }

    private void refreshMembers() {
        JSONArray m = new JSONArray().put(person(myId, name, myPub, myUid));
        for (JSONObject p : people.values()) m.put(p);
        members = m;
    }

    private static JSONObject person(String id, String name, String pub, String uid) {
        try {
            return new JSONObject().put("id", id).put("name", name).put("pub", pub).put("uid", uid);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    private void drop(String id) {
        people.remove(id);
        talking.remove(id);
        typerNames.remove(id);
    }

    private JSONArray talkingList() {
        JSONArray a = new JSONArray();
        for (String id : talking) a.put(id);
        return a;
    }

    private void changed() {
        seq++;
        broadcast();
        listener.onRoomChanged();
    }

    private void broadcast() {
        lastPublish = clock.now();
        try {
            publish("/state", state());
        } catch (JSONException ignored) { }
    }

    // ---- общее ----

    /** Вызывать несколько раз в секунду. */
    public void tick() {
        long now = clock.now();
        if (host) {
            if (playing && current() != null && current().optLong("dur") > 0
                    && position() >= current().optLong("dur")) {
                apply(msg("next", "qid", currentId()));
            }
            boolean left = false;
            for (String id : new ArrayList<>(people.keySet())) {
                Long last = seen.get(id);
                if (last == null || now - last > 25000) {
                    drop(id);
                    left = true;
                }
            }
            if (left) {
                refreshMembers();
                changed();
            } else if (now - lastPublish > 4000) {
                broadcast();
            }
        } else if (connected) {
            if (claiming && now - connectedAt > CLAIM_WAIT) {
                lead("");
                return;
            }
            // ведущий молчит: комнату берут по очереди, в порядке входа
            if (!claiming && lastFromHost != 0 && now - lastFromHost > SILENCE + NEXT_IN_LINE * place()) {
                term++;
                lead(members.length() > 0 ? members.optJSONObject(0).optString("id") : "");
                return;
            }
            if (now - lastHello > (lastFromHost == 0 ? 2000 : 8000)) {
                lastHello = now;
                publish("/cmd", msg("hello"));
            }
        }
    }

    @Override public void onMessage(String topic, byte[] payload) {
        exec.execute(() -> {
            if (closed) return;
            boolean command = topic.endsWith("/cmd");
            if (command ? !host : !topic.endsWith("/state")) return;
            try {
                JSONObject o = new JSONObject(crypto.open(payload));
                if (command) {
                    apply(o);
                    return;
                }
                JSONArray messages = o.optJSONArray("messages");
                if (messages != null) {
                    if (!host) listener.onChat(messages);
                    return;
                }
                JSONObject typing = o.optJSONObject("typing");
                if (typing != null) {
                    if (!host) noteTyping(typing.optString("from"), typing.optString("name"), typing.optBoolean("on"));
                    return;
                }
                String from = o.getString("sid");
                long round = o.optLong("term");
                if (host) {
                    // двое ведут одну комнату (например, после обрыва связи): остаётся один
                    if (from.equals(sid) || round < term || (round == term && from.compareTo(sid) > 0)) return;
                    follow();
                } else if (from.equals(sid) ? o.getLong("seq") < seq
                        : round < term && clock.now() - lastFromHost < SILENCE / 2) {
                    return;
                }
                sid = from;
                term = round;
                seq = o.getLong("seq");
                claiming = false;
                queue = o.getJSONArray("queue");
                index = o.getInt("index");
                playing = o.getBoolean("playing");
                pos = o.getLong("pos");
                at = o.getLong("at");
                members = o.getJSONArray("members");
                talking.clear();
                JSONArray who = o.getJSONArray("talking");
                for (int i = 0; i < who.length(); i++) talking.add(who.optString(i));
                lastFromHost = clock.now();
                if (o.optBoolean("left") && members.length() > 0
                        && myId.equals(members.optJSONObject(0).optString("id"))) {
                    term++;
                    lead("");
                    return;
                }
                listener.onRoomChanged();
            } catch (Exception ignored) {
                // чужое или повреждённое сообщение
            }
        });
    }

    @Override public void onConnection(boolean up) {
        exec.execute(() -> {
            if (closed) return;
            connected = up;
            lastHello = 0;
            if (up) {
                connectedAt = clock.now();
                // пока не было связи, молчание ведущего не считается
                if (lastFromHost != 0) lastFromHost = clock.now();
                if (host) broadcast();
            }
            listener.onRoomChanged();
        });
    }
}
