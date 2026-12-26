package ru.vmeste.app;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import org.json.*;

/** Выбор треков: карточки с обложкой, исполнителем, альбомом и длительностью. */
final class TrackSheet {
    interface Picked { void add(JSONArray tracks); }
    interface Search { void find(String text); }

    private static final int LIMIT = 50;
    private final Activity activity;
    private final Sheet sheet;
    private final TextView empty, confirm;
    private final List<JSONObject> all = new ArrayList<>(), visible = new ArrayList<>();
    private final LinkedHashMap<String, JSONObject> picked = new LinkedHashMap<>();
    private String filter = "";

    private final BaseAdapter adapter = new BaseAdapter() {
        @Override public int getCount() { return visible.size(); }
        @Override public Object getItem(int i) { return visible.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override public View getView(int i, View old, ViewGroup parent) {
            Holder h = old == null ? new Holder() : (Holder) old.getTag();
            JSONObject t = visible.get(i);
            String id = t.optString("id");
            h.id = id;
            h.title.setText(t.optString("title") + (t.optBoolean("explicit") ? "  🅴" : ""));
            h.artist.setText(t.optString("artist"));
            String album = t.optString("album");
            h.album.setText(album);
            h.album.setVisibility(album.isEmpty() ? View.GONE : View.VISIBLE);
            long d = t.optLong("dur");
            h.length.setText(String.format(Locale.ROOT, "%d:%02d", d / 60000, d / 1000 % 60));
            boolean on = picked.containsKey(id);
            h.check.setIcon(on ? IconButton.CHECK : IconButton.PLUS);
            h.check.setActiveColor(on);
            h.card.setBackground(Ui.ripple(Ui.round(activity, on ? 0x5535C98A : 0x14FFFFFF, 16)));
            h.art.setImageDrawable(null);
            h.art.setTag(id);
            Covers.load(t.optString("cover"), 200, b -> {
                if (id.equals(h.art.getTag())) h.art.setImageBitmap(b);
            });
            return h.root;
        }
    };

    private final class Holder {
        final FrameLayout root = new FrameLayout(activity);
        final LinearLayout card = new LinearLayout(activity);
        final ImageView art = new ImageView(activity);
        final TextView title, artist, album, length;
        final IconButton check;
        String id;

        Holder() {
            root.setPadding(0, Ui.dp(activity, 4), 0, Ui.dp(activity, 4));
            root.addView(card);
            card.setGravity(Gravity.CENTER_VERTICAL);
            int p = Ui.dp(activity, 8);
            card.setPadding(p, p, p, p);
            art.setBackground(Ui.gradient(activity, 10));
            art.setClipToOutline(true);
            art.setScaleType(ImageView.ScaleType.CENTER_CROP);
            card.addView(art, new LinearLayout.LayoutParams(Ui.dp(activity, 68), Ui.dp(activity, 68)));
            LinearLayout texts = Ui.column(activity);
            texts.setPadding(Ui.dp(activity, 12), 0, Ui.dp(activity, 6), 0);
            title = Ui.bold(line(texts, 16, Ui.TEXT));
            artist = line(texts, 14, Ui.DIM);
            album = line(texts, 12, 0x99B7C6C1);
            card.addView(texts, new LinearLayout.LayoutParams(0, -2, 1));
            length = Ui.text(card, "", 13, Ui.DIM);
            check = new IconButton(activity, IconButton.PLUS, false, "Выбрать", () -> { });
            check.setClickable(false);
            card.addView(check, new LinearLayout.LayoutParams(Ui.dp(activity, 42), Ui.dp(activity, 42)));
            root.setTag(this);
        }

        private TextView line(ViewGroup parent, int size, int color) {
            TextView v = Ui.text(parent, "", size, color);
            v.setSingleLine(true);
            v.setEllipsize(TextUtils.TruncateAt.END);
            v.setPadding(0, 0, 0, 0);
            return v;
        }
    }

    TrackSheet(Activity a, String header, Search search, Picked done) {
        activity = a;
        sheet = new Sheet(a, header, true);
        EditText field = sheet.input(search == null ? "Найти в списке" : "Трек или исполнитель", 80);
        Handler delay = new Handler(Looper.getMainLooper());
        field.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int b, int c, int d) { }
            @Override public void onTextChanged(CharSequence s, int b, int c, int d) { }
            @Override public void afterTextChanged(Editable s) {
                String q = s.toString().trim();
                delay.removeCallbacksAndMessages(null);
                if (search == null) {
                    filter = q.toLowerCase();
                    apply();
                } else if (q.length() > 1) {
                    delay.postDelayed(() -> {
                        empty.setText("Ищем…");
                        search.find(q);
                    }, 600);
                }
            }
        });
        empty = Ui.text(sheet.body, search == null ? "Загружаем…" : "Начните вводить название", 15, Ui.DIM);
        empty.setGravity(Gravity.CENTER);
        ListView list = new ListView(a);
        list.setDivider(null);
        list.setSelector(android.R.color.transparent);
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, i, id) -> toggle(visible.get(i)));
        sheet.body.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        confirm = Ui.button(sheet.body, "Отметьте треки", true, () -> {
            if (picked.isEmpty()) return;
            JSONArray out = new JSONArray();
            for (JSONObject t : picked.values()) out.put(t);
            sheet.close();
            done.add(out);
        });
        confirm.setAlpha(0.45f);
        sheet.show();
    }

    boolean showing() { return sheet.dialog.isShowing(); }

    void set(JSONArray tracks) {
        all.clear();
        for (int i = 0; i < tracks.length(); i++) all.add(tracks.optJSONObject(i));
        apply();
    }

    private void apply() {
        visible.clear();
        for (JSONObject t : all) {
            String text = (t.optString("title") + " " + t.optString("artist") + " " + t.optString("album"))
                    .toLowerCase();
            if (text.contains(filter)) visible.add(t);
        }
        empty.setText("Ничего не нашлось");
        empty.setVisibility(visible.isEmpty() ? View.VISIBLE : View.GONE);
        adapter.notifyDataSetChanged();
    }

    private void toggle(JSONObject t) {
        String id = t.optString("id");
        if (picked.remove(id) == null) {
            if (picked.size() >= LIMIT) {
                Toast.makeText(activity, "За один раз не больше " + LIMIT, Toast.LENGTH_SHORT).show();
                return;
            }
            picked.put(id, t);
        }
        confirm.setText(picked.isEmpty() ? "Отметьте треки" : "Добавить в очередь: " + picked.size());
        confirm.setAlpha(picked.isEmpty() ? 0.45f : 1f);
        adapter.notifyDataSetChanged();
    }
}
