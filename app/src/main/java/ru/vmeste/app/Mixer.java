package ru.vmeste.app;

import java.util.*;

/** Складывает голоса нескольких людей в один поток и сглаживает неровности сети. */
public final class Mixer {
    static final int BLOCK = 1600, START = 2, LIMIT = 8;

    private static final class Line {
        final ArrayDeque<short[]> blocks = new ArrayDeque<>();
        boolean started;
        int waited;
    }

    private final Map<String, Line> lines = new HashMap<>();

    public synchronized void add(String who, short[] pcm) {
        if (pcm.length != BLOCK || (!lines.containsKey(who) && lines.size() >= 8)) return;
        Line l = lines.computeIfAbsent(who, k -> new Line());
        if (l.blocks.size() >= LIMIT) l.blocks.removeFirst(); // не копим задержку
        l.blocks.add(pcm);
    }

    /** Следующие 100 мс общего звука или null, если говорить некому. */
    public synchronized short[] next() {
        int[] sum = null;
        for (Iterator<Line> it = lines.values().iterator(); it.hasNext(); ) {
            Line l = it.next();
            // ждём небольшой запас; короткую реплику проигрываем и без него
            if (!l.started && l.blocks.size() < START && ++l.waited < 3) continue;
            l.started = true;
            short[] b = l.blocks.pollFirst();
            if (b == null) {
                it.remove();
                continue;
            }
            if (sum == null) sum = new int[BLOCK];
            for (int i = 0; i < BLOCK; i++) sum[i] += b[i];
        }
        if (sum == null) return null;
        short[] out = new short[BLOCK];
        for (int i = 0; i < BLOCK; i++) out[i] = (short) Math.max(-32768, Math.min(32767, sum[i]));
        return out;
    }
}
