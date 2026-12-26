package ru.vmeste.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.*;
import android.view.View;

/** Фон плеера: плавно перекрашивается под цвет обложки. */
final class Backdrop extends View {
    private final Paint paint = new Paint();
    private int color = 0xFF2C4A42;
    private ValueAnimator running;

    Backdrop(Context c) { super(c); }

    void follow(Bitmap cover) {
        int target = 0xFF2C4A42;
        if (cover != null) {
            int p = Bitmap.createScaledBitmap(cover, 1, 1, true).getPixel(0, 0);
            float[] hsv = new float[3];
            Color.colorToHSV(p, hsv);
            hsv[1] = Math.min(1f, hsv[1] * 1.3f);
            hsv[2] = Math.max(0.28f, Math.min(0.55f, hsv[2])); // чтобы белый текст читался
            target = Color.HSVToColor(hsv);
        }
        if (running != null) running.cancel();
        running = ValueAnimator.ofArgb(color, target);
        running.setDuration(700);
        running.addUpdateListener(a -> {
            color = (Integer) a.getAnimatedValue();
            invalidate();
        });
        running.start();
    }

    @Override protected void onDraw(Canvas canvas) {
        paint.setShader(new LinearGradient(0, 0, 0, getHeight() * 0.8f, color, Ui.BG, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, getWidth(), getHeight(), paint);
    }
}
