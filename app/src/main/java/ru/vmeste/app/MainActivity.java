package ru.vmeste.app;

import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.text.InputType;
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
    private PillBar bar, loud;
    private ImageView art;
    private Equalizer wave;
    private IconButton star;
    private LyricsScreen lyricsScreen;
    private TextView words;
    private String wordsFor;
    private java.util.Set<String> liked;
    private int likedChanges; // чтобы перерисовать звёзды в очереди
    private Backdrop backdrop;
    private IconButton[] tabIcons;
    private IconButton play, mic, miniPlay;
    private LinearLayout list, people, mini;
    private View[] pages;
    private TextView[] tabs;
    private int tab;
        private QueueDrag drag;
    private String drawnQueue = "", drawnPeople = "", coverUri = null;
    private final Set<String> shown = new HashSet<>();
    private Social social;
    private boolean busy, registering;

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
        // на экранах входа не стираем уже набранное
        if (!screen.equals("account") && !screen.equals("register")) screen = "";
        render();
        main.post(clockTick);
        InboxService.listener = this::processPending;
        InboxService.visible++;
        Online.now();
        if (prefs.contains("token") && Account.signedIn(this)) InboxService.start(this);
        io.execute(() -> Account.refreshFriends(this));
        processPending();
        main.postDelayed(this::offerSave, 800);
        checkUpdate();
    }

    private static long checked;
    private static Update found;
    private boolean offering;

    private void checkUpdate() {
        long now = SystemClock.elapsedRealtime();
        if (checked != 0 && now - checked < 30 * 60000L) {
            main.postDelayed(this::offerUpdate, 1500);
            return;
        }
        checked = now;
        io.execute(() -> {
            try {
                if (Installer.current(this) <= 0) return; // сборка без постоянного ключа
                found = Update.find("build", "vmeste.apk", Installer.current(this));
                main.postDelayed(this::offerUpdate, 1000);
            } catch (Exception e) {
                checked = 0; // нет связи: проверим при следующем открытии
            }
        });
    }

    /** Во время комнаты не трогаем: установка закрывает приложение. */
    private void offerUpdate() {
        Update update = found;
        if (update == null || offering || asking || isFinishing() || room() != null) return;
        offering = true;
        Sheet sheet = new Sheet(this, "Вышло обновление", false);
        sheet.message("Приложение скачает и установит новую версию. Переписка и друзья сохранятся.");
        sheet.button("Обновить", true, () -> {
            if (!Installer.allowed(this)) {
                toast("Разрешите установку и вернитесь в приложение");
                return;
            }
            toast("Скачиваем обновление…");
            new Thread(() -> {
                try {
                    Installer.install(getApplicationContext(), update);
                } catch (Exception e) {
                    main.post(() -> toast("Не получилось обновить, проверьте связь"));
                }
            }).start();
        });
        sheet.button("Позже", false, () -> found = null);
        sheet.onClose(() -> offering = false);
        sheet.show();
    }

    /** Из комнаты могли выйти из шторки или приложение закрылось: спрашиваем о чате позже. */
    private void offerSave() {
        if (isFinishing() || room() != null || PlayerService.self != null || asking || !prefs.contains("token")) return;
        ChatStore store = ChatStore.get(this);
        List<String> rooms = store.temporary();
        if (rooms.isEmpty()) return;
        String conv = rooms.get(0);
        asking = true;
        Sheet sheet = new Sheet(this, "Сохранить чат комнаты " + conv.substring(2) + "?", false);
        sheet.message("Без сохранения переписка этой комнаты удалится.");
        sheet.button("Сохранить", true, () -> decide(conv, true));
        sheet.button("Удалить", false, () -> decide(conv, false));
        sheet.onClose(() -> asking = false);
        sheet.show();
    }

    private boolean asking;

    private void decide(String conv, boolean keep) {
        ChatStore.get(this).keep(conv, keep);
        if (keep && InboxService.self != null) InboxService.self.flush();
        asking = false;
        main.postDelayed(this::offerSave, 400);
    }

    private void leaveRoom(Room r) {
        String conv = "r:" + r.code;
        Runnable leave = () -> {
            stopService(new Intent(this, PlayerService.class));
            PlayerService.status = "";
        };
        if (!ChatStore.get(this).temporary().contains(conv)) {
            leave.run();
            return;
        }
        Sheet sheet = new Sheet(this, "Сохранить чат комнаты?", false);
        sheet.message("Без сохранения переписка удалится.");
        sheet.button("Сохранить и выйти", true, () -> {
            decide(conv, true);
            leave.run();
        });
        sheet.button("Выйти без сохранения", false, () -> {
            decide(conv, false);
            leave.run();
        });
        sheet.button("Остаться", false, () -> { });
        sheet.show();
    }

    @Override protected void onDestroy() {
        if (lyricsScreen != null) lyricsScreen.close();
        super.onDestroy();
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
        String want = room() != null ? "room" : !prefs.contains("token") ? "login"
                : Account.signedIn(this) ? "lobby" : registering ? "register" : "account";
        if (!want.equals(screen)) {
            // вышли из комнаты не кнопкой: спросить о чате
            if (screen.equals("room")) main.postDelayed(this::offerSave, 600);
            screen = want;
            if (want.equals("room")) buildRoom();
            else if (want.equals("lobby")) buildLobby();
            else if (want.equals("account")) buildAccount();
            else if (want.equals("register")) buildRegister();
            else buildLogin();
        }
        if (want.equals("room")) updateRoom();
        else if (want.equals("lobby")) info.setText(PlayerService.status);
    }

    // ---- экраны ----

    /** Фон плюс содержимое поверх него. */
    private LinearLayout screen() {
        FrameLayout root = new FrameLayout(this);
        root.addView(new Forest(this), new FrameLayout.LayoutParams(-1, -1));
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
        info = Ui.text(p, "", 14, Ui.PINK);
        info.setGravity(Gravity.CENTER);
        Ui.appearChildren(p);
    }

    /** Вход: почта или ник и пароль. */
    private void buildAccount() {
        LinearLayout card = accountCard("Вход", "По почте или нику");
        EditText login = Ui.input(card, "Почта или ник", 80);
        EditText pass = Ui.input(card, "Пароль", 64);
        login.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        pass.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        info = Ui.text(card, "", 14, Ui.CYAN);
        info.setGravity(Gravity.CENTER);
        Ui.button(card, "Войти", true, () -> {
            String who = clean(login), password = pass.getText().toString();
            if (who.isEmpty() || password.isEmpty()) signInFailed("Введите почту или ник и пароль");
            else submit("Входим и загружаем переписку…", pass, () -> Account.login(this, who, password));
        });
        Ui.button(card, "Забыли пароль?", false, () -> resetPassword(clean(login)));
        Ui.button(card, "Создать аккаунт", false, () -> {
            registering = true;
            render();
        });
    }

    private void buildRegister() {
        LinearLayout card = accountCard("Регистрация", "На почту придёт ссылка, если забудете пароль");
        EditText email = Ui.input(card, "Почта", 80);
        EditText nick = Ui.input(card, "Ник: латиница, цифры, _", 20);
        EditText name = Ui.input(card, "Имя", 24);
        EditText pass = Ui.input(card, "Пароль, от 8 символов", 64);
        email.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        nick.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        pass.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        info = Ui.text(card, "", 14, Ui.CYAN);
        info.setGravity(Gravity.CENTER);
        Ui.button(card, "Зарегистрироваться", true, () -> {
            String mail = clean(email), username = clean(nick), password = pass.getText().toString();
            String title = name.getText().toString().trim();
            if (!Cloud.validEmail(mail)) signInFailed("Проверьте адрес почты");
            else if (!Cloud.validNewName(username)) signInFailed("Ник: от 5 до 20 знаков, латиница, цифры и _");
            else if (password.length() < 8) signInFailed("Пароль: не меньше 8 символов");
            else submit("Создаём аккаунт…", pass,
                    () -> Account.register(this, mail, username, title, password));
        });
        Ui.button(card, "У меня уже есть аккаунт", false, () -> {
            registering = false;
            render();
        });
    }

    private LinearLayout accountCard(String title, String sub) {
        LinearLayout p = scroller(screen());
        p.setGravity(Gravity.CENTER_VERTICAL);
        Ui.bold(Ui.text(p, title, 32, Ui.TEXT)).setGravity(Gravity.CENTER);
        Ui.text(p, sub, 15, Ui.DIM).setGravity(Gravity.CENTER);
        return Ui.card(p);
    }

    /** Почта и ник: без пробелов по краям, строчными и без @ в начале ника. */
    private static String clean(EditText field) {
        String s = field.getText().toString().trim().toLowerCase(Locale.ROOT);
        return s.startsWith("@") ? s.substring(1) : s;
    }

    private interface Task {
        void run() throws Exception;
    }

    private void submit(String waiting, EditText focused, Task task) {
        android.view.inputmethod.InputMethodManager keyboard =
                (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        keyboard.hideSoftInputFromWindow(focused.getWindowToken(), 0);
        background(waiting, task, () -> {
            registering = false;
            social = null;
            io.execute(this::loadIdentity);
            InboxService.start(this);
            render();
        });
    }

    private void resetPassword(String login) {
        if (login.isEmpty()) {
            signInFailed("Введите почту или ник в поле выше и нажмите ещё раз");
            return;
        }
        background("Отправляем письмо…", () -> Cloud.reset(login), () -> {
            info.setText("");
            new android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle("Проверьте почту")
                    .setMessage("Если такой аккаунт есть, мы отправили ссылку для нового пароля. "
                            + "Загляните и в папку «Спам».")
                    .setPositiveButton("Понятно", null).show();
        });
    }

    private void background(String waiting, Task task, Runnable done) {
        if (busy) return;
        busy = true;
        info.setText(waiting);
        io.execute(() -> {
            try {
                task.run();
                main.post(() -> {
                    busy = false;
                    done.run();
                });
            } catch (Throwable e) {
                main.post(() -> {
                    busy = false;
                    signInFailed(e instanceof java.io.IOException && !(e instanceof Cloud.Failure)
                            ? "Нет связи с сервером. Проверьте интернет или включите VPN"
                            : String.valueOf(e.getMessage()));
                });
            }
        });
    }

    /** Ошибку входа показываем окном: строчку внизу экрана легко не заметить. */
    private void signInFailed(String why) {
        info.setText(why);
        if (!isFinishing()) {
            new android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle("Не получилось").setMessage(why).setPositiveButton("Понятно", null).show();
        }
    }

    private void buildLobby() {
        LinearLayout p = scroller(screen());
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        String hello = hour < 5 ? "Доброй ночи" : hour < 12 ? "Доброе утро" : hour < 18 ? "Добрый день" : "Добрый вечер";
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(0, dp(16), 0, 0);
        TextView h = Ui.bold(Ui.text(head, hello, 30, Ui.TEXT));
        h.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        head.addView(new Equalizer(this, true), new LinearLayout.LayoutParams(dp(32), dp(26)));
        p.addView(head);
        Ui.text(p, "@" + Account.username(this), 15, Ui.CYAN);
        Ui.button(p, "Мой профиль", false, () -> startActivity(new Intent(this, ProfileActivity.class)));

        LinearLayout hero = Ui.card(p);
        hero.setBackground(Ui.gradient(this, 22));
        Ui.bold(Ui.text(hero, "Слушать вместе", 26, Ui.TEXT));
        Ui.text(hero, "Откройте комнату и позовите друзей", 15, 0xDDFFFFFF);
        EditText name = Ui.input(hero, "Имя в комнате", 24);
        name.setText(prefs.getString("name", ""));
        TextView create = Ui.button(hero, "Создать комнату", false,
                () -> start(Crypto.newRoomCode(), name, true));
        create.setBackground(Ui.ripple(Ui.round(this, 0x66000000, 30)));

        LinearLayout mine = Ui.card(p);
        mine.setVisibility(View.GONE); // появится, когда есть сохранённые комнаты
        loadRooms(mine, name);

        LinearLayout join = Ui.card(p);
        Ui.bold(Ui.text(join, "Есть код от друга?", 19, Ui.TEXT));
        EditText code = Ui.input(join, "Код комнаты", 12);
        Ui.button(join, "Войти в комнату", false, () -> {
            String c = code.getText().toString().trim().toUpperCase();
            if (c.length() != 10) {
                code.animate().translationX(dp(12)).setDuration(60)
                        .withEndAction(() -> code.animate().translationX(0).setDuration(300)
                                .setInterpolator(new android.view.animation.BounceInterpolator()).start()).start();
                toast("В коде 10 символов");
            } else start(c, name, false);
        });

        LinearLayout first = new LinearLayout(this), second = new LinearLayout(this);
        p.addView(first, Ui.params(this, -1, -2, 14));
        p.addView(second, Ui.params(this, -1, -2, 10));
        tile(first, IconButton.CHAT, "Сообщения", this::showChats);
        tile(first, IconButton.PEOPLE, "Друзья", this::showFriends);
        tile(second, IconButton.BELL, "Уведомления", this::setupNotifications);
        tile(second, IconButton.PREV, "Выйти", this::confirmLogout);
        info = Ui.text(p, PlayerService.status, 14, Ui.PINK);
        Ui.appearChildren(p);
    }

    /** Мои комнаты: войти обратно или удалить. */
    private void loadRooms(LinearLayout card, EditText name) {
        String token = prefs.getString("token", "");
        Rooms.writer.execute(() -> {
            try {
                Cloud cloud = Account.cloud(this);
                if (cloud == null) return;
                String account = new Yandex(token).accountId();
                java.util.List<Rooms.Entry> rooms = Rooms.list(cloud, account);
                main.post(() -> drawRooms(card, name, account, rooms));
            } catch (Exception ignored) { } // нет связи: список появится в следующий раз
        });
    }

    private void drawRooms(LinearLayout card, EditText name, String account, java.util.List<Rooms.Entry> rooms) {
        card.removeAllViews();
        card.setVisibility(rooms.isEmpty() ? View.GONE : View.VISIBLE);
        if (rooms.isEmpty()) return;
        Ui.bold(Ui.text(card, "Мои комнаты (" + rooms.size() + " из " + Rooms.LIMIT + ")", 19, Ui.TEXT));
        for (Rooms.Entry r : rooms) {
            Ui.text(card, r.text(), 15, Ui.TEXT);
            Ui.button(card, "Войти", true, () -> start(r.code, name, true));
            Ui.button(card, "Удалить", false, () -> {
                Sheet sheet = new Sheet(this, "Удалить комнату " + r.code + "?", false);
                sheet.message("Очередь этой комнаты пропадёт.");
                sheet.button("Удалить", true, () -> Rooms.writer.execute(() -> {
                    try {
                        Rooms.delete(Account.cloud(this), account, r.code);
                        main.post(() -> loadRooms(card, name));
                    } catch (Exception e) {
                        main.post(() -> toast("Нет связи, комната не удалена"));
                    }
                }));
                sheet.button("Отмена", false, () -> { });
                sheet.show();
            });
        }
    }

    private void confirmLogout() {
        Sheet sheet = new Sheet(this, "Выйти из аккаунта?", false);
        sheet.message("Чаты и друзья вернутся, когда вы снова войдёте по нику и паролю.");
        sheet.button("Выйти", true, () -> {
            stopService(new Intent(this, InboxService.class));
            io.execute(() -> {
                try {
                    Account.backup(this);
                } catch (Exception e) {
                    main.post(() -> toast("Нет связи: сначала нужно сохранить переписку"));
                    return;
                }
                Account.logout(this);
                main.post(() -> {
                    prefs.edit().remove("token").apply();
                    android.webkit.CookieManager.getInstance().removeAllCookies(null);
                    social = null;
                    io.execute(this::loadIdentity);
                    render();
                });
            });
        });
        sheet.button("Отмена", false, () -> { });
        sheet.show();
    }

    private void tile(LinearLayout row, int icon, String label, Runnable click) {
        LinearLayout t = new LinearLayout(this);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setPadding(dp(8), dp(12), dp(8), dp(12));
        t.setBackground(Ui.ripple(Ui.round(this, 0x26FFFFFF, 14)));
        IconButton i = new IconButton(this, icon, true, label, click);
        i.setClickable(false);
        t.addView(i, new LinearLayout.LayoutParams(dp(44), dp(44)));
        TextView text = Ui.bold(Ui.text(t, label, 14, Ui.TEXT));
        text.setPadding(dp(8), 0, 0, 0);
        t.setOnClickListener(v -> click.run());
        Ui.springy(t);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1);
        p.leftMargin = p.rightMargin = dp(4);
        row.addView(t, p);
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
        FrameLayout base = new FrameLayout(this);
        backdrop = new Backdrop(this);
        base.addView(backdrop, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout root = Ui.column(this);
        root.setFitsSystemWindows(true);
        base.addView(root, new FrameLayout.LayoutParams(-1, -1));
        setContentView(base);
        Room r = room();
        drawnQueue = "";
        drawnPeople = "";
        coverUri = null;
        wordsFor = null;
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
        Ui.text(queue, "Нажмите, чтобы включить. Зажмите и тяните, чтобы переставить. ✕ убирает.", 13, Ui.DIM);
        list = Ui.column(this);
        queue.addView(list);
        if (drag != null) drag.reset();
        drag = new QueueDrag(list, (qid, before) -> { if (room() != null) room().move(qid, before); },
                () -> { if (room() != null) updateQueue(room()); });

        people = Ui.card(crew);
        Ui.button(crew, "Пригласить друзей", true, this::inviteFriends);
        Ui.button(crew, "Чат комнаты", false, () -> openRoomChat(r));
        Ui.button(crew, "Личные сообщения", false, this::showChats);
        Ui.button(crew, "Выйти из комнаты", false, () -> leaveRoom(r));

        mini = new LinearLayout(this);
        mini.setGravity(Gravity.CENTER_VERTICAL);
        mini.setBackground(Ui.round(this, 0xF01D332D, 20));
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
        tabIcons = new IconButton[3];
        int[] icons = {IconButton.PLAY, IconButton.QUEUE, IconButton.PEOPLE};
        for (int i = 0; i < 3; i++) {
            int n = i;
            LinearLayout cell = Ui.column(this);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            tabIcons[i] = new IconButton(this, icons[i], false, names[i], () -> showTab(n));
            tabIcons[i].flat();
            cell.addView(tabIcons[i], new LinearLayout.LayoutParams(dp(34), dp(34)));
            tabs[i] = Ui.text(cell, names[i], 12, Ui.DIM);
            tabs[i].setGravity(Gravity.CENTER);
            cell.setOnClickListener(v -> showTab(n));
            nav.addView(cell, new LinearLayout.LayoutParams(0, -2, 1));
        }
        showTab(tab);
    }

    /** Карточка плеера: обложка, название, полоса, кнопки и громкость. */
    private void buildPlayer(LinearLayout page, Room r) {
        page.setPadding(dp(16), dp(4), dp(16), dp(20));
        LinearLayout p = Ui.column(this);
        android.graphics.drawable.GradientDrawable glass = Ui.round(this, 0x2EFFFFFF, 36);
        glass.setStroke(dp(1), 0x40FFFFFF);
        p.setBackground(glass);
        p.setPadding(dp(22), dp(22), dp(22), dp(18));
        page.addView(p, Ui.params(this, -1, -2, 4));

        art = new ImageView(this) {
            @Override protected void onMeasure(int w, int h) {
                // квадрат, но не выше четверти с небольшим экрана: кнопки под ним должны помещаться
                int side = Math.min(MeasureSpec.getSize(w),
                        Math.round(getResources().getDisplayMetrics().heightPixels * 0.27f));
                setMeasuredDimension(side, side);
            }
        };
        art.setScaleType(ImageView.ScaleType.CENTER_CROP);
        art.setBackground(Ui.round(this, 0x55000000, 18));
        art.setClipToOutline(true);
        art.setContentDescription("Обложка");
        LinearLayout.LayoutParams square = new LinearLayout.LayoutParams(-1, -2);
        square.gravity = Gravity.CENTER_HORIZONTAL;
        p.addView(art, square);

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout names = Ui.column(this);
        title = Ui.bold(Ui.text(names, "", 21, Ui.TEXT));
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        artist = Ui.text(names, "", 17, 0x99FFFFFF);
        artist.setSingleLine(true);
        title.setPadding(0, 0, 0, 0);
        artist.setPadding(0, 0, 0, 0);
        head.addView(names, new LinearLayout.LayoutParams(0, -2, 1));
        wave = new Equalizer(this, false);
        wave.color(Ui.TEXT);
        head.addView(wave, new LinearLayout.LayoutParams(dp(30), dp(22)));
        p.addView(head, Ui.params(this, -1, -2, 12));

        bar = new PillBar(this, "Перемотка", v -> { if (room() != null) room().seek(v); });
        p.addView(bar, Ui.params(this, -1, -2, 2));
        LinearLayout times = new LinearLayout(this);
        time = Ui.text(times, "0:00", 13, 0x99FFFFFF);
        time.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        total = Ui.text(times, "-0:00", 13, 0x99FFFFFF);
        p.addView(times);

        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        p.addView(row, Ui.params(this, -1, -2, 0));
        star = flat(row, IconButton.STAR, "Мне нравится", this::toggleLike, 48);
        star.tint(0x88FFFFFF);
        flat(row, IconButton.REWIND, "Назад", () -> { if (room() != null) room().prev(); }, 68);
        play = flat(row, IconButton.PLAY, "Играть или пауза", this::togglePlay, 84);
        flat(row, IconButton.FORWARD, "Дальше", () -> { if (room() != null) room().next(); }, 68);
        flat(row, IconButton.PLUS, "Добавить треки", this::chooseSource, 48);

        LinearLayout sound = new LinearLayout(this);
        sound.setGravity(Gravity.CENTER_VERTICAL);
        android.media.AudioManager audio = getSystemService(android.media.AudioManager.class);
        flat(sound, IconButton.SPEAKER, "Тише", () -> audio.adjustStreamVolume(
                android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_LOWER, 0), 30);
        loud = new PillBar(this, "Громкость", v ->
                audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, v, 0));
        sound.addView(loud, new LinearLayout.LayoutParams(0, -2, 1));
        flat(sound, IconButton.SPEAKER, "Громче", () -> audio.adjustStreamVolume(
                android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_RAISE, 0), 44);
        p.addView(sound, Ui.params(this, -1, -2, 2));

        LinearLayout extra = new LinearLayout(this);
        extra.setGravity(Gravity.CENTER);
        p.addView(extra, Ui.params(this, -1, -2, 4));
        round(extra, new IconButton(this, IconButton.CHAT, false, "Чат комнаты", () -> openRoomChat(r)), 54);
        words = Ui.bold(new TextView(this));
        words.setVisibility(View.GONE); // появится, когда найдётся текст
        words.setText("≡  Текст");
        words.setTextSize(17);
        words.setTextColor(Ui.TEXT);
        words.setGravity(Gravity.CENTER);
        words.setBackground(Ui.ripple(Ui.round(this, 0x2EFFFFFF, 30)));
        words.setOnClickListener(v -> {
            lyricsScreen = new LyricsScreen(this, () -> room());
            lyricsScreen.show();
        });
        Ui.springy(words);
        extra.addView(words, new LinearLayout.LayoutParams(dp(140), dp(50)));
        mic = new IconButton(this, IconButton.MIC, false, "Микрофон", this::toggleMic);
        round(extra, mic, 58);
        Ui.appearChildren(page);
        loadLiked();
    }

    private IconButton flat(LinearLayout row, int icon, String name, Runnable click, int size) {
        IconButton b = new IconButton(this, icon, false, name, click);
        b.flat();
        // крайние кнопки и середина делят ширину так, чтобы всё влезало на узком экране
        LinearLayout.LayoutParams p = size >= 48 ? new LinearLayout.LayoutParams(0, dp(size), size)
                : new LinearLayout.LayoutParams(dp(size), dp(size));
        row.addView(b, p);
        return b;
    }

    /** Кнопка «Текст» есть только у песен, для которых он нашёлся. */
    private void findWords(JSONObject track) {
        String id = track == null ? "" : track.optString("qid");
        if (id.equals(wordsFor)) return;
        wordsFor = id;
        words.setVisibility(View.GONE);
        if (track == null) return;
        String name = track.optString("title"), who = track.optString("artist");
        long dur = track.optLong("dur");
        TextView button = words;
        new Thread(() -> {
            boolean show;
            try {
                show = !Lyrics.fetch(name, who, dur).isEmpty();
            } catch (Exception e) {
                show = true; // нет связи: не знаем, есть ли текст, на экране будет объяснение
            }
            boolean found = show;
            main.post(() -> {
                if (found && button == words && id.equals(wordsFor)) button.setVisibility(View.VISIBLE);
            });
        }).start();
    }

    private void loadLiked() {
        String token = prefs.getString("token", "");
        io.execute(() -> {
            try {
                java.util.Set<String> ids = new Yandex(token).likedIds();
                main.post(() -> {
                    liked = ids;
                    likedChanged();
                });
            } catch (Exception ignored) { } // нет связи: звезда просто не подсвечена
        });
    }

    private void showLiked() {
        Room r = room();
        JSONObject cur = r == null ? null : r.current();
        boolean on = liked != null && cur != null && liked.contains(cur.optString("id"));
        if (star != null) star.tint(on ? 0xFFFFD54A : 0x88FFFFFF);
    }

    /** Список понравившихся изменился: обновить и плеер, и звёзды в очереди. */
    private void likedChanged() {
        likedChanges++;
        showLiked();
        Room r = room();
        if (r != null && drag != null) updateQueue(r);
    }

    private void toggleLike() {
        Room r = room();
        JSONObject cur = r == null ? null : r.current();
        toggleLike(cur == null ? "" : cur.optString("id"));
    }

    private void toggleLike(String id) {
        if (id.isEmpty() || liked == null) {
            toast("Пока не получается, попробуйте чуть позже");
            return;
        }
        String token = prefs.getString("token", "");
        boolean on = !liked.contains(id);
        if (on) liked.add(id);
        else liked.remove(id);
        likedChanged();
        io.execute(() -> {
            try {
                new Yandex(token).setLiked(id, on);
                main.post(() -> toast(on ? "Добавлено в «Мне нравится»" : "Убрано из «Мне нравится»"));
            } catch (Exception e) {
                main.post(() -> {
                    if (on) liked.remove(id);
                    else liked.add(id);
                    likedChanged();
                    toast("Яндекс Музыка не приняла отметку");
                });
            }
        });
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
            tabIcons[i].tint(i == n ? Ui.TEXT : Ui.DIM);
        }
        pages[n].setAlpha(0f);
        pages[n].setTranslationX(n == from ? 0 : dp(n > from ? 60 : -60));
        pages[n].animate().alpha(1f).translationX(0).setDuration(260).start();
        mini.setVisibility(n == 0 ? View.GONE : View.VISIBLE);
    }

    private void updateRoom() {
        Room r = room();
        String state = !r.connected() ? "Нет связи, переподключаемся…"
                : r.claiming() ? "Открываем комнату…"
                : !r.hostOnline() ? "Ждём, кто откроет комнату… Проверьте код."
                : "Участников: " + r.members().length();
        if (!PlayerService.status.isEmpty()) state += "\n" + PlayerService.status;
        if (!Covers.problem.isEmpty()) state += "\n" + Covers.problem;
        roomState.setText(state);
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
        findWords(cur);
        String uri = cur == null ? "" : cur.optString("cover");
        if (!uri.equals(coverUri)) {
            coverUri = uri;
            ImageView target = art;
            Covers.load(uri, 600, b -> {
                if (!uri.equals(coverUri)) return;
                target.setImageBitmap(b);
                backdrop.follow(b);
            });
        }
        wave.setMoving(r.playing());
        // на паузе обложка чуть уменьшается
        float size = r.playing() ? 1f : 0.93f;
        art.animate().scaleX(size).scaleY(size).setDuration(280).start();
        showLiked();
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
            FrameLayout art = new FrameLayout(this);
            art.setBackground(Ui.gradient(this, 24));
            art.setClipToOutline(true);
            TextView letter = new TextView(this);
            letter.setText(n.isEmpty() ? "?" : n.substring(0, 1).toUpperCase());
            letter.setTextSize(18);
            letter.setTextColor(Ui.TEXT);
            letter.setGravity(Gravity.CENTER);
            art.addView(letter, new FrameLayout.LayoutParams(-1, -1));
            ImageView face = new ImageView(this);
            face.setScaleType(ImageView.ScaleType.CENTER_CROP);
            face.setImageBitmap(Pictures.face(this, m.optString("uid"), () -> {
                // аватарка подгрузилась: перерисовываем список
                drawnPeople = "";
                Room now = room();
                if (now != null && "room".equals(screen)) updatePeople(now);
            }));
            art.addView(face, new FrameLayout.LayoutParams(-1, -1));
            row.addView(art, new LinearLayout.LayoutParams(dp(44), dp(44)));
            boolean talking = r.talking(m.optString("id"));
            TextView label = Ui.text(row, n + (talking ? " (говорит)" : ""), 16, talking ? Ui.CYAN : Ui.TEXT);
            label.setPadding(dp(14), 0, 0, 0);
            row.setOnClickListener(v -> {
                if (m.optString("uid").isEmpty()) askFriend(m);
                else ProfileSheet.show(this, m.optString("uid"), n, "");
            });
            people.addView(row, Ui.params(this, -1, -2, 10));
        }
        Ui.text(people, "Нажмите на человека, чтобы открыть профиль", 12, Ui.DIM);
    }

    private void updateQueue(Room r) {
        String key = r.queue().toString() + r.index() + r.playing() + likedChanges;
        if (drag.active() || key.equals(drawnQueue)) return;
        drawnQueue = key;
        list.removeAllViews();
        int fresh = 0;
        for (int i = 0; i < r.queue().length(); i++) {
            JSONObject t = r.queue().optJSONObject(i);
            String qid = t.optString("qid");
            boolean now = i == r.index();
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(2), dp(10), dp(14), dp(10));
            row.setBackground(Ui.ripple(Ui.round(this, now ? 0x5535C98A : Ui.CARD, 18)));

            String track = t.optString("id");
            IconButton like = new IconButton(this, IconButton.STAR, false, "Мне нравится", () -> toggleLike(track));
            like.flat();
            like.tint(liked != null && liked.contains(track) ? 0xFFFFD54A : 0x88FFFFFF);
            row.addView(like, new LinearLayout.LayoutParams(dp(40), dp(48)));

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
            TextView b = Ui.text(texts, t.optString("artist") + ", добавил " + t.optString("by"), 12, Ui.DIM);
            b.setSingleLine(true);
            b.setPadding(0, 0, 0, 0);
            row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1));
            if (now) row.addView(new Equalizer(this, r.playing()), new LinearLayout.LayoutParams(dp(24), dp(20)));

            TextView remove = new TextView(this);
            remove.setText("✕");
            remove.setTextSize(18);
            remove.setTextColor(Ui.DIM);
            remove.setGravity(Gravity.CENTER);
            remove.setContentDescription("Убрать из очереди");
            remove.setOnClickListener(x -> row.animate().translationX(row.getWidth()).alpha(0).setDuration(220)
                    .withEndAction(() -> { if (room() != null) room().remove(qid); }).start());
            row.addView(remove, new LinearLayout.LayoutParams(dp(40), dp(48)));

            row.setTag(qid);
            row.setOnClickListener(x -> { if (room() != null) room().jump(qid); });
            drag.attach(row, () -> room() != null);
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
        Sheet sheet = new Sheet(this, "Включите автозапуск", false);
        sheet.message("Чтобы приглашения приходили в фоне, разрешите приложению «Вместе» автозапуск.");
        sheet.button("Открыть настройки", true, () -> {
            try {
                startActivity(new Intent().setComponent(new ComponentName(screen[0], screen[1])));
            } catch (RuntimeException e) {
                // на этой прошивке другого адреса: открываем страницу приложения
                startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName())));
            }
        });
        sheet.button("Позже", false, () -> { });
        sheet.show();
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
        return Friends.list(prefs, key);
    }

    private void remember(String key, JSONObject person) {
        Friends.remember(prefs, key, Friends.of(person));
        if (InboxService.self != null) {
            InboxService.self.flush();
            InboxService.self.fetch();
        }
    }

    private void send(JSONObject to, String type, String code, Runnable ok) {
        if (to.optString("uid").isEmpty()) {
            toast("Добавьте этого друга заново по нику");
            return;
        }
        if (InboxService.self == null) {
            toast("Секунду, подключаемся…");
            return;
        }
        try {
            JSONObject m = new JSONObject().put("type", type).put("code", code)
                    .put("name", prefs.getString("name", "Гость")).put("username", Account.username(this))
                    .put("push", pushTopic());
            InboxService.self.send(to, m, ok, () -> toast("Не отправилось, проверьте связь"));
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    private void askFriend(JSONObject person) {
        String pub = person.optString("pub"), name = person.optString("name");
        if (social == null || pub.isEmpty() || pub.equals(social.pub)) return;
        if (Friends.indexOf(stored("friends"), pub) >= 0) {
            toast(name + " уже у вас в друзьях");
            return;
        }
        String nick = person.optString("username");
        Sheet sheet = new Sheet(this, name, false);
        sheet.message((nick.isEmpty() ? "" : "@" + nick + "\n") + "Отправить заявку в друзья?");
        sheet.button("Добавить в друзья", true, () -> send(person, "friend", "", () -> {
            remember("asked", person);
            toast("Заявка отправлена");
        }));
        sheet.button("Отмена", false, () -> { });
        sheet.show();
    }

    private void findFriend() {
        Sheet sheet = new Sheet(this, "Найти по нику", false);
        EditText nick = sheet.input("Ник друга", 21);
        nick.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        sheet.button("Найти", true, () -> {
            String q = nick.getText().toString().trim().toLowerCase(Locale.ROOT).replace("@", "");
            io.execute(() -> {
                try {
                    JSONObject found = Account.cloud(this).find(q);
                    main.post(() -> {
                        if (found == null) toast("Такого ника нет");
                        else if (!isFinishing()) askFriend(found);
                    });
                } catch (Exception e) {
                    main.post(() -> toast("Не получилось найти, проверьте связь"));
                }
            });
        });
        sheet.show();
    }

    private void received(JSONObject m) {
        String type = m.optString("type"), pub = m.optString("pub"), name = m.optString("name");
        long age = System.currentTimeMillis() - m.optLong("t");
        boolean friend = Friends.indexOf(stored("friends"), pub) >= 0;
        if (type.equals("friend")) {
            Sheet sheet = new Sheet(this, name, false);
            sheet.message("@" + m.optString("username") + "\nХочет добавить вас в друзья");
            sheet.button("Принять", true, () -> {
                remember("friends", m);
                send(m, "accept", "", () -> toast(name + " теперь у вас в друзьях"));
            });
            sheet.button("Отклонить", false, () -> { });
            sheet.show();
        } else if (type.equals("accept") && Friends.indexOf(stored("asked"), pub) >= 0) {
            toast(name + " теперь у вас в друзьях"); // в список уже добавил InboxService
        } else if (type.equals("join") || type.equals("declined")) {
            JoinRequests.show(this, m);
        } else if (type.equals("invite") && friend && age < 10 * 60 * 1000L && JoinRequests.waiting(this, pub)) {
            JoinRequests.enter(this, m);
        } else if (type.equals("invite") && friend && age < 3 * 60 * 60 * 1000L) {
            Sheet sheet = new Sheet(this, name, false);
            sheet.message("Приглашает слушать вместе");
            sheet.button("Войти в комнату", true, () -> {
                if (prefs.contains("token")) {
                    enter(m.optString("code"), prefs.getString("name", "Гость"), false);
                }
            });
            sheet.button("Не сейчас", false, () -> { });
            sheet.show();
        }
    }

    private void showMembers() {
        Room r = room();
        if (r == null) return;
        JSONArray m = r.members();
        Sheet sheet = new Sheet(this, "Участники", false);
        LinearLayout list = sheet.list();
        for (int i = 0; i < m.length(); i++) {
            JSONObject p = m.optJSONObject(i);
            LinearLayout row = sheet.item(list, 0, p.optString("name"), p.optString("name"), "Открыть профиль", () -> {
                if (p.optString("uid").isEmpty()) askFriend(p);
                else ProfileSheet.show(this, p.optString("uid"), p.optString("name"), "");
            });
            Pictures.avatar((FrameLayout) row.getChildAt(0), p.optString("uid"));
        }
        sheet.show();
    }

    private void inviteFriends() {
        Room r = room();
        JSONArray friends = stored("friends");
        if (r == null) return;
        if (friends.length() == 0) {
            toast("Друзей пока нет: найдите их по нику в разделе «Друзья»");
            return;
        }
        Sheet sheet = new Sheet(this, "Кого пригласить", false);
        LinearLayout list = sheet.list();
        for (int i = 0; i < friends.length(); i++) {
            JSONObject f = friends.optJSONObject(i);
            sheet.item(list, 0, f.optString("name"), f.optString("name"), "Отправить приглашение", () -> {
                send(f, "invite", r.code, () -> {
                    toast("Приглашение отправлено");
                    push(f.optString("push"));
                });
            });
        }
        sheet.show();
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
        Sheet sheet = new Sheet(this, "Уведомления", false);
        LinearLayout list = sheet.list();
        sheet.item(list, IconButton.BELL, null, "Приём в фоне: " + (on ? "включён" : "выключен"),
                on ? "Нажмите, чтобы выключить" : "Нажмите, чтобы включить", () -> {
                    prefs.edit().putBoolean("background", !on).apply();
                    InboxService.start(this);
                    toast(on ? "Приглашения придут, только пока приложение открыто" : "Приём в фоне включён");
                });
        sheet.item(list, IconButton.CHECK, null, "Разрешения", "Настроить заново", this::askPermissions);
        sheet.item(list, IconButton.SEND, null, "Запасной канал ntfy", "Уведомления через другое приложение",
                this::setupPush);
        sheet.show();
    }

    private void setupPush() {
        String topic = pushTopic();
        Sheet sheet = new Sheet(this, "Канал ntfy", false);
        sheet.message("1. Установите бесплатное приложение ntfy.\n2. Нажмите «Подписаться».\n"
                + "Если не открылось, добавьте в ntfy канал вручную:\n" + topic);
        sheet.button("Подписаться", true, () -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("ntfy://ntfy.sh/" + topic)));
            } catch (ActivityNotFoundException e) {
                toast("Сначала установите ntfy");
            }
        });
        sheet.button("Скопировать канал", false, () -> {
            getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("ntfy", topic));
            toast("Скопировано");
        });
        sheet.show();
    }

    private void showFriends() {
        JSONArray friends = stored("friends");
        Sheet sheet = new Sheet(this, "Друзья", false);
        sheet.message("Ваш ник: @" + Account.username(this));
        sheet.button("Найти по нику", true, this::findFriend);
        LinearLayout list = sheet.list();
        for (int i = 0; i < friends.length(); i++) {
            JSONObject f = friends.optJSONObject(i);
            int n = i;
            Presence.State state = Presence.of(f.optString("uid"));
            String sub = f.optString("username").isEmpty() ? "Добавьте заново по нику" : "@" + f.optString("username");
            if (!state.text().isEmpty()) sub += "  •  " + state.text();
            LinearLayout row = sheet.item(list, 0, f.optString("name"), f.optString("name"), sub, () -> {
                Sheet one = new Sheet(this, f.optString("name"), false);
                if (state.room) one.button("Попроситься в комнату", true, () -> askJoin(f));
                one.button("Написать", true, () -> write(f));
                if (!f.optString("uid").isEmpty()) {
                    one.button("Профиль", false,
                            () -> ProfileSheet.show(this, f.optString("uid"), f.optString("name"), ""));
                }
                one.button("Удалить из друзей", false, () -> {
                    friends.remove(n);
                    prefs.edit().putString("friends", friends.toString()).apply();
                    if (InboxService.self != null) InboxService.self.flush();
                });
                one.show();
            });
            Pictures.avatar((FrameLayout) row.getChildAt(0), f.optString("uid"));
        }
        sheet.show();
    }

    private void askJoin(JSONObject friend) {
        JoinRequests.asked(this, friend.optString("pub"));
        send(friend, "join", "", () -> toast("Запрос отправлен. Ждём ответа"));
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
        Sheet sheet = new Sheet(this, "Сообщения", true);
        ScrollView scroll = new ScrollView(this);
        LinearLayout list = Ui.column(this);
        scroll.addView(list);
        sheet.body.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        try (Cursor c = ChatStore.get(this).chats()) {
            while (c.moveToNext()) {
                String conv = c.getString(0), title = c.getString(1);
                int unread = c.getInt(4);
                sheet.item(list, 0, title, title + (unread > 0 ? "  • " + unread : ""), Media.preview(c.getString(2)),
                        () -> startActivity(ChatActivity.intent(this, conv, title)));
            }
        }
        if (list.getChildCount() == 0) Ui.text(list, "Переписок пока нет", 15, Ui.DIM);
        sheet.button("Написать другу", true, this::showFriends);
        sheet.show();
    }

    private void progress() {
        Room r = room();
        if (r == null || !"room".equals(screen)) return;
        JSONObject cur = r.current();
        long dur = cur == null ? 0 : cur.optLong("dur");
        long pos = Math.max(0, Math.min(r.position(), dur));
        bar.set((int) pos, (int) dur);
        time.setText(mmss(pos));
        total.setText("-" + mmss(dur - pos));
        android.media.AudioManager audio = getSystemService(android.media.AudioManager.class);
        loud.set(audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC),
                audio.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC));
    }

    // ---- выбор треков ----

    private interface Load { JSONArray run(Yandex api) throws Exception; }
    private interface Done { void run(JSONArray result); }

    private void chooseSource() {
        Sheet sheet = new Sheet(this, "Добавить в очередь", false);
        LinearLayout list = sheet.list();
        sheet.item(list, IconButton.HEART, null, "Мне нравится", "Ваши любимые треки",
                () -> pickFrom("Мне нравится", Yandex::likedTracks));
        sheet.item(list, IconButton.QUEUE, null, "Мои плейлисты", "Подборки из вашего аккаунта", this::pickPlaylist);
        sheet.item(list, IconButton.SEARCH, null, "Поиск", "Любой трек Яндекс Музыки", this::searchTracks);
        sheet.show();
    }

    private void load(Load what, Done then) {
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

    private TrackSheet trackSheet(String header, TrackSheet.Search search) {
        return new TrackSheet(this, header, search, picked -> {
            if (room() != null) room().add(picked);
        });
    }

    private void pickFrom(String header, Load what) {
        TrackSheet sheet = trackSheet(header, null);
        load(what, sheet::set);
    }

    private void searchTracks() {
        String[] latest = {""};
        TrackSheet[] sheet = new TrackSheet[1];
        sheet[0] = trackSheet("Поиск", q -> {
            latest[0] = q;
            load(api -> api.search(q), found -> {
                if (q.equals(latest[0])) sheet[0].set(found);
            });
        });
    }

    private void pickPlaylist() {
        Sheet sheet = new Sheet(this, "Мои плейлисты", true);
        ScrollView scroll = new ScrollView(this);
        LinearLayout list = Ui.column(this);
        scroll.addView(list);
        sheet.body.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        TextView wait = Ui.text(list, "Загружаем…", 15, Ui.DIM);
        sheet.show();
        load(Yandex::playlists, all -> {
            list.removeView(wait);
            if (all.length() == 0) Ui.text(list, "Плейлистов нет", 15, Ui.DIM);
            for (int i = 0; i < all.length(); i++) {
                JSONObject p = all.optJSONObject(i);
                String title = p.optString("title");
                LinearLayout row = Sheet.row(list, 0, title, title, "Треков: " + p.optInt("count"));
                ImageView art = new ImageView(this);
                art.setScaleType(ImageView.ScaleType.CENTER_CROP);
                ((FrameLayout) row.getChildAt(0)).addView(art, new FrameLayout.LayoutParams(-1, -1));
                Covers.load(p.optString("cover"), 200, art::setImageBitmap);
                row.setOnClickListener(v -> {
                    sheet.close();
                    pickFrom(title, api -> api.playlistTracks(p.optInt("kind")));
                });
                Ui.springy(row);
                Ui.appear(row, i);
            }
        });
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
