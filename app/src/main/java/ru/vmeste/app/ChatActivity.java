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
    private long newest;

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
        TextView head = Ui.bold(Ui.text(page, name, 22, Ui.TEXT));
        head.setPadding(Ui.dp(this, 20), Ui.dp(this, 16), Ui.dp(this, 20), Ui.dp(this, 12));

        ListView list = new ListView(this);
        list.setStackFromBottom(true);
        list.setTranscriptMode(ListView.TRANSCRIPT_MODE_NORMAL);
        list.setDivider(null);
        list.setSelector(android.R.color.transparent);
        adapter = new CursorAdapter(this, null, false) {
            @Override public View newView(Context c, Cursor cursor, ViewGroup parent) {
                LinearLayout row = Ui.column(c);
                row.setPadding(Ui.dp(c, 12), Ui.dp(c, 4), Ui.dp(c, 12), Ui.dp(c, 4));
                TextView v = new TextView(c);
                v.setTextSize(16);
                v.setTextColor(Ui.TEXT);
                v.setPadding(Ui.dp(c, 14), Ui.dp(c, 8), Ui.dp(c, 14), Ui.dp(c, 8));
                v.setMaxWidth(Ui.dp(c, 280));
                row.addView(v, new LinearLayout.LayoutParams(-2, -2));
                ImageView image = new ImageView(c);
                image.setAdjustViewBounds(true);
                image.setScaleType(ImageView.ScaleType.FIT_CENTER);
                row.addView(image, 0, new LinearLayout.LayoutParams(-2, -2));
                return row;
            }

            @Override public void bindView(View view, Context c, Cursor m) {
                boolean mine = m.getInt(1) == 1;
                String mark = mine && conv.startsWith("d:")
                        ? (m.getInt(5) == ChatStore.DELIVERED ? "  ✓✓" : m.getInt(5) == ChatStore.SENT ? "  ✓" : "  отправляется")
                        : "";
                String when = new SimpleDateFormat("d MMM HH:mm", new Locale("ru")).format(new Date(m.getLong(4)));
                String who = mine ? "" : m.getString(2) + "\n";
                Media media = Media.parse(m.getString(3));
                String body = media == null ? m.getString(3) : media.kind == 's' ? ""
                        : media.kind == 'v' ? "▶  Видео: нажмите, чтобы смотреть" : "";
                SpannableString text = new SpannableString(who + body + (body.isEmpty() ? "" : "\n") + when + mark);
                text.setSpan(new ForegroundColorSpan(Ui.CYAN), 0, who.length(), 0);
                int tail = text.length() - when.length() - mark.length();
                text.setSpan(new ForegroundColorSpan(0xAAFFFFFF), tail, text.length(), 0);
                text.setSpan(new RelativeSizeSpan(0.7f), tail, text.length(), 0);
                LinearLayout row = (LinearLayout) view;
                row.setGravity(mine ? Gravity.END : Gravity.START);
                TextView v = (TextView) row.getChildAt(1);
                bindMedia((ImageView) row.getChildAt(0), v, media);
                v.setText(text);
                v.setBackground(mine ? Ui.gradient(c, 18) : Ui.round(c, 0x3DFFFFFF, 18));
                // выезжают только свежие сообщения, а не вся история при прокрутке
                row.animate().cancel();
                row.setAlpha(1f);
                row.setTranslationY(0f);
                if (m.getLong(4) > newest) {
                    newest = m.getLong(4);
                    if (System.currentTimeMillis() - newest < 5000) Ui.appear(row, 0);
                }
            }
        };
        list.setAdapter(adapter);
        page.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(this, 12), Ui.dp(this, 6), Ui.dp(this, 8), Ui.dp(this, 10));
        EditText input = Ui.input(row, "Сообщение", 1000);
        input.setSingleLine(false);
        input.setMaxLines(4);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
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
        s.button("Фото", true, () -> pick("image/*", 1));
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

    private void pick(String type, int request) {
        try {
            startActivityForResult(new Intent(Intent.ACTION_GET_CONTENT).setType(type), request);
        } catch (ActivityNotFoundException e) {
            toast("На телефоне нет приложения для выбора файлов");
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        toast("Отправляем файл…");
        android.net.Uri uri = data.getData();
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

    private boolean send(String text) {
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
        adapter.changeCursor(store.messages(conv));
    }

    @Override protected void onStart() {
        super.onStart();
        ChatStore.open = conv;
        ChatStore.listener = () -> runOnUiThread(this::refresh);
        InboxService.visible++;
        InboxService.start(this);
        getSystemService(NotificationManager.class).cancel(conv.hashCode());
        refresh();
    }

    @Override protected void onStop() {
        ChatStore.open = "";
        ChatStore.listener = null;
        InboxService.hidden(this);
        super.onStop();
    }

    @Override protected void onDestroy() {
        adapter.changeCursor(null);
        super.onDestroy();
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }
}
