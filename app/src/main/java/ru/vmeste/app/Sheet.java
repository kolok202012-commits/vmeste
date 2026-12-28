package ru.vmeste.app;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;

/** Панель, выезжающая снизу: все меню и окна приложения. */
final class Sheet {
    final Activity activity;
    final Dialog dialog;
    final LinearLayout body;

    Sheet(Activity a, String title, boolean tall) {
        activity = a;
        dialog = new Dialog(a, android.R.style.Theme_Material_Dialog_NoActionBar);
        body = Ui.column(a);
        float r = Ui.dp(a, 28);
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xF22B3D39, 0xF5111B19});
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        body.setBackground(bg);
        body.setPadding(Ui.dp(a, 18), Ui.dp(a, 10), Ui.dp(a, 18), Ui.dp(a, 18));

        View handle = new View(a);
        handle.setBackground(Ui.round(a, 0x55FFFFFF, 3));
        LinearLayout.LayoutParams h = new LinearLayout.LayoutParams(Ui.dp(a, 42), Ui.dp(a, 5));
        h.gravity = Gravity.CENTER_HORIZONTAL;
        body.addView(handle, h);
        TextView t = Ui.bold(Ui.text(body, title, 22, Ui.TEXT));
        t.setPadding(0, Ui.dp(a, 14), 0, Ui.dp(a, 8));

        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(body);
        Window w = dialog.getWindow();
        w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        w.getDecorView().setPadding(0, 0, 0, 0);
        w.setGravity(Gravity.BOTTOM);
        w.setWindowAnimations(R.style.SheetMotion);
        w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        w.setDimAmount(0.6f);
        w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        int height = tall ? Math.round(a.getResources().getDisplayMetrics().heightPixels * 0.9f)
                : ViewGroup.LayoutParams.WRAP_CONTENT;
        w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, height);
    }

    Sheet show() {
        if (!activity.isFinishing()) dialog.show();
        return this;
    }

    /** Действие при любом закрытии, в том числе кнопкой «назад». */
    void onClose(Runnable action) { dialog.setOnDismissListener(d -> action.run()); }

    void close() {
        if (dialog.isShowing()) dialog.dismiss();
    }

    void message(String text) {
        Ui.text(body, text, 15, Ui.DIM);
    }

    TextView button(String label, boolean primary, Runnable click) {
        return Ui.button(body, label, primary, () -> {
            close();
            click.run();
        });
    }

    EditText input(String hint, int max) {
        return Ui.input(body, hint, max);
    }

    /** Строка с картинкой слева, названием и пояснением. Картинка: значок IconButton или буква. */
    static LinearLayout row(ViewGroup parent, int icon, String letter, String title, String sub) {
        android.content.Context c = parent.getContext();
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(c, 8), Ui.dp(c, 8), Ui.dp(c, 8), Ui.dp(c, 8));
        row.setBackground(Ui.ripple(Ui.round(c, 0x14FFFFFF, 16)));

        FrameLayout art = new FrameLayout(c);
        art.setBackground(Ui.gradient(c, 12));
        art.setClipToOutline(true);
        if (letter != null) {
            TextView l = new TextView(c);
            l.setText(letter.isEmpty() ? "♪" : letter.substring(0, 1).toUpperCase());
            l.setTextSize(20);
            l.setTextColor(Ui.TEXT);
            l.setGravity(Gravity.CENTER);
            art.addView(l, new FrameLayout.LayoutParams(-1, -1));
        } else {
            IconButton i = new IconButton(c, icon, false, title, () -> { });
            i.flat();
            i.setClickable(false);
            art.addView(i, new FrameLayout.LayoutParams(-1, -1));
        }
        row.addView(art, new LinearLayout.LayoutParams(Ui.dp(c, 54), Ui.dp(c, 54)));

        LinearLayout texts = Ui.column(c);
        texts.setPadding(Ui.dp(c, 14), 0, Ui.dp(c, 8), 0);
        TextView a = Ui.bold(Ui.text(texts, title, 16, Ui.TEXT));
        a.setSingleLine(true);
        a.setEllipsize(TextUtils.TruncateAt.END);
        a.setPadding(0, 0, 0, 0);
        if (!sub.isEmpty()) {
            TextView b = Ui.text(texts, sub, 13, Ui.DIM);
            b.setMaxLines(2);
            b.setEllipsize(TextUtils.TruncateAt.END);
            b.setPadding(0, 0, 0, 0);
        }
        row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1));
        parent.addView(row, Ui.params(c, -1, -2, 8));
        return row;
    }

    /** Прокручиваемый список строк внутри панели. */
    LinearLayout list() {
        ScrollView s = new ScrollView(activity);
        LinearLayout l = Ui.column(activity);
        s.addView(l);
        body.addView(s, new LinearLayout.LayoutParams(-1, -2));
        return l;
    }

    LinearLayout item(LinearLayout list, int icon, String letter, String title, String sub, Runnable click) {
        LinearLayout r = row(list, icon, letter, title, sub);
        r.setOnClickListener(v -> {
            close();
            click.run();
        });
        Ui.springy(r);
        Ui.appear(r, list.getChildCount() - 1);
        return r;
    }
}
