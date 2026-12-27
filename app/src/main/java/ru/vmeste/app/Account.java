package ru.vmeste.app;

import android.content.*;
import android.database.Cursor;
import org.json.*;

/** Мой аккаунт на этом телефоне: вход, копия переписки и друзей. Сеть: не в главном потоке. */
public final class Account {
    private static Cloud cloud;

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("app", Context.MODE_PRIVATE);
    }

    static boolean signedIn(Context c) { return prefs(c).contains("uid"); }

    static String username(Context c) { return prefs(c).getString("username", ""); }

    static synchronized Cloud cloud(Context c) {
        SharedPreferences p = prefs(c);
        String uid = p.getString("uid", "");
        if (uid.isEmpty()) return null;
        if (cloud == null || !cloud.uid.equals(uid)) cloud = new Cloud(uid, p.getString("refresh", ""));
        return cloud;
    }

    static void register(Context c, String email, String username, String name, String password) throws Exception {
        Cloud.Entry e = Cloud.create(email, username, password);
        finish(c, e.session, e.vault, e.username, name);
    }

    static void login(Context c, String login, String password) throws Exception {
        Cloud.Entry e = Cloud.enterBy(login, password);
        finish(c, e.session, e.vault, e.username, "");
    }

    /** Кладёт на сервер то, чего там не хватает, и забирает то, что там уже есть. */
    private static void finish(Context c, Cloud session, String vault, String username, String name) throws Exception {
        SharedPreferences p = prefs(c);
        String saved = session.string("private/" + session.uid + "/keys");
        String pub, priv;
        if (saved.isEmpty()) {
            Social me = Identity.get(c);
            pub = me.pub;
            priv = p.getString("priv", "");
            session.put("private/" + session.uid + "/keys",
                    Cloud.seal(vault, new JSONObject().put("pub", pub).put("priv", priv).toString()));
        } else {
            JSONObject k = new JSONObject(Cloud.open(vault, saved));
            pub = k.getString("pub");
            priv = k.getString("priv");
        }
        JSONObject profile = session.object("profiles/" + session.uid);
        if (profile == null) {
            if (!session.string("usernames/" + username).equals(session.uid)) {
                session.put("usernames/" + username, session.uid);
            }
            profile = new JSONObject().put("username", username)
                    .put("name", name.isEmpty() ? username : name).put("pub", pub);
            session.put("profiles/" + session.uid, profile);
        }

        String friends = session.string("private/" + session.uid + "/friends");
        SharedPreferences.Editor e = p.edit();
        if (!friends.isEmpty()) {
            JSONObject all = new JSONObject(Cloud.open(vault, friends));
            e.putString("friends", all.optString("friends", "[]")).putString("asked", all.optString("asked", "[]"))
                    .putString("friendsSaved", all.optString("friends", "[]") + all.optString("asked", "[]"));
        }
        JSONObject history = session.object("private/" + session.uid + "/history");
        if (history != null) {
            ChatStore store = ChatStore.get(c);
            for (java.util.Iterator<String> i = history.keys(); i.hasNext(); ) {
                try {
                    store.restore(new JSONObject(Cloud.open(vault, history.getString(i.next()))));
                } catch (Exception ignored) { } // одна испорченная запись не должна срывать вход
            }
        }
        e.putString("uid", session.uid).putString("refresh", session.refresh).putString("vault", vault)
                .putString("username", username).putString("name", profile.optString("name", username))
                .putString("pub", pub).putString("priv", priv).commit();
        Identity.reset();
        synchronized (Account.class) { cloud = session; }
    }

    /** Друзья могли сменить имя или юзернейм: обновляет их у себя. */
    static void refreshFriends(Context c) {
        try {
            Cloud session = cloud(c);
            if (session == null) return;
            SharedPreferences p = prefs(c);
            String before = p.getString("friends", "[]");
            JSONArray friends = new JSONArray(before);
            boolean changed = false;
            for (int i = 0; i < friends.length(); i++) {
                JSONObject f = friends.getJSONObject(i);
                if (f.optString("uid").isEmpty()) continue;
                JSONObject profile = session.object("profiles/" + f.optString("uid"));
                if (profile == null) continue;
                for (String k : new String[]{"name", "username"}) {
                    String now = profile.optString(k);
                    if (!now.isEmpty() && !now.equals(f.optString(k))) {
                        f.put(k, now);
                        changed = true;
                    }
                }
            }
            // список мог измениться, пока ходили в сеть
            if (changed && before.equals(p.getString("friends", "[]"))) {
                p.edit().putString("friends", friends.toString()).apply();
            }
        } catch (Exception ignored) { } // нет связи: в другой раз
    }

    /** Отправляет в облако новые сообщения и изменившийся список друзей. */
    static synchronized void backup(Context c) throws Exception {
        Cloud session = cloud(c);
        if (session == null) return;
        SharedPreferences p = prefs(c);
        String vault = p.getString("vault", "");
        String friends = p.getString("friends", "[]"), asked = p.getString("asked", "[]");
        if (!(friends + asked).equals(p.getString("friendsSaved", "[][]"))) {
            session.put("private/" + session.uid + "/friends",
                    Cloud.seal(vault, new JSONObject().put("friends", friends).put("asked", asked).toString()));
            p.edit().putString("friendsSaved", friends + asked).apply();
        }
        ChatStore store = ChatStore.get(c);
        while (true) {
            JSONObject batch = new JSONObject();
            java.util.List<String[]> done = new java.util.ArrayList<>();
            try (Cursor m = store.unsaved()) {
                while (m.moveToNext()) {
                    JSONObject o = new JSONObject().put("conv", m.getString(0)).put("title", m.getString(1))
                            .put("id", m.getString(2)).put("mine", m.getInt(3) == 1).put("name", m.getString(4))
                            .put("sender", m.getString(5)).put("text", m.getString(6)).put("t", m.getLong(7))
                            .put("state", m.getInt(8));
                    batch.put(key(m.getString(0), m.getString(2)), Cloud.seal(vault, o.toString()));
                    done.add(new String[]{m.getString(0), m.getString(2), m.getString(8)});
                }
            }
            if (done.isEmpty()) return;
            session.patch("private/" + session.uid + "/history", batch);
            for (String[] d : done) store.saved(d[0], d[1], d[2]);
        }
    }

    /** Имя записи в базе: без символов, которые Firebase не разрешает. */
    private static String key(String conv, String id) throws Exception {
        byte[] h = java.security.MessageDigest.getInstance("SHA-256")
                .digest((conv + "|" + id).getBytes("UTF-8"));
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < 16; i++) s.append(String.format("%02x", h[i] & 0xff));
        return s.toString();
    }

    static synchronized void logout(Context c) {
        prefs(c).edit().remove("uid").remove("refresh").remove("vault").remove("username").remove("name")
                .remove("pub").remove("priv").remove("friends").remove("asked").remove("pending")
                .remove("friendsSaved").commit();
        ChatStore.get(c).clear();
        java.io.File[] cached = c.getCacheDir().listFiles();
        if (cached != null) for (java.io.File f : cached) if (f.getName().startsWith("media-")) f.delete();
        Identity.reset();
        cloud = null;
    }
}
