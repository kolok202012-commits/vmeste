package ru.vmeste.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.SystemClock;
import android.text.Layout;
import android.widget.TextView;

/**
 * Строка песни. Пока она звучит, спетая часть заливается белым слева направо,
 * а подсветка слова плавно переезжает от слова к слову.
 */
final class LyricLine extends TextView {
    private final Lyrics.Line line;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF pill = new RectF(), target = new RectF(), clip = new RectF();
    private boolean active;
    private long pos, drawnAt;
    private float glow, pillAlpha; // 0..1

    LyricLine(Context c, Lyrics.Line line) {
        super(c);
        this.line = line;
        setText(line.text.isEmpty() ? "♪" : line.text);
    }

    void setActive(boolean on) {
        active = on;
        invalidate();
    }

    /** Время песни; вызывается каждый кадр у звучащей строки. */
    void at(long ms) {
        if (ms == pos) return;
        pos = ms;
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        Layout layout = getLayout();
        long now = SystemClock.uptimeMillis();
        float dt = Math.min(64, now - drawnAt);
        drawnAt = now;
        float wantGlow = active ? 1 : 0;
        glow = approach(glow, wantGlow, dt, 120);
        float d = getResources().getDisplayMetrics().density;
        if (glow > 0.01f) {
            fill.setColor((int) (0x1C * glow) << 24 | 0xFFFFFF);
            canvas.drawRoundRect(0, 0, getWidth(), getHeight(), 14 * d, 14 * d, fill);
        }

        int word = !active || line.text.isEmpty() ? -1 : Lyrics.wordAt(line, pos);
        boolean moving = glow != wantGlow;
        if (layout != null && word >= 0) {
            long[] w = line.words.get(word);
            int from = (int) w[1], to = (int) w[2];
            int row = layout.getLineForOffset(from);
            float x0 = layout.getPrimaryHorizontal(from);
            float x1 = x0 + getPaint().measureText(line.text, from, to);
            target.set(x0 - 4 * d, layout.getLineTop(row), x1 + 4 * d, layout.getLineBottom(row));
            // на новой строчке подсветка появляется заново, а не летит по диагонали
            if (pillAlpha < 0.05f || Math.abs(pill.top - target.top) > 1) {
                pill.set(target);
                pillAlpha = 0.05f;
            } else {
                float k = 1 - (float) Math.exp(-dt / 60);
                pill.left += (target.left - pill.left) * k;
                pill.right += (target.right - pill.right) * k;
            }
            pillAlpha = approach(pillAlpha, 1, dt, 90);
            moving |= pillAlpha < 1 || Math.abs(pill.right - target.right) > 0.5f;
        } else {
            pillAlpha = approach(pillAlpha, 0, dt, 90);
            moving |= pillAlpha > 0;
        }

        canvas.save();
        canvas.translate(getTotalPaddingLeft(), getTotalPaddingTop());
        if (pillAlpha > 0.01f) {
            fill.setColor((int) (0x4D * pillAlpha) << 24 | 0xFFFFFF);
            canvas.drawRoundRect(pill, 8 * d, 8 * d, fill);
        }
        if (layout != null) {
            boolean sweeping = active && !line.text.isEmpty() && !line.words.isEmpty() && pos < line.end;
            getPaint().setColor(sweeping ? 0x80FFFFFF : 0xFFFFFFFF);
            layout.draw(canvas);
            if (sweeping) {
                getPaint().setColor(0xFFFFFFFF);
                sung(canvas, layout);
            }
        }
        canvas.restore();
        if (moving) postInvalidateOnAnimation();
    }

    /** Перерисовывает белым только уже спетое. */
    private void sung(Canvas canvas, Layout layout) {
        int word = Lyrics.wordAt(line, pos);
        if (word < 0) return;
        long[] w = line.words.get(word);
        int from = (int) w[1], to = (int) w[2];
        int row = layout.getLineForOffset(from);
        float x = layout.getPrimaryHorizontal(from)
                + getPaint().measureText(line.text, from, to) * Lyrics.progress(line, word, pos);
        for (int i = 0; i <= row; i++) {
            canvas.save();
            clip.set(0, layout.getLineTop(i), i < row ? layout.getWidth() : x, layout.getLineBottom(i));
            canvas.clipRect(clip);
            layout.draw(canvas);
            canvas.restore();
        }
    }

    private static float approach(float value, float to, float dt, float time) {
        float next = value + (to - value) * (1 - (float) Math.exp(-dt / time));
        return Math.abs(to - next) < 0.01f ? to : next;
    }
}
