package ru.vmeste.app;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.database.Cursor;
import android.os.*;
import org.json.*;

/** Принимает заявки и приглашения, в том числе когда приложение закрыто. */
public final class InboxService extends Service {
    static InboxService self;
    static Runnable listener; // есть, пока главный экран виден
    static int visible;       // сколько экранов приложения сейчас открыто

    private final Handler main = new Handler(Looper.getMainLooper());
    private Social me;
    private Mqtt mqtt;
    private boolean closed;

    static boolean background(Context c) {
        SharedPreferences p = c.getSharedPreferences("app", MODE_PRIVATE);
        return p.getBoolean("background", true) && p.contains("token");
    }

    static void start(Context c) {
        Intent i = new Intent(c, InboxService.class);
        if (background(c)) c.startForegroundService(i);
        else c.startService(i); // только пока приложение открыто
    }

    static void hidden(Context c) {
        visible--;
        if (visible <= 0 && !background(c)) c.stopService(new Intent(c, InboxService.class));
    }

    static void notifyMessage(Context c, String conv, String title, String text) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("msg", "Сообщения",
                NotificationManager.IMPORTANCE_HIGH));
        PendingIntent open = PendingIntent.getActivity(c, conv.hashCode(), ChatActivity.intent(c, conv, title),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        nm.notify(conv.hashCode(), new Notification.Builder(c, "msg").setSmallIcon(R.drawable.ic_note)
                .setContentTitle(title).setContentText(text).setContentIntent(open).setAutoCancel(true).build());
    }

    private final Runnable retry = new Runnable() {
        @Override public void run() {
            flush();
            main.postDelayed(this, 60000);
        }
    };

    private JSONObject friend(String conv) {
        try {
            JSONArray friends = new JSONArray(getSharedPreferences("app", MODE_PRIVATE).getString("friends", "[]"));
            for (int i = 0; i < friends.length(); i++) {
                JSONObject f = friends.getJSONObject(i);
                if (conv.equals("d:" + Social.idOf(f.getString("pub")))) return f;
            }
        } catch (Exception ignored) { }
        return null;
    }

    /** Отправляет всё, что ещё не дошло до друзей. */
    void flush() {
        if (closed || mqtt == null || !mqtt.ready()) return;
        ChatStore store = ChatStore.get(this);
        try (Cursor c = store.undelivered()) {
            while (c.moveToNext()) {
                String conv = c.getString(0), id = c.getString(1);
                JSONObject f = friend(conv);
                if (f == null) continue;
                JSONObject m = new JSONObject().put("type", "dm").put("id", id).put("text", c.getString(2))
                        .put("sent", c.getLong(3))
                        .put("name", getSharedPreferences("app", MODE_PRIVATE).getString("name", "Гость"));
                if (publish(f.getString("pub"), m, "dm-" + id)) store.setState(conv, id, ChatStore.SENT);
            }
        } catch (Exception ignored) { }
    }

    private boolean publish(String toPub, JSONObject message, String kind) throws Exception {
        if (mqtt == null || !mqtt.ready()) return false;
        mqtt.publish("vmeste1/in/" + Social.idOf(toPub) + "/" + me.id + "-" + kind, me.seal(toPub, message), true);
        return true;
    }

    /** true, если сообщение обработано и его можно стереть с сервера. */
    private boolean direct(JSONObject msg) throws Exception {
        String pub = msg.getString("pub"), conv = "d:" + Social.idOf(pub);
        JSONObject f = friend(conv);
        if (f == null) return false; // ещё не в друзьях: оставляем на сервере
        ChatStore store = ChatStore.get(this);
        String id = msg.getString("id");
        if (msg.getString("type").equals("ack")) {
            store.setState(conv, id, ChatStore.DELIVERED);
            return true;
        }
        String name = f.optString("name"), text = msg.getString("text");
        if (store.add(conv, name, id, false, name, "", text, msg.getLong("sent"), ChatStore.DELIVERED)
                && !conv.equals(ChatStore.open)) {
            notifyMessage(this, conv, name, text);
        }
        publish(pub, new JSONObject().put("type", "ack").put("id", id), "ack-" + id);
        return true;
    }

    @Override public void onCreate() {
        super.onCreate();
        self = this;
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("bg", "Ожидание приглашений",
                NotificationManager.IMPORTANCE_MIN));
        nm.createNotificationChannel(new NotificationChannel("social", "Приглашения и друзья",
                NotificationManager.IMPORTANCE_HIGH));
        main.postDelayed(retry, 60000);
        new Thread(() -> {
            try {
                Social s = Identity.get(this);
                main.post(() -> connect(s));
            } catch (Exception ignored) { }
        }).start();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (!background(this)) {
            stopForeground(true);
            return START_NOT_STICKY;
        }
        Notification n = new Notification.Builder(this, "bg").setSmallIcon(R.drawable.ic_note)
                .setContentTitle("Вместе ждёт приглашений").setContentIntent(open()).build();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(2, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(2, n);
        }
        return START_STICKY;
    }

    private void connect(Social s) {
        if (closed) return;
        me = s;
        Mqtt m = new Mqtt(PlayerService.BROKER, PlayerService.BROKER_PORT, true);
        mqtt = m;
        m.start(s.inbox() + "/+", new Mqtt.Listener() {
            @Override public void onConnection(boolean up) {
                if (up) main.post(InboxService.this::flush);
            }
            @Override public void onMessage(String topic, byte[] payload) {
                if (payload.length == 0) return;
                try {
                    JSONObject msg = s.open(payload);
                    main.post(() -> {
                        if (closed) return;
                        String type = msg.optString("type");
                        if (type.equals("dm") || type.equals("ack")) {
                            try {
                                if (!direct(msg)) return;
                            } catch (Exception e) {
                                return;
                            }
                        } else {
                            store(msg);
                        }
                        m.publish(topic, new byte[0], true); // сохранили: стираем с сервера
                    });
                } catch (Exception ignored) {
                    m.publish(topic, new byte[0], true);
                }
            }
        });
    }

    private void store(JSONObject msg) {
        SharedPreferences prefs = getSharedPreferences("app", MODE_PRIVATE);
        try {
            JSONArray pending = new JSONArray(prefs.getString("pending", "[]"));
            if (pending.length() >= 20) pending.remove(0);
            pending.put(msg);
            prefs.edit().putString("pending", pending.toString()).apply();
        } catch (JSONException ignored) { }
        if (listener != null) {
            listener.run();
            return;
        }
        String type = msg.optString("type"), name = msg.optString("name");
        String text = type.equals("invite") ? name + " приглашает слушать вместе"
                : type.equals("friend") ? name + " хочет добавить вас в друзья"
                : name + " принял(а) вашу заявку";
        getSystemService(NotificationManager.class).notify(type.hashCode() ^ msg.optString("pub").hashCode(),
                new Notification.Builder(this, "social").setSmallIcon(R.drawable.ic_note)
                        .setContentTitle("Вместе").setContentText(text)
                        .setContentIntent(open()).setAutoCancel(true).build());
    }

    private PendingIntent open() {
        return PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE);
    }

    /** false, если нет связи. */
    boolean send(String toPub, JSONObject message) throws Exception {
        return publish(toPub, message, message.getString("type"));
    }

    @Override public void onDestroy() {
        closed = true;
        main.removeCallbacks(retry);
        if (mqtt != null) mqtt.close();
        self = null;
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
