package ru.vmeste.app;

import android.app.*;
import android.content.*;
import android.graphics.Bitmap;
import android.os.*;
import android.text.InputType;
import android.util.Base64;
import android.view.*;
import android.widget.*;
import java.util.Locale;
import java.util.concurrent.*;
import org.json.JSONObject;

/** Мой профиль: аватарка, имя, юзернейм, «о себе». */
public final class ProfileActivity extends Activity {
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private EditText name, username, about;
    private ImageView picture;
    private TextView info, save;
    private String avatar = "";
    private boolean loaded;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        FrameLayout root = new FrameLayout(this);
        root.addView(new Forest(this), new FrameLayout.LayoutParams(-1, -1));
        ScrollView scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        LinearLayout p = Ui.column(this);
        p.setPadding(Ui.dp(this, 20), Ui.dp(this, 16), Ui.dp(this, 20), Ui.dp(this, 24));
        scroll.addView(p);
        root.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);

        Ui.bold(Ui.text(p, "Мой профиль", 28, Ui.TEXT));
        LinearLayout card = Ui.card(p);
        picture = new ImageView(this);
        picture.setScaleType(ImageView.ScaleType.CENTER_CROP);
        picture.setBackground(Ui.gradient(this, 60));
        picture.setClipToOutline(true);
        picture.setContentDescription("Аватарка");
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(Ui.dp(this, 120), Ui.dp(this, 120));
        size.gravity = Gravity.CENTER_HORIZONTAL;
        card.addView(picture, size);
        Ui.button(card, "Выбрать аватарку", false, () -> startActivityForResult(
                new Intent(Intent.ACTION_GET_CONTENT).setType("image/*"), 1));
        Ui.button(card, "Убрать аватарку", false, () -> {
            avatar = "";
            picture.setImageBitmap(null);
        });
        Ui.text(card, "Имя", 13, Ui.DIM);
        name = Ui.input(card, "Имя", 24);
        Ui.text(card, "Юзернейм: по нему вас находят", 13, Ui.DIM);
        username = Ui.input(card, "Юзернейм", 20);
        username.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        Ui.text(card, "О себе", 13, Ui.DIM);
        about = Ui.input(card, "О себе", 140);
        info = Ui.text(card, "Загружаем…", 14, Ui.CYAN);
        save = Ui.button(card, "Сохранить", true, this::save);
        load();
    }

    private void load() {
        io.execute(() -> {
            try {
                Cloud cloud = Account.cloud(this);
                JSONObject p = cloud.object("profiles/" + cloud.uid);
                main.post(() -> {
                    name.setText(p.optString("name"));
                    username.setText(p.optString("username"));
                    about.setText(p.optString("about"));
                    avatar = p.optString("avatar");
                    picture.setImageBitmap(Pictures.decode(avatar));
                    loaded = true;
                    info.setText("");
                });
            } catch (Exception e) {
                main.post(() -> info.setText("Не удалось загрузить профиль. Проверьте интернет и откройте ещё раз."));
            }
        });
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        if (request != 1 || result != RESULT_OK || data == null || data.getData() == null) return;
        io.execute(() -> {
            try {
                String picked = Base64.encodeToString(Pictures.jpeg(this, data.getData(), 160, true), Base64.NO_WRAP);
                main.post(() -> {
                    avatar = picked;
                    picture.setImageBitmap(Pictures.decode(picked));
                    info.setText("Нажмите «Сохранить»");
                });
            } catch (Throwable e) {
                main.post(() -> info.setText(String.valueOf(e.getMessage())));
            }
        });
    }

    private void save() {
        if (!loaded || !save.isEnabled()) return;
        save.setEnabled(false);
        info.setText("Сохраняем…");
        String title = name.getText().toString().trim(), bio = about.getText().toString().trim(), photo = avatar;
        String nick = username.getText().toString().trim().toLowerCase(Locale.ROOT).replace("@", "");
        io.execute(() -> {
            try {
                Cloud cloud = Account.cloud(this);
                JSONObject p = cloud.updateProfile(title, nick, bio, photo);
                getSharedPreferences("app", MODE_PRIVATE).edit().putString("username", p.optString("username"))
                        .putString("name", p.optString("name")).commit();
                main.post(() -> {
                    Toast.makeText(this, "Профиль сохранён", Toast.LENGTH_SHORT).show();
                    finish();
                });
            } catch (Throwable e) {
                main.post(() -> {
                    save.setEnabled(true);
                    info.setText(e instanceof java.io.IOException && !(e instanceof Cloud.Failure)
                            ? "Нет связи с сервером" : String.valueOf(e.getMessage()));
                });
            }
        });
    }

    @Override protected void onDestroy() {
        io.shutdown();
        super.onDestroy();
    }
}
