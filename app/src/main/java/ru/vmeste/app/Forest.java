package ru.vmeste.app;

import android.content.Context;
import android.graphics.*;
import android.view.View;
import java.util.Random;

/** Фон: туманный лес. Рисуется один раз и запоминается. */
final class Forest extends View {
    private Bitmap picture;

    Forest(Context c) { super(c); }

    @Override protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) return;
        if (picture == null || picture.getWidth() != w / 2 || picture.getHeight() != h / 2) {
            picture = paint(Math.max(1, w / 2), Math.max(1, h / 2));
        }
        canvas.drawBitmap(picture, null, new Rect(0, 0, w, h), new Paint(Paint.FILTER_BITMAP_FLAG));
    }

    private static Bitmap paint(int w, int h) {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0, 0, 0, h, 0xFF5F7570, Ui.BG, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        Random r = new Random(7);
        int[] shades = {0xFF47625A, 0xFF304A43, 0xFF1F352F, 0xFF12231F};
        for (int layer = 0; layer < shades.length; layer++) {
            float base = h * (0.34f + layer * 0.19f);
            p.setShader(null);
            p.setColor(shades[layer]);
            float size = w * (0.07f + layer * 0.025f);
            for (float x = -size; x < w + size; x += size * (0.35f + r.nextFloat() * 0.35f)) {
                float tall = size * (1.6f + r.nextFloat() * 1.8f), foot = base + r.nextFloat() * size;
                Path tree = new Path();
                for (int tier = 0; tier < 4; tier++) {
                    float top = foot - tall + tier * tall * 0.18f, half = size * (0.18f + tier * 0.11f);
                    tree.moveTo(x, top);
                    tree.lineTo(x + half, top + tall * 0.36f);
                    tree.lineTo(x - half, top + tall * 0.36f);
                    tree.close();
                }
                c.drawPath(tree, p);
            }
            c.drawRect(0, base + size * 0.5f, w, h, p);
            // полоса тумана между рядами деревьев
            p.setShader(new LinearGradient(0, base - h * 0.08f, 0, base + h * 0.12f,
                    new int[]{0x00C7D8D3, 0x55C7D8D3, 0x00C7D8D3}, null, Shader.TileMode.CLAMP));
            c.drawRect(0, base - h * 0.08f, w, base + h * 0.12f, p);
        }
        p.setShader(null);
        p.setColor(0x40000000); // чтобы белый текст читался
        c.drawRect(0, 0, w, h, p);
        return b;
    }
}
