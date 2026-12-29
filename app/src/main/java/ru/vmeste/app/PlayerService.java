package ru.vmeste.app;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.graphics.*;
import android.graphics.drawable.Icon;
import android.media.session.*;
import java.io.InputStream;
import java.net.URL;
import android.media.*;
import android.net.wifi.WifiManager;
import android.os.*;
import java.util.concurrent.*;
import org.json.JSONArray;
import org.json.JSONObject;

/** Держит комнату и плеер, пока приложение свёрнуто или экран выключен. */
public final class PlayerService extends Service {
    static final String BROKER = "broker.emqx.io";
    static final int BROKER_PORT = 8883;

    static final String ACTION_START = "start", ACTION_TOGGLE = "toggle",
            ACTION_NEXT = "next", ACTION_PREV = "prev", ACTION_LEAVE = "leave";

    static PlayerService self;
    static Runnable listener;
    static String status = "";

    Room room;
    private Rooms.Keeper keeper;
    Voice voice;
    private boolean wantMic, micForeground;
    private long micAsked;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newCachedThreadPool();
    private final Clock clock = new Clock();
    private Yandex yandex;

    private MediaPlayer player;
    private String loadedQid;
    private boolean prepared, seeking;
    private long lastSeek, retryAt, pausedTarget = -1;
    private int retries;
    private String notified = "";
    private float volume = 1f, applied = -1f;
    private MediaSession session;
    private Bitmap cover;
    private String coverUri = "";
    private int generation;

    private PowerManager.WakeLock wake;
    private WifiManager.WifiLock wifi;
    private AudioManager audio;
    private AudioFocusRequest focus;

    private final BroadcastReceiver noisy = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (room != null) room.pause(); // выдернули наушники
        }
    };

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (room != null) {
                room.tick();
                if (keeper != null) keeper.tick();
                syncVoice();
                syncPlayer();
            }
            main.postDelayed(this, 300);
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        self = this;
        Online.start(this);
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("play", "Воспроизведение",
                NotificationManager.IMPORTANCE_LOW));
        wake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "vmeste:room");
        wake.acquire(12 * 60 * 60 * 1000L);
        wifi = ((WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE))
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "vmeste:wifi");
        wifi.acquire();
        audio = getSystemService(AudioManager.class);
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attributes())
                .setOnAudioFocusChangeListener(change -> {
                    // во время звонка молчим только у себя, позиция остаётся общей
                    volume = change == AudioManager.AUDIOFOCUS_GAIN ? 1f : 0f;
                    if (volume == 0f && wantMic) setMic(false);
                    applyVolume();
                }, main)
                .build();
        session = new MediaSession(this, "vmeste");
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { if (room != null) room.play(); }
            @Override public void onPause() { if (room != null) room.pause(); }
            @Override public void onSkipToNext() { if (room != null) room.next(); }
            @Override public void onSkipToPrevious() { if (room != null) room.prev(); }
            @Override public void onSeekTo(long pos) { if (room != null) room.seek(pos); }
            @Override public void onCustomAction(String action, Bundle extras) {
                if (ACTION_LEAVE.equals(action)) stopSelf();
            }
        }, main);
        session.setActive(true);
        registerReceiver(noisy, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
        main.post(tick);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_START.equals(action)) {
            foreground("Подключаемся…");
            join(intent.getStringExtra("code"), intent.getStringExtra("name"),
                    intent.getBooleanExtra("host", false), intent.getStringExtra("token"),
                    intent.getStringExtra("id"), intent.getStringExtra("pub"));
        } else if (ACTION_TOGGLE.equals(action) && room != null) {
            if (room.playing()) room.pause(); else room.play();
        } else if (ACTION_NEXT.equals(action) && room != null) {
            room.next();
        } else if (ACTION_PREV.equals(action) && room != null) {
            room.prev();
        } else if (ACTION_LEAVE.equals(action) || room == null) {
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    private void join(String code, String name, boolean host, String token, String id, String pub) {
        leave();
        int mine = ++generation;
        status = "Проверяем подписку и подключаемся…";
        changed();
        io.execute(() -> {
            try {
                Yandex api = new Yandex(token);
                api.checkAccount();
                clock.sync();
                Crypto crypto = new Crypto(code);
                Cloud cloud = host ? Account.cloud(this) : null;
                if (host && cloud == null) throw new IllegalStateException("войдите в аккаунт заново");
                String account = host ? api.accountId() : "";
                String stored = host ? Rooms.open(cloud, account, code) : "";
                main.post(() -> {
                    if (mine != generation || self != this) return;
                    yandex = api;
                    room = new Room(host, code, name, id, pub, crypto, new Mqtt(BROKER, BROKER_PORT, true),
                            clock, main::post, new Room.Listener() {
                        @Override public void onRoomChanged() { changed(); }
                        @Override public void onChat(JSONArray messages) { saveChat(id, code, messages); }
                        @Override public JSONArray history() {
                            return ChatStore.get(PlayerService.this).history("r:" + code);
                        }
                    });
                    room.myUid = getSharedPreferences("app", MODE_PRIVATE).getString("uid", "");
                    room.restore(stored);
                    keeper = host ? new Rooms.Keeper(cloud, account, room) : null;
                    room.start();
                    voice = new Voice(crypto, new Mqtt(BROKER, BROKER_PORT, true), id);
                    audio.requestAudioFocus(focus);
                    status = "";
                    changed();
                });
            } catch (Exception e) {
                main.post(() -> {
                    if (mine != generation) return;
                    status = "Не получилось: " + e.getMessage();
                    if (Rooms.FULL.equals(e.getMessage())) {
                        android.widget.Toast.makeText(this, Rooms.FULL, android.widget.Toast.LENGTH_LONG).show();
                    }
                    changed();
                    stopSelf();
                });
            }
        });
    }

    boolean wantsMic() { return wantMic; }

    void setMic(boolean on) {
        if (room == null || voice == null) return;
        wantMic = on;
        if (on) {
            try {
                microphoneType(true);
                callMode(true);
                if (!voice.startRecording()) throw new IllegalStateException("микрофон занят");
            } catch (RuntimeException e) {
                status = "Микрофон не включился: " + e.getMessage();
                setMic(false);
                return;
            }
        } else {
            voice.stopRecording();
            callMode(false);
            if (micForeground) microphoneType(false);
        }
        micAsked = SystemClock.elapsedRealtime();
        room.mic(on);
        if (listener != null) listener.run();
    }

    private void syncVoice() {
        // напоминаем комнате о микрофоне, если связь прерывалась
        if (wantMic && !room.talking(room.myId) && SystemClock.elapsedRealtime() - micAsked > 3000) {
            micAsked = SystemClock.elapsedRealtime();
            room.mic(true);
        }
        applyVolume();
    }

    private void applyVolume() {
        float v = voice != null && voice.speaking() ? volume * 0.3f : volume;
        if (player != null && v != applied) {
            applied = v;
            player.setVolume(v, v);
        }
    }

    /** Режим связи нужен для подавления эха. */
    private void callMode(boolean on) {
        audio.setMode(on ? AudioManager.MODE_IN_COMMUNICATION : AudioManager.MODE_NORMAL);
        boolean headset = false;
        for (AudioDeviceInfo d : audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            int t = d.getType();
            headset |= t == AudioDeviceInfo.TYPE_WIRED_HEADSET || t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                    || t == AudioDeviceInfo.TYPE_USB_HEADSET || t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                    || t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO;
        }
        audio.setSpeakerphoneOn(on && !headset);
    }

    private void microphoneType(boolean on) {
        micForeground = on;
        if (Build.VERSION.SDK_INT < 30) return;
        JSONObject cur = room.current();
        startForeground(1, notification(cur == null ? "Очередь пуста" : cur.optString("title")),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                        | (on ? ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE : 0));
    }

    private void saveChat(String myId, String code, JSONArray messages) {
        ChatStore store = ChatStore.get(this);
        String conv = "r:" + code;
        for (int i = 0; i < messages.length(); i++) {
            JSONObject m = messages.optJSONObject(i);
            boolean mine = myId.equals(m.optString("from"));
            boolean added = store.add(conv, "Комната " + code, m.optString("id"), mine, m.optString("name"),
                    m.optString("uid").isEmpty() ? m.optString("from") : m.optString("from") + "|" + m.optString("uid"),
                    m.optString("text"), m.optLong("t"), ChatStore.DELIVERED);
            // о старой переписке не напоминаем
            if (added && !mine && !conv.equals(ChatStore.open) && !Reactions.removal(m.optString("text")) && clock.now() - m.optLong("t") < 60000) {
                InboxService.notifyMessage(this, conv, "Комната " + code,
                        m.optString("name") + ": " + Media.preview(m.optString("text")));
            }
        }
    }

    private void syncPlayer() {
        JSONObject cur = room.current();
        if (cur == null) {
            release();
            return;
        }
        String qid = cur.optString("qid");
        if (!qid.equals(loadedQid)) {
            retries = 0;
            load(qid, cur.optString("id"));
            updateNotification();
            return;
        }
        if (player == null && retryAt > 0 && SystemClock.elapsedRealtime() > retryAt) {
            load(qid, cur.optString("id"));
            return;
        }
        if (!prepared || seeking) return;

        long now = clock.now();
        long expected = room.position(now);
        long actual = player.getCurrentPosition();
        boolean ended = expected >= player.getDuration() - 500;
        if (room.playing() && now >= room.at()) {
            pausedTarget = -1;
            if (ended) return;
            if (!player.isPlaying()) {
                if (Math.abs(actual - expected) > 300) seek(expected);
                player.start();
            } else if (Math.abs(actual - expected) > 700
                    && SystemClock.elapsedRealtime() - lastSeek > 4000) {
                seek(expected + 250); // небольшой запас на саму перемотку
            }
        } else {
            if (player.isPlaying()) player.pause();
            long target = room.playing() ? expected : room.pausedPos();
            // один раз на каждую новую позицию, чтобы не перематывать по кругу
            if (!ended && target != pausedTarget) {
                pausedTarget = target;
                if (Math.abs(actual - target) > 300) seek(target);
            }
        }
    }

    private void seek(long ms) {
        seeking = true;
        lastSeek = SystemClock.elapsedRealtime();
        player.seekTo(ms, MediaPlayer.SEEK_CLOSEST);
    }

    private void load(String qid, String trackId) {
        release();
        loadedQid = qid;
        Yandex api = yandex;
        io.execute(() -> {
            try {
                String url = api.streamUrl(trackId);
                main.post(() -> {
                    if (room == null || !qid.equals(loadedQid) || player != null) return;
                    try {
                        MediaPlayer p = new MediaPlayer();
                        player = p;
                        p.setAudioAttributes(attributes());
                        p.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);
                        applied = -1f;
                        applyVolume();
                        p.setOnPreparedListener(x -> prepared = true);
                        p.setOnSeekCompleteListener(x -> seeking = false);
                        p.setOnErrorListener((x, what, extra) -> {
                            failed("ошибка плеера " + what);
                            return true;
                        });
                        p.setDataSource(url);
                        p.prepareAsync();
                    } catch (Exception e) {
                        failed(e.getMessage());
                    }
                });
            } catch (Exception e) {
                main.post(() -> {
                    if (qid.equals(loadedQid)) failed(e.getMessage());
                });
            }
        });
    }

    private void failed(String why) {
        String qid = loadedQid;
        release();
        loadedQid = qid;
        if (retries++ < 2) {
            retryAt = SystemClock.elapsedRealtime() + 3000;
        } else {
            status = "Трек не загрузился: " + why;
            changed();
        }
    }

    private void release() {
        if (player != null) player.release();
        player = null;
        loadedQid = null;
        prepared = false;
        seeking = false;
        retryAt = 0;
        pausedTarget = -1;
    }

    private void changed() {
        if (room != null) updateNotification();
        if (listener != null) listener.run();
    }

    private void updateNotification() {
        JSONObject cur = room.current();
        String text = cur == null ? "Очередь пуста"
                : cur.optString("title") + " — " + cur.optString("artist");
        String uri = cur == null ? "" : cur.optString("cover");
        if (!uri.equals(coverUri)) loadCover(uri);
        String key = text + room.playing() + room.at() + "/" + room.pausedPos() + (cover != null);
        if (key.equals(notified)) return;
        notified = key;
        updateSession(cur);
        getSystemService(NotificationManager.class).notify(1, notification(text));
    }

    private void updateSession(JSONObject cur) {
        MediaMetadata.Builder m = new MediaMetadata.Builder();
        if (cur != null) {
            m.putString(MediaMetadata.METADATA_KEY_TITLE, cur.optString("title"))
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, cur.optString("artist"))
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, cur.optLong("dur"));
            if (cover != null) m.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, cover);
        }
        session.setMetadata(m.build());
        long actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                | PlaybackState.ACTION_SEEK_TO;
        session.setPlaybackState(new PlaybackState.Builder().setActions(actions)
                .addCustomAction(ACTION_LEAVE, "Выйти", android.R.drawable.ic_menu_close_clear_cancel)
                .setState(room.playing() ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED,
                        Math.max(0, room.position()), room.playing() ? 1f : 0f)
                .build());
    }

    private void loadCover(String uri) {
        coverUri = uri;
        cover = null;
        Covers.load(uri, 400, b -> {
            if (room != null && b != null && uri.equals(coverUri)) {
                cover = b;
                updateNotification();
            }
        });
    }

    private Notification notification(String text) {
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE);
        JSONObject cur = room == null ? null : room.current();
        Notification.Builder b = new Notification.Builder(this, "play")
                .setSmallIcon(R.drawable.ic_note)
                .setContentTitle(cur == null ? "Вместе" : cur.optString("title"))
                .setContentText(cur == null ? text : cur.optString("artist"))
                .setLargeIcon(cover)
                .setContentIntent(open)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOnlyAlertOnce(true)
                .setOngoing(true);
        if (room != null) {
            b.addAction(action(android.R.drawable.ic_media_previous, "Назад", ACTION_PREV, 4));
            b.addAction(action(room.playing() ? android.R.drawable.ic_media_pause
                    : android.R.drawable.ic_media_play, room.playing() ? "Пауза" : "Играть", ACTION_TOGGLE, 1));
            b.addAction(action(android.R.drawable.ic_media_next, "Дальше", ACTION_NEXT, 2));
            b.addAction(action(android.R.drawable.ic_menu_close_clear_cancel, "Выйти", ACTION_LEAVE, 3));
            b.setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken())
                    .setShowActionsInCompactView(0, 1, 2));
        }
        return b.build();
    }

    private Notification.Action action(int icon, String title, String name, int id) {
        PendingIntent p = PendingIntent.getService(this, id,
                new Intent(this, PlayerService.class).setAction(name), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Action.Builder(Icon.createWithResource(this, icon), title, p).build();
    }

    private void foreground(String text) {
        notified = "";
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, notification(text), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(1, notification(text));
        }
    }

    private static AudioAttributes attributes() {
        return new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();
    }

    private void leave() {
        release();
        if (wantMic) callMode(false);
        wantMic = false;
        micForeground = false;
        if (voice != null) voice.close();
        voice = null;
        if (keeper != null) keeper.save();
        keeper = null;
        if (room != null) room.close();
        room = null;
    }

    @Override public void onDestroy() {
        generation++;
        leave();
        session.release();
        main.removeCallbacks(tick);
        unregisterReceiver(noisy);
        audio.abandonAudioFocusRequest(focus);
        if (wake.isHeld()) wake.release();
        if (wifi.isHeld()) wifi.release();
        io.shutdownNow();
        self = null;
        if (listener != null) listener.run();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
