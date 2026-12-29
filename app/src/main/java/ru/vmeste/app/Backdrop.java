package ru.vmeste.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.*;
import android.view.View;

/** Фон плеера: плавно перекрашивается под цвета обложки. */
final class Backdrop extends View {
    private final Paint paint = new Paint();
    private final ArgbBlend blend = new ArgbBlend();
    private int top = Palette.PLAIN[0], low = Palette.PLAIN[1];
    private ValueAnimator running;

    Backdrop(Context c) { super(c); }

    void follow(Bitmap cover) {
        int[] target = Palette.PLAIN;
        if (cover != null) {
            Bitmap small = Bitmap.createScaledBitmap(cover, 16, 16, true);
            int[] pixels = new int[256];
            small.getPixels(pixels, 0, 16, 0, 0, 16, 16);
            target = Palette.of(pixels, 16, 16);
        }
        if (running != null) running.cancel();
        int fromTop = top, fromLow = low, toTop = target[0], toLow = target[1];
        running = ValueAnimator.ofFloat(0, 1);
        running.setDuration(900);
        running.addUpdateListener(a -> {
            float k = (Float) a.getAnimatedValue();
            top = blend.mix(k, fromTop, toTop);
            low = blend.mix(k, fromLow, toLow);
            invalidate();
        });
        running.start();
    }

    private static final class ArgbBlend {
        private final android.animation.ArgbEvaluator e = new android.animation.ArgbEvaluator();
        int mix(float k, int a, int b) { return (Integer) e.evaluate(k, a, b); }
    }

    @Override protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        paint.setShader(null);
        paint.setColor(0xFF0C0C0E);
        canvas.drawRect(0, 0, w, h, paint);
        // два размытых пятна цветов обложки на тёмном
        glow(canvas, w * 0.15f, h * 0.22f, Math.max(w, h) * 0.65f, top);
        glow(canvas, w * 0.9f, h * 0.68f, Math.max(w, h) * 0.6f, low);
    }

    private void glow(Canvas canvas, float x, float y, float radius, int color) {
        paint.setColor(0xFF000000);
        paint.setShader(new RadialGradient(x, y, radius, color, color & 0x00FFFFFF, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, getWidth(), getHeight(), paint);
    }
}
