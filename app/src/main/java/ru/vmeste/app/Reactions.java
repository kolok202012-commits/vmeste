package ru.vmeste.app;

import java.util.*;

/**
 * Реакции на сообщения. Реакция идёт как обычное служебное сообщение, поэтому
 * доставляется, повторяется после обрыва связи и копируется в аккаунт вместе с перепиской.
 * У каждого человека на одном сообщении одна реакция: действует последняя.
 */
final class Reactions {
    static final String[] EMOJI = {"👍", "❤️", "😂", "😮", "😢", "🔥", "👎", "🎉"};
    /** С этого начинается текст каждой реакции. */
    static final String PREFIX = "\u2063r:";

    /** Сообщение о реакции; пустой значок снимает её. */
    static String make(String target, String emoji) { return PREFIX + target + ":" + emoji; }

    /** {номер сообщения, значок или ""}; null, если это не реакция. */
    static String[] parse(String text) {
        if (!text.startsWith(PREFIX)) return null;
        String[] p = text.substring(PREFIX.length()).split(":", -1);
        if (p.length != 2 || !p[0].matches("[A-Za-z0-9_-]{1,64}")) return null;
        if (!p[1].isEmpty() && !Arrays.asList(EMOJI).contains(p[1])) return null;
        return p;
    }

    /** Подпись для списка чатов и уведомлений; null, если это не реакция. */
    static String preview(String text) {
        if (!text.startsWith(PREFIX)) return null;
        String[] p = parse(text);
        return p == null || p[1].isEmpty() ? "Реакция убрана" : "Реакция " + p[1];
    }

    static boolean removal(String text) {
        String[] p = parse(text);
        return p != null && p[1].isEmpty();
    }

    /** Кто что поставил в одной переписке. Сообщения добавляются по порядку времени. */
    static final class Tally {
        private static final String ME = "\u0000me";
        private final Map<String, LinkedHashMap<String, String[]>> all = new HashMap<>(); // сообщение -> кто -> {значок, имя}

        /** sender: у чата комнаты "кто|аккаунт", у личного пусто. */
        void add(String text, boolean mine, String sender, String name) {
            String[] p = parse(text);
            if (p == null) return;
            String[] from = sender.split("\\|", 2);
            String who = mine ? ME : from.length > 1 ? from[1] : from[0];
            LinkedHashMap<String, String[]> on = all.computeIfAbsent(p[0], k -> new LinkedHashMap<>());
            if (p[1].isEmpty()) on.remove(who);
            else on.put(who, new String[]{p[1], mine ? "Вы" : name});
        }

        /** Моя реакция на сообщение или "". */
        String mine(String target) {
            Map<String, String[]> on = all.get(target);
            String[] r = on == null ? null : on.get(ME);
            return r == null ? "" : r[0];
        }

        /** Значок -> имена поставивших, в порядке появления. */
        Map<String, List<String>> on(String target) {
            Map<String, List<String>> out = new LinkedHashMap<>();
            Map<String, String[]> on = all.get(target);
            if (on != null) {
                for (String[] r : on.values()) out.computeIfAbsent(r[0], k -> new ArrayList<>()).add(r[1]);
            }
            return out;
        }
    }
}
