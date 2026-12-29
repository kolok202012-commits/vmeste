package ru.vmeste.app;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.SpannableString;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.view.*;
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
    private final List<TextView> views = new ArrayList<>();
    private Lyrics lyrics = new Lyrics();
    private String qid = null, cover = "";
    private int line = -2, word = -2;
    private long touched;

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
        dialog.setOnDismissListener(d -> main.removeCallbacksAndMessages(null));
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
        play.setIcon(r.playing() ? IconButton.PAUSE : IconButton.PLAY);
        follow(r.position());
        main.postDelayed(this::tick, 60);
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
        line = word = -2;
        touched = 0;
        list.removeAllViews();
        views.clear();
        if (!found.synced) Ui.text(list, "Для этой песни нет времени строк: только текст", 13, Ui.DIM);
        for (Lyrics.Line l : found.lines) {
            TextView v = Ui.bold(Ui.text(list, l.text.isEmpty() ? "♪" : l.text, 25, Ui.TEXT));
            v.setPadding(dp(10), dp(10), dp(10), dp(10));
            v.setAlpha(found.synced ? 0.35f : 0.85f);
            v.setPivotX(0);
            if (found.synced) {
                v.setOnClickListener(x -> {
                    touched = 0;
                    if (room.get() != null) room.get().seek(l.start);
                });
            }
            views.add(v);
        }
        Ui.text(list, "Текст: LRCLIB", 12, Ui.DIM).setPadding(dp(10), dp(24), 0, 0);
        scroll.scrollTo(0, 0);
    }

    private void follow(long pos) {
        if (!lyrics.synced || views.isEmpty()) return;
        int now = lyrics.lineAt(pos);
        int spoken = now < 0 ? -1 : Lyrics.wordAt(lyrics.lines.get(now), pos);
        if (now != line) {
            if (line >= 0 && line < views.size()) {
                TextView old = views.get(line);
                old.setText(lyrics.lines.get(line).text.isEmpty() ? "♪" : lyrics.lines.get(line).text);
                old.setBackground(null);
                old.animate().alpha(0.35f).scaleX(1f).scaleY(1f).setDuration(250).start();
            }
            line = now;
            word = -2;
            if (now >= 0) {
                TextView v = views.get(now);
                v.setBackground(Ui.round(activity, 0x1FFFFFFF, 14));
                v.animate().alpha(1f).scaleX(1.03f).scaleY(1.03f).setDuration(250).start();
            }
        }
        if (now >= 0 && spoken != word) {
            word = spoken;
            paint(views.get(now), lyrics.lines.get(now), spoken);
        }
        if (SystemClock.uptimeMillis() - touched > 4000) {
            TextView v = views.get(Math.max(0, now));
            int target = Math.max(0, v.getTop() + v.getHeight() / 2 - scroll.getHeight() * 2 / 5);
            int gap = target - scroll.getScrollY();
            // плавно догоняем нужную строку
            if (gap != 0) scroll.scrollBy(0, Math.abs(gap) < 6 ? gap : gap / 6);
        }
    }

    private void paint(TextView v, Lyrics.Line l, int spoken) {
        if (l.text.isEmpty()) return;
        SpannableString s = new SpannableString(l.text);
        if (spoken >= 0) {
            long[] w = l.words.get(spoken);
            s.setSpan(new BackgroundColorSpan(0x66FFFFFF), (int) w[1], (int) w[2], 0);
            // слова, до которых ещё не дошли, чуть бледнее
            s.setSpan(new ForegroundColorSpan(0xB0FFFFFF), (int) w[2], s.length(), 0);
        }
        v.setText(s);
    }
}
