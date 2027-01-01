package ru.vmeste.app;

import java.io.File;
import java.nio.file.*;
import java.util.Base64;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.*;
import javafx.animation.*;
import javafx.application.*;
import javafx.embed.swing.SwingFXUtils;
import javafx.geometry.*;
import javafx.scene.*;
import javafx.scene.control.*;
import javafx.scene.image.*;
import javafx.scene.layout.*;
import javafx.scene.shape.Rectangle;
import javafx.scene.web.WebView;
import javafx.stage.Stage;
import javafx.util.Duration;
import org.json.*;

/** Окно «Вместе» для компьютера: меню слева, музыка в центре, друзья справа, плеер снизу. */
public final class App extends Application {
    private static final String LOGIN = "https://oauth.yandex.ru/authorize?response_type=token"
            + "&client_id=23cabbbdc6cd418abb4b39c32c41195d";

    private final ExecutorService io = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "work");
        t.setDaemon(true);
        return t;
    });
    private final Map<String, Image> covers = new LinkedHashMap<>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Image> e) { return size() > 200; }
    };

    private Stage stage;
    private Store store;
    private Session session;
    private boolean demo;

    private final StackPane root = new StackPane();
    private VBox center, friendsBox;
    private final Map<String, Button> nav = new LinkedHashMap<>();
    private String page = "home", chat = "", chatTitle = "";
    private Label status;

    private ImageView barCover;
    private Label barTitle, barArtist, barTime, barTotal;
    private Button play, mic;
    private Slider seek;
    private String drawn = "";

    @Override public void start(Stage primary) throws Exception {
        stage = primary;
        List<String> args = getParameters().getRaw();
        demo = args.contains("--shot");
        String base = System.getenv("APPDATA");
        Path dir = demo ? Files.createTempDirectory("vmeste")
                : base == null ? Paths.get(System.getProperty("user.home"), ".vmeste") : Paths.get(base, "Vmeste");
        store = new Store(dir, new Store.Events() {
            @Override public void changed() { Platform.runLater(App.this::redraw); }
            @Override public void incoming(JSONObject m) { Platform.runLater(() -> received(m)); }
        });
        Scene scene = new Scene(root, 1280, 780);
        scene.getStylesheets().add(getClass().getResource("/style.css").toExternalForm());
        stage.setTitle("Вместе");
        stage.getIcons().add(new Image(getClass().getResourceAsStream("/icon.png")));
        stage.setMinWidth(1100);
        stage.setMinHeight(680);
        stage.setScene(scene);
        stage.setOnCloseRequest(e -> {
            if (session != null && !askSave("r:" + session.room.code, "Остаться")) e.consume();
        });
        stage.show();
        if (demo) {
            shots(new File(args.get(args.indexOf("--shot") + 1)));
            return;
        }
        route();
        checkUpdate();
        Timeline clock = new Timeline(new KeyFrame(Duration.millis(400), e -> progress()));
        clock.setCycleCount(Animation.INDEFINITE);
        clock.play();
    }

    private void checkUpdate() {
        if (PcUpdate.program() == null || PcUpdate.current() == 0) return;
        work(() -> Update.find("pc", "Vmeste-PC.zip", PcUpdate.current()), update -> {
            if (update == null || session != null
                    || !confirm("Вышло обновление", "Обновить программу сейчас? Она перезапустится.")) return;
            if (status != null) status.setText("Скачиваем обновление…");
            work(() -> {
                PcUpdate.prepare(update);
                return null;
            }, x -> Platform.exit(), why -> {
                if (status != null) status.setText("Не получилось обновить: " + why);
            });
        }, why -> { });
    }

    @Override public void stop() {
        if (session != null) session.close();
        Rooms.flush();
        if (!demo) store.goodbye();
        store.stop();
        System.exit(0);
    }

    // ---- экраны ----

    private void route() {
        if (store.get("token").isEmpty()) yandexScreen();
        else if (!store.signedIn()) loginScreen("");
        else {
            store.start();
            mainScreen();
        }
    }

    private void backdrop(Node content) {
        Pane sky = new Pane();
        sky.setMinSize(0, 0);
        javafx.scene.canvas.Canvas forest = Look.forest(1920, 1200);
        sky.getChildren().add(forest);
        // цвета обложки поверх леса
        tint.prefWidthProperty().bind(sky.widthProperty());
        tint.prefHeightProperty().bind(sky.heightProperty());
        sky.getChildren().add(tint);
        Rectangle clip = new Rectangle();
        clip.widthProperty().bind(sky.widthProperty());
        clip.heightProperty().bind(sky.heightProperty());
        sky.setClip(clip);
        root.getChildren().setAll(sky, content);
    }

    private VBox dialogCard(Node... nodes) {
        VBox card = new VBox(12, nodes);
        card.getStyleClass().add("window");
        card.setPadding(new Insets(30));
        card.setMaxSize(440, Region.USE_PREF_SIZE);
        card.setAlignment(Pos.CENTER);
        return card;
    }

    private void yandexScreen() {
        Label info = label("Нужна подписка Яндекс Плюс", "dim");
        info.setWrapText(true);
        Button enter = button("Войти через Яндекс", "primary", null);
        enter.setOnAction(e -> {
            WebView web = new WebView();
            Stage window = new Stage();
            window.setTitle("Вход в Яндекс");
            window.initOwner(stage);
            window.setScene(new Scene(web, 520, 720));
            final boolean[] done = {false};
            web.getEngine().locationProperty().addListener((o, was, url) -> {
                int i = url.indexOf("access_token=");
                String host = java.net.URI.create(url.split("#")[0].split("\\?")[0]).getHost();
                if (done[0] || i < 0 || host == null || !(host.equals("yandex.ru") || host.endsWith(".yandex.ru"))) return;
                done[0] = true;
                String token = url.substring(i + 13).split("&")[0];
                Platform.runLater(window::close);
                info.setText("Проверяем подписку…");
                work(() -> {
                    new Yandex(token).checkAccount();
                    return null;
                }, x -> {
                    store.set("token", token);
                    route();
                }, info::setText);
            });
            web.getEngine().load(LOGIN);
            window.show();
        });
        backdrop(dialogCard(label("Вместе", "h1"), label("Слушайте музыку с друзьями одновременно", "dim"),
                enter, info));
    }

    private static String clean(TextField field) {
        String s = field.getText().trim().toLowerCase(Locale.ROOT);
        return s.startsWith("@") ? s.substring(1) : s;
    }

    private static PasswordField password(String prompt) {
        PasswordField f = new PasswordField();
        f.setPromptText(prompt);
        return f;
    }

    private static Button wide(String text, String style) {
        Button b = button(text, style, null);
        b.setMaxWidth(Double.MAX_VALUE);
        return b;
    }

    private void loginScreen(String prefill) {
        TextField login = field("Почта или ник");
        login.setText(prefill);
        PasswordField pass = password("Пароль");
        Label info = label("Тот же аккаунт работает и на телефоне", "dim");
        info.setWrapText(true);
        Button enter = wide("Войти", "primary"), forgot = wide("Забыли пароль?", ""),
                register = wide("Создать аккаунт", "");
        VBox card = dialogCard(label("Вход", "h1"), login, pass, enter, forgot, register, info);
        enter.setDefaultButton(true);
        enter.setOnAction(e -> {
            String who = clean(login), secret = pass.getText();
            if (who.isEmpty() || secret.isEmpty()) {
                info.setText("Введите почту или ник и пароль");
                return;
            }
            submit(card, info, () -> {
                store.signIn(false, "", who, "", secret);
                return null;
            }, x -> route());
        });
        forgot.setOnAction(e -> {
            String who = clean(login);
            if (who.isEmpty()) {
                info.setText("Введите почту или ник в поле выше и нажмите ещё раз");
                return;
            }
            submit(card, info, () -> Cloud.reset(who), x -> {
                card.setDisable(false);
                info.setText("Если такой аккаунт есть, письмо со ссылкой отправлено. Загляните и в «Спам».");
            });
        });
        register.setOnAction(e -> registerScreen());
        backdrop(card);
    }

    private void registerScreen() {
        TextField email = field("Почта"), nick = field("Ник: латиница, цифры, _"), name = field("Имя");
        PasswordField pass = password("Пароль, от 8 символов");
        Label info = label("На почту придёт ссылка, если забудете пароль", "dim");
        info.setWrapText(true);
        Button create = wide("Зарегистрироваться", "primary"), back = wide("У меня уже есть аккаунт", "");
        VBox card = dialogCard(label("Регистрация", "h1"), email, nick, name, pass, create, back, info);
        create.setDefaultButton(true);
        create.setOnAction(e -> {
            String mail = clean(email), user = clean(nick), title = name.getText().trim(), secret = pass.getText();
            if (!Cloud.validEmail(mail)) info.setText("Проверьте адрес почты");
            else if (!Cloud.validNewName(user)) info.setText("Ник: от 5 до 20 знаков, латиница, цифры и _");
            else if (secret.length() < 8) info.setText("Пароль: не меньше 8 символов");
            else submit(card, info, () -> {
                store.signIn(true, mail, user, title, secret);
                return null;
            }, x -> route());
        });
        back.setOnAction(e -> loginScreen(""));
        backdrop(card);
    }

    private <T> void submit(VBox card, Label info, Callable<T> task, Done<T> ok) {
        card.setDisable(true);
        info.setText("Подождите…");
        work(task, ok, why -> {
            card.setDisable(false);
            info.setText(why);
            Alert a = new Alert(Alert.AlertType.ERROR, why);
            a.initOwner(stage);
            a.setTitle("Не получилось");
            a.setHeaderText(null);
            a.show();
        });
    }

    private void mainScreen() {
        nav.clear();
        VBox menu = new VBox(4);
        menu.getStyleClass().add("glass");
        menu.setPadding(new Insets(14));
        menu.setPrefWidth(220);
        menu.setMinWidth(220);
        Label brand = label("Вместе", "h1");
        brand.setStyle("-fx-text-fill: #5ee6a0;");
        menu.getChildren().addAll(brand, label("@" + store.get("username"), "dim"), gap(10), label("Меню", "h2"));
        menuItem(menu, "home", Look.HOME, "Главная");
        menuItem(menu, "now", Look.PLAY, "Сейчас играет");
        menuItem(menu, "search", Look.SEARCH, "Поиск");
        menuItem(menu, "likes", Look.HEART, "Мне нравится");
        menuItem(menu, "playlists", Look.LIST, "Плейлисты");
        menuItem(menu, "chats", Look.CHAT, "Сообщения");
        menuItem(menu, "room", Look.ROOM, "Комната");
        menuItem(menu, "profile", Look.PERSON, "Профиль");
        Region fill = new Region();
        VBox.setVgrow(fill, Priority.ALWAYS);
        menu.getChildren().addAll(fill, button("Выйти", "", this::logout));

        center = new VBox(12);
        HBox.setHgrow(center, Priority.ALWAYS);
        center.setMinWidth(0);

        friendsBox = new VBox(8);
        VBox right = new VBox(10, label("Друзья", "h2"), button("Найти по нику", "", this::findFriend),
                scroll(friendsBox));
        right.getStyleClass().add("glass");
        right.setPadding(new Insets(14));
        right.setPrefWidth(250);
        right.setMinWidth(250);

        HBox top = new HBox(14, menu, center, right);
        VBox.setVgrow(top, Priority.ALWAYS);
        status = label("", "dim");
        bottomBar = playerBar();
        VBox window = new VBox(10, top, status, bottomBar);
        window.getStyleClass().add("window");
        window.setPadding(new Insets(16));
        StackPane.setMargin(window, new Insets(22));
        backdrop(window);
        drawFriends();
        show(page);
        // чат комнаты, о котором не успели спросить (программа закрылась аварийно)
        Platform.runLater(() -> {
            if (demo || session != null) return;
            for (String conv : store.temporary()) askSave(conv, "Позже");
        });
    }

    /** Спрашивает, хранить ли чат комнаты. false: пользователь выбрал cancel. */
    private boolean askSave(String conv, String cancel) {
        if (!store.temporary().contains(conv)) return true;
        ButtonType save = new ButtonType("Сохранить"), drop = new ButtonType("Не сохранять"),
                stay = new ButtonType(cancel, ButtonBar.ButtonData.CANCEL_CLOSE);
        Alert a = new Alert(Alert.AlertType.CONFIRMATION,
                "Без сохранения переписка этой комнаты удалится.", save, drop, stay);
        a.initOwner(stage);
        a.setTitle("Чат комнаты");
        a.setHeaderText("Сохранить чат комнаты " + conv.substring(2) + "?");
        ButtonType picked = a.showAndWait().orElse(stay);
        if (picked == stay) return false;
        store.keep(conv, picked == save);
        return true;
    }

    private Node playerBar() {
        barCover = new ImageView();
        barCover.setFitWidth(56);
        barCover.setFitHeight(56);
        round(barCover, 56, 56);
        StackPane empty = new StackPane(Look.icon(Look.ROOM, 26));
        empty.setStyle("-fx-background-color: rgba(255,255,255,0.12); -fx-background-radius: 8;");
        empty.setMinSize(56, 56);
        empty.setMaxSize(56, 56);
        StackPane art = new StackPane(empty, barCover);
        art.setStyle("-fx-cursor: hand;");
        art.setOnMouseClicked(e -> show("now"));
        barTitle = label("Ничего не играет", "h2");
        barArtist = label("", "dim");
        VBox names = new VBox(2, barTitle, barArtist);
        names.setAlignment(Pos.CENTER_LEFT);
        names.setPrefWidth(230);
        names.setMinWidth(0);

        play = round(Look.PLAY, "Играть", () -> {
            if (session == null) return;
            if (session.room.playing()) session.room.pause();
            else session.room.play();
        });
        play.getStyleClass().add("big");
        HBox buttons = new HBox(12, round(Look.PREV, "Назад", () -> {
            if (session != null) session.room.prev();
        }), play, round(Look.NEXT, "Дальше", () -> {
            if (session != null) session.room.next();
        }));
        buttons.setAlignment(Pos.CENTER);
        seek = new Slider(0, 1, 0);
        HBox.setHgrow(seek, Priority.ALWAYS);
        seek.valueChangingProperty().addListener((o, was, now) -> {
            if (!now && session != null) session.room.seek((long) seek.getValue());
        });
        seek.setOnMouseReleased(e -> {
            if (session != null) session.room.seek((long) seek.getValue());
        });
        barTime = label("0:00", "dim");
        barTotal = label("0:00", "dim");
        HBox line = new HBox(8, barTime, seek, barTotal);
        line.setAlignment(Pos.CENTER);
        VBox middle = new VBox(4, buttons, line);
        HBox.setHgrow(middle, Priority.ALWAYS);

        mic = round(Look.MIC, "Микрофон (лучше в наушниках)", () -> {
            if (session != null) session.setMic(!session.micOn());
        });
        Slider volume = new Slider(0, 1, 0.8);
        loudness = volume;
        volume.setPrefWidth(110);
        volume.valueProperty().addListener((o, was, now) -> {
            if (session != null) session.volume = now.doubleValue();
        });
        HBox extra = new HBox(10, mic, label("Громкость", "dim"), volume);
        extra.setAlignment(Pos.CENTER_RIGHT);

        HBox bar = new HBox(16, art, names, middle, extra);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.getStyleClass().add("glass");
        bar.setPadding(new Insets(10, 16, 10, 12));
        return bar;
    }

    private void menuItem(VBox menu, String id, String icon, String title) {
        Button b = new Button(title, Look.icon(icon, 18));
        b.getStyleClass().add("nav");
        b.setGraphicTextGap(12);
        b.setMaxWidth(Double.MAX_VALUE);
        b.setOnAction(e -> {
            if (id.equals("chats")) chat = "";
            show(id);
        });
        nav.put(id, b);
        menu.getChildren().add(b);
    }

    private void show(String id) {
        page = id;
        drawn = "";
        nav.forEach((k, b) -> {
            b.getStyleClass().remove("on");
            if (k.equals(id)) b.getStyleClass().add("on");
        });
        center.getChildren().clear();
        // на странице плеера свои кнопки: нижняя полоса не нужна
        bottomBar.setVisible(!id.equals("now"));
        bottomBar.setManaged(!id.equals("now"));
        switch (id) {
            case "now": center.getChildren().add(nowPage(nowSource())); break;
            case "search": searchPage(); break;
            case "likes": tracksPage("Мне нравится", api -> api.likedTracks()); break;
            case "playlists": playlistsPage(); break;
            case "chats": chatsPage(); break;
            case "room": roomPage(); break;
            case "profile": profilePage(); break;
            default: homePage();
        }
    }

    private void homePage() {
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        String hello = hour < 5 ? "Доброй ночи" : hour < 12 ? "Доброе утро" : hour < 18 ? "Добрый день" : "Добрый вечер";
        Label sub = label(session == null ? "Откройте комнату и позовите друзей"
                : "Вы в комнате " + session.room.code, "dim");
        Label big = label("Слушать вместе", "h1");
        big.setStyle("-fx-font-size: 44px;");
        TextField code = field("Код комнаты от друга");
        code.setPrefWidth(220);
        HBox actions = new HBox(10, button("Создать комнату", "primary", () -> join(Crypto.newRoomCode(), true)),
                code, button("Войти", "", () -> {
            String c = code.getText().trim().toUpperCase(Locale.ROOT);
            if (c.length() != 10) status.setText("В коде 10 символов");
            else join(c, false);
        }));
        VBox hero = new VBox(14, big, sub, actions);
        hero.getStyleClass().add("hero");
        hero.setPadding(new Insets(28));
        center.getChildren().addAll(label(hello + ", " + store.get("name"), "h1"), hero);
        roomsPanel();
        VBox queue = new VBox(2);
        VBox box = panel("Очередь", scroll(queue));
        center.getChildren().add(box);
        fillQueue(queue);
    }

    private List<Rooms.Entry> myRooms; // null: ещё не загружены
    private String roomsAccount = "";
    private boolean roomsLoading;

    /** Мои комнаты: войти обратно или удалить. */
    private void roomsPanel() {
        if (demo) return;
        if (myRooms == null) {
            loadRooms();
            return;
        }
        if (myRooms.isEmpty()) return;
        VBox box = new VBox(6);
        for (Rooms.Entry r : myRooms) {
            boolean here = session != null && session.room.code.equals(r.code);
            Label name = label(r.text() + (here ? " · вы здесь" : ""), "");
            HBox line = new HBox(10, name);
            line.setAlignment(Pos.CENTER_LEFT);
            if (!here) {
                line.getChildren().addAll(button("Войти", "primary", () -> join(r.code, true)),
                        button("Удалить", "", () -> deleteRoom(r.code)));
            }
            box.getChildren().add(line);
        }
        VBox panel = new VBox(8, label("Мои комнаты (" + myRooms.size() + " из " + Rooms.LIMIT + ")", "h2"), box);
        panel.getStyleClass().add("glass");
        panel.setPadding(new Insets(14));
        center.getChildren().add(panel);
    }

    private void loadRooms() {
        if (roomsLoading) return;
        roomsLoading = true;
        String token = store.get("token");
        Rooms.writer.execute(() -> {
            List<Rooms.Entry> found = new ArrayList<>();
            String account = "";
            try {
                account = new Yandex(token).accountId();
                found = Rooms.list(store.cloud(), account);
            } catch (Exception ignored) { } // нет связи: попробуем после следующего входа или выхода
            List<Rooms.Entry> result = found;
            String id = account;
            Platform.runLater(() -> {
                roomsLoading = false;
                myRooms = result;
                roomsAccount = id;
                if (page.equals("home") && store.signedIn()) show("home");
            });
        });
    }

    private void deleteRoom(String code) {
        if (!confirm("Комната", "Удалить комнату " + code + "? Очередь этой комнаты пропадёт.")) return;
        String account = roomsAccount;
        Rooms.writer.execute(() -> {
            try {
                Rooms.delete(store.cloud(), account, code);
                Platform.runLater(() -> {
                    myRooms = null;
                    if (page.equals("home")) show("home");
                });
            } catch (Exception e) {
                Platform.runLater(() -> status.setText("Нет связи, комната не удалена"));
            }
        });
    }

    private void roomPage() {
        if (session == null) {
            center.getChildren().addAll(label("Комната", "h1"), label("Вы пока не в комнате", "dim"),
                    button("Создать комнату", "primary", () -> join(Crypto.newRoomCode(), true)));
            return;
        }
        Room r = session.room;
        Button copy = button("Скопировать код " + r.code, "", () -> {
            javafx.scene.input.ClipboardContent c = new javafx.scene.input.ClipboardContent();
            c.putString(r.code);
            javafx.scene.input.Clipboard.getSystemClipboard().setContent(c);
            status.setText("Код скопирован");
        });
        HBox people = new HBox(8);
        for (int i = 0; i < r.members().length(); i++) {
            JSONObject m = r.members().optJSONObject(i);
            boolean talking = r.talking(m.optString("id"));
            Button b = button(m.optString("name") + (talking ? " (говорит)" : ""), talking ? "primary" : "",
                    () -> showProfile(m.optString("uid"), m.optString("name"), ""));
            b.setTooltip(new Tooltip("Открыть профиль"));
            people.getChildren().add(b);
        }
        HBox head = new HBox(12, label("Комната", "h1"), copy, button("Выйти из комнаты", "", () -> leave()));
        head.setAlignment(Pos.CENTER_LEFT);
        roomTyping = label(r.typingText(), "dim");
        center.getChildren().addAll(head, people, roomTyping, conversation("r:" + r.code, null));
    }

    private interface Load { JSONArray run(Yandex api) throws Exception; }

    private void tracksPage(String title, Load load) {
        VBox list = new VBox(2, label("Загружаем…", "dim"));
        center.getChildren().addAll(label(title, "h1"), panel("Треки", scroll(list)));
        String token = store.get("token");
        work(() -> load.run(new Yandex(token)), tracks -> fillTracks(list, tracks),
                why -> list.getChildren().setAll(label(why, "dim")));
    }

    private void searchPage() {
        TextField q = field("Трек или исполнитель, затем Enter");
        VBox list = new VBox(2, label("Введите название", "dim"));
        q.setOnAction(e -> {
            String text = q.getText().trim();
            if (text.isEmpty()) return;
            list.getChildren().setAll(label("Ищем…", "dim"));
            String token = store.get("token");
            work(() -> new Yandex(token).search(text), tracks -> fillTracks(list, tracks),
                    why -> list.getChildren().setAll(label(why, "dim")));
        });
        center.getChildren().addAll(label("Поиск", "h1"), q, panel("Найденное", scroll(list)));
        Platform.runLater(q::requestFocus);
    }

    private void playlistsPage() {
        VBox list = new VBox(2, label("Загружаем…", "dim"));
        center.getChildren().addAll(label("Плейлисты", "h1"), panel("Ваши подборки", scroll(list)));
        String token = store.get("token");
        work(() -> new Yandex(token).playlists(), all -> {
            list.getChildren().clear();
            for (int i = 0; i < all.length(); i++) {
                JSONObject p = all.optJSONObject(i);
                HBox row = row(cover(p.optString("cover"), 52), p.optString("title"), "Треков: " + p.optInt("count"));
                row.setOnMouseClicked(e -> {
                    center.getChildren().clear();
                    tracksPage(p.optString("title"), api -> api.playlistTracks(p.optInt("kind")));
                });
                list.getChildren().add(row);
            }
            if (all.length() == 0) list.getChildren().add(label("Плейлистов нет", "dim"));
        }, why -> list.getChildren().setAll(label(why, "dim")));
    }

    private void fillTracks(VBox list, JSONArray tracks) {
        list.getChildren().clear();
        if (tracks.length() == 0) list.getChildren().add(label("Ничего не нашлось", "dim"));
        for (int i = 0; i < tracks.length(); i++) {
            JSONObject t = tracks.optJSONObject(i);
            Button add = round(Look.PLUS, "В очередь", () -> {
                if (session == null) {
                    status.setText("Сначала создайте комнату или войдите в неё");
                    return;
                }
                session.room.add(new JSONArray().put(t));
                status.setText("Добавлено: " + t.optString("title"));
            });
            HBox row = trackRow(i + 1, t, add);
            row.setOnMouseClicked(e -> {
                if (e.getClickCount() == 2) add.fire();
            });
            list.getChildren().add(row);
        }
    }

    private void fillQueue(VBox list) {
        list.getChildren().clear();
        if (session == null || session.room.queue().length() == 0) {
            list.getChildren().add(label("Пусто. Добавьте треки из поиска или своих плейлистов.", "dim"));
            return;
        }
        Room r = session.room;
        loadLiked();
        for (int i = 0; i < r.queue().length(); i++) {
            JSONObject t = r.queue().optJSONObject(i);
            String qid = t.optString("qid");
            Button remove = button("✕", "round", () -> r.remove(qid));
            HBox row = trackRow(i + 1, t, remove);
            String track = t.optString("id");
            Button like = button("", "round", () -> toggleLike(track));
            javafx.scene.shape.SVGPath starIcon = Look.icon(Look.STAR, 18);
            starIcon.setFill(javafx.scene.paint.Color.web(liked != null && liked.contains(track) ? "#ffd54a" : "#ffffff88"));
            like.setGraphic(starIcon);
            like.setTooltip(new Tooltip("Мне нравится"));
            like.setOnMouseClicked(javafx.event.Event::consume); // нажатие на звезду не включает песню
            row.getChildren().add(0, like);
            if (i == r.index()) row.getStyleClass().add("on");
            row.setUserData(qid);
            row.setOnMouseClicked(e -> {
                if (e.isStillSincePress()) r.jump(qid);
            });
            dragRow(list, row, r);
            list.getChildren().add(row);
        }
    }

    /** Песню в очереди можно зажать мышью и перетащить выше или ниже. */
    private void dragRow(VBox list, HBox row, Room r) {
        double[] press = {0};
        row.setOnMousePressed(e -> press[0] = list.sceneToLocal(e.getSceneX(), e.getSceneY()).getY());
        row.setOnMouseDragged(e -> {
            double y = list.sceneToLocal(e.getSceneX(), e.getSceneY()).getY();
            if (!row.getStyleClass().contains("dragged")) {
                if (Math.abs(y - press[0]) < 6) return;
                dragging = true;
                row.getStyleClass().add("dragged");
                row.setViewOrder(-1);
            }
            row.setTranslateY(y - press[0]);
            scrollNear(list, e.getSceneY());
        });
        row.setOnMouseReleased(e -> {
            if (!row.getStyleClass().remove("dragged")) return;
            double middle = row.getBoundsInParent().getMinY() + row.getHeight() / 2;
            row.setTranslateY(0);
            row.setViewOrder(0);
            int from = list.getChildren().indexOf(row), to = 0;
            for (Node other : list.getChildren()) {
                if (other != row && other.getBoundsInParent().getMinY()
                        + other.getBoundsInParent().getHeight() / 2 < middle) to++;
            }
            dragging = false;
            if (to != from) {
                list.getChildren().remove(row);
                list.getChildren().add(to, row);
                Node next = to + 1 < list.getChildren().size() ? list.getChildren().get(to + 1) : null;
                r.move((String) row.getUserData(), next == null ? "" : (String) next.getUserData());
            }
            redraw();
        });
    }

    private void scrollNear(Node content, double sceneY) {
        Node p = content.getParent();
        while (p != null && !(p instanceof ScrollPane)) p = p.getParent();
        if (p == null) return;
        ScrollPane s = (ScrollPane) p;
        javafx.geometry.Bounds view = s.localToScene(s.getBoundsInLocal());
        if (sceneY < view.getMinY() + 40) s.setVvalue(Math.max(0, s.getVvalue() - 0.02));
        else if (sceneY > view.getMaxY() - 40) s.setVvalue(Math.min(1, s.getVvalue() + 0.02));
    }

    private HBox trackRow(int number, JSONObject t, Button action) {
        Label n = label(String.valueOf(number), "dim");
        n.setMinWidth(26);
        String explicit = t.optBoolean("explicit") ? " (18+)" : "";
        HBox row = row(cover(t.optString("cover"), 44), t.optString("title") + explicit, t.optString("artist"));
        row.getChildren().add(0, n);
        Label album = label(t.has("album") ? t.optString("album") : t.optString("by"), "dim");
        album.setPrefWidth(160);
        album.setMinWidth(0);
        Label length = label(time(t.optLong("dur")), "dim");
        length.setMinWidth(42);
        row.getChildren().addAll(album, length, action);
        return row;
    }

    private void chatsPage() {
        if (!chat.isEmpty()) {
            HBox head = new HBox(12, button("‹ Назад", "", () -> {
                chat = "";
                show("chats");
            }));
            JSONObject friend = friendByConv(chat);
            chatUid = friend == null ? "" : friend.optString("uid");
            chatStatus = label("", "dim");
            chatJoin = button("Попроситься в комнату", "", () -> askJoin(friend));
            chatJoin.setVisible(false);
            head.getChildren().addAll(new VBox(label(chatTitle, "h1"), chatStatus), chatJoin);
            head.setAlignment(Pos.CENTER_LEFT);
            chatPresence();
            center.getChildren().addAll(head, conversation(chat, friendByConv(chat)));
            return;
        }
        VBox list = new VBox(4);
        Map<String, JSONObject> last = new LinkedHashMap<>();
        JSONArray friends = store.list("friends");
        List<String> convs = new ArrayList<>();
        for (int i = 0; i < friends.length(); i++) {
            String conv = conv(friends.optJSONObject(i));
            List<JSONObject> m = store.messages(conv);
            last.put(conv, friends.optJSONObject(i));
            convs.add(conv);
            HBox row = row(avatar(friends.optJSONObject(i)), friends.optJSONObject(i).optString("name"),
                    m.isEmpty() ? "Напишите первым" : Media.preview(m.get(m.size() - 1).optString("text")));
            row.setOnMouseClicked(e -> openChat(conv, last.get(conv).optString("name")));
            list.getChildren().add(row);
        }
        if (convs.isEmpty()) list.getChildren().add(label("Найдите друзей по нику справа", "dim"));
        center.getChildren().addAll(label("Сообщения", "h1"), panel("Переписки", scroll(list)));
    }

    /** Переписка с полем ввода. friend == null означает чат комнаты. */
    private Node conversation(String conv, JSONObject friend) {
        VBox list = new VBox(8);
        list.setPadding(new Insets(6));
        SimpleDateFormat when = new SimpleDateFormat("d MMM HH:mm", new Locale("ru"));
        TextField input = field("Сообщение, затем Enter");
        Button quote = button("", "", null);
        quote.setMaxWidth(Double.MAX_VALUE);
        quote.setAlignment(Pos.CENTER_LEFT);
        quote.setMinWidth(0);
        Runnable showQuote = () -> {
            boolean on = conv.equals(quoteConv) && !quoteText.isEmpty();
            quote.setVisible(on);
            quote.setManaged(on);
            quote.setText(on ? "✕  Ответ для " + quoteWho + ": " + Media.preview(quoteText).replace('\n', ' ') : "");
        };
        quote.setOnAction(e -> {
            quoteText = "";
            showQuote.run();
        });
        showQuote.run();
        List<JSONObject> history = store.messages(conv);
        Reactions.Tally tally = new Reactions.Tally();
        for (JSONObject m : history) {
            tally.add(m.optString("text"), m.optBoolean("mine"), m.optString("sender"), m.optString("name"));
        }
        for (JSONObject m : history) {
            if (m.optString("text").startsWith(Reactions.PREFIX)) continue;
            String id = m.optString("id");
            boolean mine = m.optBoolean("mine");
            String mark = mine && conv.startsWith("d:")
                    ? m.optInt("state") == 2 ? "  ✓✓" : m.optInt("state") == 1 ? "  ✓" : "  отправляется" : "";
            VBox bubble = new VBox(2);
            if (!mine && conv.startsWith("r:")) bubble.getChildren().add(label(m.optString("name"), "dim"));
            String[] parts = Media.split(m.optString("text"));
            if (!parts[1].isEmpty()) {
                Label cited = label(parts[0] + "\n" + parts[1], "dim");
                cited.setStyle("-fx-background-color: rgba(0,0,0,0.3); -fx-background-radius: 10; -fx-padding: 4 10;");
                cited.setWrapText(true);
                bubble.getChildren().add(cited);
            }
            Media media = Media.parse(parts[2]);
            Node content;
            if (media == null) {
                Label text = label(parts[2], "");
                text.setWrapText(true);
                content = text;
            } else {
                content = mediaNode(media);
            }
            bubble.getChildren().addAll(content, label(when.format(new Date(m.optLong("t"))) + mark, "dim"));
            bubble.getStyleClass().add("bubble");
            if (mine) bubble.getStyleClass().add("mine");
            bubble.setMaxWidth(440);
            // повторное нажатие на свою реакцию убирает её
            java.util.function.Consumer<String> react = emoji ->
                    send(conv, friend, Reactions.make(id, emoji.equals(tally.mine(id)) ? "" : emoji));
            Map<String, List<String>> on = tally.on(id);
            if (!on.isEmpty()) {
                HBox chips = new HBox(4);
                for (Map.Entry<String, List<String>> r : on.entrySet()) {
                    int count = r.getValue().size();
                    Button chip = new Button(count > 1 ? String.valueOf(count) : "", emojiView(r.getKey(), 18));
                    chip.setStyle("-fx-background-radius: 14; -fx-padding: 3 8; -fx-cursor: hand; -fx-text-fill: white;"
                            + "-fx-background-color: " + (r.getKey().equals(tally.mine(id))
                            ? "rgba(70,217,200,0.6);" : "rgba(0,0,0,0.4);"));
                    chip.setTooltip(new Tooltip(String.join(", ", r.getValue())));
                    chip.setOnAction(e -> react.accept(r.getKey()));
                    chips.getChildren().add(chip);
                }
                bubble.getChildren().add(chips);
            }
            replyGestures(bubble, react, () -> {
                quoteConv = conv;
                quoteWho = mine ? store.get("name") : m.optString("name");
                quoteText = m.optString("text");
                showQuote.run();
                input.requestFocus();
            });
            HBox line = new HBox(8, bubble);
            if (!mine) {
                String[] from = m.optString("sender").split("\\|", 2);
                String uid = friend != null ? friend.optString("uid") : from.length > 1 ? from[1] : "";
                JSONObject person = new JSONObject();
                try {
                    person.put("name", m.optString("name")).put("uid", uid);
                } catch (JSONException ignored) { }
                Node face = avatar(person);
                face.setStyle("-fx-cursor: hand;");
                face.setOnMouseClicked(e -> showProfile(uid, m.optString("name"), conv));
                line.getChildren().add(0, face);
            }
            line.setAlignment(mine ? Pos.BOTTOM_RIGHT : Pos.BOTTOM_LEFT);
            list.getChildren().add(line);
        }
        ScrollPane scroll = scroll(list);
        // если новых сообщений нет (поставили реакцию), остаёмся там же, где читали
        double at = conv.equals(shownConv) && list.getChildren().size() == shownCount ? shownScroll : 1;
        shownConv = conv;
        shownCount = list.getChildren().size();
        shownScroll = at;
        Platform.runLater(() -> {
            scroll.setVvalue(at);
            scroll.vvalueProperty().addListener((o, was, now) -> {
                if (scroll.getScene() != null) shownScroll = now.doubleValue();
            });
        });
        HBox.setHgrow(input, Priority.ALWAYS);
        // отправляет готовое сообщение: обычный текст или метку файла
        java.util.function.Predicate<String> raw = text -> send(conv, friend, text);
        java.util.function.Predicate<String> deliver = text -> {
            boolean answer = conv.equals(quoteConv) && !quoteText.isEmpty();
            if (!raw.test(answer ? Media.reply(quoteWho, quoteText, text) : text)) return false;
            quoteText = "";
            showQuote.run();
            return true;
        };
        Runnable send = () -> {
            String text = input.getText().trim();
            if (text.isEmpty()) return;
            if (text.length() > 880) text = text.substring(0, 880);
            if (deliver.test(text)) input.clear();
        };
        input.setOnAction(e -> send.run());
        if (friend != null) {
            String uid = friend.optString("uid");
            input.textProperty().addListener((o, was, now) -> {
                // при перерисовке текст возвращается в поле без фокуса: это не набор
                if (!uid.isEmpty() && (input.isFocused() || now.isEmpty())) typed(uid, now);
            });
        } else {
            input.textProperty().addListener((o, was, now) -> {
                if (input.isFocused() || now.isEmpty()) typedInRoom(now);
            });
        }
        ContextMenu stickers = new ContextMenu();
        HBox grid = new HBox(6);
        for (String name : Media.STICKERS) {
            ImageView v = new ImageView(sticker(name));
            v.setFitWidth(56);
            v.setFitHeight(56);
            v.setStyle("-fx-cursor: hand;");
            v.setOnMouseClicked(e -> {
                stickers.hide();
                deliver.test(Media.sticker(name));
            });
            grid.getChildren().add(v);
        }
        CustomMenuItem all = new CustomMenuItem(grid, false);
        stickers.getItems().add(all);
        Button sticker = button("Стикеры", "", null);
        sticker.setOnAction(e -> stickers.show(sticker, javafx.geometry.Side.TOP, 0, 0));
        HBox line = new HBox(8, button("Фото", "", () -> sendFile(false, deliver::test)),
                button("Видео", "", () -> sendFile(true, deliver::test)), sticker, input,
                button("Отправить", "primary", send));
        VBox box = new VBox(8, scroll, quote, line);
        box.getStyleClass().add("glass");
        box.setPadding(new Insets(12));
        VBox.setVgrow(box, Priority.ALWAYS);
        return box;
    }

    private boolean send(String conv, JSONObject friend, String text) {
        if (friend == null) {
            if (session == null || !conv.equals("r:" + session.room.code)) {
                status.setText("Вы уже не в этой комнате");
                return false;
            }
            session.room.say(text);
            return true;
        }
        try {
            store.write(friend, text);
            return true;
        } catch (Exception e) {
            status.setText("Не отправилось");
            return false;
        }
    }

    private ImageView emojiView(String emoji, int size) {
        int i = Arrays.asList(Reactions.EMOJI).indexOf(emoji);
        ImageView v = new ImageView(new Image(getClass().getResourceAsStream("/reactions/" + i + ".png")));
        v.setFitWidth(size);
        v.setFitHeight(size);
        return v;
    }

    // ---- комната ----

    private void join(String code, boolean host) {
        if (!leave()) return;
        status.setText("Подключаемся…");
        work(() -> {
            Social me = store.me();
            return new Session(host, code, store.get("name"), me.id, me.pub, store.get("uid"), store.get("token"),
                    store, () -> Platform.runLater(this::redraw), why -> Platform.runLater(() -> status.setText(why)));
        }, s -> {
            if (session != null) session.close();
            session = s;
            store.inRoom = true;
            myRooms = null;
            status.setText("");
            show("home");
        }, why -> status.setText("Не получилось: " + why));
    }

    /** false, если пользователь передумал выходить. */
    private boolean leave() {
        if (session == null) return true;
        if (!askSave("r:" + session.room.code, "Остаться")) return false;
        session.close();
        session = null;
        store.inRoom = false;
        myRooms = null;
        show("home");
        progress();
        return true;
    }

    /** Перерисовывает только то, что могло измениться, не теряя набранный текст. */
    private void redraw() {
        if (center == null || !store.signedIn() || dragging) return;
        drawFriends();
        progress();
        StringBuilder key = new StringBuilder(page + chat);
        key.append(liked == null ? -1 : likedChanges).append('|');
        if (session != null) {
            key.append(session.room.queue()).append(session.room.index()).append(session.room.members());
            for (int i = 0; i < session.room.members().length(); i++) {
                key.append(session.room.talking(session.room.members().optJSONObject(i).optString("id")));
            }
            key.append(store.messages("r:" + session.room.code).size());
        }
        for (JSONObject m : store.messages(chat)) key.append(m.optInt("state"));
        if (key.toString().equals(drawn)) return;
        drawn = key.toString();
        if (page.equals("home") || page.equals("room") || page.equals("chats")) {
            TextField typing = stage.getScene().getFocusOwner() instanceof TextField
                    ? (TextField) stage.getScene().getFocusOwner() : null;
            String text = typing == null ? "" : typing.getText(), prompt = typing == null ? "" : typing.getPromptText();
            center.getChildren().clear();
            if (page.equals("home")) homePage();
            else if (page.equals("room")) roomPage();
            else chatsPage();
            if (typing != null) restore(center, prompt, text);
        }
    }

    private void restore(javafx.scene.Parent parent, String prompt, String text) {
        for (Node n : parent.getChildrenUnmodifiable()) {
            if (n instanceof TextField && prompt.equals(((TextField) n).getPromptText())) {
                TextField f = (TextField) n;
                f.setText(text);
                Platform.runLater(() -> {
                    f.requestFocus();
                    f.positionCaret(text.length());
                });
            } else if (n instanceof javafx.scene.Parent) {
                restore((javafx.scene.Parent) n, prompt, text);
            }
        }
    }

    private String barQid = null;

    private Label chatStatus, roomTyping;
    private Button chatJoin;
    private String chatUid = "";
    private long typingSent;

    /** Подпись «в сети / печатает» под именем в открытой переписке. */
    private void chatPresence() {
        if (chatStatus == null || chatUid.isEmpty()) return;
        Presence.State s = Presence.of(chatUid);
        chatStatus.setText(Presence.isTyping(chatUid) ? "печатает…" : s.text());
        chatJoin.setVisible(s.room);
    }

    private void typed(String uid, String text) {
        long now = System.currentTimeMillis();
        if (text.trim().isEmpty()) {
            if (typingSent != 0) store.typing(uid, false);
            typingSent = 0;
        } else if (now - typingSent > 3000) {
            typingSent = now;
            store.typing(uid, true);
        }
    }

    private long roomTypingSent;

    private void typedInRoom(String text) {
        if (session == null) return;
        long now = System.currentTimeMillis();
        if (text.trim().isEmpty()) {
            if (roomTypingSent != 0) session.room.typing(false);
            roomTypingSent = 0;
        } else if (now - roomTypingSent > 3000) {
            roomTypingSent = now;
            session.room.typing(true);
        }
    }

    private final Map<String, Long> joinAsked = new HashMap<>(); // к кому попросился и когда

    private void askJoin(JSONObject friend) {
        joinAsked.put(friend.optString("pub"), System.currentTimeMillis());
        work(() -> {
            store.send(friend, "join", "");
            return null;
        }, x -> status.setText("Запрос отправлен. Ждём ответа"), why -> status.setText(why));
    }

    private void progress() {
        chatPresence();
        if (roomTyping != null && session != null) roomTyping.setText(session.room.typingText());
        recolor();
        if (seek == null) return;
        Room r = session == null ? null : session.room;
        JSONObject cur = r == null ? null : r.current();
        String qid = cur == null ? "" : cur.optString("qid");
        if (!qid.equals(barQid)) {
            barQid = qid;
            barTitle.setText(cur == null ? "Ничего не играет" : cur.optString("title"));
            barArtist.setText(cur == null ? "" : cur.optString("artist"));
            barCover.setImage(cur == null ? null : image(cur.optString("cover")));
        }
        ((javafx.scene.shape.SVGPath) play.getGraphic()).setContent(r != null && r.playing() ? Look.PAUSE : Look.PLAY);
        mic.getStyleClass().remove("primary");
        if (session != null && session.micOn()) mic.getStyleClass().add("primary");
        long dur = cur == null ? 0 : cur.optLong("dur");
        long pos = cur == null ? 0 : Math.max(0, Math.min(r.position(), dur));
        seek.setMax(Math.max(1, dur));
        if (!seek.isValueChanging() && !seek.isPressed()) seek.setValue(pos);
        barTime.setText(time(pos));
        barTotal.setText(time(dur));
    }

    // ---- сейчас играет ----

    private Node nowPage(NowPane.Source source) {
        NowPane pane = new NowPane(source);
        VBox.setVgrow(pane, Priority.ALWAYS);
        return pane;
    }

    private JSONObject current() {
        return session == null ? null : session.room.current();
    }

    private NowPane.Source nowSource() {
        loadLiked();
        return new NowPane.Source() {
            public JSONObject track() { return current(); }
            public long position() { return session == null ? 0 : session.room.position(); }
            public boolean playing() { return session != null && session.room.playing(); }
            public void toggle() {
                if (session == null) return;
                if (session.room.playing()) session.room.pause();
                else session.room.play();
            }
            public void next() { if (session != null) session.room.next(); }
            public void prev() { if (session != null) session.room.prev(); }
            public void seek(long to) { if (session != null) session.room.seek(to); }
            public double volume() { return loudness.getValue(); }
            public void volume(double v) { loudness.setValue(v); }
            public boolean liked(String id) { return liked != null && liked.contains(id); }
            public void like(String id) { toggleLike(id); }
            public Image cover(String uri) { return image(uri); }
            public Lyrics lyrics(JSONObject t) throws Exception {
                return Lyrics.fetch(t.optString("title"), t.optString("artist"), t.optLong("dur"));
            }
        };
    }

    private void loadLiked() {
        if (likedAsked || demo) return;
        likedAsked = true;
        String token = store.get("token");
        work(() -> new Yandex(token).likedIds(), ids -> {
            liked = ids;
            redraw();
        }, why -> likedAsked = false);
    }

    private void toggleLike(String id) {
        if (liked == null) {
            status.setText("Пока не получается, попробуйте чуть позже");
            return;
        }
        boolean on = !liked.contains(id);
        if (on) liked.add(id);
        else liked.remove(id);
        likedChanges++;
        redraw();
        String token = store.get("token");
        work(() -> {
            new Yandex(token).setLiked(id, on);
            return null;
        }, x -> status.setText(on ? "Добавлено в «Мне нравится»" : "Убрано из «Мне нравится»"), why -> {
            if (on) liked.remove(id);
            else liked.add(id);
            likedChanges++;
            redraw();
            status.setText("Яндекс Музыка не приняла отметку");
        });
    }

    /** Фон под цвета обложки играющей песни. */
    private void recolor() {
        JSONObject t = current();
        String uri = t == null ? "" : t.optString("cover");
        if (uri.equals(tintOf)) return;
        Image image = uri.isEmpty() ? null : image(uri);
        if (image != null && image.getProgress() < 1) return; // ещё грузится: в следующий раз
        tintOf = uri;
        paintTint(image);
    }

    private void paintTint(Image image) {
        if (image == null || image.getPixelReader() == null) {
            tint.setStyle("");
            return;
        }
        int[] pixels = new int[256];
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                pixels[y * 16 + x] = image.getPixelReader()
                        .getArgb((int) (x * image.getWidth() / 16), (int) (y * image.getHeight() / 16));
            }
        }
        int[] c = Palette.of(pixels, 16, 16);
        String top = String.format("#%06x", c[0] & 0xffffff), low = String.format("#%06x", c[1] & 0xffffff);
        tint.setStyle("-fx-background-color: linear-gradient(to bottom right, " + top + " 0%, #0c0c0e 55%, "
                + low + " 100%);");
        FadeTransition fade = new FadeTransition(Duration.millis(900), tint);
        fade.setFromValue(0.2);
        fade.setToValue(0.92);
        fade.play();
    }

    // ---- друзья ----

    private static String conv(JSONObject friend) {
        try {
            return "d:" + Social.idOf(friend.optString("pub"));
        } catch (Exception e) {
            return "d:?";
        }
    }

    private JSONObject friendByConv(String conv) {
        JSONArray friends = store.list("friends");
        for (int i = 0; i < friends.length(); i++) {
            if (conv(friends.optJSONObject(i)).equals(conv)) return friends.optJSONObject(i);
        }
        return new JSONObject();
    }

    private void openChat(String conv, String title) {
        chat = conv;
        chatTitle = title;
        show("chats");
    }

    private void drawFriends() {
        friendsBox.getChildren().clear();
        JSONArray friends = store.list("friends");
        if (friends.length() == 0) friendsBox.getChildren().add(label("Пока никого", "dim"));
        for (int i = 0; i < friends.length(); i++) {
            JSONObject f = friends.optJSONObject(i);
            Presence.State state = Presence.of(f.optString("uid"));
            VBox names = new VBox(label(f.optString("name"), ""), label("@" + f.optString("username"), "dim"));
            if (!state.text().isEmpty()) {
                Label online = label((state.online ? "● " : "") + state.text(), "dim");
                online.setWrapText(true);
                if (state.online) online.setStyle("-fx-text-fill: #5ee6a0;");
                names.getChildren().add(online);
            }
            HBox.setHgrow(names, Priority.ALWAYS);
            HBox row = new HBox(10, avatar(f), names);
            row.setAlignment(Pos.CENTER_LEFT);
            row.getStyleClass().add("friend");
            row.setOnMouseClicked(e -> friendMenu(f).show(row, e.getScreenX(), e.getScreenY()));
            friendsBox.getChildren().add(row);
        }
    }

    private ContextMenu friendMenu(JSONObject f) {
        MenuItem profile = new MenuItem("Профиль");
        profile.setOnAction(e -> showProfile(f.optString("uid"), f.optString("name"), ""));
        MenuItem write = new MenuItem("Написать"), invite = new MenuItem("Пригласить в комнату"),
                remove = new MenuItem("Удалить из друзей");
        write.setOnAction(e -> openChat(conv(f), f.optString("name")));
        invite.setDisable(session == null);
        invite.setOnAction(e -> {
            String code = session.room.code, from = store.get("name");
            work(() -> {
                store.send(f, "invite", code);
                Push.invite(f.optString("push"), from);
                return null;
            }, x -> status.setText("Приглашение отправлено"), why -> status.setText(why));
        });
        remove.setOnAction(e -> {
            store.forget(f.optString("pub"));
            drawFriends();
        });
        ContextMenu menu = new ContextMenu(profile, write, invite, remove);
        if (Presence.of(f.optString("uid")).room) {
            MenuItem ask = new MenuItem("Попроситься в комнату");
            ask.setOnAction(e -> askJoin(f));
            menu.getItems().add(2, ask);
        }
        return menu;
    }

    private void findFriend() {
        TextInputDialog d = new TextInputDialog();
        d.initOwner(stage);
        d.setTitle("Найти друга");
        d.setHeaderText(null);
        d.setContentText("Ник:");
        d.showAndWait().ifPresent(text -> {
            String q = text.trim().toLowerCase(Locale.ROOT).replace("@", "");
            work(() -> store.cloud().find(q), found -> {
                if (found == null) status.setText("Такого ника нет");
                else askFriend(found);
            }, why -> status.setText(why));
        });
    }

    private boolean confirm(String title, String text) {
        Alert a = new Alert(Alert.AlertType.CONFIRMATION, text, ButtonType.YES, ButtonType.NO);
        a.initOwner(stage);
        a.setTitle(title);
        a.setHeaderText(null);
        return a.showAndWait().orElse(ButtonType.NO) == ButtonType.YES;
    }

    private void askFriend(JSONObject person) {
        String pub = person.optString("pub"), name = person.optString("name");
        if (pub.isEmpty() || pub.equals(store.get("pub")) || person.optString("uid").isEmpty()) return;
        if (Store.indexOf(store.list("friends"), pub) >= 0) {
            status.setText(name + " уже у вас в друзьях");
            return;
        }
        if (!confirm(name, "Отправить заявку в друзья?")) return;
        work(() -> {
            store.send(person, "friend", "");
            return null;
        }, x -> {
            store.remember("asked", person);
            status.setText("Заявка отправлена");
        }, why -> status.setText(why));
    }

    private void received(JSONObject m) {
        if (center == null) return;
        String type = m.optString("type"), name = m.optString("name"), pub = m.optString("pub");
        if (type.equals("friend") && confirm(name, name + " (@" + m.optString("username") + ") хочет дружить. Принять?")) {
            store.remember("friends", m);
            work(() -> {
                store.send(m, "accept", "");
                return null;
            }, x -> drawFriends(), why -> status.setText(why));
        } else if (type.equals("join") && Store.indexOf(store.list("friends"), pub) >= 0
                && System.currentTimeMillis() - m.optLong("t") < 5 * 60 * 1000L) {
            if (session == null) {
                status.setText(name + " просится в комнату, но вы уже не в ней");
            } else {
                ButtonType yes = new ButtonType("Принять", ButtonBar.ButtonData.OK_DONE);
                ButtonType no = new ButtonType("Отклонить", ButtonBar.ButtonData.CANCEL_CLOSE);
                Alert a = new Alert(Alert.AlertType.CONFIRMATION, name + " просится к вам в комнату", yes, no);
                a.initOwner(stage);
                a.setTitle(name);
                a.setHeaderText(null);
                boolean take = a.showAndWait().orElse(no) == yes && session != null;
                String code = take ? session.room.code : "";
                work(() -> {
                    store.send(m, take ? "invite" : "declined", code);
                    return null;
                }, x -> status.setText(take ? "Приняли: " + name : "Отклонили: " + name), why -> status.setText(why));
            }
        } else if (type.equals("accept")) {
            status.setText(name + " теперь у вас в друзьях");
        } else if (type.equals("declined") && waitingFor(pub)) {
            joinAsked.remove(pub);
            status.setText(name + " отклонил(а) ваш запрос");
            Alert a = new Alert(Alert.AlertType.INFORMATION, name + " отклонил(а) ваш запрос в комнату", ButtonType.OK);
            a.initOwner(stage);
            a.setTitle(name);
            a.setHeaderText(null);
            a.show();
        } else if (type.equals("invite") && Store.indexOf(store.list("friends"), pub) >= 0 && waitingFor(pub)) {
            joinAsked.remove(pub);
            join(m.optString("code"), false);
        } else if (type.equals("invite") && Store.indexOf(store.list("friends"), pub) >= 0
                && System.currentTimeMillis() - m.optLong("t") < 3 * 60 * 60 * 1000L
                && confirm(name, name + " приглашает слушать вместе. Войти?")) {
            join(m.optString("code"), false);
        } else if (type.equals("dm") && !Reactions.removal(m.optString("text"))) {
            status.setText("Новое сообщение от " + name);
            java.awt.Toolkit.getDefaultToolkit().beep();
        }
    }

    private boolean waitingFor(String pub) {
        return System.currentTimeMillis() - joinAsked.getOrDefault(pub, 0L) < 10 * 60 * 1000L;
    }

    private void logout() {
        if (!confirm("Выход", "Выйти из аккаунта? Чаты вернутся после входа.")) return;
        if (!leave()) return;
        myRooms = null;
        store.goodbye();
        store.signOut();
        store.set("token", "");
        java.net.CookieHandler.setDefault(new java.net.CookieManager());
        center = null;
        seek = null;
        page = "home";
        chat = "";
        route();
    }

    // ---- мелочи ----

    private interface Done<T> { void accept(T value); }

    private <T> void work(Callable<T> task, Done<T> ok, Done<String> failed) {
        io.execute(() -> {
            try {
                T value = task.call();
                Platform.runLater(() -> ok.accept(value));
            } catch (Throwable e) {
                String why = e instanceof java.io.IOException && !(e instanceof Cloud.Failure)
                        ? "Нет связи. Проверьте интернет или включите VPN" : String.valueOf(e.getMessage());
                Platform.runLater(() -> failed.accept(why));
            }
        });
    }

    private static Label label(String text, String style) {
        Label l = new Label(text);
        if (!style.isEmpty()) l.getStyleClass().add(style);
        return l;
    }

    private static Button button(String text, String style, Runnable click) {
        Button b = new Button(text);
        for (String s : style.split(" ")) if (!s.isEmpty()) b.getStyleClass().add(s);
        b.setMinWidth(Region.USE_PREF_SIZE);
        if (click != null) b.setOnAction(e -> click.run());
        return b;
    }

    private static Button round(String icon, String hint, Runnable click) {
        Button b = new Button();
        b.setGraphic(Look.icon(icon, 16));
        b.setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
        b.getStyleClass().add("round");
        b.setTooltip(new Tooltip(hint));
        b.setOnAction(e -> click.run());
        return b;
    }

    private static TextField field(String prompt) {
        TextField f = new TextField();
        f.setPromptText(prompt);
        return f;
    }

    private static Region gap(double h) {
        Region r = new Region();
        r.setMinHeight(h);
        return r;
    }

    private static ScrollPane scroll(Node content) {
        ScrollPane s = new ScrollPane(content);
        s.setFitToWidth(true);
        s.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        VBox.setVgrow(s, Priority.ALWAYS);
        return s;
    }

    private static VBox panel(String title, Node content) {
        VBox v = new VBox(8, label(title, "h2"), content);
        v.getStyleClass().add("glass");
        v.setPadding(new Insets(14));
        VBox.setVgrow(v, Priority.ALWAYS);
        return v;
    }

    private static HBox row(Node art, String title, String sub) {
        Label a = label(title, ""), b = label(sub, "dim");
        a.setStyle("-fx-font-weight: bold;");
        VBox names = new VBox(1, a, b);
        names.setMinWidth(0);
        names.setPrefWidth(120);
        HBox.setHgrow(names, Priority.ALWAYS);
        HBox row = new HBox(12, art, names);
        row.setAlignment(Pos.CENTER_LEFT);
        row.getStyleClass().add("row");
        return row;
    }

    private static void round(Node n, double w, double h) {
        Rectangle clip = new Rectangle(w, h);
        clip.setArcWidth(16);
        clip.setArcHeight(16);
        n.setClip(clip);
    }

    private Image image(String uri) {
        // обложки берём только с серверов Яндекса
        String path = Yandex.coverPath(uri);
        if (path.isEmpty()) return null;
        return covers.computeIfAbsent(path, u -> new Image("https://" + u.replace("%%", "200x200"), true));
    }

    private Node cover(String uri, double size) {
        StackPane p = new StackPane(Look.icon(Look.ROOM, size / 2));
        p.setStyle("-fx-background-color: #2c6b52; -fx-background-radius: 8;");
        p.setMinSize(size, size);
        p.setMaxSize(size, size);
        Image image = image(uri);
        if (image != null) {
            ImageView v = new ImageView(image);
            v.setFitWidth(size);
            v.setFitHeight(size);
            p.getChildren().add(v);
        }
        round(p, size, size);
        return p;
    }

    private final Map<String, javafx.beans.property.ObjectProperty<Image>> avatars = new HashMap<>();

    private Node avatar(JSONObject person) {
        String name = person.optString("name"), uid = person.optString("uid");
        Label letter = new Label(name.isEmpty() ? "?" : name.substring(0, 1).toUpperCase());
        letter.setStyle("-fx-background-color: #2c8a62; -fx-background-radius: 30; -fx-font-weight: bold;");
        letter.setAlignment(Pos.CENTER);
        letter.setMinSize(38, 38);
        ImageView picture = new ImageView();
        picture.setFitWidth(38);
        picture.setFitHeight(38);
        picture.setClip(new javafx.scene.shape.Circle(19, 19, 19));
        javafx.beans.property.ObjectProperty<Image> face = avatars.get(uid);
        if (face == null) {
            face = new javafx.beans.property.SimpleObjectProperty<>();
            if (!demo && !uid.isEmpty()) {
                avatars.put(uid, face);
                javafx.beans.property.ObjectProperty<Image> target = face;
                work(() -> store.cloud().object("profiles/" + uid),
                        p -> target.set(p == null ? null : decode(p.optString("avatar"))),
                        why -> avatars.remove(uid));
            }
        }
        picture.imageProperty().bind(face);
        StackPane box = new StackPane(letter, picture);
        box.setMinSize(38, 38);
        box.setMaxSize(38, 38);
        return box;
    }

    private void showProfile(String uid, String name, String currentConv) {
        if (uid.isEmpty()) {
            status.setText("Это старое сообщение, профиль недоступен");
            return;
        }
        work(() -> {
            JSONObject found = store.cloud().object("profiles/" + uid);
            if (found != null) Presence.refresh(store.cloud(), Collections.singletonList(uid));
            return found;
        }, p -> {
            if (p == null) {
                status.setText("Профиль не найден");
                return;
            }
            try {
                p.put("uid", uid);
            } catch (JSONException ignored) { }
            ImageView view = new ImageView(decode(p.optString("avatar")));
            view.setFitWidth(120);
            view.setFitHeight(120);
            view.setClip(new javafx.scene.shape.Circle(60, 60, 60));
            StackPane frame = new StackPane(Look.icon(Look.PERSON, 52), view);
            frame.setStyle("-fx-background-color: #2c6b52; -fx-background-radius: 60;");
            frame.setMinSize(120, 120);
            frame.setMaxSize(120, 120);
            Label about = label(p.optString("about"), "dim");
            about.setWrapText(true);
            VBox box = new VBox(8, frame, label(p.optString("name"), "h2"), label("@" + p.optString("username"), "dim"),
                    label(Presence.of(uid).text(), "dim"), about);
            box.setAlignment(Pos.CENTER);
            box.setPrefWidth(320);

            Dialog<ButtonType> dialog = new Dialog<>();
            dialog.initOwner(stage);
            dialog.setTitle("Профиль");
            dialog.getDialogPane().getStylesheets().add(getClass().getResource("/style.css").toExternalForm());
            dialog.getDialogPane().setContent(box);
            String pub = p.optString("pub");
            boolean me = uid.equals(store.get("uid"));
            boolean friend = Store.indexOf(store.list("friends"), pub) >= 0;
            ButtonType add = new ButtonType("Добавить в друзья"), write = new ButtonType("Написать");
            if (!me && !friend) dialog.getDialogPane().getButtonTypes().add(add);
            if (friend && !conv(p).equals(currentConv)) dialog.getDialogPane().getButtonTypes().add(write);
            dialog.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);
            ButtonType picked = dialog.showAndWait().orElse(ButtonType.CLOSE);
            if (picked == add) askFriend(p);
            else if (picked == write) openChat(conv(p), p.optString("name"));
        }, why -> status.setText(why));
    }

    // ---- ответ на сообщение ----

    private boolean dragging;
    private Node bottomBar;
    private Slider loudness;
    private final Region tint = new Region();
    private String tintOf = "";
    private Set<String> liked;
    private boolean likedAsked;
    private int likedChanges;
    private String shownConv = "";
    private int shownCount;
    private double shownScroll = 1;
    private String quoteConv = "", quoteWho = "", quoteText = "";

    /** Сдвиг пузыря мышью влево отвечает; по правой кнопке реакции и «Ответить». */
    private void replyGestures(Node bubble, java.util.function.Consumer<String> react, Runnable reply) {
        double[] from = {0};
        bubble.setOnMousePressed(e -> from[0] = e.getSceneX());
        bubble.setOnMouseDragged(e -> bubble.setTranslateX(Math.max(-90, Math.min(0, e.getSceneX() - from[0]))));
        bubble.setOnMouseReleased(e -> {
            boolean far = bubble.getTranslateX() < -56;
            bubble.setTranslateX(0);
            if (far) reply.run();
        });
        MenuItem item = new MenuItem("Ответить");
        item.setOnAction(e -> reply.run());
        HBox emojis = new HBox(8);
        ContextMenu menu = new ContextMenu(new CustomMenuItem(emojis, false), item);
        for (String emoji : Reactions.EMOJI) {
            ImageView v = emojiView(emoji, 28);
            v.setStyle("-fx-cursor: hand;");
            v.setOnMouseClicked(e -> {
                menu.hide();
                react.accept(emoji);
            });
            emojis.getChildren().add(v);
        }
        bubble.setOnContextMenuRequested(e -> menu.show(bubble, e.getScreenX(), e.getScreenY()));
    }

    private static Image decode(String base64) {
        if (base64.isEmpty()) return null;
        try {
            return new Image(new java.io.ByteArrayInputStream(Base64.getDecoder().decode(base64)));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** JPEG не больше side точек; square обрезает до квадрата. */
    private static byte[] jpeg(File file, int side, boolean square) throws Exception {
        java.awt.image.BufferedImage in = javax.imageio.ImageIO.read(file);
        if (in == null) throw new Exception("Не получилось открыть картинку (подойдут JPG и PNG)");
        if (square) {
            int edge = Math.min(in.getWidth(), in.getHeight());
            in = in.getSubimage((in.getWidth() - edge) / 2, (in.getHeight() - edge) / 2, edge, edge);
        }
        double scale = Math.min(1, side / (double) Math.max(in.getWidth(), in.getHeight()));
        int w = Math.max(1, (int) (in.getWidth() * scale)), h = Math.max(1, (int) (in.getHeight() * scale));
        java.awt.image.BufferedImage out = new java.awt.image.BufferedImage(w, h,
                java.awt.image.BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D g = out.createGraphics();
        g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,
                java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(in, 0, 0, w, h, java.awt.Color.WHITE, null);
        g.dispose();
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(out, "jpg", bytes);
        return bytes.toByteArray();
    }

    private File choose(String title, String... patterns) {
        javafx.stage.FileChooser chooser = new javafx.stage.FileChooser();
        chooser.setTitle(title);
        chooser.getExtensionFilters().add(new javafx.stage.FileChooser.ExtensionFilter(title, patterns));
        return chooser.showOpenDialog(stage);
    }

    // ---- профиль ----

    private void profilePage() {
        VBox box = new VBox(10, label("Загружаем…", "dim"));
        box.getStyleClass().add("glass");
        box.setPadding(new Insets(20));
        box.setMaxWidth(440);
        center.getChildren().addAll(label("Профиль", "h1"), box);
        work(() -> store.cloud().object("profiles/" + store.cloud().uid), p -> {
            if (p == null) {
                box.getChildren().setAll(label("Профиль не найден", "dim"));
                return;
            }
            String[] picture = {p.optString("avatar")};
            ImageView view = new ImageView(decode(picture[0]));
            view.setFitWidth(110);
            view.setFitHeight(110);
            view.setClip(new javafx.scene.shape.Circle(55, 55, 55));
            StackPane frame = new StackPane(Look.icon(Look.PERSON, 48), view);
            frame.setStyle("-fx-background-color: #2c6b52; -fx-background-radius: 60;");
            frame.setMaxSize(110, 110);
            frame.setMinSize(110, 110);
            TextField name = field("Имя"), nick = field("Юзернейм"), about = field("О себе");
            name.setText(p.optString("name"));
            nick.setText(p.optString("username"));
            about.setText(p.optString("about"));
            Button pick = button("Выбрать аватарку", "", () -> {
                File file = choose("Картинки", "*.jpg", "*.jpeg", "*.png");
                if (file == null) return;
                work(() -> Base64.getEncoder().encodeToString(jpeg(file, 160, true)), data -> {
                    picture[0] = data;
                    view.setImage(decode(data));
                    status.setText("Нажмите «Сохранить»");
                }, why -> status.setText(why));
            });
            Button clear = button("Убрать", "", () -> {
                picture[0] = "";
                view.setImage(null);
            });
            Button save = button("Сохранить", "primary", null);
            save.setOnAction(e -> {
                String title = name.getText().trim(), bio = about.getText().trim(), photo = picture[0];
                String user = nick.getText().trim().toLowerCase(Locale.ROOT).replace("@", "");
                if (title.length() > 24) title = title.substring(0, 24);
                if (bio.length() > 140) bio = bio.substring(0, 140);
                String t = title, b = bio;
                save.setDisable(true);
                work(() -> store.cloud().updateProfile(t, user, b, photo), done -> {
                    store.set("username", done.optString("username"));
                    store.set("name", done.optString("name"));
                    mainScreen();
                    status.setText("Профиль сохранён");
                }, why -> {
                    save.setDisable(false);
                    status.setText(why);
                });
            });
            box.getChildren().setAll(frame, new HBox(8, pick, clear), label("Имя", "dim"), name,
                    label("Юзернейм: по нему вас находят", "dim"), nick, label("О себе", "dim"), about, save);
        }, why -> box.getChildren().setAll(label(why, "dim")));
    }

    // ---- стикеры, фото, видео ----

    private final Map<String, Image> photos = new LinkedHashMap<>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Image> e) { return size() > 60; }
    };

    private Image sticker(String name) {
        return new Image(getClass().getResourceAsStream("/stickers/" + name + ".png"));
    }

    /** Скачанные и расшифрованные файлы лежат во временной папке. */
    private File fetch(Media m) throws Exception {
        File file = new File(System.getProperty("java.io.tmpdir"), "vmeste-" + m.id + (m.kind == 'v' ? ".mp4" : ".jpg"));
        if (file.exists()) return file;
        File part = File.createTempFile("vmeste", ".part");
        Files.write(part.toPath(), m.download(store.cloud()));
        Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        return file;
    }

    private Node mediaNode(Media m) {
        if (m.kind == 'v') return button("Смотреть видео", "", () -> {
            status.setText("Загружаем видео…");
            work(() -> fetch(m), file -> {
                status.setText("");
                watch(file);
            }, why -> status.setText("Видео не загрузилось: " + why));
        });
        ImageView view = new ImageView();
        view.setPreserveRatio(true);
        if (m.kind == 's') {
            view.setFitWidth(128);
            view.setImage(sticker(m.id));
            return view;
        }
        view.setFitWidth(300);
        view.setFitHeight(300);
        view.setImage(photos.get(m.id));
        if (view.getImage() == null) {
            work(() -> new Image(fetch(m).toURI().toString()), image -> {
                photos.put(m.id, image);
                view.setImage(image);
            }, why -> status.setText("Фото не загрузилось: " + why));
        }
        view.setOnMouseClicked(e -> {
            if (view.getImage() == null || !e.isStillSincePress()) return;
            ImageView full = new ImageView(view.getImage());
            full.setPreserveRatio(true);
            StackPane pane = new StackPane(full);
            pane.setStyle("-fx-background-color: black;");
            full.fitWidthProperty().bind(pane.widthProperty());
            full.fitHeightProperty().bind(pane.heightProperty());
            Stage window = new Stage();
            window.setTitle("Фото");
            window.setScene(new Scene(pane, 900, 650));
            window.show();
        });
        return view;
    }

    private void watch(File file) {
        try {
            javafx.scene.media.MediaPlayer player =
                    new javafx.scene.media.MediaPlayer(new javafx.scene.media.Media(file.toURI().toString()));
            javafx.scene.media.MediaView view = new javafx.scene.media.MediaView(player);
            StackPane pane = new StackPane(view);
            pane.setStyle("-fx-background-color: black;");
            view.fitWidthProperty().bind(pane.widthProperty());
            view.fitHeightProperty().bind(pane.heightProperty());
            Stage window = new Stage();
            window.setTitle("Видео. Щелчок: пауза");
            window.setScene(new Scene(pane, 800, 600));
            pane.setOnMouseClicked(e -> {
                if (player.getStatus() == javafx.scene.media.MediaPlayer.Status.PLAYING) player.pause();
                else player.play();
            });
            window.setOnHidden(e -> player.dispose());
            player.setOnError(() -> {
                window.close();
                openOutside(file);
            });
            window.show();
            player.play();
        } catch (Exception e) {
            openOutside(file);
        }
    }

    /** Формат, который приложение не умеет, открывает обычный плеер Windows. */
    private void openOutside(File file) {
        new Thread(() -> {
            try {
                java.awt.Desktop.getDesktop().open(file);
            } catch (Exception e) {
                Platform.runLater(() -> status.setText("Не удалось открыть видео"));
            }
        }).start();
    }

    private void sendFile(boolean video, java.util.function.Consumer<String> send) {
        File file = video ? choose("Видео до 8 МБ", "*.mp4", "*.m4v") : choose("Картинки", "*.jpg", "*.jpeg", "*.png");
        if (file == null) return;
        if (video && file.length() > Media.MAX_BYTES) {
            status.setText("Видео больше 8 МБ");
            return;
        }
        status.setText("Отправляем файл…");
        work(() -> Media.upload(store.cloud(), video,
                video ? Files.readAllBytes(file.toPath()) : jpeg(file, 1280, false)), message -> {
            status.setText("");
            send.accept(message);
        }, why -> status.setText("Не отправилось: " + why));
    }

    private static String time(long ms) {
        return String.format("%d:%02d", ms / 60000, ms / 1000 % 60);
    }

    // ---- снимки экрана для проверки вида при сборке ----

    /** Страница плеера с выдуманной песней и текстом, только для снимка. */
    private void demoNow() {
        javafx.scene.image.WritableImage art = new javafx.scene.image.WritableImage(200, 200);
        for (int y = 0; y < 200; y++) {
            for (int x = 0; x < 200; x++) {
                boolean sun = Math.hypot(x - 100, y - 80) < 46;
                art.getPixelWriter().setArgb(x, y, sun ? 0xFFFFC46B : 0xFF000000 | (200 - y * 3 / 5) << 16 | 40 << 8 | (60 + x / 4));
            }
        }
        show("now");
        center.getChildren().setAll(nowPage(new NowPane.Source() {
            public JSONObject track() {
                try {
                    return new JSONObject().put("qid", "1").put("id", "1").put("title", "Огни на воде")
                            .put("artist", "Тихий берег").put("dur", 198000).put("cover", "demo");
                } catch (JSONException e) {
                    return null;
                }
            }
            public long position() { return 14200; }
            public boolean playing() { return true; }
            public void toggle() { }
            public void next() { }
            public void prev() { }
            public void seek(long to) { }
            public double volume() { return 0.4; }
            public void volume(double v) { }
            public boolean liked(String id) { return true; }
            public void like(String id) { }
            public Image cover(String uri) { return art; }
            public Lyrics lyrics(JSONObject t) {
                return Lyrics.parse("[00:02.00]Вечер тихо опускается на город\n[00:07.00]Фонари зажглись вдоль старой мостовой\n"
                        + "[00:12.00]Мы идём с тобою рядом по дороге\n[00:17.00]И река несёт огни перед собой\n"
                        + "[00:22.00]Это просто пример строки для снимка\n[00:27.00]Чтобы было видно, как выглядит текст", "", 198000);
            }
        }));
        paintTint(art);
    }

    private void shots(File dir) throws Exception {
        dir.mkdirs();
        store.set("username", "alex");
        store.set("name", "Алекс");
        store.set("uid", "demo");
        store.set("pub", "demo");
        JSONArray friends = new JSONArray();
        for (String[] f : new String[][]{{"Маша", "masha"}, {"Тимур", "timur_07"}, {"Равиль", "ravil"}}) {
            friends.put(new JSONObject().put("name", f[0]).put("username", f[1]).put("pub", f[1]).put("uid", f[1]));
        }
        store.set("friends", friends.toString());
        String conv = conv(friends.getJSONObject(0));
        store.add(conv, "Маша", "1", false, "Маша", "", "Привет! Включишь тот трек?", 1000, 2, true);
        store.add(conv, "Маша", "2", true, "", "", "Уже добавляю", 2000, 2, true);
        store.add(conv, "Маша", "3", false, "Маша", "", Media.sticker("love"), 3000, 2, true);
        store.add(conv, "Маша", "4", true, "", "", Media.reply("Маша", "Включишь тот трек?", "Да, сейчас"), 4000, 2, true);
        store.add(conv, "Маша", "5", false, "Маша", "", Reactions.make("2", "❤️"), 5000, 2, true);
        store.add(conv, "Маша", "6", true, "", "", Reactions.make("1", "🔥"), 6000, 2, true);
        store.add(conv, "Маша", "7", false, "Маша", "", Reactions.make("1", "🔥"), 7000, 2, true);
        List<Runnable> steps = new ArrayList<>();
        steps.add(() -> loginScreen(""));
        steps.add(this::registerScreen);
        steps.add(() -> {
            mainScreen();
            JSONArray tracks = new JSONArray();
            try {
                for (String[] t : new String[][]{{"Утренний туман", "Северный лес"}, {"Огни на воде", "Тихий берег"},
                        {"Дорога домой", "Полночь"}, {"Зелёный свет", "Компас"}}) {
                    tracks.put(new JSONObject().put("title", t[0]).put("artist", t[1]).put("album", "Демо")
                            .put("dur", 198000));
                }
            } catch (JSONException ignored) { }
            VBox list = new VBox(2);
            fillTracks(list, tracks);
            center.getChildren().remove(center.getChildren().size() - 1);
            center.getChildren().add(panel("Популярное", scroll(list)));
        });
        steps.add(() -> openChat(conv, "Маша"));
        steps.add(this::demoNow);
        Timeline t = new Timeline();
        for (int i = 0; i < steps.size(); i++) {
            int n = i;
            t.getKeyFrames().add(new KeyFrame(Duration.seconds(i * 3 + 0.5), e -> steps.get(n).run()));
            t.getKeyFrames().add(new KeyFrame(Duration.seconds(i * 3 + 2.8), e -> {
                try {
                    javax.imageio.ImageIO.write(SwingFXUtils.fromFXImage(stage.getScene().snapshot(null), null), "png",
                            new File(dir, "pc" + (n + 1) + ".png"));
                } catch (Exception ex) {
                    ex.printStackTrace();
                }
                if (n == steps.size() - 1) Platform.exit();
            }));
        }
        t.play();
    }
}
