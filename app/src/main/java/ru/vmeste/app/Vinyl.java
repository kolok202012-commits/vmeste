package ru.vmeste.app;

import android.content.Context;
import android.graphics.*;
import android.os.SystemClock;
import android.view.View;

/** Пластинка с обложкой: крутится, пока играет музыка. */
final class Vinyl extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix matrix = new Matrix();
    private Bitmap cover;
    private BitmapShader shader;
    private boolean spinning;
    private float angle, speed;
    private long last;

    Vinyl(Context c) { super(c); }

    void setCover(Bitmap b) {
        if (b == cover) return;
        cover = b;
        shader = b == null ? null : new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        setAlpha(0.3f);
        animate().alpha(1f).setDuration(450).start();
        invalidate();
    }

    void setSpinning(boolean on) {
        if (on == spinning) return;
        spinning = on;
        last = 0;
        invalidate();
    }

    @Override protected void onMeasure(int w, int h) {
        int side = Math.min(MeasureSpec.getSize(w), Ui.dp(getContext(), 290));
        setMeasuredDimension(MeasureSpec.getSize(w), side);
    }

    @Override protected void onDraw(Canvas canvas) {
        long now = SystemClock.uptimeMillis();
        float dt = last == 0 ? 0 : Math.min(100, now - last) / 1000f;
        last = now;
        // плавный разгон и остановка
        speed += ((spinning ? 24f : 0f) - speed) * Math.min(1f, dt * 3f);
        angle = (angle + speed * dt) % 360f;

        float cx = getWidth() / 2f, cy = getHeight() / 2f, r = Math.min(cx, cy) - Ui.dp(getContext(), 6);
        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
        paint.setShadowLayer(Ui.dp(getContext(), 18), 0, 0, 0x888B5CF6);
        paint.setColor(0x66000000);
        canvas.drawCircle(cx, cy, r, paint);
        paint.clearShadowLayer();

        canvas.save();
        canvas.rotate(angle, cx, cy);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.5f);
        paint.setColor(0x22FFFFFF);
        for (int i = 1; i <= 5; i++) canvas.drawCircle(cx, cy, r * (0.68f + i * 0.055f), paint);
        paint.setStyle(Paint.Style.FILL);
        float inner = r * 0.68f;
        if (shader != null) {
            float scale = inner * 2 / Math.min(cover.getWidth(), cover.getHeight());
            matrix.setScale(scale, scale);
            matrix.postTranslate(cx - cover.getWidth() * scale / 2, cy - cover.getHeight() * scale / 2);
            shader.setLocalMatrix(matrix);
            paint.setShader(shader);
        } else {
            paint.setShader(new SweepGradient(cx, cy, new int[]{Ui.VIOLET, Ui.PINK, Ui.CYAN, Ui.VIOLET}, null));
        }
        canvas.drawCircle(cx, cy, inner, paint);
        paint.setShader(null);
        paint.setColor(Ui.BG);
        canvas.drawCircle(cx, cy, r * 0.09f, paint);
        paint.setColor(0x33FFFFFF);
        canvas.drawArc(cx - r * 0.9f, cy - r * 0.9f, cx + r * 0.9f, cy + r * 0.9f, -60, 40, true, paint);
        canvas.restore();
        if (spinning || speed > 0.3f) postInvalidateDelayed(16);
    }
}
