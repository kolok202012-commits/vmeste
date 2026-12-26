package ru.vmeste.app;

import android.content.SharedPreferences;
import org.json.*;

/** Списки друзей ("friends") и отправленных заявок ("asked"). */
final class Friends {
    static JSONArray list(SharedPreferences prefs, String key) {
        try {
            return new JSONArray(prefs.getString(key, "[]"));
        } catch (JSONException e) {
            return new JSONArray();
        }
    }

    static int indexOf(JSONArray list, String pub) {
        for (int i = 0; i < list.length(); i++) {
            if (pub.equals(list.optJSONObject(i).optString("pub"))) return i;
        }
        return -1;
    }

    /** Из профиля или входящего сообщения берёт только нужные поля. */
    static JSONObject of(JSONObject from) {
        JSONObject f = new JSONObject();
        try {
            for (String k : new String[]{"name", "pub", "uid", "username", "push"}) f.put(k, from.optString(k));
        } catch (JSONException ignored) { }
        return f;
    }

    static synchronized void remember(SharedPreferences prefs, String key, JSONObject friend) {
        JSONArray list = list(prefs, key);
        int i = indexOf(list, friend.optString("pub"));
        if (i >= 0) list.remove(i);
        list.put(friend);
        prefs.edit().putString(key, list.toString()).apply();
    }
}
