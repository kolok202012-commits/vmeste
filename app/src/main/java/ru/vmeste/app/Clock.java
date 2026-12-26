package ru.vmeste.app;

import java.net.*;

/** Общее время комнаты: поправка часов телефона по NTP. */
public final class Clock {
    private volatile long offset;

    public long now() { return System.currentTimeMillis() + offset; }

    /** Сетевой вызов. Возвращает false, если ни один сервер не ответил. */
    public boolean sync() {
        for (String host : new String[]{"pool.ntp.org", "time.google.com", "ntp1.vniiftri.ru"}) {
            long bestDelay = Long.MAX_VALUE, best = 0;
            for (int i = 0; i < 3; i++) {
                try (DatagramSocket s = new DatagramSocket()) {
                    s.setSoTimeout(1500);
                    byte[] b = new byte[48];
                    b[0] = 0x1B;
                    long t1 = System.currentTimeMillis();
                    s.send(new DatagramPacket(b, 48, InetAddress.getByName(host), 123));
                    s.receive(new DatagramPacket(b, 48));
                    long t4 = System.currentTimeMillis();
                    long t2 = time(b, 32), t3 = time(b, 40);
                    long delay = (t4 - t1) - (t3 - t2);
                    if (delay < bestDelay) {
                        bestDelay = delay;
                        best = ((t2 - t1) + (t3 - t4)) / 2;
                    }
                } catch (Exception ignored) { }
            }
            if (bestDelay != Long.MAX_VALUE) { offset = best; return true; }
        }
        return false;
    }

    private static long time(byte[] b, int at) {
        long sec = 0, frac = 0;
        for (int i = 0; i < 4; i++) {
            sec = (sec << 8) | (b[at + i] & 0xff);
            frac = (frac << 8) | (b[at + 4 + i] & 0xff);
        }
        return (sec - 2208988800L) * 1000 + (frac * 1000 >>> 32);
    }
}
