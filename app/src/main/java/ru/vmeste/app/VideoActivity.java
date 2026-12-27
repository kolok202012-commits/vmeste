package ru.vmeste.app;

import android.app.Activity;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.*;

/** Просмотр видео из переписки. */
public final class VideoActivity extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);
        VideoView video = new VideoView(this);
        root.addView(video, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        setContentView(root);
        MediaController controls = new MediaController(this);
        controls.setAnchorView(video);
        video.setMediaController(controls);
        video.setOnErrorListener((p, what, extra) -> {
            Toast.makeText(this, "Телефон не смог открыть это видео", Toast.LENGTH_LONG).show();
            finish();
            return true;
        });
        video.setVideoPath(getIntent().getStringExtra("path"));
        video.start();
    }
}
