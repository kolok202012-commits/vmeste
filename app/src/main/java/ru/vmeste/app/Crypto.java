package ru.vmeste.app;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.Arrays;
import java.util.zip.*;
import javax.crypto.*;
import javax.crypto.spec.*;

/** Шифрование сообщений комнаты: сервер-посредник видит только случайные байты. */
public final class Crypto {
    private static final int MAX_PLAIN = 512 * 1024;
    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();
    public final String topic;

    /** Конструктор медленный (PBKDF2), вызывать не в главном потоке. */
    public Crypto(String roomCode) throws GeneralSecurityException {
        PBEKeySpec spec = new PBEKeySpec(roomCode.toCharArray(),
                "vmeste-v1".getBytes(StandardCharsets.UTF_8), 60000, 256);
        byte[] raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        key = new SecretKeySpec(raw, "AES");
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        sha.update("topic:".getBytes(StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder();
        for (byte b : sha.digest(raw)) hex.append(String.format("%02x", b & 0xff));
        topic = "vmeste1/" + hex.substring(0, 32);
    }

    public static String newRoomCode() {
        String abc = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
        SecureRandom r = new SecureRandom();
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < 10; i++) s.append(abc.charAt(r.nextInt(abc.length())));
        return s.toString();
    }

    public byte[] seal(String text) throws GeneralSecurityException, IOException {
        return sealBytes(text.getBytes(StandardCharsets.UTF_8));
    }

    public byte[] sealBytes(byte[] plain) throws GeneralSecurityException, IOException {
        ByteArrayOutputStream zipped = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(zipped)) {
            gz.write(plain);
        }
        byte[] iv = new byte[12];
        random.nextBytes(iv);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
        byte[] enc = c.doFinal(zipped.toByteArray());
        byte[] out = Arrays.copyOf(iv, 12 + enc.length);
        System.arraycopy(enc, 0, out, 12, enc.length);
        return out;
    }

    /** Бросает исключение, если сообщение подделано или зашифровано другим кодом. */
    public String open(byte[] data) throws GeneralSecurityException, IOException {
        return new String(openBytes(data), StandardCharsets.UTF_8);
    }

    public byte[] openBytes(byte[] data) throws GeneralSecurityException, IOException {
        if (data.length < 28) throw new GeneralSecurityException("short message");
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, data, 0, 12));
        byte[] zipped = c.doFinal(data, 12, data.length - 12);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPInputStream gz = new GZIPInputStream(new ByteArrayInputStream(zipped))) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = gz.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > MAX_PLAIN) throw new IOException("message too large");
            }
        }
        return out.toByteArray();
    }
}
