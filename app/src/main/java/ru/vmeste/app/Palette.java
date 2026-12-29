package ru.vmeste.app;

/** Два главных цвета обложки для фона: верхней и нижней половины. */
final class Palette {
    static final int[] PLAIN = {0xFF2C4A42, 0xFF1D332D};

    static int[] of(int[] pixels, int width, int height) {
        return new int[]{dominant(pixels, 0, width * (height / 2)),
                dominant(pixels, width * (height / 2), width * height)};
    }

    /** Средний цвет, где яркие и насыщенные точки важнее чёрных и серых. */
    private static int dominant(int[] p, int from, int to) {
        double r = 0, g = 0, b = 0, sum = 0;
        for (int i = from; i < to; i++) {
            int cr = p[i] >> 16 & 255, cg = p[i] >> 8 & 255, cb = p[i] & 255;
            int max = Math.max(cr, Math.max(cg, cb)), min = Math.min(cr, Math.min(cg, cb));
            double w = 0.02 + (max == 0 ? 0 : (max - min) / (double) max) * (max / 255.0);
            r += cr * w;
            g += cg * w;
            b += cb * w;
            sum += w;
        }
        if (sum == 0) return PLAIN[0];
        r /= sum;
        g /= sum;
        b /= sum;
        // ни слишком темно, ни так светло, что белый текст не виден
        double max = Math.max(1, Math.max(r, Math.max(g, b)));
        double k = Math.max(70, Math.min(150, max)) / max;
        return 0xFF000000 | (int) (r * k) << 16 | (int) (g * k) << 8 | (int) (b * k);
    }
}
