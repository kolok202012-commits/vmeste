package ru.vmeste.app;

import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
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

    private TextView info, title, artist, time, total, miniTitle, roomState;
    private SeekBar bar;
    private Vinyl vinyl;
    private IconButton play, mic, miniPlay;
    private LinearLayout list, people, mini;
    private View[] pages;
    private TextView[] tabs;
    private int tab;
    private boolean dragging;
    private String drawnQueue = "", drawnPeople = "", coverUri = null;
    private final Set<String> shown = new HashSet<>();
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

    /** Фон плюс содержимое поверх него. */
    private LinearLayout screen() {
        FrameLayout root = new FrameLayout(this);
        root.addView(new Aurora(this), new FrameLayout.LayoutParams(-1, -1));
        LinearLayout content = Ui.column(this);
        content.setFitsSystemWindows(true);
        root.addView(content, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        return content;
    }

    private LinearLayout scroller(ViewGroup parent) {
        ScrollView s = new ScrollView(this);
        s.setFillViewport(true);
        LinearLayout l = Ui.column(this);
        l.setPadding(dp(20), dp(8), dp(20), dp(24));
        s.addView(l);
        parent.addView(s);
        return l;
    }

    private void buildLogin() {
        LinearLayout p = scroller(screen());
        p.setGravity(Gravity.CENTER_VERTICAL);
        Vinyl v = new Vinyl(this);
        v.setSpinning(true);
        p.addView(v);
        Ui.bold(Ui.text(p, "Вместе", 40, Ui.TEXT)).setGravity(Gravity.CENTER);
        Ui.text(p, "Слушайте музыку с друзьями одновременно.\nНужна подписка Яндекс Плюс.", 16, Ui.DIM)
                .setGravity(Gravity.CENTER);
        Ui.button(p, "Войти через Яндекс", true,
                () -> startActivityForResult(new Intent(this, LoginActivity.class), 1));
        Ui.button(p, "Вставить токен вручную", false, () -> {
            EditText e = new EditText(this);
            e.setSingleLine(true);
            new AlertDialog.Builder(this).setTitle("OAuth-токен").setView(e)
                    .setPositiveButton("Готово", (d, w) -> saveToken(e.getText().toString().trim()))
                    .setNegativeButton("Отмена", null).show();
        });
        info = Ui.text(p, "", 14, Ui.PINK);
        info.setGravity(Gravity.CENTER);
        Ui.appearChildren(p);
    }

    private void buildLobby() {
        LinearLayout p = scroller(screen());
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(0, dp(16), 0, 0);
        Ui.bold(Ui.text(head, "Вместе  ", 36, Ui.TEXT));
        head.addView(new Equalizer(this, true), new LinearLayout.LayoutParams(dp(32), dp(26)));
        p.addView(head);

        LinearLayout me = Ui.card(p);
        Ui.text(me, "Ваше имя", 13, Ui.DIM);
        EditText name = Ui.input(me, "Как вас называть", 24);
        name.setText(prefs.getString("name", ""));

        LinearLayout create = Ui.card(p);
        Ui.bold(Ui.text(create, "Своя комната", 20, Ui.TEXT));
        Ui.text(create, "Создайте и позовите друзей", 14, Ui.DIM);
        Ui.button(create, "Создать комнату", true, () -> start(Crypto.newRoomCode(), name, true));

        LinearLayout join = Ui.card(p);
        Ui.bold(Ui.text(join, "Есть код?", 20, Ui.TEXT));
        EditText code = Ui.input(join, "Код комнаты друга", 12);
        Ui.button(join, "Войти в комнату", false, () -> {
            String c = code.getText().toString().trim().toUpperCase();
            if (c.length() != 10) {
                code.animate().translationX(dp(12)).setDuration(60)
                        .withEndAction(() -> code.animate().translationX(0).setDuration(300)
                                .setInterpolator(new android.view.animation.BounceInterpolator()).start()).start();
                toast("В коде 10 символов");
            } else start(c, name, false);
        });

        LinearLayout more = Ui.card(p);
        Ui.button(more, "Сообщения", false, this::showChats);
        Ui.button(more, "Друзья", false, this::showFriends);
        Ui.button(more, "Уведомления", false, this::setupNotifications);
        info = Ui.text(p, PlayerService.status, 14, Ui.PINK);
        TextView out = Ui.text(p, "Выйти из аккаунта", 14, Ui.DIM);
        out.setGravity(Gravity.CENTER);
        out.setPadding(0, dp(16), 0, dp(16));
        out.setOnClickListener(v -> {
            prefs.edit().remove("token").apply();
            stopService(new Intent(this, InboxService.class));
            android.webkit.CookieManager.getInstance().removeAllCookies(null);
            render();
        });
        Ui.appearChildren(p);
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
        LinearLayout root = screen();
        Room r = room();
        drawnQueue = "";
        drawnPeople = "";
        coverUri = null;
        shown.clear();

        TextView code = Ui.bold(Ui.text(root, "Код  " + r.code + "   ↗", 15, Ui.TEXT));
        code.setGravity(Gravity.CENTER);
        code.setBackground(Ui.ripple(Ui.round(this, 0x26FFFFFF, 30)));
        code.setPadding(dp(18), dp(10), dp(18), dp(10));
        LinearLayout.LayoutParams chip = Ui.params(this, -2, -2, 12);
        chip.gravity = Gravity.CENTER_HORIZONTAL;
        code.setLayoutParams(chip);
        code.setOnClickListener(v -> startActivity(Intent.createChooser(
                new Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, "Код комнаты в приложении «Вместе»: " + r.code),
                "Отправить код")));
        Ui.springy(code);
        roomState = Ui.text(root, "", 13, Ui.DIM);
        roomState.setGravity(Gravity.CENTER);

        FrameLayout holder = new FrameLayout(this);
        root.addView(holder, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout player = scroller(holder), queue = scroller(holder), crew = scroller(holder);
        pages = new View[]{(View) player.getParent(), (View) queue.getParent(), (View) crew.getParent()};
        buildPlayer(player, r);

        Ui.button(queue, "+ Добавить треки", true, this::chooseSource);
        Ui.text(queue, "Нажмите, чтобы включить. Удерживайте, чтобы убрать.", 13, Ui.DIM);
        list = Ui.column(this);
        queue.addView(list);

        people = Ui.card(crew);
        Ui.button(crew, "Пригласить друзей", true, this::inviteFriends);
        Ui.button(crew, "Чат комнаты", false, () -> openRoomChat(r));
        Ui.button(crew, "Личные сообщения", false, this::showChats);
        Ui.button(crew, "Выйти из комнаты", false, () -> {
            stopService(new Intent(this, PlayerService.class));
            PlayerService.status = "";
        });

        mini = new LinearLayout(this);
        mini.setGravity(Gravity.CENTER_VERTICAL);
        mini.setBackground(Ui.round(this, 0xF0261F42, 20));
        mini.setPadding(dp(16), dp(6), dp(8), dp(6));
        miniTitle = Ui.text(mini, "", 14, Ui.TEXT);
        miniTitle.setSingleLine(true);
        miniTitle.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        miniPlay = new IconButton(this, IconButton.PLAY, true, "Играть или пауза", this::togglePlay);
        mini.addView(miniPlay, new LinearLayout.LayoutParams(dp(48), dp(48)));
        mini.setOnClickListener(v -> showTab(0));
        LinearLayout.LayoutParams mp = Ui.params(this, -1, -2, 4);
        mp.leftMargin = mp.rightMargin = dp(12);
        root.addView(mini, mp);

        LinearLayout nav = new LinearLayout(this);
        nav.setPadding(dp(12), dp(8), dp(12), dp(10));
        root.addView(nav);
        String[] names = {"Плеер", "Очередь", "Комната"};
        tabs = new TextView[3];
        for (int i = 0; i < 3; i++) {
            int n = i;
            TextView t = Ui.bold(Ui.text(nav, names[i], 14, Ui.DIM));
            t.setGravity(Gravity.CENTER);
            t.setLayoutParams(new LinearLayout.LayoutParams(0, dp(44), 1));
            t.setOnClickListener(v -> showTab(n));
            tabs[i] = t;
        }
        showTab(tab);
    }

    private void buildPlayer(LinearLayout p, Room r) {
        vinyl = new Vinyl(this);
        p.addView(vinyl, Ui.params(this, -1, -2, 4));
        title = Ui.bold(Ui.text(p, "", 24, Ui.TEXT));
        title.setGravity(Gravity.CENTER);
        title.setMaxLines(2);
        artist = Ui.text(p, "", 16, Ui.DIM);
        artist.setGravity(Gravity.CENTER);

        bar = new SeekBar(this);
        bar.setProgressTintList(ColorStateList.valueOf(Ui.PINK));
        bar.setThumbTintList(ColorStateList.valueOf(Ui.TEXT));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(0x55FFFFFF));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int v, boolean user) { }
            @Override public void onStartTrackingTouch(SeekBar s) { dragging = true; }
            @Override public void onStopTrackingTouch(SeekBar s) {
                dragging = false;
                if (room() != null) room().seek(s.getProgress());
            }
        });
        p.addView(bar, Ui.params(this, -1, -2, 14));
        LinearLayout times = new LinearLayout(this);
        times.setPadding(dp(14), 0, dp(14), 0);
        time = Ui.text(times, "0:00", 12, Ui.DIM);
        time.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        total = Ui.text(times, "0:00", 12, Ui.DIM);
        p.addView(times);

        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER);
        p.addView(row, Ui.params(this, -1, -2, 8));
        round(row, new IconButton(this, IconButton.PREV, false, "Назад",
                () -> { if (room() != null) room().prev(); }), 68);
        play = new IconButton(this, IconButton.PLAY, true, "Играть или пауза", this::togglePlay);
        round(row, play, 96);
        round(row, new IconButton(this, IconButton.NEXT, false, "Дальше",
                () -> { if (room() != null) room().next(); }), 68);

        LinearLayout extra = new LinearLayout(this);
        extra.setGravity(Gravity.CENTER);
        p.addView(extra, Ui.params(this, -1, -2, 6));
        round(extra, new IconButton(this, IconButton.CHAT, false, "Чат комнаты", () -> openRoomChat(r)), 64);
        mic = new IconButton(this, IconButton.MIC, false, "Микрофон", this::toggleMic);
        round(extra, mic, 72);
        round(extra, new IconButton(this, IconButton.PLUS, false, "Добавить треки", this::chooseSource), 64);
        Ui.appearChildren(p);
    }

    private void round(LinearLayout row, View v, int size) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(size), dp(size));
        p.leftMargin = p.rightMargin = dp(10);
        row.addView(v, p);
    }

    private void openRoomChat(Room r) {
        startActivity(ChatActivity.intent(this, "r:" + r.code, "Комната " + r.code));
    }

    private void togglePlay() {
        Room now = room();
        if (now == null) return;
        if (now.playing()) now.pause(); else now.play();
    }

    private void showTab(int n) {
        int from = tab;
        tab = n;
        for (int i = 0; i < 3; i++) {
            pages[i].setVisibility(i == n ? View.VISIBLE : View.GONE);
            tabs[i].setTextColor(i == n ? Ui.TEXT : Ui.DIM);
            tabs[i].setBackground(i == n ? Ui.gradient(this, 22) : null);
        }
        pages[n].setAlpha(0f);
        pages[n].setTranslationX(n == from ? 0 : dp(n > from ? 60 : -60));
        pages[n].animate().alpha(1f).translationX(0).setDuration(260).start();
        mini.setVisibility(n == 0 ? View.GONE : View.VISIBLE);
    }

    private void updateRoom() {
        Room r = room();
        String state = !r.connected() ? "Нет связи, переподключаемся…"
                : !r.hostOnline() ? "Ждём создателя комнаты… Проверьте код."
                : "Участников: " + r.members().length();
        roomState.setText(PlayerService.status.isEmpty() ? state : state + "\n" + PlayerService.status);
        updatePeople(r);

        JSONObject cur = r.current();
        String name = cur == null ? "Добавьте первый трек" : cur.optString("title");
        if (!name.contentEquals(title.getText())) {
            title.setText(name);
            artist.setText(cur == null ? "Нажмите «плюс» внизу" : cur.optString("artist"));
            Ui.appear(title, 0);
            Ui.appear(artist, 1);
        }
        miniTitle.setText(cur == null ? "Очередь пуста" : name + " — " + cur.optString("artist"));
        String uri = cur == null ? "" : cur.optString("cover");
        if (!uri.equals(coverUri)) {
            coverUri = uri;
            Vinyl target = vinyl;
            Covers.load(uri, 400, b -> {
                if (uri.equals(coverUri)) target.setCover(b);
            });
        }
        vinyl.setSpinning(r.playing());
        int icon = r.playing() ? IconButton.PAUSE : IconButton.PLAY;
        play.setIcon(icon);
        miniPlay.setIcon(icon);
        mic.setActive(PlayerService.self.wantsMic());
        progress();
        updateQueue(r);
    }

    private void updatePeople(Room r) {
        StringBuilder key = new StringBuilder(r.members().toString());
        for (int i = 0; i < r.members().length(); i++) {
            key.append(r.talking(r.members().optJSONObject(i).optString("id")));
        }
        if (key.toString().equals(drawnPeople)) return;
        drawnPeople = key.toString();
        people.removeAllViews();
        Ui.bold(Ui.text(people, "Кто здесь", 18, Ui.TEXT));
        for (int i = 0; i < r.members().length(); i++) {
            JSONObject m = r.members().optJSONObject(i);
            String n = m.optString("name");
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            TextView face = Ui.bold(Ui.text(row, n.isEmpty() ? "?" : n.substring(0, 1).toUpperCase(), 18, Ui.TEXT));
            face.setGravity(Gravity.CENTER);
            face.setBackground(Ui.gradient(this, 24));
            face.setLayoutParams(new LinearLayout.LayoutParams(dp(44), dp(44)));
            boolean talking = r.talking(m.optString("id"));
            TextView label = Ui.text(row, n + (talking ? "  · говорит" : ""), 16, talking ? Ui.CYAN : Ui.TEXT);
            label.setPadding(dp(14), 0, 0, 0);
            row.setOnClickListener(v -> askFriend(m));
            people.addView(row, Ui.params(this, -1, -2, 10));
        }
        Ui.text(people, "Нажмите на человека, чтобы добавить в друзья", 12, Ui.DIM);
    }

    private void updateQueue(Room r) {
        String key = r.queue().toString() + r.index() + r.playing();
        if (key.equals(drawnQueue)) return;
        drawnQueue = key;
        list.removeAllViews();
        int fresh = 0;
        for (int i = 0; i < r.queue().length(); i++) {
            JSONObject t = r.queue().optJSONObject(i);
            String qid = t.optString("qid");
            boolean now = i == r.index();
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(10), dp(10), dp(14), dp(10));
            row.setBackground(Ui.ripple(Ui.round(this, now ? 0x558B5CF6 : Ui.CARD, 18)));

            ImageView art = new ImageView(this);
            art.setBackground(Ui.gradient(this, 12));
            art.setClipToOutline(true);
            art.setScaleType(ImageView.ScaleType.CENTER_CROP);
            row.addView(art, new LinearLayout.LayoutParams(dp(52), dp(52)));
            Covers.load(t.optString("cover"), 100, art::setImageBitmap);

            LinearLayout texts = Ui.column(this);
            texts.setPadding(dp(12), 0, dp(8), 0);
            TextView a = Ui.bold(Ui.text(texts, t.optString("title"), 15, Ui.TEXT));
            a.setSingleLine(true);
            a.setPadding(0, 0, 0, 0);
            TextView b = Ui.text(texts, t.optString("artist") + " · " + t.optString("by"), 12, Ui.DIM);
            b.setSingleLine(true);
            b.setPadding(0, 0, 0, 0);
            row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1));
            if (now) row.addView(new Equalizer(this, r.playing()), new LinearLayout.LayoutParams(dp(24), dp(20)));

            row.setOnClickListener(x -> { if (room() != null) room().jump(qid); });
            row.setOnLongClickListener(x -> {
                if (room() == null) return true;
                row.animate().translationX(row.getWidth()).alpha(0).setDuration(220)
                        .withEndAction(() -> { if (room() != null) room().remove(qid); }).start();
                return true;
            });
            Ui.springy(row);
            list.addView(row, Ui.params(this, -1, -2, 8));
            // анимируем только новые треки
            if (shown.add(qid)) Ui.appear(row, fresh++);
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
        long pos = Math.max(0, Math.min(r.position(), dur));
        bar.setMax((int) dur);
        if (!dragging) bar.setProgress((int) pos);
        time.setText(mmss(pos));
        total.setText(mmss(dur));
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

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private static String mmss(long ms) {
        return String.format("%d:%02d", ms / 60000, ms / 1000 % 60);
    }
}
