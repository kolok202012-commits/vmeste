package ru.vmeste.app;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import javax.xml.parsers.DocumentBuilderFactory;
import org.json.*;
import org.w3c.dom.Document;

/** Запросы к Яндекс Музыке (неофициальный API). Все методы сетевые. */
public final class Yandex {
    public static final class NoPlusException extends IOException {
        NoPlusException() { super("Нужна активная подписка Яндекс Плюс"); }
    }

    private static final String SIGN_SALT = "XGRlBW9FXlekgbPrRHuSiA";
    private final String api;
    private final String token;
    private String uid;

    public Yandex(String token) { this(token, "https://api.music.yandex.net"); }

    Yandex(String token, String api) {
        this.token = token;
        this.api = api;
    }

    /** Проверяет токен и подписку. Возвращает отображаемое имя. */
    public String checkAccount() throws IOException, JSONException {
        JSONObject r = result(request("/account/status", null)).getJSONObject("result");
        JSONObject account = r.getJSONObject("account");
        JSONObject plus = r.optJSONObject("plus");
        if (plus == null || !plus.optBoolean("hasPlus")) throw new NoPlusException();
        uid = String.valueOf(account.getLong("uid"));
        return account.optString("displayName", account.optString("login", "Я"));
    }

    /** Номер аккаунта Яндекса: по нему считается лимит комнат. */
    String accountId() throws IOException, JSONException { return uid(); }

    private String uid() throws IOException, JSONException {
        if (uid == null) checkAccount();
        return uid;
    }

    /** [{kind, title, count}] */
    public JSONArray playlists() throws IOException, JSONException {
        JSONArray in = result(request("/users/" + uid() + "/playlists/list", null)).getJSONArray("result");
        JSONArray out = new JSONArray();
        for (int i = 0; i < in.length(); i++) {
            JSONObject p = in.getJSONObject(i);
            JSONObject art = p.optJSONObject("cover");
            String cover = art == null ? "" : art.optString("uri");
            if (cover.isEmpty()) cover = p.optString("ogImage");
            out.put(new JSONObject().put("cover", cover).put("kind", p.getInt("kind"))
                    .put("title", p.optString("title")).put("count", p.optInt("trackCount")));
        }
        return out;
    }

    public JSONArray playlistTracks(int kind) throws IOException, JSONException {
        JSONArray items = result(request("/users/" + uid() + "/playlists/" + kind, null))
                .getJSONObject("result").getJSONArray("tracks");
        return resolve(items);
    }

    public JSONArray likedTracks() throws IOException, JSONException {
        JSONArray items = result(request("/users/" + uid() + "/likes/tracks", null))
                .getJSONObject("result").getJSONObject("library").getJSONArray("tracks");
        return resolve(items);
    }

    /** Номера треков из «Мне нравится». */
    public java.util.Set<String> likedIds() throws IOException, JSONException {
        JSONArray items = result(request("/users/" + uid() + "/likes/tracks", null))
                .getJSONObject("result").getJSONObject("library").getJSONArray("tracks");
        java.util.Set<String> out = new java.util.HashSet<>();
        for (int i = 0; i < items.length(); i++) out.add(items.getJSONObject(i).optString("id"));
        return out;
    }

    /** Ставит или убирает «Мне нравится» в своём аккаунте. */
    public void setLiked(String id, boolean on) throws IOException, JSONException {
        request("/users/" + uid() + "/likes/tracks/" + (on ? "add-multiple" : "remove"),
                "track-ids=" + URLEncoder.encode(id, "UTF-8"));
    }

    public JSONArray search(String text) throws IOException, JSONException {
        JSONObject r = result(request("/search?type=track&page=0&text="
                + URLEncoder.encode(text, "UTF-8"), null)).getJSONObject("result");
        JSONObject tracks = r.optJSONObject("tracks");
        return tracks == null ? new JSONArray() : simplify(tracks.getJSONArray("results"));
    }

    /** Списки приходят то с полными треками, то только с номерами: добираем недостающее. */
    private JSONArray resolve(JSONArray items) throws IOException, JSONException {
        List<String> ids = new ArrayList<>();
        JSONArray full = new JSONArray();
        for (int i = 0; i < items.length() && i < 300; i++) {
            JSONObject it = items.getJSONObject(i);
            JSONObject t = it.optJSONObject("track");
            if (t != null) full.put(t);
            else ids.add(it.getString("id"));
        }
        if (ids.isEmpty()) return simplify(full);
        String body = "with-positions=false&track-ids=" + URLEncoder.encode(String.join(",", ids), "UTF-8");
        return simplify(result(request("/tracks", body)).getJSONArray("result"));
    }

    private static JSONArray simplify(JSONArray in) throws JSONException {
        JSONArray out = new JSONArray();
        for (int i = 0; i < in.length(); i++) {
            JSONObject t = in.getJSONObject(i);
            if (!t.optBoolean("available", true)) continue;
            StringBuilder artists = new StringBuilder();
            JSONArray a = t.optJSONArray("artists");
            for (int j = 0; a != null && j < a.length(); j++) {
                if (j > 0) artists.append(", ");
                artists.append(a.getJSONObject(j).optString("name"));
            }
            JSONArray albums = t.optJSONArray("albums");
            JSONObject album = albums == null ? null : albums.optJSONObject(0);
            out.put(new JSONObject().put("album", album == null ? "" : album.optString("title"))
                    .put("explicit", "explicit".equals(t.optString("contentWarning")))
                    .put("id", t.getString("id")).put("title", t.optString("title"))
                    .put("artist", artists.toString()).put("dur", t.optLong("durationMs"))
                    .put("cover", cover(t, album)));
        }
        return out;
    }

    /** Обложка трека, а если у него своей нет, то альбома. */
    private static String cover(JSONObject track, JSONObject album) {
        String[] found = {track.optString("coverUri"), track.optString("ogImage"),
                album == null ? "" : album.optString("coverUri"), album == null ? "" : album.optString("ogImage")};
        for (String uri : found) {
            if (!uri.isEmpty() && !uri.equals("null")) return uri;
        }
        return "";
    }

    /** "сервер/путь" без https://, если это картинка с сервера Яндекса, иначе "". */
    static String coverPath(String uri) {
        if (uri.startsWith("https://")) uri = uri.substring(8);
        else if (uri.startsWith("//")) uri = uri.substring(2);
        int slash = uri.indexOf('/');
        return slash > 0 && uri.substring(0, slash).matches("[a-z0-9.-]+\\.yandex\\.net") ? uri : "";
    }

    /** Временная ссылка на поток для своего аккаунта с Плюсом. */
    public String streamUrl(String trackId) throws Exception {
        JSONArray list = result(request("/tracks/" + URLEncoder.encode(trackId, "UTF-8")
                + "/download-info", null)).getJSONArray("result");
        JSONObject best = null;
        for (int i = 0; i < list.length(); i++) {
            JSONObject d = list.getJSONObject(i);
            if (!"mp3".equals(d.optString("codec")) || d.optBoolean("preview")) continue;
            if (best == null || d.optInt("bitrateInKbps") > best.optInt("bitrateInKbps")) best = d;
        }
        // без подписки сервис отдаёт только отрывки: их не играем
        if (best == null) throw new NoPlusException();
        URL info = new URL(best.getString("downloadInfoUrl"));
        byte[] xml = read(open(info, false));
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        Document doc = f.newDocumentBuilder().parse(new ByteArrayInputStream(xml));
        String host = tag(doc, "host"), path = tag(doc, "path"), ts = tag(doc, "ts"), s = tag(doc, "s");
        byte[] md5 = MessageDigest.getInstance("MD5")
                .digest((SIGN_SALT + path.substring(1) + s).getBytes(StandardCharsets.UTF_8));
        StringBuilder sign = new StringBuilder();
        for (byte b : md5) sign.append(String.format("%02x", b & 0xff));
        return "https://" + host + "/get-mp3/" + sign + "/" + ts + path;
    }

    private static String tag(Document d, String name) {
        return d.getElementsByTagName(name).item(0).getTextContent();
    }

    private HttpURLConnection open(URL url, boolean auth) throws IOException {
        HttpURLConnection c = (HttpURLConnection) url.openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(15000);
        if (auth) {
            c.setInstanceFollowRedirects(false); // токен не должен уйти на другой адрес
            c.setRequestProperty("Authorization", "OAuth " + token);
            c.setRequestProperty("X-Yandex-Music-Client", "YandexMusicAndroid/24023621");
            c.setRequestProperty("Accept-Language", "ru");
        }
        return c;
    }

    private String request(String path, String form) throws IOException {
        HttpURLConnection c = open(new URL(api + path), true);
        if (form != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            try (OutputStream o = c.getOutputStream()) {
                o.write(form.getBytes(StandardCharsets.UTF_8));
            }
        }
        return new String(read(c), StandardCharsets.UTF_8);
    }

    private static byte[] read(HttpURLConnection c) throws IOException {
        try {
            int code = c.getResponseCode();
            if (code == 401) throw new IOException("Вход устарел, войдите заново");
            if (code != 200) throw new IOException("Яндекс Музыка ответила ошибкой " + code);
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                return out.toByteArray();
            }
        } finally {
            c.disconnect();
        }
    }

    private static JSONObject result(String body) throws JSONException {
        return new JSONObject(body);
    }
}
