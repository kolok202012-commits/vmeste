package ru.vmeste.app;

import android.annotation.SuppressLint;
import android.media.*;
import android.media.audiofx.*;
import java.io.*;

/** Голосовой разговор в комнате: несколько человек сразу, с подавлением эха и шума. */
public final class Voice implements Mqtt.Listener {
    private static final int RATE = 16000, BLOCK = Mixer.BLOCK;
    private static final int SILENCE = 350; // тише этого не отправляем: меньше эха и трафика

    private final Crypto crypto;
    private final Mqtt mqtt;
    private final String myId;
    private final Mixer mixer = new Mixer();
    private volatile boolean closed, recording;
    private volatile long heard;

    public Voice(Crypto crypto, Mqtt mqtt, String myId) {
        this.crypto = crypto;
        this.mqtt = mqtt;
        this.myId = myId;
        mqtt.start(crypto.topic + "/voice", this);
        Thread t = new Thread(this::playLoop, "voice-play");
        t.setDaemon(true);
        t.start();
    }

    public boolean recording() { return recording; }

    /** Звучала ли речь только что: тогда музыку делаем тише. */
    public boolean speaking() { return System.currentTimeMillis() - heard < 700; }

    /** Вызывать только после разрешения на микрофон. */
    @SuppressLint("MissingPermission")
    public boolean startRecording() {
        if (recording) return true;
        int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        // режим связи включает встроенную в телефон обработку голоса
        AudioRecord rec = new AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, BLOCK * 4));
        if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
            rec.release();
            return false;
        }
        recording = true;
        new Thread(() -> {
            AcousticEchoCanceler echo = AcousticEchoCanceler.isAvailable()
                    ? AcousticEchoCanceler.create(rec.getAudioSessionId()) : null;
            if (echo != null) echo.setEnabled(true);
            NoiseSuppressor noise = NoiseSuppressor.isAvailable()
                    ? NoiseSuppressor.create(rec.getAudioSessionId()) : null;
            if (noise != null) noise.setEnabled(true);
            int[] state = {0, 0};
            short[] pcm = new short[BLOCK];
            int tail = 0;
            try {
                rec.startRecording();
                while (recording && !closed) {
                    int got = 0;
                    while (got < BLOCK && recording) {
                        int n = rec.read(pcm, got, BLOCK - got);
                        if (n <= 0) return;
                        got += n;
                    }
                    if (got < BLOCK) return;
                    long energy = 0;
                    for (short s : pcm) energy += (long) s * s;
                    if (Math.sqrt(energy / (double) BLOCK) > SILENCE) {
                        tail = 5; // не обрезаем концы слов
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
                if (echo != null) echo.release();
                if (noise != null) noise.release();
                rec.release();
            }
        }, "voice-record").start();
        return true;
    }

    public void stopRecording() { recording = false; }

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

    private void playLoop() {
        AudioTrack out = null;
        try {
            while (!closed) {
                short[] block = mixer.next();
                if (block == null) {
                    Thread.sleep(40);
                    continue;
                }
                if (out == null) {
                    out = new AudioTrack.Builder()
                            .setAudioAttributes(new AudioAttributes.Builder()
                                    .setUsage(AudioAttributes.USAGE_MEDIA).build())
                            .setAudioFormat(new AudioFormat.Builder().setSampleRate(RATE)
                                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                            .setBufferSizeInBytes(BLOCK * 4)
                            .build();
                    out.play();
                }
                heard = System.currentTimeMillis();
                out.write(block, 0, block.length); // блокируется и задаёт темп
            }
        } catch (InterruptedException ignored) {
        } finally {
            if (out != null) out.release();
        }
    }

    public void close() {
        recording = false;
        closed = true;
        mqtt.close();
    }
}
