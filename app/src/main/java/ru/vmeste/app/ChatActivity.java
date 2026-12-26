package ru.vmeste.app;

import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.os.Bundle;
import android.text.InputFilter;
import android.view.*;
import android.widget.*;
import java.text.SimpleDateFormat;
import java.util.*;

/** Переписка: чат комнаты ("r:КОД") или личные сообщения ("d:номер друга"). */
public final class ChatActivity extends Activity {
    private String conv, name;
    private ChatStore store;
    private CursorAdapter adapter;

    static Intent intent(Context c, String conv, String title) {
        return new Intent(c, ChatActivity.class).putExtra("conv", conv).putExtra("title", title);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        conv = getIntent().getStringExtra("conv");
        name = getIntent().getStringExtra("title");
        store = ChatStore.get(this);

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setFitsSystemWindows(true);
        TextView head = new TextView(this);
        head.setText(name);
        head.setTextSize(22);
        head.setPadding(24, 24, 24, 24);
        page.addView(head);

        ListView list = new ListView(this);
        list.setStackFromBottom(true);
        list.setTranscriptMode(ListView.TRANSCRIPT_MODE_NORMAL);
        list.setDivider(null);
        adapter = new CursorAdapter(this, null, false) {
            @Override public View newView(Context c, Cursor cursor, ViewGroup parent) {
                TextView v = new TextView(c);
                v.setTextSize(16);
                v.setPadding(24, 12, 24, 12);
                return v;
            }

            @Override public void bindView(View view, Context c, Cursor m) {
                boolean mine = m.getInt(1) == 1;
                String mark = mine && conv.startsWith("d:")
                        ? (m.getInt(5) == ChatStore.DELIVERED ? "  ✓✓" : m.getInt(5) == ChatStore.SENT ? "  ✓" : "  🕓")
                        : "";
                String when = new SimpleDateFormat("d MMM HH:mm", new Locale("ru")).format(new Date(m.getLong(4)));
                TextView v = (TextView) view;
                v.setText((mine ? "Вы" : m.getString(2)) + "  ·  " + when + mark + "\n" + m.getString(3));
                v.setGravity(mine ? Gravity.END : Gravity.START);
            }
        };
        list.setAdapter(adapter);
        page.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        LinearLayout row = new LinearLayout(this);
        EditText input = new EditText(this);
        input.setHint("Сообщение");
        input.setMaxLines(4);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(1000)});
        row.addView(input, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button send = new Button(this);
        send.setText("➤");
        send.setContentDescription("Отправить");
        send.setOnClickListener(v -> {
            String text = input.getText().toString().trim();
            if (!text.isEmpty() && send(text)) input.setText("");
        });
        row.addView(send);
        page.addView(row);
        setContentView(page);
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
