package ru.vmeste.app;

import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.os.Bundle;
import android.text.*;
import android.text.style.*;
import android.view.*;
import android.widget.*;
import java.text.SimpleDateFormat;
import java.util.*;

/** Переписка: чат комнаты ("r:КОД") или личные сообщения ("d:номер друга"). */
public final class ChatActivity extends Activity {
    private String conv, name;
    private ChatStore store;
    private CursorAdapter adapter;
    private Reactions.Tally reactions = new Reactions.Tally();
    private long newest;
    private String friendUid = "";
    private String quoteWho = "", quoteText = ""; // на что сейчас отвечаем
    private TextView quoteBar;
    private EditText field;
    private TextView status, ask;
    private final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
    private final java.util.concurrent.ExecutorService net = java.util.concurrent.Executors.newSingleThreadExecutor();
    private long typingSent;
    private volatile java.net.HttpURLConnection typingStream;
    private volatile int generation;

    private final Runnable statusTick = new Runnable() {
        @Override public void run() {
            if (friendUid.isEmpty()) {
                Room room = chatRoom();
                String typers = room == null ? "" : room.typingText();
                if (!typers.contentEquals(status.getText())) status.setText(typers);
                status.setVisibility(typers.isEmpty() ? View.GONE : View.VISIBLE);
                main.postDelayed(this, 700);
                return;
            }
            Presence.State s = Presence.of(friendUid);
            String text = Presence.isTyping(friendUid) ? "печатает…" : s.text();
            if (!text.contentEquals(status.getText())) status.setText(text);
            status.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
            ask.setVisibility(s.room ? View.VISIBLE : View.GONE);
            main.postDelayed(this, 700);
        }
    };

    static Intent intent(Context c, String conv, String title) {
        return new Intent(c, ChatActivity.class).putExtra("conv", conv).putExtra("title", title);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        conv = getIntent().getStringExtra("conv");
        name = getIntent().getStringExtra("title");
        store = ChatStore.get(this);

        LinearLayout page = Ui.column(this);
        page.setFitsSystemWindows(true);
        if (conv.startsWith("d:")) friendUid = friendUid();
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(Ui.dp(this, 16), Ui.dp(this, 12), Ui.dp(this, 16), Ui.dp(this, 10));
        if (!friendUid.isEmpty()) {
            FrameLayout art = new FrameLayout(this);
            art.setBackground(Ui.gradient(this, 22));
            art.setClipToOutline(true);
            Pictures.avatar(art, friendUid);
            head.addView(art, new LinearLayout.LayoutParams(Ui.dp(this, 44), Ui.dp(this, 44)));
            head.setOnClickListener(v -> ProfileSheet.show(this, friendUid, name, conv));
        }
        TextView title = new TextView(this);
        title.setText(name);
        title.setTextSize(22);
        title.setTextColor(Ui.TEXT);
        title.setPadding(Ui.dp(this, 12), 0, 0, 0);
        LinearLayout names = Ui.column(this);
        names.addView(Ui.bold(title));
        status = Ui.text(names, "", 13, Ui.CYAN);
        status.setPadding(Ui.dp(this, 12), 0, 0, 0);
        status.setVisibility(View.GONE);
        head.addView(names, new LinearLayout.LayoutParams(0, -2, 1));
        page.addView(head);
        ask = Ui.button(page, "Попроситься в комнату", false, this::askJoin);
        ask.setVisibility(View.GONE);

        ListView list = new SwipeList(this, this::replyTo);
        list.setStackFromBottom(true);
        list.setTranscriptMode(ListView.TRANSCRIPT_MODE_NORMAL);
        list.setDivider(null);
        list.setSelector(android.R.color.transparent);
        adapter = new CursorAdapter(this, null, false) {
            @Override public View newView(Context c, Cursor cursor, ViewGroup parent) {
                LinearLayout row = new LinearLayout(c);
                row.setPadding(Ui.dp(c, 10), Ui.dp(c, 4), Ui.dp(c, 10), Ui.dp(c, 4));
                Bubble b = new Bubble();
                b.art = new FrameLayout(c);
                b.art.setBackground(Ui.gradient(c, 18));
                b.art.setClipToOutline(true);
                b.letter = new TextView(c);
                b.letter.setTextColor(Ui.TEXT);
                b.letter.setGravity(Gravity.CENTER);
                b.art.addView(b.letter, new FrameLayout.LayoutParams(-1, -1));
                b.face = new ImageView(c);
                b.face.setScaleType(ImageView.ScaleType.CENTER_CROP);
                b.art.addView(b.face, new FrameLayout.LayoutParams(-1, -1));
                LinearLayout.LayoutParams art = new LinearLayout.LayoutParams(Ui.dp(c, 36), Ui.dp(c, 36));
                art.rightMargin = Ui.dp(c, 8);
                row.addView(b.art, art);
                LinearLayout column = Ui.column(c);
                b.quote = new TextView(c);
                b.quote.setTextSize(13);
                b.quote.setTextColor(Ui.DIM);
                b.quote.setMaxLines(2);
                b.quote.setMaxWidth(Ui.dp(c, 260));
                b.quote.setPadding(Ui.dp(c, 10), Ui.dp(c, 4), Ui.dp(c, 10), Ui.dp(c, 4));
                b.quote.setBackground(Ui.round(c, 0x66000000, 10));
                column.addView(b.quote, new LinearLayout.LayoutParams(-2, -2));
                b.image = new ImageView(c);
                b.image.setAdjustViewBounds(true);
                b.image.setScaleType(ImageView.ScaleType.FIT_CENTER);
                column.addView(b.image, new LinearLayout.LayoutParams(-2, -2));
                b.text = new TextView(c);
                b.text.setTextSize(16);
                b.text.setTextColor(Ui.TEXT);
                b.text.setPadding(Ui.dp(c, 14), Ui.dp(c, 8), Ui.dp(c, 14), Ui.dp(c, 8));
                b.text.setMaxWidth(Ui.dp(c, 270));
                column.addView(b.text, new LinearLayout.LayoutParams(-2, -2));
                b.chips = new LinearLayout(c);
                column.addView(b.chips, new LinearLayout.LayoutParams(-2, -2));
                row.addView(column, new LinearLayout.LayoutParams(-2, -2));
                row.setTag(b);
                return row;
            }

            @Override public void bindView(View view, Context c, Cursor m) {
                Bubble b = (Bubble) view.getTag();
                boolean mine = m.getInt(1) == 1;
                String mark = mine && conv.startsWith("d:")
                        ? (m.getInt(5) == ChatStore.DELIVERED ? "  ✓✓" : m.getInt(5) == ChatStore.SENT ? "  ✓" : "  отправляется")
                        : "";
                String when = new SimpleDateFormat("d MMM HH:mm", new Locale("ru")).format(new Date(m.getLong(4)));
                String who = mine || conv.startsWith("d:") ? "" : m.getString(2) + "\n";
                String[] parts = Media.split(m.getString(3));
                Media media = Media.parse(parts[2]);
                String body = media == null ? parts[2] : media.kind == 'v' ? "▶  Видео: нажмите, чтобы смотреть" : "";
                SpannableString text = new SpannableString(who + body + (body.isEmpty() ? "" : "\n") + when + mark);
                text.setSpan(new ForegroundColorSpan(Ui.CYAN), 0, who.length(), 0);
                int tail = text.length() - when.length() - mark.length();
                text.setSpan(new ForegroundColorSpan(0xAAFFFFFF), tail, text.length(), 0);
                text.setSpan(new RelativeSizeSpan(0.7f), tail, text.length(), 0);
                LinearLayout row = (LinearLayout) view;
                row.setGravity((mine ? Gravity.END : Gravity.START) | Gravity.BOTTOM);
                b.quote.setVisibility(parts[1].isEmpty() ? View.GONE : View.VISIBLE);
                b.quote.setText(parts[0] + "\n" + parts[1]);
                bindMedia(b.image, b.text, media);
                b.text.setText(text);
                b.text.setBackground(mine ? Ui.gradient(c, 18) : Ui.round(c, 0x3DFFFFFF, 18));
                String id = m.getString(6);
                bindChips(b.chips, id, mine);
                // долгое нажатие по пузырю, фото или пустому месту строки
                int position = m.getPosition();
                View.OnLongClickListener menu = v -> {
                    messageMenu(position, id);
                    return true;
                };
                row.setOnLongClickListener(menu);
                b.text.setOnLongClickListener(menu);
                b.image.setOnLongClickListener(menu);

                b.art.setVisibility(mine ? View.GONE : View.VISIBLE);
                if (!mine) {
                    String[] from = m.getString(7).split("\\|", 2);
                    String uid = conv.startsWith("d:") ? friendUid : from.length > 1 ? from[1] : "";
                    String sender = m.getString(2);
                    b.letter.setText(sender.isEmpty() ? "?" : sender.substring(0, 1).toUpperCase());
                    b.face.setImageBitmap(Pictures.face(c, uid, () -> notifyDataSetChanged()));
                    b.art.setContentDescription("Профиль: " + sender);
                    b.art.setOnClickListener(v -> {
                        if (uid.isEmpty()) toast("Это старое сообщение, профиль недоступен");
                        else ProfileSheet.show(ChatActivity.this, uid, sender, conv);
                    });
                }
                // выезжают только свежие сообщения, а не вся история при прокрутке
                row.animate().cancel();
                row.setAlpha(1f);
                row.setTranslationX(0f);
                row.setTranslationY(0f);
                if (m.getLong(4) > newest) {
                    newest = m.getLong(4);
                    if (System.currentTimeMillis() - newest < 5000) Ui.appear(row, 0);
                }
            }
        };
        list.setAdapter(adapter);
        page.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));

        quoteBar = Ui.text(page, "", 14, Ui.TEXT);
        quoteBar.setMaxLines(2);
        quoteBar.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16), Ui.dp(this, 8));
        quoteBar.setBackground(Ui.round(this, 0x66000000, 12));
        quoteBar.setVisibility(View.GONE);
        quoteBar.setContentDescription("Отменить ответ");
        quoteBar.setOnClickListener(v -> clearQuote());

        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(this, 12), Ui.dp(this, 6), Ui.dp(this, 8), Ui.dp(this, 10));
        EditText input = Ui.input(row, "Сообщение", 880);
        field = input;
        input.setSingleLine(false);
        input.setMaxLines(4);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { typed(s.toString().trim()); }
            @Override public void afterTextChanged(Editable e) { }
        });
        row.addView(new IconButton(this, IconButton.PLUS, false, "Фото, видео или стикер", this::attach), 0,
                new LinearLayout.LayoutParams(Ui.dp(this, 50), Ui.dp(this, 50)));
        row.addView(new IconButton(this, IconButton.SEND, true, "Отправить", () -> {
            String text = input.getText().toString().trim();
            if (!text.isEmpty() && send(text)) input.setText("");
        }), new LinearLayout.LayoutParams(Ui.dp(this, 58), Ui.dp(this, 58)));
        page.addView(row);
        android.widget.FrameLayout root = new android.widget.FrameLayout(this);
        root.addView(new Forest(this), new android.widget.FrameLayout.LayoutParams(-1, -1));
        root.addView(page, new android.widget.FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
    }

    private static final class Bubble {
        FrameLayout art;
        ImageView face, image;
        TextView letter, quote, text;
        LinearLayout chips;
    }

    /** Отмечает «печатает» не чаще раза в три секунды; пустое поле снимает отметку. */
    private void typed(String text) {
        Room room = chatRoom();
        if (friendUid.isEmpty() && room == null) return;
        long now = System.currentTimeMillis();
        if (text.isEmpty()) {
            if (typingSent == 0) return;
            typingSent = 0;
            if (room != null) room.typing(false);
            else background(c -> Presence.stopTyping(c, friendUid));
        } else if (now - typingSent > 3000) {
            typingSent = now;
            if (room != null) room.typing(true);
            else background(c -> Presence.typing(c, friendUid));
        }
    }

    /** Комната этого чата, если мы сейчас в ней. */
    private Room chatRoom() {
        Room room = PlayerService.self == null ? null : PlayerService.self.room;
        return room != null && conv.equals("r:" + room.code) ? room : null;
    }

    private interface CloudTask { void run(Cloud c) throws Exception; }

    private void background(CloudTask task) {
        net.execute(() -> {
            try {
                Cloud cloud = Account.cloud(this);
                if (cloud != null) task.run(cloud);
            } catch (Exception ignored) { }
        });
    }

    /** Слушает, кто сейчас мне печатает. */
    private void listenTyping() {
        int mine = ++generation;
        Thread t = new Thread(() -> {
            while (mine == generation) {
                try {
                    Cloud cloud = Account.cloud(this);
                    if (cloud == null) return;
                    java.net.HttpURLConnection c = cloud.stream("typing/" + cloud.uid);
                    typingStream = c;
                    try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(
                            c.getInputStream(), java.nio.charset.StandardCharsets.UTF_8))) {
                        String line;
                        while (mine == generation && (line = r.readLine()) != null) {
                            if (line.startsWith("data: {")) {
                                org.json.JSONObject d = new org.json.JSONObject(line.substring(6));
                                Presence.typingEvent(d.getString("path"), d.opt("data"));
                            } else if (line.equals("event: auth_revoked") || line.equals("event: cancel")) {
                                break;
                            }
                        }
                    } finally {
                        c.disconnect();
                    }
                } catch (Exception ignored) { }
                try {
                    Thread.sleep(5000);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "typing");
        t.setDaemon(true);
        t.start();
    }

    private void askJoin() {
        org.json.JSONArray friends = Friends.list(getSharedPreferences("app", MODE_PRIVATE), "friends");
        for (int i = 0; i < friends.length(); i++) {
            org.json.JSONObject f = friends.optJSONObject(i);
            if (!friendUid.equals(f.optString("uid")) || InboxService.self == null) continue;
            try {
                SharedPreferences prefs = getSharedPreferences("app", MODE_PRIVATE);
                org.json.JSONObject m = new org.json.JSONObject().put("type", "join").put("code", "")
                        .put("name", prefs.getString("name", "Гость")).put("username", Account.username(this))
                        .put("push", prefs.getString("push", ""));
                JoinRequests.asked(this, f.optString("pub"));
                InboxService.self.send(f, m, () -> toast("Запрос отправлен. Ждём ответа"),
                        () -> toast("Не отправилось, проверьте связь"));
            } catch (org.json.JSONException e) {
                throw new IllegalStateException(e);
            }
            return;
        }
        toast("Нет связи, попробуйте ещё раз");
    }

    private String friendUid() {
        org.json.JSONArray friends = Friends.list(getSharedPreferences("app", MODE_PRIVATE), "friends");
        for (int i = 0; i < friends.length(); i++) {
            org.json.JSONObject f = friends.optJSONObject(i);
            try {
                if (conv.equals("d:" + Social.idOf(f.optString("pub")))) return f.optString("uid");
            } catch (java.security.GeneralSecurityException ignored) { }
        }
        return "";
    }

    /** Значки реакций под сообщением; нажатие ставит такую же или убирает свою. */
    private void bindChips(LinearLayout chips, String id, boolean mine) {
        chips.removeAllViews();
        java.util.Map<String, java.util.List<String>> on = reactions.on(id);
        chips.setVisibility(on.isEmpty() ? View.GONE : View.VISIBLE);
        chips.setGravity(mine ? Gravity.END : Gravity.START);
        for (java.util.Map.Entry<String, java.util.List<String>> r : on.entrySet()) {
            String emoji = r.getKey();
            int count = r.getValue().size();
            TextView chip = new TextView(this);
            chip.setText(count > 1 ? emoji + " " + count : emoji);
            chip.setTextSize(15);
            chip.setTextColor(Ui.TEXT);
            chip.setPadding(Ui.dp(this, 10), Ui.dp(this, 3), Ui.dp(this, 10), Ui.dp(this, 3));
            chip.setBackground(Ui.round(this, emoji.equals(reactions.mine(id)) ? 0x9946D9C8 : 0x66000000, 14));
            chip.setContentDescription("Реакция " + emoji + ": " + TextUtils.join(", ", r.getValue()));
            chip.setOnClickListener(v -> react(id, emoji));
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
            p.topMargin = p.rightMargin = Ui.dp(this, 4);
            chips.addView(chip, p);
        }
    }

    /** Повторное нажатие на свою реакцию убирает её. */
    private void react(String id, String emoji) {
        deliver(Reactions.make(id, emoji.equals(reactions.mine(id)) ? "" : emoji));
    }

    private void messageMenu(int position, String id) {
        Sheet s = new Sheet(this, "Реакция", false);
        LinearLayout line = new LinearLayout(this);
        for (String emoji : Reactions.EMOJI) {
            TextView v = new TextView(this);
            v.setText(emoji);
            v.setTextSize(26);
            v.setTextColor(Ui.TEXT);
            v.setGravity(Gravity.CENTER);
            if (emoji.equals(reactions.mine(id))) v.setBackground(Ui.round(this, 0x9946D9C8, 20));
            v.setOnClickListener(x -> {
                s.close();
                react(id, emoji);
            });
            line.addView(v, new LinearLayout.LayoutParams(0, Ui.dp(this, 52), 1));
        }
        s.body.addView(line, new LinearLayout.LayoutParams(-1, -2));
        for (java.util.Map.Entry<String, java.util.List<String>> r : reactions.on(id).entrySet()) {
            s.message(r.getKey() + "  " + TextUtils.join(", ", r.getValue()));
        }
        s.button("Ответить", false, () -> replyTo(position));
        s.show();
    }

    private void replyTo(int position) {
        Cursor m = adapter.getCursor();
        if (m == null || !m.moveToPosition(position)) return;
        quoteWho = m.getInt(1) == 1
                ? getSharedPreferences("app", MODE_PRIVATE).getString("name", "Я") : m.getString(2);
        quoteText = m.getString(3);
        quoteBar.setText("Ответ для " + quoteWho + " (нажмите, чтобы отменить)\n" + Media.preview(quoteText));
        quoteBar.setVisibility(View.VISIBLE);
        field.requestFocus();
        ((android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                .showSoftInput(field, 0);
    }

    private void clearQuote() {
        quoteText = "";
        quoteBar.setVisibility(View.GONE);
    }

    private void bindMedia(ImageView image, TextView text, Media media) {
        image.setOnClickListener(null);
        image.setClickable(false);
        text.setOnClickListener(null);
        text.setClickable(false);
        image.setImageDrawable(null);
        if (media == null) {
            image.setVisibility(View.GONE);
            return;
        }
        if (media.kind == 'v') {
            image.setVisibility(View.GONE);
            text.setOnClickListener(v -> playVideo(media));
            return;
        }
        image.setVisibility(View.VISIBLE);
        if (media.kind == 's') {
            image.getLayoutParams().width = image.getLayoutParams().height = Ui.dp(this, 128);
            image.setImageResource(getResources().getIdentifier("st_" + media.id, "drawable", getPackageName()));
            return;
        }
        image.getLayoutParams().width = Ui.dp(this, 240);
        image.getLayoutParams().height = -2;
        android.graphics.Bitmap photo = Pictures.photo(this, media, () -> adapter.notifyDataSetChanged());
        if (photo == null) {
            image.getLayoutParams().height = Ui.dp(this, 180);
            image.setBackgroundColor(0x33FFFFFF);
            return;
        }
        image.setBackground(null);
        image.setImageBitmap(photo);
        image.setOnClickListener(v -> {
            Dialog d = new Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
            ImageView full = new ImageView(this);
            full.setImageBitmap(photo);
            full.setOnClickListener(x -> d.dismiss());
            d.setContentView(full);
            d.show();
        });
    }

    private void playVideo(Media media) {
        toast("Загружаем видео…");
        new Thread(() -> {
            try {
                String path = Pictures.fetch(this, media).getPath();
                runOnUiThread(() -> startActivity(new Intent(this, VideoActivity.class).putExtra("path", path)));
            } catch (Throwable e) {
                runOnUiThread(() -> toast("Видео не загрузилось: " + e.getMessage()));
            }
        }).start();
    }

    private void attach() {
        Sheet s = new Sheet(this, "Отправить", false);
        s.button("Сфотографировать", true, this::shoot);
        s.button("Фото из галереи", false, () -> pick("image/*", 1));
        s.button("Видео (до 8 МБ)", false, () -> pick("video/*", 2));
        LinearLayout line = null;
        for (int i = 0; i < Media.STICKERS.length; i++) {
            if (i % 4 == 0) {
                line = new LinearLayout(this);
                s.body.addView(line, new LinearLayout.LayoutParams(-1, -2));
            }
            String sticker = Media.STICKERS[i];
            ImageView v = new ImageView(this);
            v.setImageResource(getResources().getIdentifier("st_" + sticker, "drawable", getPackageName()));
            v.setContentDescription("Стикер " + (i + 1));
            v.setPadding(Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8));
            v.setAdjustViewBounds(true);
            v.setOnClickListener(x -> {
                s.close();
                send(Media.sticker(sticker));
            });
            line.addView(v, new LinearLayout.LayoutParams(0, Ui.dp(this, 84), 1));
        }
        s.show();
    }

    private static final int SHOT = 3;

    /** Снимает камерой телефона и сразу отправляет в чат. */
    private void shoot() {
        PhotoProvider.file(this).delete();
        android.net.Uri target = PhotoProvider.uri(this);
        Intent camera = new Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE)
                .putExtra(android.provider.MediaStore.EXTRA_OUTPUT, target)
                .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        camera.setClipData(android.content.ClipData.newRawUri("", target));
        try {
            startActivityForResult(camera, SHOT);
        } catch (ActivityNotFoundException e) {
            toast("На телефоне нет приложения камеры");
        }
    }

    private void pick(String type, int request) {
        try {
            startActivityForResult(new Intent(Intent.ACTION_GET_CONTENT).setType(type), request);
        } catch (ActivityNotFoundException e) {
            toast("На телефоне нет приложения для выбора файлов");
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        if (result != RESULT_OK) return;
        // камера пишет снимок в наш файл и ничего не возвращает
        android.net.Uri uri = request == SHOT ? PhotoProvider.uri(this) : data == null ? null : data.getData();
        if (uri == null || request == SHOT && PhotoProvider.file(this).length() == 0) return;
        toast("Отправляем файл…");
        boolean video = request == 2;
        new Thread(() -> {
            try {
                Cloud cloud = Account.cloud(this);
                byte[] bytes = video ? Pictures.read(this, uri, Media.MAX_BYTES) : Pictures.jpeg(this, uri, 1280, false);
                String message = Media.upload(cloud, video, bytes);
                runOnUiThread(() -> send(message));
            } catch (Throwable e) {
                runOnUiThread(() -> toast("Не отправилось: " + e.getMessage()));
            }
        }).start();
    }

    private boolean send(String body) {
        boolean sent = deliver(quoteText.isEmpty() ? body : Media.reply(quoteWho, quoteText, body));
        if (sent) clearQuote();
        return sent;
    }

    private boolean deliver(String text) {
        if (conv.startsWith("d:")) {
            store.add(conv, name, UUID.randomUUID().toString(), true, "", "", text,
                    System.currentTimeMillis(), ChatStore.QUEUED);
            if (InboxService.self != null) InboxService.self.flush();
            return true;
        }
        Room room = PlayerService.self == null ? null : PlayerService.self.room;
        if (room == null || !conv.equals("r:" + room.code)) {
            toast("Вы уже не в этой комнате: переписка доступна только для чтения");
            return false;
        }
        if (!room.connected() || !room.hostOnline()) {
            toast("Нет связи с комнатой");
            return false;
        }
        room.say(text);
        return true;
    }

    private void refresh() {
        store.markRead(conv);
        reactions = store.reactions(conv);
        adapter.changeCursor(store.shown(conv));
    }

    @Override protected void onStart() {
        super.onStart();
        ChatStore.open = conv;
        ChatStore.listener = () -> runOnUiThread(this::refresh);
        InboxService.chatListener = m -> JoinRequests.show(this, m);
        InboxService.visible++;
        InboxService.start(this);
        if (!friendUid.isEmpty()) {
            Online.now();
            listenTyping();
            main.post(statusTick);
        } else if (conv.startsWith("r:")) {
            main.post(statusTick);
        }
        getSystemService(NotificationManager.class).cancel(conv.hashCode());
        refresh();
    }

    @Override protected void onStop() {
        ChatStore.open = "";
        ChatStore.listener = null;
        InboxService.chatListener = null;
        generation++;
        java.net.HttpURLConnection c = typingStream;
        if (c != null) new Thread(c::disconnect).start();
        main.removeCallbacks(statusTick);
        typed("");
        InboxService.hidden(this);
        super.onStop();
    }

    @Override protected void onDestroy() {
        adapter.changeCursor(null);
        net.shutdown();
        super.onDestroy();
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }
}
