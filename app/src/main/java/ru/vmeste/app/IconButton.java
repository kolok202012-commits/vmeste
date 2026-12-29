package ru.vmeste.app;

import android.content.Context;
import android.graphics.*;
import android.os.SystemClock;
import android.view.View;

/** Круглая кнопка с нарисованным значком. */
final class IconButton extends View {
    static final int PLAY = 0, PAUSE = 1, NEXT = 2, PREV = 3, MIC = 4, PLUS = 5, CHAT = 6, SEND = 7,
            QUEUE = 8, PEOPLE = 9, CHECK = 10, HEART = 11, SEARCH = 12, BELL = 13,
            REWIND = 14, FORWARD = 15, STAR = 16, SPEAKER = 17;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final boolean accent;
    private int icon;
    private boolean active, plain, filled;
    private int tint = Ui.TEXT;

    IconButton(Context c, int icon, boolean accent, String description, Runnable click) {
        super(c);
        this.icon = icon;
        this.accent = accent;
        setContentDescription(description);
        setClickable(true);
        setOnClickListener(v -> click.run());
        Ui.springy(this);
    }

    /** Только значок, без круга. */
    void flat() {
        plain = true;
        invalidate();
    }

    void tint(int color) {
        tint = color;
        invalidate();
    }

    void setActiveColor(boolean on) {
        filled = on;
        invalidate();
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
        if (accent || active || filled) {
            paint.setShader(new LinearGradient(cx - r, cy - r, cx + r, cy + r, Ui.VIOLET, Ui.PINK,
                    Shader.TileMode.CLAMP));
        } else {
            paint.setShader(null);
            paint.setColor(0x26FFFFFF);
        }
        if (!plain) canvas.drawCircle(cx, cy, r, paint);
        paint.setShader(null);
        paint.setColor(tint);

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
            case QUEUE:
                for (int i = -1; i <= 1; i++) {
                    p.addRoundRect(cx - s, cy + i * s * 0.65f - s * 0.12f, cx + s, cy + i * s * 0.65f + s * 0.12f,
                            6, 6, Path.Direction.CW);
                }
                break;
            case PEOPLE:
                p.addCircle(cx, cy - s * 0.45f, s * 0.45f, Path.Direction.CW);
                p.addRoundRect(cx - s * 0.85f, cy + s * 0.2f, cx + s * 0.85f, cy + s, s * 0.45f, s * 0.45f,
                        Path.Direction.CW);
                break;
            case CHECK:
            case SEARCH:
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(s * 0.24f);
                paint.setStrokeCap(Paint.Cap.ROUND);
                if (icon == CHECK) {
                    canvas.drawLine(cx - s * 0.75f, cy, cx - s * 0.2f, cy + s * 0.55f, paint);
                    canvas.drawLine(cx - s * 0.2f, cy + s * 0.55f, cx + s * 0.8f, cy - s * 0.55f, paint);
                } else {
                    canvas.drawCircle(cx - s * 0.2f, cy - s * 0.2f, s * 0.65f, paint);
                    canvas.drawLine(cx + s * 0.3f, cy + s * 0.3f, cx + s * 0.9f, cy + s * 0.9f, paint);
                }
                paint.setStyle(Paint.Style.FILL);
                break;
            case HEART:
                p.moveTo(cx, cy + s * 0.9f);
                p.cubicTo(cx - s * 1.8f, cy - s * 0.3f, cx - s * 0.6f, cy - s * 1.4f, cx, cy - s * 0.4f);
                p.cubicTo(cx + s * 0.6f, cy - s * 1.4f, cx + s * 1.8f, cy - s * 0.3f, cx, cy + s * 0.9f);
                break;
            case FORWARD:
                triangle(p, cx - s * 1.25f, cy, s * 1.25f, s * 0.8f);
                triangle(p, cx, cy, s * 1.25f, s * 0.8f);
                break;
            case REWIND:
                triangle(p, cx + s * 1.25f, cy, -s * 1.25f, s * 0.8f);
                triangle(p, cx, cy, -s * 1.25f, s * 0.8f);
                break;
            case STAR:
                for (int i = 0; i < 10; i++) {
                    double angle = Math.PI * i / 5 - Math.PI / 2;
                    float far = s * (i % 2 == 0 ? 1.15f : 0.5f);
                    float x = cx + far * (float) Math.cos(angle), y = cy + far * (float) Math.sin(angle);
                    if (i == 0) p.moveTo(x, y);
                    else p.lineTo(x, y);
                }
                p.close();
                break;
            case SPEAKER:
                p.addRect(cx - s * 0.8f, cy - s * 0.35f, cx - s * 0.2f, cy + s * 0.35f, Path.Direction.CW);
                p.moveTo(cx - s * 0.3f, cy - s * 0.35f);
                p.lineTo(cx + s * 0.35f, cy - s * 0.9f);
                p.lineTo(cx + s * 0.35f, cy + s * 0.9f);
                p.lineTo(cx - s * 0.3f, cy + s * 0.35f);
                p.close();
                break;
            case BELL:
                p.addRoundRect(cx - s * 0.65f, cy - s * 0.8f, cx + s * 0.65f, cy + s * 0.5f, s * 0.65f, s * 0.65f,
                        Path.Direction.CW);
                p.addRect(cx - s * 0.9f, cy + s * 0.25f, cx + s * 0.9f, cy + s * 0.55f, Path.Direction.CW);
                p.addCircle(cx, cy + s * 0.8f, s * 0.22f, Path.Direction.CW);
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
