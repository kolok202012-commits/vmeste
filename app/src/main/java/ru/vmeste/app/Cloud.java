package ru.vmeste.app;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.*;
import org.json.*;

/**
 * Аккаунты и хранилище в Firebase (REST). Пароль наружу не уходит: из него получаются два
 * разных ключа, один для входа, второй для шифрования копии переписки.
 */
public final class Cloud {
    static String authUrl = "https://identitytoolkit.googleapis.com/v1/accounts";
    static String tokenUrl = "https://securetoken.googleapis.com/v1/token";
    static String db = "https://vmeste-6d648-default-rtdb.europe-west1.firebasedatabase.app";
    static String apiKey = "AIzaSyBC9U_2vqGmdlGhY7bl6Q3yhhP6z-YbzYc";

    static final class Failure extends IOException {
        final int code;
        Failure(int code, String message) {
            super(message);
            this.code = code;
        }
    }

    public final String uid, refresh;
    private String token = "";
    private long expires;

    Cloud(String uid, String refresh) {
        this.uid = uid;
        this.refresh = refresh;
    }

    /** Для новых аккаунтов ник не короче 5 знаков; старые короткие продолжают работать. */
    static boolean validNewName(String username) {
        return validName(username) && username.length() >= 5;
    }

    static boolean validName(String username) {
        return username.matches("[a-z0-9_]{3,20}");
    }

    /** [ключ для входа, ключ шифрования], оба в base64. Медленно: не в главном потоке. */
    static String[] keys(String username, String password) throws GeneralSecurityException {
        return new String[]{derive(password, "vmeste-auth:" + username), derive(password, "vmeste-vault:" + username)};
    }

    private static String derive(String password, String salt) throws GeneralSecurityException {
        PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt.getBytes(StandardCharsets.UTF_8), 120000, 256);
        return Base64.getEncoder().encodeToString(
                SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded());
    }

    static String seal(String vaultKey, String text) throws GeneralSecurityException {
        return sealData(vaultKey, text.getBytes(StandardCharsets.UTF_8));
    }

    static String open(String vaultKey, String sealed) throws GeneralSecurityException {
        return new String(openData(vaultKey, sealed), StandardCharsets.UTF_8);
    }

    static String sealData(String vaultKey, byte[] data) throws GeneralSecurityException {
        byte[] iv = new byte[12];
        new SecureRandom().nextBytes(iv);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(Base64.getDecoder().decode(vaultKey), "AES"),
                new GCMParameterSpec(128, iv));
        byte[] enc = c.doFinal(data);
        byte[] out = Arrays.copyOf(iv, 12 + enc.length);
        System.arraycopy(enc, 0, out, 12, enc.length);
        return Base64.getEncoder().encodeToString(out);
    }

    static byte[] openData(String vaultKey, String sealed) throws GeneralSecurityException {
        byte[] data = Base64.getDecoder().decode(sealed);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(Base64.getDecoder().decode(vaultKey), "AES"),
                new GCMParameterSpec(128, data, 0, 12));
        return c.doFinal(data, 12, data.length - 12);
    }

    // ---- профиль ----

    /** Большая запись: сервер не присылает её обратно. */
    void putBig(String path, String value) throws Exception {
        http("PUT", url(path) + "&print=silent", JSONObject.quote(value), "application/json", null);
    }

    /**
     * Меняет имя, юзернейм, «о себе» и аватарку (base64 маленького JPEG, пусто: без неё).
     * Возвращает сохранённый профиль.
     */
    JSONObject updateProfile(String name, String username, String about, String avatar) throws Exception {
        JSONObject profile = object("profiles/" + uid);
        if (profile == null) throw new Failure(400, "Профиль не найден");
        String old = profile.getString("username"), email = "";
        if (!username.equals(old)) {
            if (!validNewName(username)) throw new Failure(400, "Юзернейм: от 5 до 20 знаков, латиница, цифры и _");
            email = emailOf(old);
            if (email.isEmpty()) {
                throw new Failure(400, "У старого аккаунта без почты юзернейм менять нельзя: по нему вы входите");
            }
            String owner = string("usernames/" + username), taken = emailOf(username);
            if (!owner.isEmpty() && !owner.equals(uid) || !taken.isEmpty() && !taken.equals(email)) {
                throw new Failure(400, "Этот юзернейм уже занят");
            }
            if (owner.isEmpty()) put("usernames/" + username, uid);
            if (taken.isEmpty()) put("logins/" + username, email);
        }
        profile.put("username", username).put("name", name.isEmpty() ? username : name)
                .put("about", about).put("avatar", avatar);
        put("profiles/" + uid, profile);
        if (!username.equals(old)) {
            // освобождаем прежний юзернейм
            try {
                delete("logins/" + old);
                delete("usernames/" + old);
            } catch (Failure ignored) { }
        }
        return profile;
    }

    // ---- вход по почте или нику ----

    private static final String EMAIL_TAKEN = "Эта почта уже зарегистрирована";
    private static final String NAME_TAKEN = "Этот ник уже занят. Если он ваш, нажмите «Войти»";

    /** Открытая сессия, ключ шифрования и ник. */
    static final class Entry {
        final Cloud session;
        final String vault, username;
        Entry(Cloud session, String vault, String username) {
            this.session = session;
            this.vault = vault;
            this.username = username;
        }
    }

    static boolean validEmail(String email) {
        return email.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+") && !email.endsWith("@vmeste.app");
    }

    /** Почта, к которой привязан ник; пусто, если такой привязки нет. Читается без входа. */
    static String emailOf(String username) throws Exception {
        if (!validName(username)) return "";
        Object v = new JSONTokener(http("GET", db + "/logins/" + username + ".json", null, null, null)).nextValue();
        return v instanceof String ? (String) v : "";
    }

    /** Новый аккаунт. Повторный вызов после обрыва связи доделывает начатое. */
    static Entry create(String email, String username, String password) throws Exception {
        if (!emailOf(username).isEmpty()) throw new Failure(400, NAME_TAKEN);
        Cloud c;
        try {
            c = enter(":signUp", email, password);
        } catch (Failure taken) {
            if (!EMAIL_TAKEN.equals(taken.getMessage())) throw taken;
            try {
                c = enter(":signInWithPassword", email, password);
            } catch (Failure wrong) {
                throw taken;
            }
        }
        JSONObject profile = c.object("profiles/" + c.uid);
        if (profile != null && !username.equals(profile.optString("username"))) throw new Failure(400, EMAIL_TAKEN);
        String owner = c.string("usernames/" + username);
        if (owner.isEmpty()) c.put("usernames/" + username, c.uid);
        else if (!owner.equals(c.uid)) throw new Failure(400, NAME_TAKEN);
        String vault = c.vault();
        c.put("logins/" + username, email);
        return new Entry(c, vault, username);
    }

    /** login: почта или ник. Старые аккаунты без почты входят по нику, как раньше. */
    static Entry enterBy(String login, String password) throws Exception {
        String email = login, username = "";
        if (login.indexOf('@') < 0) {
            username = login;
            Failure rules = null;
            try {
                email = emailOf(username);
            } catch (Failure f) {
                rules = f;
                email = "";
            }
            if (email.isEmpty()) {
                try {
                    String[] keys = keys(username, password);
                    return new Entry(login(username, keys[0]), keys[1], username);
                } catch (Failure f) {
                    throw rules != null ? rules : f;
                }
            }
        }
        Cloud c = enter(":signInWithPassword", email, password);
        if (username.isEmpty()) {
            JSONObject profile = c.object("profiles/" + c.uid);
            if (profile == null) {
                throw new Failure(400, "Регистрация не завершена: зарегистрируйтесь ещё раз с этой почтой");
            }
            username = profile.getString("username");
        }
        return new Entry(c, c.vault(), username);
    }

    /** Ключ шифрования переписки: случайный, лежит там, где его читает только владелец. */
    private String vault() throws Exception {
        String key = string("private/" + uid + "/vault");
        if (key.isEmpty()) {
            byte[] random = new byte[32];
            new SecureRandom().nextBytes(random);
            key = Base64.getEncoder().encodeToString(random);
            put("private/" + uid + "/vault", key);
        }
        return key;
    }

    /** Письмо со ссылкой для нового пароля; возвращает адрес, куда оно ушло. */
    static String reset(String login) throws Exception {
        String email = login.indexOf('@') < 0 ? emailOf(login) : login;
        if (email.isEmpty()) throw new Failure(400, "У этого ника нет привязанной почты");
        http("POST", authUrl + ":sendOobCode?key=" + apiKey,
                new JSONObject().put("requestType", "PASSWORD_RESET").put("email", email).toString(),
                "application/json", null);
        return email;
    }

    /** Старый вход: вместо почты ник, вместо пароля производный ключ. */
    static Cloud login(String username, String authKey) throws Exception {
        return enter(":signInWithPassword", username + "@vmeste.app", authKey);
    }

    private static Cloud enter(String method, String email, String password) throws Exception {
        JSONObject body = new JSONObject().put("email", email).put("password", password)
                .put("returnSecureToken", true);
        JSONObject r = new JSONObject(http("POST", authUrl + method + "?key=" + apiKey,
                body.toString(), "application/json", null));
        Cloud c = new Cloud(r.getString("localId"), r.getString("refreshToken"));
        c.token = r.getString("idToken");
        c.expires = System.currentTimeMillis() + 50 * 60000;
        return c;
    }

    private synchronized String token() throws Exception {
        if (System.currentTimeMillis() < expires) return token;
        JSONObject r = new JSONObject(http("POST", tokenUrl + "?key=" + apiKey,
                "grant_type=refresh_token&refresh_token=" + URLEncoder.encode(refresh, "UTF-8"),
                "application/x-www-form-urlencoded", null));
        token = r.getString("id_token");
        expires = System.currentTimeMillis() + 50 * 60000;
        return token;
    }

    private String url(String path) throws Exception {
        return db + "/" + path + ".json?auth=" + token();
    }

    /** JSON по пути; "null", если там пусто. */
    String get(String path) throws Exception {
        return http("GET", url(path), null, null, null);
    }

    JSONObject object(String path) throws Exception {
        String s = get(path);
        return s.startsWith("{") ? new JSONObject(s) : null;
    }

    String string(String path) throws Exception {
        Object v = new JSONTokener(get(path)).nextValue();
        return v instanceof String ? (String) v : "";
    }

    /** Возвращает ответ сервера: в нём уже подставлено серверное время. */
    String put(String path, Object value) throws Exception {
        String json = value instanceof String ? JSONObject.quote((String) value) : value.toString();
        return http("PUT", url(path), json, "application/json", null);
    }

    /** Обновляет только перечисленные поля. */
    void patch(String path, JSONObject value) throws Exception {
        http("POST", url(path), value.toString(), "application/json", "PATCH");
    }

    void delete(String path) throws Exception {
        http("DELETE", url(path), null, null, null);
    }

    /** Поток событий об изменениях; закрывает тот, кто открыл. */
    HttpURLConnection stream(String path) throws Exception {
        HttpURLConnection c = (HttpURLConnection) URI.create(url(path)).toURL().openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(75000); // сервер шлёт keep-alive каждые 30 секунд
        c.setRequestProperty("Accept", "text/event-stream");
        c.setRequestProperty("Accept-Encoding", "identity"); // сжатие задерживает события
        return c;
    }

    /** null, если такого ника нет. */
    JSONObject find(String username) throws Exception {
        if (!validName(username)) return null;
        String id = string("usernames/" + username);
        if (id.isEmpty()) return null;
        JSONObject p = object("profiles/" + id);
        return p == null ? null : p.put("uid", id);
    }

    void send(String toUid, byte[] envelope) throws Exception {
        put("inbox/" + toUid + "/" + uid + "-" + UUID.randomUUID(), new JSONObject().put("from", uid)
                .put("data", Base64.getEncoder().encodeToString(envelope)));
    }

    private static String http(String method, String address, String body, String type, String override)
            throws Exception {
        HttpURLConnection c = (HttpURLConnection) URI.create(address).toURL().openConnection();
        try {
            c.setConnectTimeout(15000);
            c.setReadTimeout(20000);
            c.setRequestMethod(method);
            if (address.contains(":sendOobCode")) c.setRequestProperty("X-Firebase-Locale", "ru");
            if (override != null) c.setRequestProperty("X-HTTP-Method-Override", override);
            if (body != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", type);
                try (OutputStream o = c.getOutputStream()) {
                    o.write(body.getBytes(StandardCharsets.UTF_8));
                }
            }
            int code = c.getResponseCode();
            InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (in != null) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                in.close();
            }
            String text = new String(out.toByteArray(), StandardCharsets.UTF_8);
            if (code >= 400) throw new Failure(code, explain(text, code));
            return text;
        } finally {
            c.disconnect();
        }
    }

    private static String explain(String body, int code) {
        if (body.contains("EMAIL_EXISTS")) return EMAIL_TAKEN;
        if (body.contains("INVALID_EMAIL")) return "Проверьте адрес почты";
        if (body.contains("INVALID_LOGIN_CREDENTIALS") || body.contains("INVALID_PASSWORD")
                || body.contains("EMAIL_NOT_FOUND")) return "Неверный логин или пароль";
        if (body.contains("OPERATION_NOT_ALLOWED") || body.contains("CONFIGURATION_NOT_FOUND")) {
            return "В Firebase не включён вход по Email/Password";
        }
        if (body.contains("API key")) return "Неверный ключ Firebase";
        if (body.contains("TOO_MANY_ATTEMPTS")) return "Слишком много попыток, подождите немного";
        if (body.contains("Permission denied")) return "База отклонила запрос: проверьте правила в Firebase";
        return "Ошибка сервера (" + code + ")";
    }
}
