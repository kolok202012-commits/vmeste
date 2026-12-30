package ru.vmeste.app;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import javax.net.ssl.*;

/** Минимальный клиент MQTT 3.1.1 (только QoS 0) с переподключением. */
public final class Mqtt {
    public interface Listener {
        void onMessage(String topic, byte[] payload);
        void onConnection(boolean connected);
    }

    private final String host;
    private final int port;
    private final boolean tls;
    private final ExecutorService writer = Executors.newSingleThreadExecutor();
    private final ScheduledExecutorService pinger = Executors.newSingleThreadScheduledExecutor();
    private volatile boolean closed;
    private volatile Socket socket;
    private volatile OutputStream out;
    private String[] topics;
    private Listener listener;

    public Mqtt(String host, int port, boolean tls) {
        this.host = host;
        this.port = port;
        this.tls = tls;
    }

    public void start(String subscribeTopic, Listener l) { start(l, subscribeTopic); }

    public void start(Listener l, String... subscribeTopics) {
        topics = subscribeTopics;
        listener = l;
        Thread t = new Thread(this::loop, "mqtt");
        t.setDaemon(true);
        t.start();
        pinger.scheduleWithFixedDelay(() -> send(new byte[]{(byte) 0xC0, 0}), 25, 25, TimeUnit.SECONDS);
    }

    private volatile boolean ready;

    public boolean ready() { return ready; }

    public void publish(String to, byte[] payload) { publish(to, payload, false); }

    /** retain: сервер сохранит сообщение и отдаст при подключении; пустое стирает. */
    public void publish(String to, byte[] payload, boolean retain) {
        try {
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            string(body, to);
            body.write(payload);
            send(packet(retain ? 0x31 : 0x30, body.toByteArray()));
        } catch (IOException ignored) { }
    }

    public void close() {
        send(new byte[]{(byte) 0xE0, 0});
        closed = true;
        pinger.shutdownNow();
        writer.execute(this::drop);
        writer.shutdown();
    }

    private void send(byte[] data) {
        try {
            writer.execute(() -> {
                OutputStream o = out;
                if (o == null) return;
                try {
                    o.write(data);
                    o.flush();
                } catch (IOException e) {
                    drop();
                }
            });
        } catch (RejectedExecutionException ignored) { }
    }

    private void drop() {
        out = null;
        ready = false;
        Socket s = socket;
        if (s != null) try { s.close(); } catch (IOException ignored) { }
    }

    private void loop() {
        long pause = 1000;
        while (!closed) {
            try {
                Socket s = new Socket();
                socket = s;
                s.connect(new InetSocketAddress(host, port), 10000);
                if (tls) {
                    SSLSocket ssl = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault())
                            .createSocket(s, host, port, true);
                    SSLParameters p = ssl.getSSLParameters();
                    p.setEndpointIdentificationAlgorithm("HTTPS"); // проверка имени сервера
                    ssl.setSSLParameters(p);
                    ssl.startHandshake();
                    s = ssl;
                    socket = s;
                }
                s.setSoTimeout(70000);
                DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
                OutputStream o = s.getOutputStream();

                ByteArrayOutputStream c = new ByteArrayOutputStream();
                string(c, "MQTT");
                c.write(4);
                c.write(2);      // чистая сессия
                c.write(0);
                c.write(60);     // keep-alive, секунды
                string(c, "vm" + Long.toHexString(ThreadLocalRandom.current().nextLong()));
                o.write(packet(0x10, c.toByteArray()));
                o.flush();
                if ((in.readUnsignedByte() >> 4) != 2) throw new IOException("no CONNACK");
                byte[] ack = new byte[length(in)];
                in.readFully(ack);
                if (ack.length < 2 || ack[1] != 0) throw new IOException("connection refused");

                ByteArrayOutputStream sub = new ByteArrayOutputStream();
                sub.write(0);
                sub.write(1);
                for (String topic : topics) {
                    string(sub, topic);
                    sub.write(0);
                }
                o.write(packet(0x82, sub.toByteArray()));
                o.flush();
                out = o;
                pause = 1000;

                while (!closed) {
                    int first = in.readUnsignedByte();
                    int len = length(in);
                    if (len > 1024 * 1024) throw new IOException("packet too large");
                    byte[] body = new byte[len];
                    in.readFully(body);
                    int type = first >> 4;
                    if (type == 9) { // подписка подтверждена
                        ready = true;
                        listener.onConnection(true);
                    }
                    if (type == 3) {
                        int tl = ((body[0] & 0xff) << 8) | (body[1] & 0xff);
                        int from = 2 + tl + (((first >> 1) & 3) > 0 ? 2 : 0);
                        byte[] payload = new byte[len - from];
                        System.arraycopy(body, from, payload, 0, payload.length);
                        listener.onMessage(new String(body, 2, tl, StandardCharsets.UTF_8), payload);
                    }
                }
            } catch (Exception e) {
                // обрыв связи: переподключаемся ниже
            }
            drop();
            if (closed) break;
            listener.onConnection(false);
            try { Thread.sleep(pause); } catch (InterruptedException e) { break; }
            pause = Math.min(pause * 2, 15000);
        }
    }

    private static void string(OutputStream o, String s) throws IOException {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        o.write(b.length >> 8);
        o.write(b.length & 0xff);
        o.write(b);
    }

    private static byte[] packet(int header, byte[] body) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(header);
        int n = body.length;
        do {
            int d = n % 128;
            n /= 128;
            o.write(n > 0 ? d | 0x80 : d);
        } while (n > 0);
        o.write(body);
        return o.toByteArray();
    }

    private static int length(DataInputStream in) throws IOException {
        int value = 0, mult = 1;
        for (int i = 0; i < 4; i++) {
            int d = in.readUnsignedByte();
            value += (d & 127) * mult;
            if ((d & 128) == 0) return value;
            mult *= 128;
        }
        throw new IOException("bad length");
    }
}
