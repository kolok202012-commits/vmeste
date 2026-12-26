package ru.vmeste.app;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.*;
import java.util.Base64;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.json.*;

/**
 * Личность без сервера: пара ключей на телефоне. Личные сообщения (заявки в друзья,
 * приглашения) может прочитать только получатель, и они подписаны отправителем.
 */
public final class Social {
    public final String id, pub;
    private final PrivateKey secret;

    private Social(String pub, PrivateKey secret) throws GeneralSecurityException {
        this.pub = pub;
        this.secret = secret;
        this.id = idOf(pub);
    }

    public static String[] newKeys() throws GeneralSecurityException {
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        KeyPair k = g.generateKeyPair();
        Base64.Encoder e = Base64.getEncoder();
        return new String[]{e.encodeToString(k.getPublic().getEncoded()),
                e.encodeToString(k.getPrivate().getEncoded())};
    }

    public static Social load(String pub, String priv) throws GeneralSecurityException {
        return new Social(pub, KeyFactory.getInstance("RSA").generatePrivate(
                new PKCS8EncodedKeySpec(Base64.getDecoder().decode(priv))));
    }

    public static String idOf(String pub) throws GeneralSecurityException {
        byte[] h = MessageDigest.getInstance("SHA-256").digest(pub.getBytes(StandardCharsets.US_ASCII));
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < 12; i++) s.append(String.format("%02x", h[i] & 0xff));
        return s.toString();
    }

    private static PublicKey publicKey(String pub) throws GeneralSecurityException {
        return KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(pub)));
    }

    public byte[] seal(String toPub, JSONObject message) throws Exception {
        byte[] json = message.put("to", idOf(toPub)).put("pub", pub)
                .put("t", System.currentTimeMillis()).toString().getBytes(StandardCharsets.UTF_8);
        Signature sign = Signature.getInstance("SHA256withRSA");
        sign.initSign(secret);
        sign.update(json);
        ByteArrayOutputStream plain = new ByteArrayOutputStream();
        DataOutputStream p = new DataOutputStream(plain);
        byte[] sig = sign.sign();
        p.writeShort(sig.length);
        p.write(sig);
        p.write(json);

        KeyGenerator kg = KeyGenerator.getInstance("AES");
        kg.init(256);
        SecretKey key = kg.generateKey();
        byte[] iv = new byte[12];
        new SecureRandom().nextBytes(iv);
        Cipher aes = Cipher.getInstance("AES/GCM/NoPadding");
        aes.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
        Cipher rsa = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding");
        rsa.init(Cipher.ENCRYPT_MODE, publicKey(toPub));

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        DataOutputStream o = new DataOutputStream(out);
        byte[] wrapped = rsa.doFinal(key.getEncoded());
        o.writeShort(wrapped.length);
        o.write(wrapped);
        o.write(iv);
        o.write(aes.doFinal(plain.toByteArray()));
        return out.toByteArray();
    }

    /** Бросает исключение, если сообщение чужое или подделано. */
    public JSONObject open(byte[] data) throws Exception {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(data));
        byte[] wrapped = new byte[in.readUnsignedShort()];
        in.readFully(wrapped);
        byte[] iv = new byte[12];
        in.readFully(iv);
        byte[] enc = new byte[in.available()];
        in.readFully(enc);
        Cipher rsa = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding");
        rsa.init(Cipher.DECRYPT_MODE, secret);
        Cipher aes = Cipher.getInstance("AES/GCM/NoPadding");
        aes.init(Cipher.DECRYPT_MODE, new SecretKeySpec(rsa.doFinal(wrapped), "AES"), new GCMParameterSpec(128, iv));
        DataInputStream p = new DataInputStream(new ByteArrayInputStream(aes.doFinal(enc)));
        byte[] sig = new byte[p.readUnsignedShort()];
        p.readFully(sig);
        byte[] json = new byte[p.available()];
        p.readFully(json);
        JSONObject m = new JSONObject(new String(json, StandardCharsets.UTF_8));
        Signature verify = Signature.getInstance("SHA256withRSA");
        verify.initVerify(publicKey(m.getString("pub")));
        verify.update(json);
        if (!verify.verify(sig) || !id.equals(m.getString("to"))) throw new GeneralSecurityException("bad message");
        return m;
    }

    public String inbox() { return "vmeste1/in/" + id; }
}
