package ru.vmeste.app;

import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.text.InputFilter;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

public final class MainActivity extends Activity {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private SharedPreferences prefs;
    private String screen = "";

    private TextView info, title, time;
    private SeekBar bar;
    private Button play;
    private LinearLayout list;
    private boolean dragging;
    private String drawnQueue = "";
    private Button mic;
    private Social social;

    private final Runnable clockTick = new Runnable() {
        @Override public void run() {
            progress();
            main.postDelayed(this, 500);
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("app", MODE_PRIVATE);
        io.execute(this::loadIdentity);
        if (state == null && !prefs.getBoolean("setupDone", false)) askPermissions();
    }

    @Override protected void onStart() {
        super.onStart();
        PlayerService.listener = this::render;
        screen = "";
        render();
        main.post(clockTick);
        InboxService.listener = this::processPending;
        InboxService.visible++;
        if (prefs.contains("token")) InboxService.start(this);
        processPending();
    }

    @Override protected void onStop() {
        PlayerService.listener = null;
        main.removeCallbacks(clockTick);
        InboxService.listener = null;
        InboxService.hidden(this);
        super.onStop();
    }

    private static Room room() {
        return PlayerService.self == null ? null : PlayerService.self.room;
    }

    private void render() {
        String want = room() != null ? "room" : prefs.contains("token") ? "lobby" : "login";
        if (!want.equals(screen)) {
            screen = want;
            if (want.equals("room")) buildRoom();
            else if (want.equals("lobby")) buildLobby();
            else buildLogin();
        }
        if (want.equals("room")) updateRoom();
        else if (want.equals("lobby")) info.setText(PlayerService.status);
    }

    // ---- экраны ----

    private LinearLayout page() {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        p.setPadding(pad, pad, pad, pad);
        p.setFitsSystemWindows(true);
        ScrollView s = new ScrollView(this);
        s.addView(p);
        setContentView(s);
        return p;
    }

    private void buildLogin() {
        LinearLayout p = page();
        text(p, "Вместе", 32);
        text(p, "Слушайте Яндекс Музыку с друзьями одновременно. У каждого участника "
                + "должна быть подписка Яндекс Плюс.", 16);
        button(p, "Войти через Яндекс",
                () -> startActivityForResult(new Intent(this, LoginActivity.class), 1));
        button(p, "Вставить токен вручную", () -> {
            EditText e = new EditText(this);
            e.setSingleLine(true);
            new AlertDialog.Builder(this).setTitle("OAuth-токен").setView(e)
                    .setPositiveButton("Готово", (d, w) -> saveToken(e.getText().toString().trim()))
                    .setNegativeButton("Отмена", null).show();
        });
        info = text(p, "", 14);
    }

    private void buildLobby() {
        LinearLayout p = page();
        text(p, "Вместе", 32);
        EditText name = input(p, "Ваше имя", 24);
        name.setText(prefs.getString("name", ""));
        button(p, "Создать комнату", () -> start(Crypto.newRoomCode(), name, true));
        EditText code = input(p, "Код комнаты друга", 12);
        button(p, "Войти в комнату", () -> {
            String c = code.getText().toString().trim().toUpperCase();
            if (c.length() != 10) toast("В коде 10 символов");
            else start(c, name, false);
        });
        button(p, "Сообщения", this::showChats);
        button(p, "Друзья", this::showFriends);
        button(p, "Уведомления", this::setupNotifications);
        info = text(p, PlayerService.status, 14);
        button(p, "Выйти из аккаунта", () -> {
            prefs.edit().remove("token").apply();
            stopService(new Intent(this, InboxService.class));
            android.webkit.CookieManager.getInstance().removeAllCookies(null);
            render();
        });
    }

    private void start(String code, EditText nameField, boolean host) {
        String name = nameField.getText().toString().trim();
        if (name.isEmpty()) name = host ? "Хозяин" : "Гость";
        prefs.edit().putString("name", name).apply();
        enter(code, name, host);
    }

    private void enter(String code, String name, boolean host) {
        if (social == null) {
            toast("Секунду, готовим ключи…");
            return;
        }
        startForegroundService(new Intent(this, PlayerService.class)
                .setAction(PlayerService.ACTION_START)
                .putExtra("code", code).putExtra("name", name).putExtra("host", host)
                .putExtra("token", prefs.getString("token", ""))
                .putExtra("id", social.id).putExtra("pub", social.pub));
    }

    private void buildRoom() {
        LinearLayout p = page();
        Room r = room();
        button(p, "Код: " + r.code + "  (отправить другу)", () -> startActivity(Intent.createChooser(
                new Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, "Код комнаты в приложении «Вместе»: " + r.code),
                "Отправить код")));
        button(p, "Пригласить друзей", this::inviteFriends);
        button(p, "Участники", this::showMembers);
        info = text(p, "", 14);
        button(p, "Чат комнаты", () -> startActivity(ChatActivity.intent(this, "r:" + r.code, "Комната " + r.code)));
        button(p, "Сообщения", this::showChats);
        title = text(p, "", 20);
        bar = new SeekBar(this);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int v, boolean user) { }
            @Override public void onStartTrackingTouch(SeekBar s) { dragging = true; }
            @Override public void onStopTrackingTouch(SeekBar s) {
                dragging = false;
                if (room() != null) room().seek(s.getProgress());
            }
        });
        p.addView(bar);
        time = text(p, "", 14);
        LinearLayout row = new LinearLayout(this);
        p.addView(row);
        button(row, "⏮", () -> { if (room() != null) room().prev(); });
        play = button(row, "▶", () -> {
            Room now = room();
            if (now == null) return;
            if (now.playing()) now.pause(); else now.play();
        });
        button(row, "⏭", () -> { if (room() != null) room().next(); });
        mic = button(p, "🎤", this::toggleMic);
        mic.setContentDescription("Микрофон");
        button(p, "+ Добавить треки", this::chooseSource);
        text(p, "Очередь (нажмите, чтобы включить; удерживайте, чтобы убрать)", 14);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        p.addView(list);
        button(p, "Выйти из комнаты", () -> {
            stopService(new Intent(this, PlayerService.class));
            PlayerService.status = "";
        });
        drawnQueue = "";
    }

    private void updateRoom() {
        Room r = room();
        StringBuilder who = new StringBuilder();
        for (int i = 0; i < r.members().length(); i++) {
            JSONObject m = r.members().optJSONObject(i);
            who.append(i > 0 ? ", " : "").append(m.optString("name"));
            if (r.talking(m.optString("id"))) who.append(" 🎤");
        }
        mic.setText(PlayerService.self.wantsMic() ? "🎤 ●" : "🎤");
        String state = !r.connected() ? "Нет связи, переподключаемся…"
                : !r.hostOnline() ? "Ждём создателя комнаты… Проверьте код."
                : "В комнате: " + who;
        info.setText(PlayerService.status.isEmpty() ? state : state + "\n" + PlayerService.status);
        JSONObject cur = r.current();
        title.setText(cur == null ? "Добавьте первый трек"
                : cur.optString("title") + "\n" + cur.optString("artist"));
        play.setText(r.playing() ? "⏸" : "▶");
        progress();

        String key = r.queue().toString() + r.index();
        if (key.equals(drawnQueue)) return;
        drawnQueue = key;
        list.removeAllViews();
        for (int i = 0; i < r.queue().length(); i++) {
            JSONObject t = r.queue().optJSONObject(i);
            String qid = t.optString("qid");
            TextView v = text(list, (i == r.index() ? "▶ " : "") + t.optString("title") + " — "
                    + t.optString("artist") + "\nдобавил(а): " + t.optString("by"), 15);
            v.setOnClickListener(x -> { if (room() != null) room().jump(qid); });
            v.setOnLongClickListener(x -> {
                if (room() != null) room().remove(qid);
                return true;
            });
        }
    }

    // ---- разрешения при первом запуске ----

    private void askPermissions() {
        String[] wanted = Build.VERSION.SDK_INT >= 33
                ? new String[]{"android.permission.POST_NOTIFICATIONS", "android.permission.RECORD_AUDIO"}
                : new String[]{"android.permission.RECORD_AUDIO"};
        requestPermissions(wanted, 3);
    }

    private void askBattery() {
        if (!getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName())) {
            try {
                startActivityForResult(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:" + getPackageName())), 4);
                return;
            } catch (ActivityNotFoundException ignored) { }
        }
        askAutostart();
    }

    /** Автозапуск нельзя запросить системным окном: можно только открыть нужные настройки. */
    private void askAutostart() {
        prefs.edit().putBoolean("setupDone", true).apply();
        String maker = Build.MANUFACTURER.toLowerCase();
        String[] screen;
        if (maker.equals("xiaomi")) {
            screen = new String[]{"com.miui.securitycenter",
                    "com.miui.permcenter.autostart.AutoStartManagementActivity"};
        } else if (maker.equals("huawei") || maker.equals("honor")) {
            screen = new String[]{"com.huawei.systemmanager",
                    "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"};
        } else if (maker.equals("oppo") || maker.equals("realme")) {
            screen = new String[]{"com.coloros.safecenter",
                    "com.coloros.safecenter.permission.startup.StartupAppListActivity"};
        } else if (maker.equals("vivo")) {
            screen = new String[]{"com.vivo.permissionmanager",
                    "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"};
        } else {
            return;
        }
        new AlertDialog.Builder(this).setTitle("Включите автозапуск")
                .setMessage("Чтобы приглашения приходили в фоне, разрешите приложению «Вместе» автозапуск.")
                .setPositiveButton("Открыть настройки", (d, w) -> {
                    try {
                        startActivity(new Intent().setComponent(new ComponentName(screen[0], screen[1])));
                    } catch (RuntimeException e) {
                        // на этой прошивке другого адреса: открываем страницу приложения
                        startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:" + getPackageName())));
                    }
                })
                .setNegativeButton("Позже", null).show();
    }

    // ---- микрофон ----

    private void toggleMic() {
        PlayerService s = PlayerService.self;
        if (s == null) return;
        if (s.wantsMic()) {
            s.setMic(false);
        } else if (checkSelfPermission("android.permission.RECORD_AUDIO") != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.RECORD_AUDIO"}, 2);
        } else {
            s.setMic(true);
            toast("Микрофон включён. С наушниками эха меньше всего");
        }
    }

    @Override public void onRequestPermissionsResult(int request, String[] names, int[] results) {
        if (request == 3) askBattery();
        if (request == 2 && results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) toggleMic();
    }

    // ---- друзья и приглашения ----

    private void loadIdentity() {
        try {
            Social loaded = Identity.get(this);
            main.post(() -> social = loaded);
        } catch (Exception e) {
            main.post(() -> toast("Не удалось создать ключи: " + e.getMessage()));
        }
    }

    private void processPending() {
        if (!prefs.contains("token")) return;
        JSONArray pending = stored("pending");
        prefs.edit().remove("pending").apply();
        for (int i = 0; i < pending.length(); i++) received(pending.optJSONObject(i));
    }

    private JSONArray stored(String key) {
        try {
            return new JSONArray(prefs.getString(key, "[]"));
        } catch (JSONException e) {
            return new JSONArray();
        }
    }

    private static int indexOf(JSONArray list, String pub) {
        for (int i = 0; i < list.length(); i++) {
            if (pub.equals(list.optJSONObject(i).optString("pub"))) return i;
        }
        return -1;
    }

    private void remember(String key, String name, String pub, String push) {
        JSONArray list = stored(key);
        int i = indexOf(list, pub);
        if (i >= 0) list.remove(i);
        try {
            list.put(new JSONObject().put("name", name).put("pub", pub).put("push", push));
        } catch (JSONException ignored) { }
        prefs.edit().putString(key, list.toString()).apply();
    }

    private boolean send(String toPub, String type, String code) {
        try {
            JSONObject m = new JSONObject().put("type", type).put("code", code)
                    .put("name", prefs.getString("name", "Гость")).put("push", pushTopic());
            if (InboxService.self == null || !InboxService.self.send(toPub, m)) {
                toast("Нет связи, попробуйте через несколько секунд");
                return false;
            }
            return true;
        } catch (Exception e) {
            toast("Не отправилось: " + e.getMessage());
            return false;
        }
    }

    private void askFriend(JSONObject person) {
        String pub = person.optString("pub"), name = person.optString("name");
        if (social == null || pub.isEmpty() || pub.equals(social.pub)) return;
        if (indexOf(stored("friends"), pub) >= 0) {
            toast(name + " уже у вас в друзьях");
            return;
        }
        new AlertDialog.Builder(this).setTitle("Добавить в друзья: " + name + "?")
                .setPositiveButton("Отправить заявку", (d, w) -> {
                    if (send(pub, "friend", "")) {
                        remember("asked", name, pub, "");
                        toast("Заявка отправлена");
                    }
                }).setNegativeButton("Отмена", null).show();
    }

    private void received(JSONObject m) {
        String type = m.optString("type"), pub = m.optString("pub"), name = m.optString("name");
        long age = System.currentTimeMillis() - m.optLong("t");
        boolean friend = indexOf(stored("friends"), pub) >= 0;
        if (type.equals("friend")) {
            new AlertDialog.Builder(this).setTitle(name + " хочет добавить вас в друзья")
                    .setPositiveButton("Принять", (d, w) -> {
                        remember("friends", name, pub, m.optString("push"));
                        send(pub, "accept", "");
                    }).setNegativeButton("Отклонить", null).show();
        } else if (type.equals("accept") && indexOf(stored("asked"), pub) >= 0) {
            remember("friends", name, pub, m.optString("push"));
            toast(name + " теперь у вас в друзьях");
        } else if (type.equals("invite") && friend && age < 3 * 60 * 60 * 1000L) {
            new AlertDialog.Builder(this).setTitle(name + " приглашает в комнату")
                    .setPositiveButton("Войти", (d, w) -> {
                        if (prefs.contains("token")) {
                            enter(m.optString("code"), prefs.getString("name", "Гость"), false);
                        }
                    }).setNegativeButton("Не сейчас", null).show();
        }
    }

    private String[] namesOf(JSONArray list) {
        String[] names = new String[list.length()];
        for (int i = 0; i < names.length; i++) names[i] = list.optJSONObject(i).optString("name");
        return names;
    }

    private void showMembers() {
        Room r = room();
        if (r == null) return;
        JSONArray m = r.members();
        new AlertDialog.Builder(this).setTitle("Нажмите, чтобы добавить в друзья")
                .setItems(namesOf(m), (d, i) -> askFriend(m.optJSONObject(i))).show();
    }

    private void inviteFriends() {
        Room r = room();
        JSONArray friends = stored("friends");
        if (r == null) return;
        if (friends.length() == 0) {
            toast("Друзей пока нет: добавьте их из списка участников");
            return;
        }
        new AlertDialog.Builder(this).setTitle("Кого пригласить")
                .setItems(namesOf(friends), (d, i) -> {
                    JSONObject f = friends.optJSONObject(i);
                    if (send(f.optString("pub"), "invite", r.code)) {
                        toast("Приглашение отправлено");
                        push(f.optString("push"));
                    }
                }).show();
    }

    private String pushTopic() {
        String topic = prefs.getString("push", "");
        if (!Push.valid(topic)) {
            topic = Push.newTopic();
            prefs.edit().putString("push", topic).apply();
        }
        return topic;
    }

    private void push(String topic) {
        String from = prefs.getString("name", "Друг");
        io.execute(() -> {
            try {
                Push.invite(topic, from);
            } catch (Exception e) {
                main.post(() -> toast("Приглашение ждёт в приложении, но уведомление не ушло"));
            }
        });
    }

    private void setupNotifications() {
        boolean on = prefs.getBoolean("background", true);
        new AlertDialog.Builder(this).setTitle("Уведомления").setItems(new String[]{
                on ? "Приём в фоне: включён (выключить)" : "Приём в фоне: выключен (включить)",
                "Настроить разрешения заново",
                "Запасной канал через ntfy"}, (d, w) -> {
            if (w == 0) {
                prefs.edit().putBoolean("background", !on).apply();
                InboxService.start(this);
                toast(on ? "Приглашения придут, только пока приложение открыто" : "Приём в фоне включён");
            } else if (w == 1) {
                askPermissions();
            } else {
                setupPush();
            }
        }).show();
    }

    private void setupPush() {
        String topic = pushTopic();
        new AlertDialog.Builder(this).setTitle("Уведомления о приглашениях")
                .setMessage("1. Установите бесплатное приложение ntfy.\n2. Нажмите «Подписаться».\n"
                        + "Если не открылось, добавьте в ntfy канал вручную:\n" + topic)
                .setPositiveButton("Подписаться", (d, w) -> {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("ntfy://ntfy.sh/" + topic)));
                    } catch (ActivityNotFoundException e) {
                        toast("Сначала установите ntfy");
                    }
                })
                .setNegativeButton("Скопировать канал", (d, w) -> {
                    getSystemService(ClipboardManager.class)
                            .setPrimaryClip(ClipData.newPlainText("ntfy", topic));
                    toast("Скопировано");
                }).show();
    }

    private void showFriends() {
        JSONArray friends = stored("friends");
        if (friends.length() == 0) {
            toast("Друзей пока нет: добавьте их из комнаты");
            return;
        }
        new AlertDialog.Builder(this).setTitle("Друзья").setItems(namesOf(friends), (d, i) -> {
            JSONObject f = friends.optJSONObject(i);
            new AlertDialog.Builder(this).setTitle(f.optString("name"))
                    .setPositiveButton("Написать", (x, w) -> write(f))
                    .setNegativeButton("Удалить из друзей", (x, w) -> {
                        friends.remove(i);
                        prefs.edit().putString("friends", friends.toString()).apply();
                    }).show();
        }).show();
    }

    private void write(JSONObject friend) {
        try {
            startActivity(ChatActivity.intent(this, "d:" + Social.idOf(friend.optString("pub")),
                    friend.optString("name")));
        } catch (java.security.GeneralSecurityException e) {
            toast("Не удалось открыть переписку");
        }
    }

    /** Список переписок: личные и комнаты, новые сверху. */
    private void showChats() {
        List<String> convs = new ArrayList<>(), titles = new ArrayList<>(), rows = new ArrayList<>();
        try (Cursor c = ChatStore.get(this).chats()) {
            while (c.moveToNext()) {
                int unread = c.getInt(4);
                convs.add(c.getString(0));
                titles.add(c.getString(1));
                rows.add(c.getString(1) + (unread > 0 ? "  (" + unread + ")" : "") + "\n" + c.getString(2));
            }
        }
        AlertDialog.Builder b = new AlertDialog.Builder(this).setTitle("Сообщения")
                .setPositiveButton("Написать другу", (d, w) -> showFriends())
                .setNegativeButton("Закрыть", null);
        b.setItems(rows.toArray(new String[0]),
                (d, i) -> startActivity(ChatActivity.intent(this, convs.get(i), titles.get(i))));
        b.show();
    }

    private void progress() {
        Room r = room();
        if (r == null || !"room".equals(screen)) return;
        JSONObject cur = r.current();
        long dur = cur == null ? 0 : cur.optLong("dur");
        long pos = Math.min(r.position(), dur);
        bar.setMax((int) dur);
        if (!dragging) bar.setProgress((int) pos);
        time.setText(mmss(pos) + " / " + mmss(dur));
    }

    // ---- выбор треков ----

    private interface Load { JSONArray run(Yandex api) throws Exception; }

    private void chooseSource() {
        new AlertDialog.Builder(this).setTitle("Откуда добавить")
                .setItems(new String[]{"Мне нравится", "Мои плейлисты", "Поиск"}, (d, w) -> {
                    if (w == 0) load(Yandex::likedTracks, this::pickTracks);
                    else if (w == 1) load(Yandex::playlists, this::pickPlaylist);
                    else searchDialog();
                }).show();
    }

    private interface Done { void run(JSONArray result); }

    private void load(Load what, Done then) {
        toast("Загружаем…");
        String token = prefs.getString("token", "");
        io.execute(() -> {
            try {
                JSONArray result = what.run(new Yandex(token));
                main.post(() -> {
                    if (!isFinishing() && room() != null) then.run(result);
                });
            } catch (Exception e) {
                main.post(() -> toast(String.valueOf(e.getMessage())));
            }
        });
    }

    private void searchDialog() {
        EditText e = new EditText(this);
        e.setSingleLine(true);
        new AlertDialog.Builder(this).setTitle("Название или исполнитель").setView(e)
                .setPositiveButton("Найти", (d, w) -> {
                    String q = e.getText().toString().trim();
                    if (!q.isEmpty()) load(api -> api.search(q), this::pickTracks);
                }).setNegativeButton("Отмена", null).show();
    }

    private void pickPlaylist(JSONArray playlists) {
        if (playlists.length() == 0) {
            toast("Плейлистов нет");
            return;
        }
        String[] names = new String[playlists.length()];
        for (int i = 0; i < names.length; i++) {
            JSONObject p = playlists.optJSONObject(i);
            names[i] = p.optString("title") + " (" + p.optInt("count") + ")";
        }
        new AlertDialog.Builder(this).setTitle("Плейлист").setItems(names, (d, w) -> {
            int kind = playlists.optJSONObject(w).optInt("kind");
            load(api -> api.playlistTracks(kind), this::pickTracks);
        }).show();
    }

    private void pickTracks(JSONArray tracks) {
        if (tracks.length() == 0) {
            toast("Ничего не нашлось");
            return;
        }
        String[] names = new String[tracks.length()];
        boolean[] checked = new boolean[tracks.length()];
        for (int i = 0; i < names.length; i++) {
            JSONObject t = tracks.optJSONObject(i);
            names[i] = t.optString("title") + " — " + t.optString("artist");
        }
        new AlertDialog.Builder(this).setTitle("Отметьте треки (до 50 за раз)")
                .setMultiChoiceItems(names, checked, (d, i, on) -> checked[i] = on)
                .setPositiveButton("В очередь", (d, w) -> add(tracks, checked))
                .setNegativeButton("Отмена", null).show();
    }

    private void add(JSONArray tracks, boolean[] checked) {
        JSONArray picked = new JSONArray();
        for (int i = 0; i < checked.length && picked.length() < 50; i++) {
            if (checked[i]) picked.put(tracks.optJSONObject(i));
        }
        if (picked.length() > 0 && room() != null) room().add(picked);
    }

    // ---- мелочи ----

    @Override protected void onActivityResult(int request, int result, Intent data) {
        if (request == 4) askAutostart();
        if (request == 1 && result == RESULT_OK && data != null) {
            saveToken(data.getStringExtra("token"));
        }
    }

    private void saveToken(String token) {
        if (token == null || token.isEmpty()) return;
        toast("Проверяем подписку…");
        io.execute(() -> {
            try {
                new Yandex(token).checkAccount();
                main.post(() -> {
                    prefs.edit().putString("token", token).apply();
                    InboxService.start(this);
                    render();
                });
            } catch (Exception e) {
                main.post(() -> {
                    if ("login".equals(screen)) info.setText(String.valueOf(e.getMessage()));
                });
            }
        });
    }

    private TextView text(ViewGroup parent, String s, int size) {
        TextView v = new TextView(this);
        v.setText(s);
        v.setTextSize(size);
        v.setPadding(0, dp(8), 0, dp(8));
        parent.addView(v);
        return v;
    }

    private Button button(ViewGroup parent, String s, Runnable click) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setOnClickListener(v -> click.run());
        parent.addView(b);
        return b;
    }

    private EditText input(ViewGroup parent, String hint, int max) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setSingleLine(true);
        e.setFilters(new InputFilter[]{new InputFilter.LengthFilter(max)});
        parent.addView(e);
        return e;
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private static String mmss(long ms) {
        return String.format("%d:%02d", ms / 60000, ms / 1000 % 60);
    }
}
