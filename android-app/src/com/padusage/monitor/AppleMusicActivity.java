package com.padusage.monitor;

import android.app.Activity;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public class AppleMusicActivity extends Activity {
    private static final String BASE_URL = "http://127.0.0.1:8787";
    private static final int BG = Color.rgb(9, 11, 18);
    private static final int PANEL = Color.rgb(21, 25, 37);
    private static final int BORDER = Color.rgb(44, 49, 65);
    private static final int TEXT = Color.rgb(244, 246, 251);
    private static final int MUTED = Color.rgb(143, 152, 170);
    private static final int PINK = Color.rgb(255, 82, 112);
    private static final int LIME = Color.rgb(185, 243, 123);
    private static final int RED = Color.rgb(255, 108, 125);

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ScheduledExecutorService executor = Executors.newScheduledThreadPool(2);
    private final List<LyricLine> lyricLines = new ArrayList<>();
    private final List<TextView> lyricViews = new ArrayList<>();
    private TextView status;
    private TextView title;
    private TextView artist;
    private TextView album;
    private TextView time;
    private TextView lyricStatus;
    private TextView lyricOffsetValue;
    private TextView playbackOffsetValue;
    private ImageView artwork;
    private ProgressBar progress;
    private Button previous;
    private Button toggle;
    private Button next;
    private LinearLayout lyricList;
    private ScrollView lyricScroll;
    private long basePositionMs;
    private long baseElapsedMs;
    private long durationMs;
    private boolean playing;
    private int artworkVersion = -1;
    private int currentLyricIndex = -1;
    private String lyricFingerprint = "";
    private String currentTrackKey = "";
    private String lyricBaseStatus = "歌词 · LRCLIB";
    private long lyricOffsetMs;
    private long playbackOffsetMs;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        SharedPreferences preferences = getSharedPreferences("apple_music", MODE_PRIVATE);
        if (!preferences.getBoolean("gsm_tc_zero_offset_migrated", false)) {
            playbackOffsetMs = 0;
            preferences.edit()
                .putLong("playback_offset_ms", 0)
                .putBoolean("gsm_tc_zero_offset_migrated", true)
                .apply();
        } else {
            playbackOffsetMs = preferences.getLong("playback_offset_ms", 0);
        }
        setContentView(buildUi());
        getWindow().getDecorView().post(this::enterImmersiveMode);
        executor.scheduleAtFixedRate(this::pollState, 0, 1200, TimeUnit.MILLISECONDS);
        mainHandler.post(progressTicker);
    }

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(10), dp(8), dp(10), dp(10));
        root.setBackgroundColor(BG);
        root.addView(buildHeader(), new LinearLayout.LayoutParams(-1, -2));

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams bodyParams = new LinearLayout.LayoutParams(-1, 0, 1);
        bodyParams.topMargin = dp(5);
        root.addView(body, bodyParams);

        LinearLayout player = new LinearLayout(this);
        player.setOrientation(LinearLayout.VERTICAL);
        player.setGravity(Gravity.CENTER_HORIZONTAL);
        player.setPadding(dp(16), dp(14), dp(16), dp(12));
        player.setBackground(roundRect(PANEL, BORDER, 15));
        LinearLayout.LayoutParams playerParams = new LinearLayout.LayoutParams(0, -1, .43f);
        playerParams.setMargins(0, 0, dp(5), 0);
        body.addView(player, playerParams);

        artwork = new ImageView(this);
        artwork.setScaleType(ImageView.ScaleType.CENTER_CROP);
        artwork.setBackground(roundRect(Color.rgb(40, 24, 34), Color.rgb(92, 43, 58), 14));
        artwork.setContentDescription("Apple Music 专辑封面");
        player.addView(artwork, new LinearLayout.LayoutParams(dp(245), dp(245)));

        TextView musicLabel = text("APPLE MUSIC · 电脑播放", 9, PINK, Typeface.BOLD);
        musicLabel.setLetterSpacing(.1f);
        LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(-1, -2);
        labelParams.topMargin = dp(10);
        player.addView(musicLabel, labelParams);
        title = text("未检测到正在播放的音乐", 23, TEXT, Typeface.BOLD);
        title.setSingleLine(true);
        player.addView(title);
        artist = text("请先在电脑上打开 Apple Music", 12, MUTED, Typeface.NORMAL);
        artist.setSingleLine(true);
        player.addView(artist);
        album = text("", 9, MUTED, Typeface.NORMAL);
        album.setSingleLine(true);
        player.addView(album);

        LinearLayout timeline = new LinearLayout(this);
        timeline.setOrientation(LinearLayout.HORIZONTAL);
        timeline.setGravity(Gravity.CENTER_VERTICAL);
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100000);
        progress.setProgressTintList(ColorStateList.valueOf(PINK));
        progress.setProgressBackgroundTintList(ColorStateList.valueOf(Color.rgb(43, 47, 60)));
        timeline.addView(progress, new LinearLayout.LayoutParams(0, dp(5), 1));
        time = text("--:-- / --:--", 9, MUTED, Typeface.NORMAL);
        time.setPadding(dp(9), 0, 0, 0);
        timeline.addView(time);
        LinearLayout.LayoutParams timelineParams = new LinearLayout.LayoutParams(-1, -2);
        timelineParams.topMargin = dp(8);
        player.addView(timeline, timelineParams);

        LinearLayout syncControls = new LinearLayout(this);
        syncControls.setOrientation(LinearLayout.HORIZONTAL);
        syncControls.setGravity(Gravity.CENTER_VERTICAL);
        playbackOffsetValue = text("播放同步 +0.0s", 9, MUTED, Typeface.NORMAL);
        syncControls.addView(playbackOffsetValue, new LinearLayout.LayoutParams(0, -2, 1));
        syncControls.addView(playbackOffsetButton("−0.1s", -100));
        syncControls.addView(playbackOffsetButton("默认", Long.MIN_VALUE));
        syncControls.addView(playbackOffsetButton("+0.1s", 100));
        LinearLayout.LayoutParams syncParams = new LinearLayout.LayoutParams(-1, -2);
        syncParams.topMargin = dp(4);
        player.addView(syncControls, syncParams);
        updatePlaybackOffsetLabel();

        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.HORIZONTAL);
        controls.setGravity(Gravity.CENTER);
        previous = playerButton("上一首", "previous");
        toggle = playerButton("播放", "toggle");
        next = playerButton("下一首", "next");
        controls.addView(previous);
        controls.addView(toggle);
        controls.addView(next);
        LinearLayout.LayoutParams controlsParams = new LinearLayout.LayoutParams(-1, 0, 1);
        controlsParams.topMargin = dp(8);
        player.addView(controls, controlsParams);

        LinearLayout lyricsPanel = new LinearLayout(this);
        lyricsPanel.setOrientation(LinearLayout.VERTICAL);
        lyricsPanel.setPadding(dp(16), dp(13), dp(16), dp(12));
        lyricsPanel.setBackground(roundRect(PANEL, BORDER, 15));
        LinearLayout.LayoutParams lyricsParams = new LinearLayout.LayoutParams(0, -1, .57f);
        lyricsParams.setMargins(dp(5), 0, 0, 0);
        body.addView(lyricsPanel, lyricsParams);
        LinearLayout lyricsHeader = new LinearLayout(this);
        lyricsHeader.setOrientation(LinearLayout.HORIZONTAL);
        lyricsHeader.setGravity(Gravity.CENTER_VERTICAL);
        lyricsHeader.addView(text("实时歌词", 16, TEXT, Typeface.BOLD), new LinearLayout.LayoutParams(0, -2, 1));
        lyricsHeader.addView(lyricOffsetButton("−0.5s", -500));
        lyricsHeader.addView(lyricOffsetButton("重置", Long.MIN_VALUE));
        lyricsHeader.addView(lyricOffsetButton("+0.5s", 500));
        lyricsPanel.addView(lyricsHeader);
        lyricStatus = text("歌词 · LRCLIB", 9, MUTED, Typeface.NORMAL);
        LinearLayout lyricMeta = new LinearLayout(this);
        lyricMeta.setOrientation(LinearLayout.HORIZONTAL);
        lyricMeta.addView(lyricStatus, new LinearLayout.LayoutParams(0, -2, 1));
        lyricOffsetValue = text("偏移 0.0s", 9, MUTED, Typeface.NORMAL);
        lyricMeta.addView(lyricOffsetValue);
        lyricsPanel.addView(lyricMeta);
        lyricScroll = new ScrollView(this);
        lyricScroll.setFillViewport(true);
        lyricScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        lyricList = new LinearLayout(this);
        lyricList.setOrientation(LinearLayout.VERTICAL);
        lyricList.setGravity(Gravity.CENTER_VERTICAL);
        lyricScroll.addView(lyricList, new ScrollView.LayoutParams(-1, -2));
        lyricsPanel.addView(lyricScroll, new LinearLayout.LayoutParams(-1, 0, 1));
        showLyricsMessage("等待歌曲信息…");
        return root;
    }

    private View buildHeader() {
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        Button back = new Button(this);
        back.setText("‹ 监控面板");
        styleButton(back, MUTED);
        back.setOnClickListener(v -> finish());
        header.addView(back);
        LinearLayout identity = new LinearLayout(this);
        identity.setOrientation(LinearLayout.VERTICAL);
        identity.setPadding(dp(10), 0, 0, 0);
        identity.addView(text("APPLE MUSIC", 23, TEXT, Typeface.BOLD));
        identity.addView(text("封面 · 实时歌词 · 播放控制", 9, MUTED, Typeface.NORMAL));
        header.addView(identity, new LinearLayout.LayoutParams(0, -2, 1));
        status = text("● 正在连接", 11, PINK, Typeface.BOLD);
        status.setPadding(dp(12), dp(8), dp(12), dp(8));
        status.setBackground(roundRect(Color.rgb(18, 23, 33), BORDER, 11));
        header.addView(status);
        return header;
    }

    private Button playerButton(String value, String action) {
        Button button = new Button(this);
        button.setText(value);
        styleButton(button, TEXT);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
        params.setMargins(dp(4), 0, dp(4), 0);
        button.setLayoutParams(params);
        button.setOnClickListener(v -> sendAction(action));
        return button;
    }

    private Button lyricOffsetButton(String value, long delta) {
        Button button = new Button(this);
        button.setText(value);
        styleButton(button, MUTED);
        button.setTextSize(9);
        button.setPadding(dp(8), dp(5), dp(8), dp(5));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2);
        params.setMargins(dp(4), 0, 0, 0);
        button.setLayoutParams(params);
        button.setOnClickListener(v -> {
            lyricOffsetMs = delta == Long.MIN_VALUE ? 0 : Math.max(-10000, Math.min(10000, lyricOffsetMs + delta));
            if (!currentTrackKey.isEmpty()) {
                getSharedPreferences("apple_music", MODE_PRIVATE).edit()
                    .putLong("lyric_offset_" + currentTrackKey.hashCode(), lyricOffsetMs).apply();
            }
            currentLyricIndex = -1;
            updateLyricOffsetLabel();
        });
        return button;
    }

    private Button playbackOffsetButton(String value, long delta) {
        Button button = new Button(this);
        button.setText(value);
        styleButton(button, MUTED);
        button.setTextSize(8);
        button.setPadding(dp(7), dp(4), dp(7), dp(4));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2);
        params.setMargins(dp(3), 0, 0, 0);
        button.setLayoutParams(params);
        button.setOnClickListener(v -> {
            playbackOffsetMs = delta == Long.MIN_VALUE ? 0 : Math.max(-3000, Math.min(3000, playbackOffsetMs + delta));
            getSharedPreferences("apple_music", MODE_PRIVATE).edit()
                .putLong("playback_offset_ms", playbackOffsetMs).apply();
            updatePlaybackOffsetLabel();
        });
        return button;
    }

    private void styleButton(Button button, int color) {
        button.setTextSize(11);
        button.setTextColor(color);
        button.setAllCaps(false);
        button.setMinHeight(0);
        button.setMinWidth(0);
        button.setPadding(dp(12), dp(8), dp(12), dp(8));
        button.setBackground(roundRect(Color.rgb(25, 29, 41), BORDER, 11));
    }

    private void pollState() {
        try {
            JSONObject music = getJson(BASE_URL + "/api/apple-music/state");
            mainHandler.post(() -> render(music));
        } catch (Exception error) {
            mainHandler.post(() -> {
                status.setText("● 等待 USB");
                status.setTextColor(RED);
            });
        }
    }

    private void render(JSONObject music) {
        boolean available = music.optBoolean("available", false);
        status.setText(available ? "● Apple Music 已连接" : "● 等待播放");
        status.setTextColor(available ? LIME : PINK);
        setControlsEnabled(available);
        if (!available) {
            title.setText("未检测到正在播放的音乐");
            artist.setText("请先在电脑上打开 Apple Music");
            album.setText("");
            playing = false;
            basePositionMs = 0;
            durationMs = 0;
            currentTrackKey = "";
            showLyricsMessage("播放歌曲后会自动匹配歌词");
            return;
        }

        title.setText(emptyFallback(music.optString("title"), "未知曲目"));
        artist.setText(emptyFallback(music.optString("artist"), "未知歌手"));
        album.setText(music.optString("album", ""));
        boolean newPlaying = "Playing".equalsIgnoreCase(music.optString("playbackStatus"));
        toggle.setText(newPlaying ? "暂停" : "播放");
        long reportedPosition = Math.max(0, music.has("positionMs") ? music.optLong("positionMs") : music.optLong("positionSeconds") * 1000L);
        long reportedDuration = Math.max(0, music.has("durationMs") ? music.optLong("durationMs") : music.optLong("durationSeconds") * 1000L);
        long now = SystemClock.elapsedRealtime();
        String newTrackKey = music.optString("title") + '\u0000' + music.optString("artist") + '\u0000' + reportedDuration;
        long predictedPosition = basePositionMs + (playing ? Math.max(0, now - baseElapsedMs) : 0);
        boolean trackChanged = !newTrackKey.equals(currentTrackKey);
        if (trackChanged || newPlaying != playing) {
            basePositionMs = reportedPosition;
        } else if (newPlaying) {
            long drift = reportedPosition - predictedPosition;
            if (Math.abs(drift) > 5000) basePositionMs = reportedPosition;
            else basePositionMs = predictedPosition + Math.max(-40, Math.min(40, drift));
        } else {
            basePositionMs = reportedPosition;
        }
        baseElapsedMs = now;
        durationMs = reportedDuration;
        playing = newPlaying;
        currentTrackKey = newTrackKey;
        if (trackChanged) {
            lyricOffsetMs = getSharedPreferences("apple_music", MODE_PRIVATE)
                .getLong("lyric_offset_" + currentTrackKey.hashCode(), 0);
            updateLyricOffsetLabel();
        }

        int newArtworkVersion = music.optInt("artworkVersion", 0);
        if (newArtworkVersion != artworkVersion) {
            artworkVersion = newArtworkVersion;
            if (music.optBoolean("hasArtwork")) executor.execute(this::loadArtwork);
            else artwork.setImageDrawable(null);
        }
        renderLyrics(music.optJSONObject("lyrics"));
    }

    private void renderLyrics(JSONObject lyrics) {
        if (lyrics == null) return;
        String state = lyrics.optString("status", "idle");
        JSONArray lines = lyrics.optJSONArray("lines");
        String fingerprint = state + ":" + (lines == null ? 0 : lines.length()) + ":" + (lines == null ? "" : lines.toString().hashCode());
        if (fingerprint.equals(lyricFingerprint)) return;
        lyricFingerprint = fingerprint;
        if ("loading".equals(state)) {
            setLyricBaseStatus("歌词 · 正在从 LRCLIB 严格匹配");
            showLyricsMessage("正在匹配歌词…");
            return;
        }
        if (!"found".equals(state) || lines == null || lines.length() == 0) {
            setLyricBaseStatus("歌词 · LRCLIB");
            showLyricsMessage("暂未找到这首歌的歌词");
            return;
        }
        boolean synced = lyrics.optBoolean("synced", false);
        setLyricBaseStatus(synced ? "歌词 · LRCLIB · 时间同步" : "歌词 · LRCLIB · 纯文本");
        lyricLines.clear();
        lyricViews.clear();
        lyricList.removeAllViews();
        currentLyricIndex = -1;
        for (int i = 0; i < lines.length(); i++) {
            JSONObject line = lines.optJSONObject(i);
            if (line == null) continue;
            lyricLines.add(new LyricLine(line.optLong("timeMs", -1), line.optString("text", "♪")));
            TextView view = text(line.optString("text", "♪"), 15, MUTED, Typeface.NORMAL);
            view.setGravity(Gravity.CENTER);
            view.setPadding(dp(8), dp(7), dp(8), dp(7));
            lyricViews.add(view);
            lyricList.addView(view, new LinearLayout.LayoutParams(-1, -2));
        }
    }

    private void showLyricsMessage(String value) {
        lyricLines.clear();
        lyricViews.clear();
        lyricList.removeAllViews();
        TextView message = text(value, 15, MUTED, Typeface.NORMAL);
        message.setGravity(Gravity.CENTER);
        lyricList.addView(message, new LinearLayout.LayoutParams(-1, dp(240)));
        currentLyricIndex = -1;
    }

    private final Runnable progressTicker = new Runnable() {
        @Override public void run() {
            long position = basePositionMs;
            if (playing) position += Math.max(0, SystemClock.elapsedRealtime() - baseElapsedMs);
            long displayPosition = Math.max(0, position + playbackOffsetMs);
            if (durationMs > 0) displayPosition = Math.min(displayPosition, durationMs);
            int value = durationMs > 0 ? (int) Math.min(100000, displayPosition * 100000L / durationMs) : 0;
            progress.setProgress(value);
            time.setText(formatTime(displayPosition) + " / " + formatTime(durationMs));
            time.setContentDescription("PadUsagePositionMs=" + displayPosition);
            updateCurrentLyric(displayPosition + lyricOffsetMs);
            mainHandler.postDelayed(this, 50);
        }
    };

    private void updateCurrentLyric(long positionMs) {
        if (lyricLines.isEmpty() || lyricLines.get(0).timeMs < 0) return;
        int index = -1;
        for (int i = 0; i < lyricLines.size(); i++) {
            if (lyricLines.get(i).timeMs <= positionMs) index = i; else break;
        }
        if (index == currentLyricIndex) return;
        if (currentLyricIndex >= 0 && currentLyricIndex < lyricViews.size()) {
            TextView old = lyricViews.get(currentLyricIndex);
            old.setTextColor(MUTED);
            old.setTypeface(Typeface.DEFAULT, Typeface.NORMAL);
            old.setTextSize(15);
        }
        currentLyricIndex = index;
        if (index >= 0 && index < lyricViews.size()) {
            TextView current = lyricViews.get(index);
            current.setTextColor(TEXT);
            current.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            current.setTextSize(18);
            lyricScroll.post(() -> lyricScroll.smoothScrollTo(0, Math.max(0, current.getTop() - lyricScroll.getHeight() / 2)));
        }
    }

    private void loadArtwork() {
        try {
            byte[] bytes = getBytes(BASE_URL + "/api/apple-music/artwork");
            Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
            if (bitmap != null) mainHandler.post(() -> artwork.setImageBitmap(bitmap));
        } catch (Exception ignored) {
            // Keep the current placeholder when Apple Music has no artwork.
        }
    }

    private void setLyricBaseStatus(String value) {
        lyricBaseStatus = value;
        updateLyricOffsetLabel();
    }

    private void updateLyricOffsetLabel() {
        if (lyricStatus != null) lyricStatus.setText(lyricBaseStatus);
        if (lyricOffsetValue != null) {
            lyricOffsetValue.setText(String.format(Locale.getDefault(), "偏移 %+.1fs", lyricOffsetMs / 1000f));
            lyricOffsetValue.setTextColor(lyricOffsetMs == 0 ? MUTED : PINK);
        }
    }

    private void updatePlaybackOffsetLabel() {
        if (playbackOffsetValue != null) {
            playbackOffsetValue.setText(String.format(Locale.getDefault(), "播放同步 %+.1fs", playbackOffsetMs / 1000f));
            playbackOffsetValue.setTextColor(playbackOffsetMs == 0 ? MUTED : PINK);
        }
    }

    private void sendAction(String action) {
        setControlsEnabled(false);
        executor.execute(() -> {
            try {
                JSONObject result = postJson(BASE_URL + "/api/apple-music/control", new JSONObject().put("action", action));
                mainHandler.post(() -> render(result));
            } catch (Exception error) {
                mainHandler.post(() -> {
                    status.setText("● 控制失败");
                    status.setTextColor(RED);
                });
            } finally {
                mainHandler.post(() -> setControlsEnabled(true));
            }
        });
    }

    private void setControlsEnabled(boolean enabled) {
        previous.setEnabled(enabled);
        toggle.setEnabled(enabled);
        next.setEnabled(enabled);
        previous.setAlpha(enabled ? 1f : .4f);
        toggle.setAlpha(enabled ? 1f : .4f);
        next.setAlpha(enabled ? 1f : .4f);
    }

    private JSONObject getJson(String target) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(target).openConnection();
        connection.setConnectTimeout(1800);
        connection.setReadTimeout(7000);
        try { return new JSONObject(read(connection)); }
        finally { connection.disconnect(); }
    }

    private JSONObject postJson(String target, JSONObject body) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(target).openConnection();
        connection.setRequestMethod("POST");
        connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        connection.setConnectTimeout(1800);
        connection.setReadTimeout(10000);
        connection.setDoOutput(true);
        try (OutputStream output = connection.getOutputStream()) {
            output.write(body.toString().getBytes(StandardCharsets.UTF_8));
        }
        try { return new JSONObject(read(connection)); }
        finally { connection.disconnect(); }
    }

    private byte[] getBytes(String target) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(target).openConnection();
        connection.setConnectTimeout(1800);
        connection.setReadTimeout(7000);
        try (InputStream input = connection.getInputStream(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) >= 0) output.write(buffer, 0, count);
            return output.toByteArray();
        } finally { connection.disconnect(); }
    }

    private String read(HttpURLConnection connection) throws Exception {
        InputStream stream = connection.getResponseCode() >= 400 ? connection.getErrorStream() : connection.getInputStream();
        if (stream == null) return "{}";
        StringBuilder result = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) result.append(line);
        }
        if (connection.getResponseCode() >= 400) throw new IllegalStateException(result.toString());
        return result.toString();
    }

    private void enterImmersiveMode() {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController controller = getWindow().getDecorView().getWindowInsetsController();
            if (controller != null) {
                controller.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION |
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN |
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            );
        }
    }

    private TextView text(String value, int size, int color, int style) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setTypeface(Typeface.DEFAULT, style);
        return view;
    }

    private GradientDrawable roundRect(int fill, int stroke, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(fill);
        drawable.setCornerRadius(dp(radius));
        drawable.setStroke(dp(1), stroke);
        return drawable;
    }

    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private static String emptyFallback(String value, String fallback) { return value == null || value.isEmpty() ? fallback : value; }
    private static String formatTime(long millis) {
        long seconds = Math.max(0, millis / 1000);
        return String.format(Locale.getDefault(), "%d:%02d", seconds / 60, seconds % 60);
    }

    @Override
    protected void onDestroy() {
        executor.shutdownNow();
        mainHandler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private static class LyricLine {
        final long timeMs;
        final String text;
        LyricLine(long timeMs, String text) { this.timeMs = timeMs; this.text = text; }
    }
}
