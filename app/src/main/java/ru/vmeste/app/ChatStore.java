package ru.vmeste.app;

import android.content.*;
import android.database.Cursor;
import android.database.sqlite.*;
import org.json.*;

/** История всех переписок на этом телефоне, без ограничения по количеству. */
public final class ChatStore extends SQLiteOpenHelper {
    static final int QUEUED = 0, SENT = 1, DELIVERED = 2;
    static Runnable listener;   // открытый экран переписки
    static String open = "";    // какая переписка сейчас на экране
    private static ChatStore instance;

    static final String CREATE = "CREATE TABLE msg(id TEXT, conv TEXT, title TEXT, mine INTEGER, name TEXT, sender TEXT,"
            + " text TEXT, t INTEGER, state INTEGER, unread INTEGER, saved INTEGER DEFAULT 0, PRIMARY KEY(conv, id))";
    static final String CHATS = "SELECT conv, title, text, MAX(t), SUM(unread) FROM msg"
            + " GROUP BY conv ORDER BY MAX(t) DESC";

    static synchronized ChatStore get(Context c) {
        if (instance == null) instance = new ChatStore(c.getApplicationContext());
        return instance;
    }

    private ChatStore(Context c) { super(c, "chat.db", null, 2); }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL(CREATE);
        db.execSQL("CREATE INDEX by_time ON msg(conv, t)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int from, int to) {
        db.execSQL("ALTER TABLE msg ADD COLUMN saved INTEGER DEFAULT 0");
    }

    /** Значение saved для чата комнаты, пока не решено, хранить ли его. */
    private static final int TEMPORARY = 2;

    /** false, если такое сообщение уже есть. */
    boolean add(String conv, String title, String id, boolean mine, String name, String sender, String text, long t, int state) {
        ContentValues v = new ContentValues();
        v.put("id", id);
        v.put("conv", conv);
        v.put("title", title);
        v.put("mine", mine ? 1 : 0);
        v.put("name", name);
        v.put("sender", sender);
        v.put("text", text);
        v.put("t", t);
        v.put("state", state);
        v.put("unread", !mine && !conv.equals(open) && !Reactions.removal(text) ? 1 : 0);
        if (conv.startsWith("r:")) v.put("saved", TEMPORARY);
        boolean added = getWritableDatabase().insertWithOnConflict("msg", null, v,
                SQLiteDatabase.CONFLICT_IGNORE) != -1;
        if (added) changed();
        return added;
    }

    void setState(String conv, String id, int state) {
        ContentValues v = new ContentValues();
        v.put("state", state);
        v.put("saved", 0);
        getWritableDatabase().update("msg", v, "conv=? AND id=? AND state<?",
                new String[]{conv, id, String.valueOf(state)});
        changed();
    }

    /** Ещё не скопированное в облако. */
    Cursor unsaved() {
        return getReadableDatabase().rawQuery(
                "SELECT conv, title, id, mine, name, sender, text, t, state FROM msg WHERE saved=0 LIMIT 100", null);
    }

    void saved(String conv, String id, String state) {
        ContentValues v = new ContentValues();
        v.put("saved", 1);
        // если статус успел измениться, запись уйдёт в облако ещё раз
        getWritableDatabase().update("msg", v, "conv=? AND id=? AND state=?", new String[]{conv, id, state});
    }

    /** Сообщение из облачной копии: уже прочитано и повторно не копируется. */
    void restore(JSONObject m) throws JSONException {
        ContentValues v = new ContentValues();
        for (String k : new String[]{"conv", "title", "id", "name", "sender", "text"}) v.put(k, m.getString(k));
        v.put("mine", m.getBoolean("mine") ? 1 : 0);
        v.put("t", m.getLong("t"));
        v.put("state", m.getInt("state"));
        v.put("unread", 0);
        v.put("saved", 1);
        getWritableDatabase().insertWithOnConflict("msg", null, v, SQLiteDatabase.CONFLICT_IGNORE);
    }

    /** Открытый экран перечитает переписку. */
    void refresh() { changed(); }

    void clear() {
        getWritableDatabase().delete("msg", null, null);
    }

    void markRead(String conv) {
        ContentValues v = new ContentValues();
        v.put("unread", 0);
        getWritableDatabase().update("msg", v, "conv=?", new String[]{conv});
    }

    Cursor messages(String conv) {
        return getReadableDatabase().rawQuery(
                "SELECT rowid AS _id, mine, name, text, t, state, id, sender FROM msg WHERE conv=? ORDER BY t, rowid",
                new String[]{conv});
    }

    /** То же без служебных сообщений о реакциях: то, что видно на экране. */
    Cursor shown(String conv) {
        return getReadableDatabase().rawQuery(
                "SELECT rowid AS _id, mine, name, text, t, state, id, sender FROM msg"
                        + " WHERE conv=? AND substr(text,1,?)<>? ORDER BY t, rowid",
                new String[]{conv, String.valueOf(Reactions.PREFIX.length()), Reactions.PREFIX});
    }

    Reactions.Tally reactions(String conv) {
        Reactions.Tally tally = new Reactions.Tally();
        try (Cursor c = messages(conv)) {
            while (c.moveToNext()) tally.add(c.getString(3), c.getInt(1) == 1, c.getString(7), c.getString(2));
        }
        return tally;
    }

    Cursor chats() { return getReadableDatabase().rawQuery(CHATS, null); }

    /** Личные сообщения без подтверждения доставки: [conv, id, text]. */
    Cursor undelivered() {
        return getReadableDatabase().rawQuery(
                "SELECT conv, id, text, t FROM msg WHERE mine=1 AND state=0 AND conv LIKE 'd:%' ORDER BY t LIMIT 100",
                null);
    }

    /** Комнаты, по чатам которых ещё не спрашивали, сохранять ли их. */
    java.util.List<String> temporary() {
        java.util.List<String> out = new java.util.ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT DISTINCT conv FROM msg WHERE saved=" + TEMPORARY, null)) {
            while (c.moveToNext()) out.add(c.getString(0));
        }
        return out;
    }

    /** Оставить чат комнаты (и скопировать в облако) или стереть несохранённое. */
    void keep(String conv, boolean keep) {
        String where = "conv=? AND saved=" + TEMPORARY;
        if (keep) {
            ContentValues v = new ContentValues();
            v.put("saved", 0);
            getWritableDatabase().update("msg", v, where, new String[]{conv});
        } else {
            getWritableDatabase().delete("msg", where, new String[]{conv});
        }
        changed();
    }

    /** Переписка комнаты для того, кто вошёл позже. */
    JSONArray history(String conv) {
        JSONArray out = new JSONArray();
        try (Cursor c = messages(conv)) {
            while (c.moveToNext()) {
                String[] from = c.getString(7).split("\\|", 2); // "кто|аккаунт"
                out.put(new JSONObject().put("id", c.getString(6)).put("from", from[0])
                        .put("uid", from.length > 1 ? from[1] : "").put("name", c.getString(2))
                        .put("text", c.getString(3)).put("t", c.getLong(4)));
            }
        } catch (JSONException ignored) { }
        return out;
    }

    private void changed() {
        if (listener != null) listener.run();
    }
}
