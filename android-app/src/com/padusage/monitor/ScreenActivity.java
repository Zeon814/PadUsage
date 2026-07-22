package com.padusage.monitor;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class ScreenActivity extends Activity {
    private static final String FRAME_URL = "http://127.0.0.1:8787/api/screen/frame";
    private static final int BG = Color.rgb(6, 8, 13);
    private static final int PANEL = Color.rgb(18, 23, 33);
    private static final int BORDER = Color.rgb(44, 49, 65);
    private static final int TEXT = Color.rgb(244, 246, 251);
    private static final int MUTED = Color.rgb(143, 152, 170);
    private static final int LIME = Color.rgb(185, 243, 123);
    private static final int ORANGE = Color.rgb(255, 177, 82);

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService streamExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService decodeExecutor = Executors.newSingleThreadExecutor();
    private final Object decodeLock = new Object();
    private final Object renderLock = new Object();
    private ImageView viewer;
    private TextView status;
    private Button scaleButton;
    private volatile boolean running;
    private volatile int streamGeneration;
    private volatile HttpURLConnection connection;
    private Bitmap currentBitmap;
    private byte[] pendingJpeg;
    private long pendingCapturedAt;
    private int pendingDecodeGeneration;
    private boolean decodeScheduled;
    private Bitmap pendingBitmap;
    private long pendingBitmapCapturedAt;
    private int pendingRenderGeneration;
    private boolean renderScheduled;
    private boolean fillScreen;
    private long fpsWindowStarted;
    private int fpsFrames;
    private volatile long clockOffsetMs = Long.MAX_VALUE;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(buildUi());
        getWindow().getDecorView().post(this::enterImmersiveMode);
    }

    @Override
    protected void onStart() {
        super.onStart();
        running = true;
        fpsWindowStarted = 0;
        fpsFrames = 0;
        int generation = ++streamGeneration;
        streamExecutor.execute(() -> streamLoop(generation));
    }

    @Override
    protected void onStop() {
        running = false;
        streamGeneration += 1;
        HttpURLConnection active = connection;
        if (active != null) active.disconnect();
        clearPendingFrames();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        running = false;
        streamGeneration += 1;
        streamExecutor.shutdownNow();
        decodeExecutor.shutdownNow();
        clearPendingFrames();
        if (currentBitmap != null) currentBitmap.recycle();
        currentBitmap = null;
        super.onDestroy();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) enterImmersiveMode();
    }

    private View buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(BG);

        viewer = new ImageView(this);
        viewer.setBackgroundColor(Color.BLACK);
        viewer.setScaleType(ImageView.ScaleType.FIT_CENTER);
        root.addView(viewer, new FrameLayout.LayoutParams(-1, -1));

        Button expandButton = button("展开", LIME);
        expandButton.setVisibility(View.GONE);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(8), dp(6), dp(8), dp(6));
        header.setBackgroundColor(Color.argb(220, 9, 11, 18));

        Button back = button("‹ 监控面板", MUTED);
        back.setOnClickListener(v -> finish());
        header.addView(back, new LinearLayout.LayoutParams(-2, -2));

        TextView title = text("电脑画面", 17, TEXT, Typeface.BOLD);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(0, -2, 1);
        titleParams.setMargins(dp(10), 0, 0, 0);
        header.addView(title, titleParams);

        status = text("正在连接…", 10, ORANGE, Typeface.BOLD);
        status.setPadding(dp(10), dp(6), dp(10), dp(6));
        status.setBackground(roundRect(PANEL, BORDER, 10));
        LinearLayout.LayoutParams statusParams = new LinearLayout.LayoutParams(-2, -2);
        statusParams.setMargins(0, 0, dp(8), 0);
        header.addView(status, statusParams);

        scaleButton = button("适应", LIME);
        scaleButton.setOnClickListener(v -> {
            fillScreen = !fillScreen;
            viewer.setScaleType(fillScreen ? ImageView.ScaleType.CENTER_CROP : ImageView.ScaleType.FIT_CENTER);
            scaleButton.setText(fillScreen ? "铺满" : "适应");
        });
        header.addView(scaleButton, new LinearLayout.LayoutParams(-2, -2));

        Button collapseButton = button("收起", MUTED);
        LinearLayout.LayoutParams collapseParams = new LinearLayout.LayoutParams(-2, -2);
        collapseParams.setMargins(dp(8), 0, 0, 0);
        header.addView(collapseButton, collapseParams);
        collapseButton.setOnClickListener(v -> {
            header.setVisibility(View.GONE);
            expandButton.setVisibility(View.VISIBLE);
        });
        expandButton.setOnClickListener(v -> {
            expandButton.setVisibility(View.GONE);
            header.setVisibility(View.VISIBLE);
        });

        FrameLayout.LayoutParams headerParams = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        root.addView(header, headerParams);
        FrameLayout.LayoutParams expandParams = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        expandParams.setMargins(0, dp(6), dp(8), 0);
        root.addView(expandButton, expandParams);
        return root;
    }

    private void streamLoop(int generation) {
        long sequence = 0;
        setStatus(generation, "正在连接…", ORANGE);
        while (isActive(generation)) {
            try {
                HttpURLConnection active = (HttpURLConnection) new URL(FRAME_URL + "?after=" + sequence).openConnection();
                connection = active;
                active.setConnectTimeout(5000);
                active.setReadTimeout(3000);
                active.setUseCaches(false);
                active.setRequestProperty("Connection", "keep-alive");
                if (active.getResponseCode() != 200) throw new IOException("HTTP " + active.getResponseCode());
                int contentLength = active.getContentLength();
                if (contentLength < 1024 || contentLength > 8 * 1024 * 1024) throw new IOException("Invalid frame size");
                long capturedAt = active.getHeaderFieldLong("X-Captured-At", 0);
                long serverSentAt = active.getHeaderFieldLong("X-Server-Sent-At", 0);
                if (serverSentAt > 0) {
                    long candidate = System.currentTimeMillis() - serverSentAt;
                    if (candidate < clockOffsetMs) clockOffsetMs = candidate;
                }
                sequence = active.getHeaderFieldLong("X-Sequence", sequence);
                try (InputStream input = new BufferedInputStream(active.getInputStream(), 64 * 1024)) {
                    queueDecode(readExactly(input, contentLength), capturedAt, generation);
                } finally {
                    if (connection == active) connection = null;
                }
            } catch (Exception error) {
                if (isActive(generation)) {
                    setStatus(generation, "连接中断，正在重连", ORANGE);
                    try { Thread.sleep(700); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
                }
            }
        }
    }

    private void queueDecode(byte[] jpeg, long capturedAt, int generation) {
        synchronized (decodeLock) {
            pendingJpeg = jpeg;
            pendingCapturedAt = capturedAt;
            pendingDecodeGeneration = generation;
            if (decodeScheduled) return;
            decodeScheduled = true;
        }
        decodeExecutor.execute(this::decodeLatestFrames);
    }

    private void decodeLatestFrames() {
        while (true) {
            byte[] jpeg;
            long capturedAt;
            int generation;
            synchronized (decodeLock) {
                jpeg = pendingJpeg;
                capturedAt = pendingCapturedAt;
                generation = pendingDecodeGeneration;
                pendingJpeg = null;
                if (jpeg == null) {
                    decodeScheduled = false;
                    return;
                }
            }
            if (!isActive(generation)) continue;
            Bitmap bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
            if (bitmap != null) queueRender(bitmap, capturedAt, generation);
        }
    }

    private void queueRender(Bitmap bitmap, long capturedAt, int generation) {
        boolean shouldSchedule = false;
        synchronized (renderLock) {
            Bitmap dropped = pendingBitmap;
            pendingBitmap = bitmap;
            pendingBitmapCapturedAt = capturedAt;
            pendingRenderGeneration = generation;
            if (dropped != null) dropped.recycle();
            if (!renderScheduled) {
                renderScheduled = true;
                shouldSchedule = true;
            }
        }
        if (shouldSchedule) mainHandler.post(this::renderLatestFrame);
    }

    private void renderLatestFrame() {
        Bitmap bitmap;
        long capturedAt;
        int generation;
        synchronized (renderLock) {
            bitmap = pendingBitmap;
            capturedAt = pendingBitmapCapturedAt;
            generation = pendingRenderGeneration;
            pendingBitmap = null;
            renderScheduled = false;
        }
        if (bitmap == null) return;
        if (!isActive(generation)) {
            bitmap.recycle();
            return;
        }

        Bitmap previous = currentBitmap;
        currentBitmap = bitmap;
        viewer.setImageBitmap(bitmap);
        if (previous != null && previous != bitmap) previous.recycle();

        fpsFrames += 1;
        long now = android.os.SystemClock.elapsedRealtime();
        if (fpsWindowStarted == 0) fpsWindowStarted = now;
        if (now - fpsWindowStarted >= 1000) {
            float fps = fpsFrames * 1000f / Math.max(1, now - fpsWindowStarted);
            long offset = clockOffsetMs == Long.MAX_VALUE ? 0 : clockOffsetMs;
            long latency = capturedAt > 0 ? Math.max(0, System.currentTimeMillis() - offset - capturedAt) : 0;
            status.setText(String.format(Locale.getDefault(), "● 已连接  %d×%d  %.1f FPS  %dms",
                    bitmap.getWidth(), bitmap.getHeight(), fps, latency));
            status.setTextColor(LIME);
            fpsFrames = 0;
            fpsWindowStarted = now;
        }
    }

    private void clearPendingFrames() {
        synchronized (decodeLock) {
            pendingJpeg = null;
        }
        synchronized (renderLock) {
            if (pendingBitmap != null) pendingBitmap.recycle();
            pendingBitmap = null;
            renderScheduled = false;
        }
    }

    private byte[] readExactly(InputStream input, int length) throws IOException {
        byte[] data = new byte[length];
        int offset = 0;
        while (offset < length) {
            int count = input.read(data, offset, length - offset);
            if (count < 0) throw new EOFException("Incomplete screen frame");
            offset += count;
        }
        return data;
    }

    private boolean isActive(int generation) {
        return running && streamGeneration == generation;
    }

    private void setStatus(int generation, String value, int color) {
        mainHandler.post(() -> {
            if (status != null && isActive(generation)) {
                status.setText(value);
                status.setTextColor(color);
            }
        });
    }

    private Button button(String value, int color) {
        Button button = new Button(this);
        button.setText(value);
        button.setTextSize(10);
        button.setTextColor(color);
        button.setAllCaps(false);
        button.setMinHeight(0);
        button.setMinWidth(0);
        button.setPadding(dp(11), dp(6), dp(11), dp(6));
        button.setBackground(roundRect(PANEL, BORDER, 10));
        return button;
    }

    private TextView text(String value, float size, int color, int style) {
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextSize(size);
        text.setTextColor(color);
        text.setTypeface(Typeface.create("sans-serif", style));
        return text;
    }

    private GradientDrawable roundRect(int fill, int stroke, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(fill);
        drawable.setCornerRadius(dp(radius));
        drawable.setStroke(dp(1), stroke);
        return drawable;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void enterImmersiveMode() {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController controller = getWindow().getInsetsController();
            if (controller != null) {
                controller.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY |
                View.SYSTEM_UI_FLAG_FULLSCREEN |
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION |
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN |
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION |
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            );
        }
    }
}
