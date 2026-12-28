package ru.vmeste.app;

import android.app.Activity;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.widget.*;
import org.json.*;

/** Чужой профиль: аватарка, имя, юзернейм, «о себе». */
final class ProfileSheet {
    /** openChat: кнопка «Написать» нужна, только если это не уже открытая переписка. */
    static void show(Activity a, String uid, String name, String currentConv) {
        Sheet sheet = new Sheet(a, "Профиль", false);
        TextView wait = Ui.text(sheet.body, "Загружаем…", 15, Ui.DIM);
        sheet.show();
        Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            try {
                Cloud cloud = Account.cloud(a);
                JSONObject p = cloud.object("profiles/" + uid);
                if (p == null) throw new Exception("нет профиля");
                p.put("uid", uid);
                // виден только друзьям; у остальных подписи не будет
                Presence.refresh(cloud, java.util.Collections.singletonList(uid));
                main.post(() -> fill(a, sheet, wait, p, currentConv));
            } catch (Exception e) {
                main.post(() -> wait.setText("Не удалось загрузить профиль " + name));
            }
        }).start();
    }

    private static void fill(Activity a, Sheet sheet, TextView wait, JSONObject p, String currentConv) {
        sheet.body.removeView(wait);
        FrameLayout art = new FrameLayout(a);
        art.setBackground(Ui.gradient(a, 60));
        art.setClipToOutline(true);
        String name = p.optString("name");
        TextView letter = new TextView(a);
        letter.setText(name.isEmpty() ? "?" : name.substring(0, 1).toUpperCase());
        letter.setTextSize(44);
        letter.setTextColor(Ui.TEXT);
        letter.setGravity(Gravity.CENTER);
        art.addView(letter, new FrameLayout.LayoutParams(-1, -1));
        ImageView picture = new ImageView(a);
        picture.setScaleType(ImageView.ScaleType.CENTER_CROP);
        picture.setImageBitmap(Pictures.decode(p.optString("avatar")));
        art.addView(picture, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(Ui.dp(a, 120), Ui.dp(a, 120));
        size.gravity = Gravity.CENTER_HORIZONTAL;
        sheet.body.addView(art, size);
        Ui.bold(Ui.text(sheet.body, name, 22, Ui.TEXT)).setGravity(Gravity.CENTER);
        Ui.text(sheet.body, "@" + p.optString("username"), 15, Ui.CYAN).setGravity(Gravity.CENTER);
        String seen = Presence.of(p.optString("uid")).text();
        if (!seen.isEmpty()) Ui.text(sheet.body, seen, 14, Ui.DIM).setGravity(Gravity.CENTER);
        if (!p.optString("about").isEmpty()) {
            Ui.text(sheet.body, p.optString("about"), 15, Ui.DIM).setGravity(Gravity.CENTER);
        }

        SharedPreferences prefs = a.getSharedPreferences("app", Activity.MODE_PRIVATE);
        String pub = p.optString("pub");
        if (p.optString("uid").equals(prefs.getString("uid", ""))) return;
        if (Friends.indexOf(Friends.list(prefs, "friends"), pub) < 0) {
            sheet.button("Добавить в друзья", true, () -> addFriend(a, prefs, p));
            return;
        }
        try {
            String conv = "d:" + Social.idOf(pub);
            if (!conv.equals(currentConv)) {
                sheet.button("Написать", true, () -> a.startActivity(ChatActivity.intent(a, conv, name)));
            } else {
                Ui.text(sheet.body, "Вы друзья", 14, Ui.DIM).setGravity(Gravity.CENTER);
            }
        } catch (java.security.GeneralSecurityException ignored) { }
    }

    private static void addFriend(Activity a, SharedPreferences prefs, JSONObject person) {
        if (InboxService.self == null) {
            toast(a, "Нет связи, попробуйте ещё раз");
            return;
        }
        try {
            JSONObject m = new JSONObject().put("type", "friend").put("code", "")
                    .put("name", prefs.getString("name", "Гость")).put("username", Account.username(a))
                    .put("push", prefs.getString("push", ""));
            InboxService.self.send(Friends.of(person), m, () -> {
                Friends.remember(prefs, "asked", Friends.of(person));
                toast(a, "Заявка отправлена");
            }, () -> toast(a, "Не отправилось, проверьте связь"));
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void toast(Activity a, String s) { Toast.makeText(a, s, Toast.LENGTH_SHORT).show(); }
}
