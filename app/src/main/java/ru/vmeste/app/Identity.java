package ru.vmeste.app;

import android.content.Context;
import android.content.SharedPreferences;

/** Ключи этого телефона: создаются один раз. Вызывать не в главном потоке. */
public final class Identity {
    private static Social cached;

    static synchronized void reset() { cached = null; }

    static synchronized Social get(Context c) throws Exception {
        if (cached != null) return cached;
        SharedPreferences prefs = c.getSharedPreferences("app", Context.MODE_PRIVATE);
        String pub = prefs.getString("pub", ""), priv = prefs.getString("priv", "");
        if (pub.isEmpty() || priv.isEmpty()) {
            String[] keys = Social.newKeys();
            pub = keys[0];
            priv = keys[1];
            prefs.edit().putString("pub", pub).putString("priv", priv).apply();
        }
        cached = Social.load(pub, priv);
        return cached;
    }
}
