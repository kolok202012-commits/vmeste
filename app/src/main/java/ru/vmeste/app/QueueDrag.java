package ru.vmeste.app;

import android.view.*;
import android.view.animation.OvershootInterpolator;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;

/** Очередь, где песню можно зажать и перетащить выше или ниже. */
final class QueueDrag {
    private final LinearLayout list;
    private final BiConsumer<String, String> moved; // что перетащили и перед чем ("" — в конец)
    private final Runnable done;
    private View row;
    private int from, to, startScroll;
    private float startY, fingerY;

    QueueDrag(LinearLayout list, BiConsumer<String, String> moved, Runnable done) {
        this.list = list;
        this.moved = moved;
        this.done = done;
    }

    /** Пока тянут, список нельзя перерисовывать. */
    boolean active() { return row != null; }

    void reset() {
        list.removeCallbacks(edge);
        row = null;
    }

    /** У строки в getTag() должен лежать номер песни в очереди. */
    void attach(View v, BooleanSupplier allowed) {
        v.setOnLongClickListener(x -> {
            if (row != null || !allowed.getAsBoolean()) return true;
            row = x;
            from = to = list.indexOfChild(x);
            startY = fingerY;
            startScroll = scroll().getScrollY();
            x.animate().cancel();
            x.setAlpha(1f);
            x.animate().scaleX(1.04f).scaleY(1.04f).setDuration(120).start();
            x.setElevation(Ui.dp(x.getContext(), 12));
            x.getParent().requestDisallowInterceptTouchEvent(true);
            x.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            list.post(edge);
            return true;
        });
        v.setOnTouchListener((x, e) -> {
            fingerY = e.getRawY();
            int a = e.getActionMasked();
            if (row != x) {
                if (a == MotionEvent.ACTION_DOWN) {
                    x.animate().scaleX(0.96f).scaleY(0.96f).setDuration(90).start();
                } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                    x.animate().scaleX(1f).scaleY(1f).setDuration(280)
                            .setInterpolator(new OvershootInterpolator(3f)).start();
                }
                return false;
            }
            if (a == MotionEvent.ACTION_MOVE) {
                follow();
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                x.setPressed(false);
                drop(a == MotionEvent.ACTION_UP);
            }
            return true;
        });
    }

    private ScrollView scroll() {
        ViewParent p = list.getParent();
        while (!(p instanceof ScrollView)) p = p.getParent();
        return (ScrollView) p;
    }

    /** Двигает строку за пальцем и раздвигает остальные. */
    private void follow() {
        float shift = fingerY - startY + scroll().getScrollY() - startScroll;
        row.setTranslationY(shift);
        float center = row.getTop() + shift + row.getHeight() / 2f;
        int place = 0;
        for (int i = 0; i < list.getChildCount(); i++) {
            View other = list.getChildAt(i);
            if (other != row && other.getTop() + other.getHeight() / 2f < center) place++;
        }
        if (place == to) return;
        to = place;
        float step = row.getHeight() + Ui.dp(list.getContext(), 8);
        for (int i = 0; i < list.getChildCount(); i++) {
            View other = list.getChildAt(i);
            if (other == row) continue;
            float y = i > from && i <= to ? -step : i < from && i >= to ? step : 0;
            other.animate().translationY(y).setStartDelay(0).setDuration(150).start();
        }
    }

    /** У края экрана список прокручивается сам. */
    private final Runnable edge = new Runnable() {
        @Override public void run() {
            if (row == null) return;
            ScrollView s = scroll();
            int[] at = new int[2];
            s.getLocationOnScreen(at);
            int zone = Ui.dp(list.getContext(), 72), step = Ui.dp(list.getContext(), 9);
            int move = fingerY < at[1] + zone ? -step : fingerY > at[1] + s.getHeight() - zone ? step : 0;
            if (move != 0 && s.canScrollVertically(move)) {
                s.scrollBy(0, move);
                follow();
            }
            list.postDelayed(this, 16);
        }
    };

    private void drop(boolean keep) {
        list.removeCallbacks(edge);
        View dragged = row;
        row = null;
        for (int i = 0; i < list.getChildCount(); i++) {
            View v = list.getChildAt(i);
            v.animate().cancel();
            v.setTranslationY(0);
            v.setScaleX(1f);
            v.setScaleY(1f);
            v.setAlpha(1f);
        }
        dragged.setElevation(0);
        if (keep && to != from) {
            // сразу показываем новый порядок, не дожидаясь ответа от создателя комнаты
            list.removeView(dragged);
            list.addView(dragged, to);
            View next = list.getChildAt(to + 1);
            moved.accept((String) dragged.getTag(), next == null ? "" : (String) next.getTag());
        }
        done.run();
    }
}
