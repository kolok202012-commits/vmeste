package ru.vmeste.app;

import android.app.Activity;
import android.app.Dialog;
import android.animation.ValueAnimator;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.*;
import android.view.animation.PathInterpolator;
import android.widget.*;
import java.util.*;
import java.util.function.Supplier;

/** Экран с текстом: строки едут вслед за песней, звучащие строка и слово подсвечены. */
final class LyricsScreen {
    private final Activity activity;
    private final Supplier<Room> room;
    private final Dialog dialog;
    private final Backdrop backdrop;
    private final TextView title, artist;
    private final ScrollView scroll;
    private final LinearLayout list;
    private final IconButton play;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<LyricLine> views = new ArrayList<>();
    private Lyrics lyrics = new Lyrics();
    private String qid = null, cover = "";
    private int line = -2, scrolledTo = -2;
    private boolean playing;
    private long touched;
    private ValueAnimator glide;
    private final Runnable frame = this::tick;

    LyricsScreen(Activity a, Supplier<Room> room) {
        activity = a;
        this.room = room;
        dialog = new Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        FrameLayout base = new FrameLayout(a);
        backdrop = new Backdrop(a);
        base.addView(backdrop, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout page = Ui.column(a);
        page.setFitsSystemWindows(true);
        base.addView(page, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout head = new LinearLayout(a);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(24), dp(20), dp(16), dp(8));
        LinearLayout names = Ui.column(a);
        title = Ui.bold(Ui.text(names, "", 20, Ui.TEXT));
        artist = Ui.text(names, "", 14, Ui.DIM);
        title.setSingleLine(true);
        artist.setSingleLine(true);
        head.addView(names, new LinearLayout.LayoutParams(0, -2, 1));
        TextView close = new TextView(a);
        close.setText("✕");
        close.setTextSize(24);
        close.setTextColor(Ui.TEXT);
        close.setGravity(Gravity.CENTER);
        close.setContentDescription("Закрыть текст");
        close.setOnClickListener(v -> dialog.dismiss());
        head.addView(close, new LinearLayout.LayoutParams(dp(52), dp(52)));
        page.addView(head);

        scroll = new ScrollView(a);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setVerticalFadingEdgeEnabled(true);
        scroll.setFadingEdgeLength(dp(90));
        scroll.setOnTouchListener((v, e) -> {
            touched = SystemClock.uptimeMillis(); // читают сами: пока не перематываем
            scrolledTo = -2;
            if (glide != null) glide.cancel();
            return false;
        });
        list = Ui.column(a);
        list.setPadding(dp(14), dp(160), dp(14), dp(320));
        scroll.addView(list);
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        play = new IconButton(a, IconButton.PLAY, false, "Играть или пауза", () -> {
            Room r = room.get();
            if (r == null) return;
            if (r.playing()) r.pause();
            else r.play();
        });
        play.flat();
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(76), dp(76));
        p.gravity = Gravity.CENTER_HORIZONTAL;
        page.addView(play, p);

        dialog.setContentView(base);
        dialog.setOnDismissListener(d -> {
            main.removeCallbacksAndMessages(null);
            scroll.removeCallbacks(frame);
            if (glide != null) glide.cancel();
        });
    }

    private int dp(int v) { return Ui.dp(activity, v); }

    void show() {
        dialog.show();
        tick();
    }

    void close() {
        if (dialog.isShowing()) dialog.dismiss();
    }

    private void tick() {
        Room r = room.get();
        if (r == null) {
            close();
            return;
        }
        org.json.JSONObject cur = r.current();
        String now = cur == null ? "" : cur.optString("qid");
        if (!now.equals(qid)) load(now, cur);
        if (r.playing() != playing) {
            playing = r.playing();
            play.setIcon(playing ? IconButton.PAUSE : IconButton.PLAY);
        }
        follow(r.position());
        scroll.postOnAnimation(frame); // каждый кадр: заливка слов идёт без рывков
    }

    private void load(String id, org.json.JSONObject track) {
        qid = id;
        lyrics = new Lyrics();
        title.setText(track == null ? "Ничего не играет" : track.optString("title"));
        artist.setText(track == null ? "" : track.optString("artist"));
        cover = track == null ? "" : track.optString("cover");
        String uri = cover;
        Covers.load(uri, 200, (Bitmap b) -> {
            if (uri.equals(cover)) backdrop.follow(b);
        });
        if (track == null) {
            message("Добавьте песню в очередь");
            return;
        }
        message("Ищем текст…");
        String name = track.optString("title"), who = track.optString("artist");
        long dur = track.optLong("dur");
        new Thread(() -> {
            try {
                Lyrics found = Lyrics.fetch(name, who, dur);
                main.post(() -> {
                    if (id.equals(qid) && dialog.isShowing()) draw(found);
                });
            } catch (Exception e) {
                main.post(() -> {
                    if (id.equals(qid) && dialog.isShowing()) message("Текст не загрузился. Проверьте связь.");
                });
            }
        }).start();
    }

    private void message(String text) {
        list.removeAllViews();
        views.clear();
        Ui.text(list, text, 18, Ui.DIM).setGravity(Gravity.CENTER);
    }

    private void draw(Lyrics found) {
        if (found.isEmpty()) {
            message("Для этой песни текста в базе нет");
            return;
        }
        lyrics = found;
        line = scrolledTo = -2;
        touched = 0;
        list.removeAllViews();
        views.clear();
        if (!found.synced) Ui.text(list, "Для этой песни нет времени строк: только текст", 13, Ui.DIM);
        for (Lyrics.Line l : found.lines) {
            LyricLine v = new LyricLine(activity, l);
            v.setTextSize(25);
            v.setTextColor(Ui.TEXT);
            Ui.bold(v);
            v.setPadding(dp(10), dp(10), dp(24), dp(10));
            v.setAlpha(found.synced ? 0.35f : 0.85f);
            v.setPivotX(0);
            if (found.synced) {
                v.setOnClickListener(x -> {
                    touched = 0;
                    if (room.get() != null) room.get().seek(l.start);
                });
            }
            list.addView(v);
            views.add(v);
        }
        Ui.text(list, "Текст: LRCLIB", 12, Ui.DIM).setPadding(dp(10), dp(24), 0, 0);
        scroll.scrollTo(0, 0);
    }

    private void follow(long pos) {
        if (!lyrics.synced || views.isEmpty()) return;
        int now = lyrics.lineAt(pos);
        if (now != line) {
            if (line >= 0 && line < views.size()) emphasize(views.get(line), false);
            line = now;
            if (now >= 0) emphasize(views.get(now), true);
        }
        if (now >= 0) views.get(now).at(pos);
        int want = Math.max(0, now);
        if (want != scrolledTo && SystemClock.uptimeMillis() - touched > 4000) {
            TextView v = views.get(want);
            if (v.getHeight() == 0 || scroll.getHeight() == 0) return; // ещё не разложено
            scrolledTo = want;
            glideTo(Math.max(0, v.getTop() + v.getHeight() / 2 - scroll.getHeight() * 2 / 5));
        }
    }

    private void emphasize(LyricLine v, boolean on) {
        v.setActive(on);
        v.animate().alpha(on ? 1f : 0.35f).scaleX(on ? 1.04f : 1f).scaleY(on ? 1.04f : 1f)
                .setDuration(420).setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
    }

    /** Одно мягкое движение к нужной строке: разгон и торможение. */
    private void glideTo(int target) {
        if (glide != null) glide.cancel();
        glide = ValueAnimator.ofInt(scroll.getScrollY(), target);
        glide.setDuration(650);
        glide.setInterpolator(new PathInterpolator(0.3f, 0f, 0.2f, 1f));
        glide.addUpdateListener(a -> scroll.scrollTo(0, (Integer) a.getAnimatedValue()));
        glide.start();
    }
}
