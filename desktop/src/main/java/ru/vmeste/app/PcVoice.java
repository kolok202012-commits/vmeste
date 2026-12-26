package ru.vmeste.app;

import java.io.*;
import javax.sound.sampled.*;

/** Голос в комнате на компьютере: тот же формат, что у телефона. */
final class PcVoice implements Mqtt.Listener {
    private static final int BLOCK = Mixer.BLOCK, SILENCE = 350;
    private static final AudioFormat FORMAT = new AudioFormat(16000, 16, 1, true, false);

    private final Crypto crypto;
    private final Mqtt mqtt;
    private final String myId;
    private final Mixer mixer = new Mixer();
    private volatile boolean closed, recording;
    private volatile long heard;

    PcVoice(Crypto crypto, Mqtt mqtt, String myId) {
        this.crypto = crypto;
        this.mqtt = mqtt;
        this.myId = myId;
        mqtt.start(crypto.topic + "/voice", this);
        Thread t = new Thread(this::play, "voice-play");
        t.setDaemon(true);
        t.start();
    }

    boolean recording() { return recording; }

    boolean speaking() { return System.currentTimeMillis() - heard < 700; }

    boolean startRecording() {
        if (recording) return true;
        TargetDataLine line;
        try {
            line = AudioSystem.getTargetDataLine(FORMAT);
            line.open(FORMAT, BLOCK * 8);
        } catch (Exception e) {
            return false;
        }
        recording = true;
        Thread t = new Thread(() -> {
            int[] state = {0, 0};
            byte[] raw = new byte[BLOCK * 2];
            short[] pcm = new short[BLOCK];
            int tail = 0;
            line.start();
            try {
                while (recording && !closed) {
                    if (line.read(raw, 0, raw.length) < raw.length) continue;
                    long energy = 0;
                    for (int i = 0; i < BLOCK; i++) {
                        pcm[i] = (short) ((raw[i * 2] & 0xff) | raw[i * 2 + 1] << 8);
                        energy += (long) pcm[i] * pcm[i];
                    }
                    if (Math.sqrt(energy / (double) BLOCK) > SILENCE) {
                        tail = 5;
                        heard = System.currentTimeMillis();
                    } else if (tail == 0) {
                        continue;
                    } else {
                        tail--;
                    }
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                    DataOutputStream o = new DataOutputStream(bytes);
                    o.writeUTF(myId);
                    o.write(Adpcm.encode(pcm, state));
                    mqtt.publish(crypto.topic + "/voice", crypto.sealBytes(bytes.toByteArray()));
                }
            } catch (Exception ignored) {
            } finally {
                recording = false;
                line.close();
            }
        }, "voice-record");
        t.setDaemon(true);
        t.start();
        return true;
    }

    void stopRecording() { recording = false; }

    @Override public void onMessage(String topic, byte[] payload) {
        try {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(crypto.openBytes(payload)));
            String from = in.readUTF();
            if (from.equals(myId)) return;
            byte[] data = new byte[in.available()];
            in.readFully(data);
            mixer.add(from, Adpcm.decode(data));
        } catch (Exception ignored) { }
    }

    @Override public void onConnection(boolean connected) { }

    private void play() {
        SourceDataLine out = null;
        try {
            while (!closed) {
                short[] block = mixer.next();
                if (block == null) {
                    Thread.sleep(40);
                    continue;
                }
                if (out == null) {
                    out = AudioSystem.getSourceDataLine(FORMAT);
                    out.open(FORMAT, BLOCK * 4);
                    out.start();
                }
                heard = System.currentTimeMillis();
                byte[] raw = new byte[block.length * 2];
                for (int i = 0; i < block.length; i++) {
                    raw[i * 2] = (byte) block[i];
                    raw[i * 2 + 1] = (byte) (block[i] >> 8);
                }
                out.write(raw, 0, raw.length);
            }
        } catch (Exception ignored) {
        } finally {
            if (out != null) out.close();
        }
    }

    void close() {
        recording = false;
        closed = true;
        mqtt.close();
    }
}
