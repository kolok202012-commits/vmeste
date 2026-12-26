package ru.vmeste.app;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import org.json.JSONObject;

/**
 * Уведомления через бесплатный сервис ntfy. Получатель ставит приложение ntfy и подписывается
 * на свой секретный канал. Код комнаты сюда не передаётся: он идёт только в зашифрованном виде.
 */
public final class Push {
    static String server = "https://ntfy.sh";

    public static String newTopic() {
        String abc = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789";
        SecureRandom r = new SecureRandom();
        StringBuilder s = new StringBuilder("vmeste-");
        for (int i = 0; i < 24; i++) s.append(abc.charAt(r.nextInt(abc.length())));
        return s.toString();
    }

    /** Чужие данные не должны заставить приложение писать в произвольный канал. */
    public static boolean valid(String topic) {
        return topic.matches("vmeste-[A-Za-z0-9]{24}");
    }

    public static void invite(String topic, String from) throws Exception {
        if (!valid(topic)) return;
        byte[] body = new JSONObject().put("topic", topic).put("title", "Вместе")
                .put("message", from + " приглашает слушать вместе. Нажмите, чтобы открыть.")
                .put("click", "vmeste://open").put("priority", 4)
                .toString().getBytes(StandardCharsets.UTF_8);
        HttpURLConnection c = (HttpURLConnection) URI.create(server).toURL().openConnection();
        try {
            c.setConnectTimeout(10000);
            c.setReadTimeout(10000);
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            try (OutputStream o = c.getOutputStream()) {
                o.write(body);
            }
            if (c.getResponseCode() != 200) throw new IOException("ntfy: ошибка " + c.getResponseCode());
        } finally {
            c.disconnect();
        }
    }
}
