package ru.vmeste.app;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;
import org.json.*;

/**
 * Текст песни из открытой базы LRCLIB. Там отмечено начало каждой строки; где нет отметок
 * для отдельных слов, их время прикидывается по числу слогов.
 */
final class Lyrics {
    static final class Line {
        final long start;
        long end;
        final String text;
        /** Начало каждого слова: {время, с какой буквы, до какой}. */
        final List<long[]> words = new ArrayList<>();
        Line(long start, String text) {
            this.start = start;
            this.text = text;
        }
    }

    final List<Line> lines = new ArrayList<>();
    /** false: есть только сплошной текст без времени. */
    boolean synced;

    boolean isEmpty() { return lines.isEmpty(); }

    /** Номер строки, которая звучит сейчас, или -1 до начала первой. */
    int lineAt(long pos) {
        int found = -1;
        for (int i = 0; synced && i < lines.size() && lines.get(i).start <= pos; i++) found = i;
        return found;
    }

    /** Номер слова в строке, которое звучит сейчас, или -1. */
    static int wordAt(Line line, long pos) {
        if (pos >= line.end) return -1;
        int found = -1;
        for (int i = 0; i < line.words.size() && line.words.get(i)[0] <= pos; i++) found = i;
        return found;
    }

    /** Какая часть слова уже спета, 0..1. */
    static float progress(Line line, int word, long pos) {
        long[] w = line.words.get(word);
        long next = word + 1 < line.words.size() ? line.words.get(word + 1)[0] : line.end;
        // перед паузой слово не тянется всю паузу
        long length = Math.max(1, Math.min(next - w[0], 250 * (w[2] - w[1]) + 200));
        return Math.max(0, Math.min(1, (pos - w[0]) / (float) length));
    }

    private static final Pattern STAMP = Pattern.compile("\\[(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?\\]");
    private static final Pattern WORD_STAMP = Pattern.compile("<(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?>");

    private static long millis(Matcher m) {
        String f = m.group(3) == null ? "0" : (m.group(3) + "00").substring(0, 3);
        return Long.parseLong(m.group(1)) * 60000 + Long.parseLong(m.group(2)) * 1000 + Long.parseLong(f);
    }

    static Lyrics parse(String synced, String plain, long duration) {
        Lyrics out = new Lyrics();
        Map<Line, String> raw = new HashMap<>();
        for (String row : synced.split("\n")) {
            Matcher m = STAMP.matcher(row);
            List<Long> starts = new ArrayList<>();
            int from = 0;
            while (m.find() && m.start() == from) { // у повторяющейся строки отметок несколько
                starts.add(millis(m));
                from = m.end();
            }
            if (starts.isEmpty()) continue;
            String body = row.substring(from).trim();
            String text = WORD_STAMP.matcher(body).replaceAll("").replaceAll("\\s+", " ").trim();
            for (long start : starts) {
                Line line = new Line(start, text);
                out.lines.add(line);
                raw.put(line, body);
            }
        }
        if (!out.lines.isEmpty()) {
            out.synced = true;
            Collections.sort(out.lines, (a, b) -> Long.compare(a.start, b.start));
            for (int i = 0; i < out.lines.size(); i++) {
                Line line = out.lines.get(i);
                long next = i + 1 < out.lines.size() ? out.lines.get(i + 1).start : Math.max(duration, line.start + 5000);
                line.end = Math.max(line.start + 1, next);
                if (!exact(line, raw.get(line))) estimate(line);
            }
            return out;
        }
        for (String row : plain.split("\n")) {
            if (!row.trim().isEmpty()) out.lines.add(new Line(0, row.trim()));
        }
        return out;
    }

    /** Отметки слов из самой базы, если они там есть. */
    private static boolean exact(Line line, String body) {
        Matcher m = WORD_STAMP.matcher(body);
        int at = 0;
        boolean any = false;
        while (m.find()) {
            int stop = body.indexOf('<', m.end());
            String word = body.substring(m.end(), stop < 0 ? body.length() : stop).trim();
            int place = word.isEmpty() ? -1 : line.text.indexOf(word, at);
            if (place < 0) continue;
            line.words.add(new long[]{millis(m), place, place + word.length()});
            at = place + word.length();
            any = true;
        }
        return any;
    }

    private static int syllables(String word) {
        int n = 0;
        for (char c : word.toLowerCase(Locale.ROOT).toCharArray()) {
            if ("aeiouyаеёиоуыэюя".indexOf(c) >= 0) n++;
        }
        return n;
    }

    private static void estimate(Line line) {
        Matcher m = Pattern.compile("\\S+").matcher(line.text);
        List<int[]> words = new ArrayList<>();
        double total = 0;
        while (m.find()) {
            int weight = Math.max(1, syllables(m.group()));
            words.add(new int[]{m.start(), m.end(), weight});
            total += weight;
        }
        if (words.isEmpty()) return;
        // после строки часто идёт проигрыш: не растягиваем слова на всю паузу
        long sung = Math.min(line.end - line.start, (long) (total * 340) + 400);
        double passed = 0;
        for (int[] w : words) {
            line.words.add(new long[]{line.start + (long) (sung * passed / total), w[0], w[1]});
            passed += w[2];
        }
    }

    // ---- загрузка ----

    private static final Map<String, Lyrics> cache = Collections.synchronizedMap(new HashMap<>());

    /** Сетевой запрос. Пустой результат, если такой песни в базе нет. */
    static Lyrics fetch(String title, String artist, long duration) throws IOException, JSONException {
        String key = artist + "\n" + title + "\n" + duration / 1000;
        Lyrics ready = cache.get(key);
        if (ready != null) return ready;
        String who = artist.split(",")[0].trim();
        String names = "track_name=" + enc(title) + "&artist_name=" + enc(who);
        String body = get("/api/get?" + names + "&duration=" + Math.round(duration / 1000.0));
        JSONObject best = body == null ? null : new JSONObject(body);
        if (best == null || text(best, "syncedLyrics").isEmpty()) {
            String found = get("/api/search?" + names);
            JSONArray all = found == null ? new JSONArray() : new JSONArray(found);
            for (int i = 0; i < all.length(); i++) {
                JSONObject o = all.getJSONObject(i);
                // отметки времени годятся только для записи той же длины
                boolean fits = Math.abs(o.optDouble("duration", 0) - duration / 1000.0) <= 3;
                if (fits && !text(o, "syncedLyrics").isEmpty()) {
                    best = o;
                    break;
                }
                if (best == null && !text(o, "plainLyrics").isEmpty()) {
                    best = new JSONObject().put("plainLyrics", text(o, "plainLyrics"));
                }
            }
        }
        Lyrics result = best == null ? new Lyrics()
                : parse(text(best, "syncedLyrics"), text(best, "plainLyrics"), duration);
        cache.put(key, result);
        return result;
    }

    private static String text(JSONObject o, String key) {
        return o.isNull(key) ? "" : o.optString(key);
    }

    private static String enc(String s) throws UnsupportedEncodingException {
        return URLEncoder.encode(s, "UTF-8");
    }

    /** null, если ничего не найдено. */
    private static String get(String path) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL("https://lrclib.net" + path).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(15000);
        c.setRequestProperty("User-Agent", "Vmeste (https://github.com/kolok202012-commits/vmeste)");
        try {
            int code = c.getResponseCode();
            if (code == 404) return null;
            if (code != 200) throw new IOException("База текстов ответила ошибкой " + code);
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                return new String(out.toByteArray(), StandardCharsets.UTF_8);
            }
        } finally {
            c.disconnect();
        }
    }
}
