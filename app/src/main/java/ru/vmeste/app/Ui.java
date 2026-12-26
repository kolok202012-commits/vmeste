package ru.vmeste.app;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.text.InputFilter;
import android.view.*;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.*;

/** Общий стиль «Вместе»: цвета, карточки, кнопки, анимации. */
final class Ui {
    // «стекло» над туманным лесом: полупрозрачные панели и зелёный акцент
    static final int BG = 0xFF101A18, CARD = 0x2BFFFFFF, LINE = 0x55FFFFFF, TEXT = 0xFFFFFFFF,
            DIM = 0xFFB7C6C1, VIOLET = 0xFF1F9D63, PINK = 0xFF35C98A, CYAN = 0xFF8FF0C0;

    static int dp(Context c, float v) { return Math.round(v * c.getResources().getDisplayMetrics().density); }

    static GradientDrawable round(Context c, int color, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(c, radius));
        return d;
    }

    static GradientDrawable gradient(Context c, float radius) {
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{VIOLET, PINK});
        d.setCornerRadius(dp(c, radius));
        return d;
    }

    static Drawable ripple(Drawable content) {
        return new RippleDrawable(ColorStateList.valueOf(0x44FFFFFF), content, null);
    }

    static LinearLayout.LayoutParams params(Context c, int width, int height, int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(width, height);
        p.topMargin = dp(c, top);
        return p;
    }

    static LinearLayout column(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    static LinearLayout card(ViewGroup parent) {
        Context c = parent.getContext();
        LinearLayout l = column(c);
        GradientDrawable bg = round(c, CARD, 22);
        bg.setStroke(dp(c, 1), LINE);
        l.setBackground(bg);
        int pad = dp(c, 16);
        l.setPadding(pad, pad, pad, pad);
        parent.addView(l, params(c, -1, -2, 14));
        return l;
    }

    static TextView text(ViewGroup parent, String s, float size, int color) {
        Context c = parent.getContext();
        TextView v = new TextView(c);
        v.setText(s);
        v.setTextSize(size);
        v.setTextColor(color);
        v.setPadding(0, dp(c, 4), 0, dp(c, 4));
        parent.addView(v);
        return v;
    }

    static TextView bold(TextView v) {
        v.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        return v;
    }

    /** Кнопка: главная с градиентом, остальные полупрозрачные. */
    static TextView button(ViewGroup parent, String label, boolean primary, Runnable click) {
        Context c = parent.getContext();
        TextView b = new TextView(c);
        b.setText(label);
        b.setTextSize(16);
        b.setTextColor(TEXT);
        b.setGravity(Gravity.CENTER);
        bold(b);
        b.setBackground(ripple(primary ? gradient(c, 16) : round(c, 0x26FFFFFF, 16)));
        b.setOnClickListener(v -> click.run());
        springy(b);
        parent.addView(b, params(c, -1, dp(c, 52), 10));
        return b;
    }

    static EditText input(ViewGroup parent, String hint, int max) {
        Context c = parent.getContext();
        EditText e = new EditText(c);
        e.setHint(hint);
        e.setHintTextColor(DIM);
        e.setTextColor(TEXT);
        e.setSingleLine(true);
        e.setFilters(new InputFilter[]{new InputFilter.LengthFilter(max)});
        GradientDrawable bg = round(c, 0x22000000, 14);
        bg.setStroke(dp(c, 1), LINE);
        e.setBackground(bg);
        e.setPadding(dp(c, 16), dp(c, 14), dp(c, 16), dp(c, 14));
        parent.addView(e, params(c, -1, -2, 8));
        return e;
    }

    /** Элемент чуть сжимается под пальцем и пружинит обратно. */
    static void springy(View v) {
        v.setOnTouchListener((view, e) -> {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                view.animate().scaleX(0.94f).scaleY(0.94f).setDuration(90).start();
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                view.animate().scaleX(1f).scaleY(1f).setDuration(280)
                        .setInterpolator(new OvershootInterpolator(3f)).start();
            }
            return false;
        });
    }

    /** Появление снизу с задержкой по номеру. */
    static void appear(View v, int order) {
        v.setAlpha(0f);
        v.setTranslationY(dp(v.getContext(), 28));
        v.animate().alpha(1f).translationY(0f).setStartDelay(Math.min(order, 10) * 55L).setDuration(380)
                .setInterpolator(new DecelerateInterpolator()).start();
    }

    static void appearChildren(ViewGroup g) {
        for (int i = 0; i < g.getChildCount(); i++) appear(g.getChildAt(i), i);
    }
}
