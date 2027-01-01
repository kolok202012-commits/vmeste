package ru.vmeste.app;

import android.app.Activity;
import android.content.*;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;
import org.json.*;

/** Запрос в комнату: хозяин принимает или отклоняет, а принятый сразу входит. */
final class JoinRequests {
    private static final long FRESH = 10 * 60 * 1000L;

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("app", Context.MODE_PRIVATE);
    }

    private static JSONObject all(Context c) {
        try {
            return new JSONObject(prefs(c).getString("joinAsked", "{}"));
        } catch (JSONException e) {
            return new JSONObject();
        }
    }

    /** Запоминает, к кому я попросился. */
    static void asked(Context c, String pub) {
        try {
            prefs(c).edit().putString("joinAsked", all(c).put(pub, System.currentTimeMillis()).toString()).apply();
        } catch (JSONException ignored) { }
    }

    /** true, если это ответ на мой недавний запрос. */
    static boolean waiting(Context c, String pub) {
        return System.currentTimeMillis() - all(c).optLong(pub) < FRESH;
    }

    static void answered(Context c, String pub) {
        JSONObject o = all(c);
        o.remove(pub);
        prefs(c).edit().putString("joinAsked", o.toString()).apply();
    }

    /** Меня приняли: входим в комнату без лишних вопросов. */
    static void enter(Context context, JSONObject invite) {
        Context c = context.getApplicationContext();
        answered(c, invite.optString("pub"));
        String code = invite.optString("code"), token = prefs(c).getString("token", "");
        if (code.isEmpty() || token.isEmpty()) return;
        Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            try {
                Social me = Identity.get(c);
                main.post(() -> {
                    Toast.makeText(c, invite.optString("name") + " принял(а) запрос", Toast.LENGTH_SHORT).show();
                    c.startForegroundService(new Intent(c, PlayerService.class)
                            .setAction(PlayerService.ACTION_START)
                            .putExtra("code", code).putExtra("name", prefs(c).getString("name", "Гость"))
                            .putExtra("host", false).putExtra("token", token)
                            .putExtra("id", me.id).putExtra("pub", me.pub));
                    c.startActivity(new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                            | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
                });
            } catch (Exception e) {
                main.post(() -> Toast.makeText(c, "Не получилось войти в комнату", Toast.LENGTH_LONG).show());
            }
        }).start();
    }

    /** Окно у хозяина (запрос) или у гостя (отказ). */
    static void show(Activity a, JSONObject m) {
        if (a.isFinishing()) return;
        String name = m.optString("name"), pub = m.optString("pub");
        if (m.optString("type").equals("declined")) {
            if (!waiting(a, pub)) return;
            answered(a, pub);
            Sheet sheet = new Sheet(a, name, false);
            sheet.message("Отклонил(а) ваш запрос в комнату");
            sheet.button("Понятно", true, () -> { });
            sheet.show();
            return;
        }
        if (Friends.indexOf(Friends.list(prefs(a), "friends"), pub) < 0
                || System.currentTimeMillis() - m.optLong("t") > 5 * 60 * 1000L) return;
        Room r = PlayerService.self == null ? null : PlayerService.self.room;
        if (r == null) {
            Toast.makeText(a, name + " просится в комнату, но вы уже не в ней", Toast.LENGTH_LONG).show();
            return;
        }
        Sheet sheet = new Sheet(a, name, false);
        sheet.message("Просится к вам в комнату");
        sheet.button("Принять", true, () -> reply(a, m, "invite", r.code));
        sheet.button("Отклонить", false, () -> reply(a, m, "declined", ""));
        sheet.show();
    }

    private static void reply(Context c, JSONObject to, String type, String code) {
        Context app = c.getApplicationContext();
        Runnable failed = () -> Toast.makeText(app, "Не отправилось, проверьте связь", Toast.LENGTH_LONG).show();
        if (InboxService.self == null) {
            failed.run();
            return;
        }
        try {
            JSONObject message = new JSONObject().put("type", type).put("code", code)
                    .put("name", prefs(c).getString("name", "Гость")).put("username", Account.username(c))
                    .put("push", prefs(c).getString("push", ""));
            InboxService.self.send(to, message, () -> { }, failed);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }
}
