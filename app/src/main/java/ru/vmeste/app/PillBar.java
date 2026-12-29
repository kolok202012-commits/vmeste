package ru.vmeste.app;

import android.content.Context;
import android.graphics.*;
import android.view.*;
import java.util.function.IntConsumer;

/** Тонкая полоса без ползунка: прогресс песни и громкость. */
final class PillBar extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path clip = new Path();
    private final IntConsumer picked;
    private int value, max = 1;
    private boolean held;

    PillBar(Context c, String description, IntConsumer picked) {
        super(c);
        this.picked = picked;
        setContentDescription(description);
    }

    boolean held() { return held; }

    void set(int v, int limit) {
        if (held) return;
        max = Math.max(1, limit);
        value = Math.max(0, Math.min(v, max));
        invalidate();
    }

    @Override protected void onMeasure(int w, int h) {
        setMeasuredDimension(MeasureSpec.getSize(w), Ui.dp(getContext(), 32));
    }

    @Override protected void onDraw(Canvas canvas) {
        float tall = Ui.dp(getContext(), held ? 12 : 7), y = (getHeight() - tall) / 2f;
        clip.reset();
        clip.addRoundRect(0, y, getWidth(), y + tall, tall / 2, tall / 2, Path.Direction.CW);
        canvas.save();
        canvas.clipPath(clip);
        paint.setColor(0x50FFFFFF);
        canvas.drawRect(0, y, getWidth(), y + tall, paint);
        paint.setColor(0xF0FFFFFF);
        canvas.drawRect(0, y, getWidth() * (float) value / max, y + tall, paint);
        canvas.restore();
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) {
            held = true;
            getParent().requestDisallowInterceptTouchEvent(true);
        }
        if (!held) return false;
        value = Math.round(max * Math.max(0, Math.min(1, e.getX() / Math.max(1, getWidth()))));
        if (a == MotionEvent.ACTION_UP) picked.accept(value);
        if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) held = false;
        invalidate();
        return true;
    }
}
