package ru.vmeste.app;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;

/**
 * Стикеры, фото и видео в чатах. В сообщении лежит короткая метка, а сам файл
 * зашифрован своим случайным ключом и хранится в базе.
 */
final class Media {
    static final String[] STICKERS = {"smile", "laugh", "love", "sad", "heart", "music", "fire", "sleep"};
    static final int MAX_BYTES = 8 * 1024 * 1024;

    private static final char MARK = '\u2063'; // невидимый знак, с клавиатуры не набрать

    final char kind; // s: стикер, p: фото, v: видео
    final String id, key;

    private Media(char kind, String id, String key) {
        this.kind = kind;
        this.id = id;
        this.key = key;
    }

    /** null, если это обычный текст. */
    static Media parse(String text) {
        if (text.length() < 4 || text.charAt(0) != MARK || text.charAt(2) != ':') return null;
        String[] p = text.substring(3).split(":");
        char kind = text.charAt(1);
        if (kind == 's') {
            for (String s : STICKERS) if (s.equals(p[0])) return new Media(kind, p[0], "");
            return null;
        }
        if ((kind != 'p' && kind != 'v') || p.length != 2 || !p[0].matches("[a-f0-9]{32}")) return null;
        return new Media(kind, p[0], p[1]);
    }

    private static final char REPLY = '\u2064'; // тоже невидимый

    /** Сообщение с цитатой того, на что отвечают. */
    static String reply(String who, String quoted, String body) {
        String snippet = preview(quoted).replace('\n', ' ').replace(REPLY, ' ');
        if (snippet.length() > 80) snippet = snippet.substring(0, 80) + "…";
        if (who.length() > 24) who = who.substring(0, 24);
        return REPLY + who.replace(REPLY, ' ') + REPLY + snippet + REPLY + body;
    }

    /** {чьё сообщение цитируют, цитата, сам текст}; без ответа первые два пустые. */
    static String[] split(String text) {
        if (!text.isEmpty() && text.charAt(0) == REPLY) {
            String[] p = text.substring(1).split(String.valueOf(REPLY), 3);
            if (p.length == 3) return p;
        }
        return new String[]{"", "", text};
    }

    /** Подпись для списка чатов и уведомлений. */
    static String preview(String text) {
        String reaction = Reactions.preview(text);
        if (reaction != null) return reaction;
        text = split(text)[2];
        Media m = parse(text);
        if (m == null) return text;
        return m.kind == 's' ? "Стикер" : m.kind == 'p' ? "Фото" : "Видео";
    }

    static String sticker(String name) { return MARK + "s:" + name; }

    /** Шифрует и отправляет файл; возвращает метку для сообщения. Медленно. */
    static String upload(Cloud cloud, boolean video, byte[] data) throws Exception {
        if (data.length > MAX_BYTES) throw new Exception("Файл больше 8 МБ");
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        String key = Base64.getEncoder().encodeToString(random);
        String id = UUID.randomUUID().toString().replace("-", "");
        cloud.putBig("media/" + id, Cloud.sealData(key, data));
        return MARK + (video ? "v:" : "p:") + id + ":" + key;
    }

    byte[] download(Cloud cloud) throws Exception {
        String sealed = cloud.string("media/" + id);
        if (sealed.isEmpty()) throw new Exception("Файл не найден");
        return Cloud.openData(key, sealed);
    }
}
