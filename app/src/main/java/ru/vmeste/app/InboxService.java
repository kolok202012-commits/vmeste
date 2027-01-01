package ru.vmeste.app;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.database.Cursor;
import android.os.*;
import java.io.*;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.concurrent.*;
import org.json.*;

/** Принимает заявки и приглашения, в том числе когда приложение закрыто. */
public final class InboxService extends Service {
    static InboxService self;
    static Runnable listener; // есть, пока главный экран виден
    static int visible;       // сколько экранов приложения сейчас открыто
    static java.util.function.Consumer<JSONObject> chatListener; // открыт чат: запрос покажет он

    private final Handler main = new Handler(Looper.getMainLooper());
    private Social me;
    private volatile boolean closed;
    private volatile HttpURLConnection stream;
    private Thread reader, follower;
    private final ScheduledExecutorService net = Executors.newSingleThreadScheduledExecutor();

    static boolean background(Context c) {
        SharedPreferences p = c.getSharedPreferences("app", MODE_PRIVATE);
        return p.getBoolean("background", true) && p.contains("token") && p.contains("uid");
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
                .setContentTitle(title).setContentText(Media.preview(text)).setContentIntent(open).setAutoCancel(true).build());
    }

    private SharedPreferences prefs() {
        return getSharedPreferences("app", MODE_PRIVATE);
    }

    private JSONObject friend(String conv) {
        try {
            JSONArray friends = new JSONArray(prefs().getString("friends", "[]"));
            for (int i = 0; i < friends.length(); i++) {
                JSONObject f = friends.getJSONObject(i);
                if (conv.equals("d:" + Social.idOf(f.getString("pub")))) return f;
            }
        } catch (Exception ignored) { }
        return null;
    }

    private void run(Runnable task) {
        if (!net.isShutdown()) net.execute(task);
    }

    /** Отправляет всё, что ещё не ушло, и обновляет копию в облаке. */
    void flush() { run(this::flushNow); }

    /** Перечитывает входящие: например, после добавления в друзья. */
    void fetch() { run(this::fetchNow); }

    private void flushNow() {
        Cloud cloud = Account.cloud(this);
        if (cloud == null) return;
        ChatStore store = ChatStore.get(this);
        try {
            me = Identity.get(this);
            try (Cursor c = store.undelivered()) {
                while (c.moveToNext()) {
                    String conv = c.getString(0), id = c.getString(1);
                    JSONObject f = friend(conv);
                    if (f == null || f.optString("uid").isEmpty()) continue;
                    publish(cloud, f, new JSONObject().put("type", "dm").put("id", id).put("text", c.getString(2))
                            .put("sent", c.getLong(3)).put("name", prefs().getString("name", "Гость")));
                    store.setState(conv, id, ChatStore.SENT);
                }
            }
            Account.backup(this);
        } catch (Exception ignored) { } // нет связи: повторим через минуту
    }

    private void publish(Cloud cloud, JSONObject to, JSONObject message) throws Exception {
        message.put("uid", cloud.uid);
        cloud.send(to.getString("uid"), me.seal(to.getString("pub"), message));
    }

    private void fetchNow() {
        Cloud cloud = Account.cloud(this);
        if (cloud == null || closed) return;
        try {
            me = Identity.get(this);
            JSONObject box = cloud.object("inbox/" + cloud.uid);
            if (box == null) return;
            java.util.List<Object[]> messages = new java.util.ArrayList<>();
            for (java.util.Iterator<String> i = box.keys(); i.hasNext(); ) {
                String key = i.next();
                try {
                    JSONObject entry = box.getJSONObject(key);
                    JSONObject msg = me.open(Base64.getDecoder().decode(entry.getString("data")));
                    // отправитель в письме должен совпадать с тем, кто его положил на сервер
                    if (!msg.getString("uid").equals(entry.getString("from"))) throw new SecurityException();
                    messages.add(new Object[]{key, msg});
                } catch (Exception bad) {
                    cloud.delete("inbox/" + cloud.uid + "/" + key);
                }
            }
            messages.sort((a, b) -> Long.compare(((JSONObject) a[1]).optLong("t"), ((JSONObject) b[1]).optLong("t")));
            for (Object[] m : messages) {
                if (handle(cloud, (JSONObject) m[1])) cloud.delete("inbox/" + cloud.uid + "/" + m[0]);
            }
            Account.backup(this);
        } catch (Exception ignored) { }
    }

    /** true, если сообщение обработано и его можно стереть с сервера. */
    private boolean handle(Cloud cloud, JSONObject msg) throws Exception {
        String type = msg.getString("type"), pub = msg.getString("pub"), conv = "d:" + Social.idOf(pub);
        if (!type.equals("dm") && !type.equals("ack")) {
            if (type.equals("accept") && Friends.indexOf(Friends.list(prefs(), "asked"), pub) >= 0) {
                Friends.remember(prefs(), "friends", Friends.of(msg));
            }
            main.post(() -> store(msg));
            return true;
        }
        JSONObject f = friend(conv);
        if (f == null) { // ещё не в друзьях: ждём неделю и забываем
            return System.currentTimeMillis() - msg.optLong("t") > 7L * 24 * 60 * 60 * 1000;
        }
        ChatStore store = ChatStore.get(this);
        String id = msg.getString("id");
        if (type.equals("ack")) {
            store.setState(conv, id, ChatStore.DELIVERED);
            return true;
        }
        String name = f.optString("name"), text = msg.getString("text");
        if (store.add(conv, name, id, false, name, "", text, msg.getLong("sent"), ChatStore.DELIVERED)
                && !conv.equals(ChatStore.open) && !Reactions.removal(text)) {
            notifyMessage(this, conv, name, text);
        }
        publish(cloud, f, new JSONObject().put("type", "ack").put("id", id));
        return true;
    }

    private volatile HttpURLConnection mirror;

    /** Подхватывает переписку, которую тот же аккаунт ведёт на компьютере. */
    private void follow() {
        long pause = 2000;
        while (!closed) {
            try {
                Cloud cloud = Account.cloud(this);
                if (cloud != null) {
                    HttpURLConnection c = cloud.stream("private/" + cloud.uid + "/history");
                    mirror = c;
                    try (BufferedReader r = new BufferedReader(
                            new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
                        String line;
                        while (!closed && (line = r.readLine()) != null) {
                            if (line.equals("event: auth_revoked") || line.equals("event: cancel")) break;
                            if (line.startsWith("data: {")) {
                                merge(new JSONObject(line.substring(6)).optJSONObject("data"));
                                pause = 2000;
                            }
                        }
                    } finally {
                        c.disconnect();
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
    }

    private void merge(JSONObject records) {
        if (records == null) return;
        String vault = prefs().getString("vault", "");
        ChatStore store = ChatStore.get(this);
        for (java.util.Iterator<String> i = records.keys(); i.hasNext(); ) {
            try {
                store.restore(new JSONObject(Cloud.open(vault, records.getString(i.next()))));
            } catch (Exception ignored) { }
        }
        store.refresh();
    }

    /** Держит открытое соединение с ящиком входящих, переподключается при обрывах. */
    private void listen() {
        long pause = 2000;
        while (!closed) {
            try {
                Cloud cloud = Account.cloud(this);
                if (cloud != null) {
                    HttpURLConnection c = cloud.stream("inbox/" + cloud.uid);
                    stream = c;
                    try (BufferedReader r = new BufferedReader(
                            new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
                        String line;
                        while (!closed && (line = r.readLine()) != null) {
                            if (line.equals("event: put") || line.equals("event: patch")) {
                                pause = 2000;
                                fetch();
                            } else if (line.equals("event: auth_revoked") || line.equals("event: cancel")) {
                                break;
                            }
                        }
                    } finally {
                        c.disconnect();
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
    }

    @Override public void onCreate() {
        super.onCreate();
        self = this;
        Online.start(this);
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("bg", "Ожидание приглашений",
                NotificationManager.IMPORTANCE_MIN));
        nm.createNotificationChannel(new NotificationChannel("social", "Приглашения и друзья",
                NotificationManager.IMPORTANCE_HIGH));
        net.scheduleWithFixedDelay(this::flushNow, 1, 60, TimeUnit.SECONDS);
        reader = new Thread(this::listen, "inbox");
        reader.start();
        follower = new Thread(this::follow, "history");
        follower.start();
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

    private void store(JSONObject msg) {
        SharedPreferences prefs = getSharedPreferences("app", MODE_PRIVATE);
        String kind = msg.optString("type"), from = msg.optString("pub");
        // приняли мой запрос, а приложение открыто: входим сразу
        if (kind.equals("invite") && visible > 0 && JoinRequests.waiting(this, from)
                && Friends.indexOf(Friends.list(prefs, "friends"), from) >= 0) {
            JoinRequests.enter(this, msg);
            return;
        }
        if ((kind.equals("join") || kind.equals("declined")) && listener == null && chatListener != null) {
            chatListener.accept(msg);
            return;
        }
        if (kind.equals("declined") && !JoinRequests.waiting(this, from)) return;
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
        String text = type.equals("invite") ? JoinRequests.waiting(this, from)
                        ? name + " принял(а) запрос: нажмите, чтобы войти" : name + " приглашает слушать вместе"
                : type.equals("declined") ? name + " отклонил(а) ваш запрос"
                : type.equals("join") ? name + " просится к вам в комнату"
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

    /** Отправляет заявку или приглашение; результат приходит в главный поток. */
    void send(JSONObject to, JSONObject message, Runnable ok, Runnable failed) {
        run(() -> {
            try {
                me = Identity.get(this);
                publish(Account.cloud(this), to, message);
                main.post(ok);
            } catch (Exception e) {
                main.post(failed);
            }
        });
    }

    @Override public void onDestroy() {
        closed = true;
        net.shutdown();
        if (reader != null) reader.interrupt();
        if (follower != null) follower.interrupt();
        HttpURLConnection m = mirror;
        if (m != null) new Thread(m::disconnect).start();
        HttpURLConnection c = stream;
        if (c != null) new Thread(c::disconnect).start();
        self = null;
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
