package ru.vmeste.app;

import android.content.Context;
import android.graphics.*;
import android.os.SystemClock;
import android.view.View;

/** Фон с медленно плывущими цветными пятнами. */
final class Aurora extends View {
    private final Paint paint = new Paint();
    private final int[] colors = {0x668B5CF6, 0x55EC4899, 0x3322D3EE};
    private final RadialGradient[] spots = new RadialGradient[3];
    private final Matrix matrix = new Matrix();
    private float radius;

    Aurora(Context c) { super(c); }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        radius = Math.max(w, h) * 0.55f;
        for (int i = 0; i < 3; i++) {
            spots[i] = new RadialGradient(0, 0, Math.max(1, radius), colors[i], colors[i] & 0x00FFFFFF,
                    Shader.TileMode.CLAMP);
        }
    }

    @Override protected void onDraw(Canvas canvas) {
        canvas.drawColor(Ui.BG);
        double t = SystemClock.uptimeMillis() / 6000.0;
        for (int i = 0; i < 3; i++) {
            float x = (float) (getWidth() * (0.5 + 0.45 * Math.sin(t * (1 + i * 0.3) + i * 2.1)));
            float y = (float) (getHeight() * (0.2 + i * 0.3 + 0.12 * Math.cos(t * 0.8 + i)));
            matrix.setTranslate(x, y);
            spots[i].setLocalMatrix(matrix);
            paint.setShader(spots[i]);
            canvas.drawCircle(x, y, radius, paint);
        }
        postInvalidateDelayed(50);
    }
}
