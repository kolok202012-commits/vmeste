package ru.vmeste.app;

import java.util.UUID;
import java.util.concurrent.*;
import javafx.animation.*;
import javafx.application.Platform;
import javafx.scene.media.Media;
import javafx.scene.media.MediaPlayer;
import javafx.util.Duration;
import org.json.*;

/** Открытая комната и плеер, который держится вровень с остальными. */
final class Session {
    private static final String BROKER = "broker.emqx.io";
    private static final int PORT = 8883;

    final Room room;
    private final PcVoice voice;
    private final Clock clock = new Clock();
    private final Yandex api;
    private final Runnable changed;
    private final java.util.function.Consumer<String> problem;
    private final ExecutorService io = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "room");
        t.setDaemon(true);
        return t;
    });
    private final Timeline timer;

    private final Rooms.Keeper keeper;
    private MediaPlayer player;
    private String loadedQid = "";
    private boolean ready, wantMic, closed;
    private long lastSeek, retryAt, pausedTarget = -1, micAsked;
    private int retries;
    double volume = 0.8;

    /** Медленно: вызывать не в главном потоке. */
    Session(boolean host, String code, String name, String id, String pub, String uid, String token,
            Store store, Runnable changed, java.util.function.Consumer<String> problem) throws Exception {
        this.changed = changed;
        this.problem = problem;
        api = new Yandex(token);
        api.checkAccount();
        clock.sync();
        Crypto crypto = new Crypto(code);
        String me = id + "-pc"; // тот же аккаунт с телефона не должен с нами путаться
        room = new Room(host, code, name, me, pub, crypto, new Mqtt(BROKER, PORT, true), clock, Platform::runLater,
                new Room.Listener() {
                    @Override public void onRoomChanged() { changed.run(); }
                    @Override public void onChat(JSONArray messages) {
                        for (int i = 0; i < messages.length(); i++) {
                            JSONObject m = messages.optJSONObject(i);
                            store.addTemporary("r:" + code, "Комната " + code, m.optString("id"),
                                    me.equals(m.optString("from")), m.optString("name"),
                                    m.optString("uid").isEmpty() ? m.optString("from")
                                            : m.optString("from") + "|" + m.optString("uid"), m.optString("text"),
                                    m.optLong("t"));
                        }
                        changed.run();
                    }
                    @Override public JSONArray history() {
                        JSONArray out = new JSONArray();
                        for (JSONObject m : store.messages("r:" + code)) {
                            try {
                                String[] from = m.optString("sender").split("\\|", 2);
                                out.put(new JSONObject().put("id", m.optString("id")).put("from", from[0])
                                        .put("uid", from.length > 1 ? from[1] : "")
                                        .put("name", m.optString("name")).put("text", m.optString("text"))
                                        .put("t", m.optLong("t")));
                            } catch (JSONException ignored) { }
                        }
                        return out;
                    }
                });
        room.myUid = uid;
        if (host) {
            Cloud cloud = store.cloud();
            String account = api.accountId();
            room.restore(Rooms.open(cloud, account, code));
            keeper = new Rooms.Keeper(cloud, account, room);
        } else {
            keeper = null;
        }
        voice = new PcVoice(crypto, new Mqtt(BROKER, PORT, true), me);
        timer = new Timeline(new KeyFrame(Duration.millis(300), e -> tick()));
        timer.setCycleCount(Animation.INDEFINITE);
        Platform.runLater(() -> {
            if (closed) return;
            room.start();
            timer.play();
        });
    }

    boolean micOn() { return wantMic; }

    void setMic(boolean on) {
        if (on && !voice.startRecording()) {
            problem.accept("Микрофон не найден или занят");
            return;
        }
        if (!on) voice.stopRecording();
        wantMic = on;
        micAsked = System.currentTimeMillis();
        room.mic(on);
        changed.run();
    }

    private void tick() {
        room.tick();
        if (keeper != null) keeper.tick();
        if (wantMic && !room.talking(room.myId) && System.currentTimeMillis() - micAsked > 3000) {
            micAsked = System.currentTimeMillis();
            room.mic(true);
        }
        if (player != null) player.setVolume(voice.speaking() ? volume * 0.3 : volume);
        sync();
    }

    private void sync() {
        JSONObject cur = room.current();
        if (cur == null) {
            release();
            return;
        }
        String qid = cur.optString("qid");
        if (!qid.equals(loadedQid)) {
            retries = 0;
            load(qid, cur.optString("id"));
            return;
        }
        if (player == null && retryAt > 0 && System.currentTimeMillis() > retryAt) {
            load(qid, cur.optString("id"));
            return;
        }
        if (!ready) return;
        long now = clock.now();
        long expected = room.position(now);
        long actual = (long) player.getCurrentTime().toMillis();
        boolean ended = expected >= player.getTotalDuration().toMillis() - 500;
        boolean playing = player.getStatus() == MediaPlayer.Status.PLAYING;
        if (room.playing() && now >= room.at()) {
            pausedTarget = -1;
            if (ended) return;
            if (!playing) {
                if (Math.abs(actual - expected) > 300) seek(expected);
                player.play();
            } else if (Math.abs(actual - expected) > 700 && System.currentTimeMillis() - lastSeek > 4000) {
                seek(expected + 200);
            }
        } else {
            if (playing) player.pause();
            long target = room.playing() ? expected : room.pausedPos();
            if (!ended && target != pausedTarget) {
                pausedTarget = target;
                if (Math.abs(actual - target) > 300) seek(target);
            }
        }
    }

    private void seek(long ms) {
        lastSeek = System.currentTimeMillis();
        player.seek(Duration.millis(ms));
    }

    private void load(String qid, String trackId) {
        release();
        loadedQid = qid;
        io.execute(() -> {
            try {
                String url = api.streamUrl(trackId);
                Platform.runLater(() -> {
                    if (closed || !qid.equals(loadedQid) || player != null) return;
                    try {
                        MediaPlayer p = new MediaPlayer(new Media(url));
                        player = p;
                        p.setVolume(volume);
                        p.setOnReady(() -> ready = true);
                        p.setOnError(() -> failed(p.getError() == null ? "ошибка плеера" : p.getError().getMessage()));
                    } catch (Exception e) {
                        failed(e.getMessage());
                    }
                });
            } catch (Exception e) {
                Platform.runLater(() -> {
                    if (qid.equals(loadedQid)) failed(e.getMessage());
                });
            }
        });
    }

    private void failed(String why) {
        String qid = loadedQid;
        release();
        loadedQid = qid;
        if (retries++ < 2) retryAt = System.currentTimeMillis() + 3000;
        else problem.accept("Трек не загрузился: " + why);
    }

    private void release() {
        if (player != null) player.dispose();
        player = null;
        loadedQid = "";
        ready = false;
        retryAt = 0;
        pausedTarget = -1;
    }

    void close() {
        closed = true;
        if (keeper != null) keeper.save();
        timer.stop();
        release();
        voice.close();
        room.close();
        io.shutdownNow();
    }
}
