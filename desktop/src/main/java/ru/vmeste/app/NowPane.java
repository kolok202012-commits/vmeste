package ru.vmeste.app;

import java.util.*;
import javafx.animation.*;
import javafx.application.Platform;
import javafx.geometry.*;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.image.*;
import javafx.scene.layout.*;
import javafx.scene.shape.Rectangle;
import javafx.scene.shape.SVGPath;
import javafx.util.Duration;
import org.json.JSONObject;

/** Страница «Сейчас играет»: карточка плеера и текст, который едет вслед за песней. */
final class NowPane extends HBox {
    /** Всё, что странице нужно от программы. */
    interface Source {
        JSONObject track();
        long position();
        boolean playing();
        void toggle();
        void next();
        void prev();
        void seek(long to);
        double volume();
        void volume(double v);
        boolean liked(String id);
        void like(String id);
        Image cover(String uri);
        /** Медленный сетевой вызов. */
        Lyrics lyrics(JSONObject track) throws Exception;
    }

    private static final String STAR = "M12 2l3 7 7 .6-5.3 4.7 1.6 7.2L12 17.7 5.7 21.5l1.6-7.2L2 9.6 9 9z";
    private static final String REWIND = "M12 5v14L2 12zm10 0v14l-10-7z";
    private static final String FORWARD = "M2 5l10 7-10 7zm10 0l10 7-10 7z";

    private final Source source;
    private final ImageView art = new ImageView();
    private final Label title = text("", 21, true, 1), artist = text("", 16, false, 0.6),
            time = text("0:00", 12, false, 0.6), total = text("-0:00", 12, false, 0.6);
    private final Pill bar, loud;
    private final Button play, star;
    private final VBox lines = new VBox(4);
    private final ScrollPane scroll = new ScrollPane(lines);
    private final List<FlowPane> views = new ArrayList<>();
    private final Timeline clock;
    private final AnimationTimer frames;
    private long frameAt, position;
    private double glow; // проявление подсветки слова
    private Lyrics lyrics = new Lyrics();
    private String qid = null;
    private int line = -2, word = -2;
    private long touched;
    private boolean attached;

    NowPane(Source source) {
        super(18);
        this.source = source;

        art.setFitWidth(270);
        art.setFitHeight(270);
        Rectangle clip = new Rectangle(270, 270);
        clip.setArcWidth(28);
        clip.setArcHeight(28);
        art.setClip(clip);
        StackPane cover = new StackPane(art);
        cover.setMinSize(270, 270);
        cover.setMaxSize(270, 270);
        cover.setStyle("-fx-background-color: rgba(0,0,0,0.35); -fx-background-radius: 14;");

        bar = new Pill(v -> source.seek((long) v));
        HBox times = new HBox(time, gap(), total);
        star = button(STAR, 20, "Мне нравится", () -> {
            JSONObject t = source.track();
            if (t != null) source.like(t.optString("id"));
        });
        play = button(Look.PAUSE, 34, "Играть или пауза", source::toggle);
        HBox buttons = new HBox(22, star, button(REWIND, 30, "Назад", source::prev), play,
                button(FORWARD, 30, "Дальше", source::next), spacer(36));
        buttons.setAlignment(Pos.CENTER);
        loud = new Pill(v -> source.volume(v / 1000));
        HBox.setHgrow(loud, Priority.ALWAYS);
        HBox sound = new HBox(10, text("−", 18, true, 0.6), loud, text("+", 18, true, 0.6));
        sound.setAlignment(Pos.CENTER);

        VBox card = new VBox(8, cover, title, artist, bar, times, buttons, sound);
        card.setPadding(new Insets(20));
        card.setMinWidth(310);
        card.setMaxWidth(310);
        card.setMaxHeight(Region.USE_PREF_SIZE);
        card.setStyle("-fx-background-color: rgba(255,255,255,0.14); -fx-background-radius: 34;"
                + "-fx-border-color: rgba(255,255,255,0.3); -fx-border-radius: 34;");

        lines.setPadding(new Insets(120, 10, 260, 10));
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setOnScroll(e -> touched = System.currentTimeMillis()); // читают сами: пока не перематываем
        HBox.setHgrow(scroll, Priority.ALWAYS);
        scroll.setMinWidth(0);
        getChildren().addAll(card, scroll);

        clock = new Timeline(new KeyFrame(Duration.millis(60), e -> tick()));
        clock.setCycleCount(Animation.INDEFINITE);
        clock.play();
        frames = new AnimationTimer() {
            @Override public void handle(long now) {
                double dt = frameAt == 0 ? 16 : Math.min(64, (now - frameAt) / 1e6);
                frameAt = now;
                if (getScene() != null) follow(dt);
            }
        };
        frames.start();
        tick();
    }

    private void tick() {
        // страницу закрыли: часы больше не нужны
        if (getScene() != null) attached = true;
        else if (attached) {
            clock.stop();
            frames.stop();
            return;
        }
        JSONObject t = source.track();
        String now = t == null ? "" : t.optString("qid");
        if (!now.equals(qid)) load(now, t);
        long dur = t == null ? 0 : t.optLong("dur");
        long pos = Math.max(0, Math.min(source.position(), dur));
        bar.set(pos, dur);
        loud.set(source.volume() * 1000, 1000);
        time.setText(mmss(pos));
        total.setText("-" + mmss(dur - pos));
        ((SVGPath) play.getGraphic()).setContent(source.playing() ? Look.PAUSE : Look.PLAY);
        boolean on = t != null && source.liked(t.optString("id"));
        ((SVGPath) star.getGraphic()).setFill(javafx.scene.paint.Color.web(on ? "#ffd54a" : "#ffffff88"));
        Image image = t == null ? null : source.cover(t.optString("cover"));
        if (art.getImage() != image) art.setImage(image);
    }

    private void load(String id, JSONObject t) {
        qid = id;
        lyrics = new Lyrics();
        title.setText(t == null ? "Ничего не играет" : t.optString("title"));
        artist.setText(t == null ? "" : t.optString("artist"));
        if (t == null) {
            message("Создайте комнату и добавьте песню");
            return;
        }
        message("Ищем текст…");
        Thread job = new Thread(() -> {
            try {
                Lyrics found = source.lyrics(t);
                Platform.runLater(() -> {
                    if (id.equals(qid)) draw(found);
                });
            } catch (Exception e) {
                Platform.runLater(() -> {
                    if (id.equals(qid)) message("Текст не загрузился. Проверьте связь.");
                });
            }
        }, "lyrics");
        job.setDaemon(true);
        job.start();
    }

    private void message(String s) {
        views.clear();
        lines.getChildren().setAll(text(s, 18, false, 0.6));
    }

    private void draw(Lyrics found) {
        if (found.isEmpty()) {
            message("Для этой песни текста в базе нет");
            return;
        }
        lyrics = found;
        line = word = -2;
        touched = 0;
        views.clear();
        lines.getChildren().clear();
        if (!found.synced) lines.getChildren().add(text("Для этой песни нет времени строк: только текст", 12, false, 0.6));
        for (Lyrics.Line l : found.lines) {
            FlowPane row = new FlowPane(0, 2);
            row.setPadding(new Insets(6, 8, 6, 8));
            row.setMinWidth(0);
            for (String w : (l.text.isEmpty() ? "♪" : l.text).split(" ")) {
                Label label = text(w, 24, true, 1);
                label.setPadding(new Insets(1, 4, 1, 4));
                row.getChildren().add(label);
            }
            row.setOpacity(found.synced ? 0.35 : 0.85);
            if (found.synced) {
                row.setStyle("-fx-cursor: hand;");
                row.setOnMouseClicked(e -> {
                    touched = 0;
                    source.seek(l.start);
                });
            }
            views.add(row);
            lines.getChildren().add(row);
        }
        lines.getChildren().add(text("Текст: LRCLIB", 11, false, 0.6));
        scroll.setVvalue(0);
    }

    private void follow(double dt) {
        JSONObject t = source.track();
        if (t == null || !lyrics.synced || views.isEmpty()) return;
        position = Math.max(0, Math.min(source.position(), t.optLong("dur")));
        int now = lyrics.lineAt(position);
        if (now != line) {
            if (line >= 0 && line < views.size()) {
                FlowPane old = views.get(line);
                old.setStyle("-fx-cursor: hand;");
                for (Node n : old.getChildren()) n.setStyle(style(24, true, 1));
                fade(old, 0.35);
            }
            line = now;
            word = -2;
            if (now >= 0) {
                views.get(now).setStyle("-fx-cursor: hand; -fx-background-color: rgba(255,255,255,0.12);"
                        + "-fx-background-radius: 14;");
                fade(views.get(now), 1);
            }
        }
        if (now >= 0) paint(lyrics.lines.get(now), views.get(now).getChildren(), dt);
        if (System.currentTimeMillis() - touched > 4000) {
            double room = lines.getHeight() - scroll.getViewportBounds().getHeight();
            if (room <= 0) return;
            Node v = views.get(Math.max(0, now));
            double want = v.getBoundsInParent().getMinY() + v.getBoundsInParent().getHeight() / 2
                    - scroll.getViewportBounds().getHeight() * 0.4;
            double target = Math.max(0, Math.min(1, want / room));
            double gap = target - scroll.getVvalue();
            // шаг зависит от длины кадра, поэтому движение ровное при любой частоте
            scroll.setVvalue(Math.abs(gap) * room < 0.5 ? target : scroll.getVvalue() + gap * (1 - Math.exp(-dt / 170)));
        }
    }

    /** Спетые слова белые, звучащее заливается слева направо. */
    private void paint(Lyrics.Line l, List<Node> words, double dt) {
        int spoken = Lyrics.wordAt(l, position);
        // какое по счёту слово строки звучит: отметки времени и подписи делятся по пробелам
        int index = spoken < 0 ? -1 : (int) l.text.substring(0, (int) l.words.get(spoken)[1]).chars()
                .filter(c -> c == ' ').count();
        if (index != word) {
            word = index;
            glow = 0;
            for (int i = 0; i < words.size(); i++) {
                words.get(i).setStyle(style(24, true, index >= 0 && i > index ? 0.5 : 1));
            }
        }
        if (index < 0 || index >= words.size()) return;
        glow += (1 - glow) * (1 - Math.exp(-dt / 90));
        double done = Lyrics.progress(l, spoken, position) * 100;
        words.get(index).setStyle(String.format(Locale.ROOT,
                "-fx-font-size: 24px; -fx-font-weight: bold;"
                        + "-fx-text-fill: linear-gradient(to right, white %.1f%%, rgba(255,255,255,0.5) %.1f%%);"
                        + "-fx-background-color: rgba(255,255,255,%.3f); -fx-background-radius: 8;",
                done, done, 0.3 * glow));
    }

    private static void fade(Node n, double to) {
        FadeTransition f = new FadeTransition(Duration.millis(250), n);
        f.setToValue(to);
        f.play();
    }

    private static String mmss(long ms) {
        return String.format("%d:%02d", ms / 60000, ms / 1000 % 60);
    }

    private static String style(int size, boolean bold, double alpha) {
        return "-fx-font-size: " + size + "px; -fx-text-fill: rgba(255,255,255," + alpha + ");"
                + (bold ? "-fx-font-weight: bold;" : "");
    }

    private static Label text(String s, int size, boolean bold, double alpha) {
        Label l = new Label(s);
        l.setStyle(style(size, bold, alpha));
        return l;
    }

    private static Region gap() {
        Region r = new Region();
        HBox.setHgrow(r, Priority.ALWAYS);
        return r;
    }

    private static Region spacer(double width) {
        Region r = new Region();
        r.setMinWidth(width);
        return r;
    }

    private static Button button(String path, double size, String hint, Runnable click) {
        Button b = new Button("", Look.icon(path, size));
        b.setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
        b.setStyle("-fx-background-color: transparent; -fx-border-color: transparent; -fx-padding: 0;"
                + "-fx-min-width: 36; -fx-min-height: 44;");
        b.setTooltip(new Tooltip(hint));
        b.setOnAction(e -> click.run());
        return b;
    }

    /** Тонкая полоса без ползунка: нажать или потянуть. */
    private static final class Pill extends Pane {
        private final Region back = new Region(), fill = new Region();
        private double value, max = 1;
        private boolean held;

        Pill(java.util.function.DoubleConsumer picked) {
            back.setStyle("-fx-background-color: rgba(255,255,255,0.3); -fx-background-radius: 4;");
            fill.setStyle("-fx-background-color: white; -fx-background-radius: 4;");
            getChildren().addAll(back, fill);
            setMinHeight(20);
            setPrefHeight(20);
            setStyle("-fx-cursor: hand;");
            setOnMousePressed(e -> {
                held = true;
                drag(e.getX());
            });
            setOnMouseDragged(e -> drag(e.getX()));
            setOnMouseReleased(e -> {
                held = false;
                picked.accept(value);
            });
        }

        private void drag(double x) {
            value = max * Math.max(0, Math.min(1, x / Math.max(1, getWidth())));
            requestLayout();
        }

        void set(double v, double limit) {
            if (held) return;
            max = Math.max(1, limit);
            value = v;
            requestLayout();
        }

        @Override protected void layoutChildren() {
            back.resizeRelocate(0, 6, getWidth(), 8);
            fill.resizeRelocate(0, 6, getWidth() * value / max, 8);
        }
    }
}
