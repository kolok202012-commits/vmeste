package ru.vmeste.app;

import android.content.Context;
import android.graphics.*;
import android.os.SystemClock;
import android.view.View;

/** Прыгающие столбики. */
final class Equalizer extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private boolean moving;

    Equalizer(Context c, boolean moving) {
        super(c);
        this.moving = moving;
        paint.setColor(Ui.PINK);
    }

    void setMoving(boolean on) {
        if (on == moving) return;
        moving = on;
        invalidate();
    }

    void color(int c) {
        paint.setColor(c);
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        double t = SystemClock.uptimeMillis() / 160.0;
        float w = getWidth() / 7f;
        for (int i = 0; i < 4; i++) {
            float k = moving ? (float) (0.25 + 0.75 * Math.abs(Math.sin(t * (0.6 + i * 0.23) + i * 1.7))) : 0.3f;
            canvas.drawRoundRect(i * 2 * w, getHeight() * (1 - k), i * 2 * w + w, getHeight(), w / 2, w / 2, paint);
        }
        if (moving) postInvalidateDelayed(40);
    }
}
