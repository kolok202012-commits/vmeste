package ru.vmeste.app;

import android.content.Context;
import android.graphics.*;
import android.os.SystemClock;
import android.view.View;

/** Круглая кнопка с нарисованным значком. */
final class IconButton extends View {
    static final int PLAY = 0, PAUSE = 1, NEXT = 2, PREV = 3, MIC = 4, PLUS = 5, CHAT = 6, SEND = 7;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final boolean accent;
    private int icon;
    private boolean active;

    IconButton(Context c, int icon, boolean accent, String description, Runnable click) {
        super(c);
        this.icon = icon;
        this.accent = accent;
        setContentDescription(description);
        setClickable(true);
        setOnClickListener(v -> click.run());
        Ui.springy(this);
    }

    void setIcon(int i) {
        if (i == icon) return;
        icon = i;
        setRotation(-60);
        animate().rotation(0).setDuration(220).start();
        invalidate();
    }

    /** Включённое состояние: вокруг расходятся волны. */
    void setActive(boolean on) {
        if (on == active) return;
        active = on;
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        float cx = getWidth() / 2f, cy = getHeight() / 2f, r = Math.min(cx, cy) * 0.82f;
        paint.setStyle(Paint.Style.FILL);
        if (active) {
            float k = (SystemClock.uptimeMillis() % 1200) / 1200f;
            paint.setShader(null);
            paint.setColor(Ui.PINK);
            paint.setAlpha((int) (110 * (1 - k)));
            canvas.drawCircle(cx, cy, r + (Math.min(cx, cy) - r) * k, paint);
            paint.setAlpha(255);
        }
        if (accent || active) {
            paint.setShader(new LinearGradient(cx - r, cy - r, cx + r, cy + r, Ui.VIOLET, Ui.PINK,
                    Shader.TileMode.CLAMP));
        } else {
            paint.setShader(null);
            paint.setColor(0x26FFFFFF);
        }
        canvas.drawCircle(cx, cy, r, paint);
        paint.setShader(null);
        paint.setColor(Ui.TEXT);

        float s = r * 0.42f;
        Path p = new Path();
        switch (icon) {
            case PLAY:
                triangle(p, cx - s * 0.6f, cy, s * 1.5f, s);
                break;
            case PAUSE:
                p.addRoundRect(cx - s * 0.75f, cy - s, cx - s * 0.2f, cy + s, 6, 6, Path.Direction.CW);
                p.addRoundRect(cx + s * 0.2f, cy - s, cx + s * 0.75f, cy + s, 6, 6, Path.Direction.CW);
                break;
            case NEXT:
                triangle(p, cx - s * 0.8f, cy, s * 1.3f, s * 0.85f);
                p.addRect(cx + s * 0.55f, cy - s * 0.85f, cx + s * 0.85f, cy + s * 0.85f, Path.Direction.CW);
                break;
            case PREV:
                triangle(p, cx + s * 0.8f, cy, -s * 1.3f, s * 0.85f);
                p.addRect(cx - s * 0.85f, cy - s * 0.85f, cx - s * 0.55f, cy + s * 0.85f, Path.Direction.CW);
                break;
            case MIC:
                p.addRoundRect(cx - s * 0.38f, cy - s, cx + s * 0.38f, cy + s * 0.3f, s * 0.38f, s * 0.38f,
                        Path.Direction.CW);
                canvas.drawPath(p, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(s * 0.18f);
                canvas.drawArc(cx - s * 0.68f, cy - s * 0.6f, cx + s * 0.68f, cy + s * 0.62f, 0, 180, false, paint);
                canvas.drawLine(cx, cy + s * 0.62f, cx, cy + s, paint);
                p.reset();
                break;
            case PLUS:
                p.addRoundRect(cx - s, cy - s * 0.14f, cx + s, cy + s * 0.14f, 6, 6, Path.Direction.CW);
                p.addRoundRect(cx - s * 0.14f, cy - s, cx + s * 0.14f, cy + s, 6, 6, Path.Direction.CW);
                break;
            case CHAT:
                p.addRoundRect(cx - s, cy - s * 0.8f, cx + s, cy + s * 0.5f, s * 0.4f, s * 0.4f, Path.Direction.CW);
                p.moveTo(cx - s * 0.5f, cy + s * 0.4f);
                p.lineTo(cx - s * 0.7f, cy + s);
                p.lineTo(cx, cy + s * 0.4f);
                p.close();
                break;
            default:
                triangle(p, cx - s * 0.7f, cy, s * 1.7f, s * 0.9f);
                break;
        }
        canvas.drawPath(p, paint);
        if (active) postInvalidateDelayed(30);
    }

    private static void triangle(Path p, float x, float y, float width, float half) {
        p.moveTo(x, y - half);
        p.lineTo(x + width, y);
        p.lineTo(x, y + half);
        p.close();
    }
}
