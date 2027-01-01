package ru.vmeste.app;

import java.util.Random;
import javafx.scene.canvas.*;
import javafx.scene.effect.GaussianBlur;
import javafx.scene.paint.*;
import javafx.scene.shape.SVGPath;

/** Внешний вид: туманный лес, «стеклянные» панели, значки. */
final class Look {
    static final String HOME = "M12 3 2 11h3v9h5v-6h4v6h5v-9h3z";
    static final String SEARCH = "M10 3a7 7 0 1 0 4.2 12.6l5 5 1.4-1.4-5-5A7 7 0 0 0 10 3zm0 2a5 5 0 1 1 0 10 5 5 0 0 1 0-10z";
    static final String HEART = "M12 21C5 15 2 12 2 8a5 5 0 0 1 10-2 5 5 0 0 1 10 2c0 4-3 7-10 13z";
    static final String LIST = "M3 5h18v2H3zm0 6h18v2H3zm0 6h12v2H3z";
    static final String CHAT = "M3 4h18v13H8l-5 4z";
    static final String ROOM = "M4 14v-2a8 8 0 0 1 16 0v2h1v6h-5v-6h2v-2a6 6 0 0 0-12 0v2h2v6H3v-6z";
    static final String PLAY = "M7 4l13 8-13 8z";
    static final String PAUSE = "M6 4h4v16H6zm8 0h4v16h-4z";
    static final String NEXT = "M5 4l11 8-11 8zm12 0h3v16h-3z";
    static final String PREV = "M19 4L8 12l11 8zM4 4h3v16H4z";
    static final String MIC = "M12 3a3 3 0 0 0-3 3v5a3 3 0 0 0 6 0V6a3 3 0 0 0-3-3zM6 11a6 6 0 0 0 5 5.9V20H8v2h8v-2h-3v-3.1a6 6 0 0 0 5-5.9h-2a4 4 0 0 1-8 0z";
    static final String PERSON = "M12 3a5 5 0 1 0 0 10 5 5 0 0 0 0-10zM3 21c0-4 4-6 9-6s9 2 9 6z";
    static final String PLUS = "M11 4h2v7h7v2h-7v7h-2v-7H4v-2h7z";

    static final String STAR = "M12 2l3 7 7 .6-5.3 4.7 1.6 7.2L12 17.7 5.7 21.5l1.6-7.2L2 9.6 9 9z";

    static SVGPath icon(String path, double size) {
        SVGPath p = new SVGPath();
        p.setContent(path);
        p.setFill(Color.WHITE);
        p.setScaleX(size / 24);
        p.setScaleY(size / 24);
        return p;
    }

    static Canvas forest(double w, double h) {
        Canvas canvas = new Canvas(w, h);
        GraphicsContext g = canvas.getGraphicsContext2D();
        g.setFill(new LinearGradient(0, 0, 0, 1, true, CycleMethod.NO_CYCLE,
                new Stop(0, Color.web("#6d837e")), new Stop(1, Color.web("#101a18"))));
        g.fillRect(0, 0, w, h);
        Random r = new Random(7);
        String[] shades = {"#506b63", "#38524b", "#263e37", "#162a25", "#0d1c19"};
        for (int layer = 0; layer < shades.length; layer++) {
            double base = h * (0.22 + layer * 0.19), size = w * (0.028 + layer * 0.011);
            g.setFill(Color.web(shades[layer]));
            for (double x = -size; x < w + size; x += size * (0.3 + r.nextDouble() * 0.35)) {
                double tall = size * (1.6 + r.nextDouble() * 1.8), foot = base + r.nextDouble() * size;
                for (int tier = 0; tier < 4; tier++) {
                    double top = foot - tall + tier * tall * 0.18, half = size * (0.16 + tier * 0.11);
                    g.fillPolygon(new double[]{x, x + half, x - half},
                            new double[]{top, top + tall * 0.36, top + tall * 0.36}, 3);
                }
            }
            g.fillRect(0, base + size * 0.5, w, h);
            g.setFill(new LinearGradient(0, base - h * 0.08, 0, base + h * 0.13, false, CycleMethod.NO_CYCLE,
                    new Stop(0, Color.web("#c7d8d3", 0)), new Stop(0.5, Color.web("#c7d8d3", 0.3)),
                    new Stop(1, Color.web("#c7d8d3", 0))));
            g.fillRect(0, base - h * 0.08, w, h * 0.21);
        }
        canvas.setEffect(new GaussianBlur(7));
        return canvas;
    }
}
