package com.padusage.monitor;

import android.app.Activity;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.GridLayout;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public class MainActivity extends Activity {
    private static final String BASE_URL = "http://127.0.0.1:8787";
    private static final int BG = Color.rgb(9, 11, 18);
    private static final int PANEL = Color.rgb(21, 25, 37);
    private static final int BORDER = Color.rgb(44, 49, 65);
    private static final int TEXT = Color.rgb(244, 246, 251);
    private static final int MUTED = Color.rgb(143, 152, 170);
    private static final int LIME = Color.rgb(185, 243, 123);
    private static final int CYAN = Color.rgb(114, 219, 255);
    private static final int VIOLET = Color.rgb(180, 156, 255);
    private static final int ORANGE = Color.rgb(255, 180, 92);
    private static final int RED = Color.rgb(255, 108, 125);

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2);
    private final Map<String, MetricCard> cards = new HashMap<>();
    private TextView hostTitle;
    private TextView connectionStatus;
    private NetworkPanel networkPanel;
    private DiskPanel diskPanel;
    private SystemInfoPanel systemInfoPanel;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        setContentView(buildUi());
        getWindow().getDecorView().post(this::enterImmersiveMode);

        scheduler.scheduleAtFixedRate(this::loadMetrics, 0, 1, TimeUnit.SECONDS);
        mainHandler.post(this::updateClock);
    }

    private void enterImmersiveMode() {
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController controller = getWindow().getDecorView().getWindowInsetsController();
            if (controller != null) {
                controller.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_FULLSCREEN |
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION |
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY |
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN |
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION |
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            );
        }
    }

    private View buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(BG);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setSaveEnabled(false);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(10), dp(8), dp(10), dp(14));
        scroll.addView(content, new ScrollView.LayoutParams(-1, -2));

        content.addView(buildHeader());
        content.addView(sectionLabel("电脑实时状态"));

        GridLayout hardware = grid(4);
        addCard(hardware, "cpu", "CPU 使用率", "处理器", LIME);
        addCard(hardware, "memory", "内存使用率", "物理内存", VIOLET);
        addCard(hardware, "gpu", "GPU 使用率", "NVIDIA GPU", CYAN);
        addCard(hardware, "temp", "GPU 核心温度", "显卡传感器", ORANGE);
        content.addView(hardware);

        GridLayout overview = grid(4);
        networkPanel = new NetworkPanel();
        addPanel(overview, networkPanel, 2, 138);
        addCard(overview, "uptime", "运行时间", "本次 Windows 启动", LIME, false, 138);
        addCard(overview, "clock", "当前时间", "本地时间", VIOLET, false, 138);
        diskPanel = new DiskPanel();
        addPanel(overview, diskPanel, 2, 158);
        systemInfoPanel = new SystemInfoPanel();
        addPanel(overview, systemInfoPanel, 2, 158);
        content.addView(overview);

        scroll.post(() -> scroll.scrollTo(0, 0));
        return scroll;
    }

    private View buildHeader() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(4), dp(2), dp(4), dp(6));

        LinearLayout identity = new LinearLayout(this);
        identity.setOrientation(LinearLayout.VERTICAL);
        TextView eyebrow = text("PADUSAGE · USB MONITOR", 10, MUTED, Typeface.BOLD);
        eyebrow.setLetterSpacing(.12f);
        hostTitle = text("正在连接电脑…", 25, TEXT, Typeface.BOLD);
        identity.addView(eyebrow);
        identity.addView(hostTitle);
        row.addView(identity, new LinearLayout.LayoutParams(0, -2, 1));

        Button screenButton = new Button(this);
        screenButton.setText("电脑画面");
        screenButton.setTextSize(11);
        screenButton.setTextColor(LIME);
        screenButton.setAllCaps(false);
        screenButton.setMinHeight(0);
        screenButton.setMinWidth(0);
        screenButton.setPadding(dp(12), dp(7), dp(12), dp(7));
        screenButton.setBackground(roundRect(Color.rgb(18, 23, 33), BORDER, 11));
        screenButton.setOnClickListener(v -> startActivity(new Intent(this, ScreenActivity.class)));
        LinearLayout.LayoutParams screenParams = new LinearLayout.LayoutParams(-2, -2);
        screenParams.setMargins(0, 0, dp(8), 0);
        row.addView(screenButton, screenParams);

        Button musicButton = new Button(this);
        musicButton.setText("Apple Music");
        musicButton.setTextSize(11);
        musicButton.setTextColor(Color.rgb(255, 111, 132));
        musicButton.setAllCaps(false);
        musicButton.setMinHeight(0);
        musicButton.setMinWidth(0);
        musicButton.setPadding(dp(12), dp(7), dp(12), dp(7));
        musicButton.setBackground(roundRect(Color.rgb(18, 23, 33), BORDER, 11));
        musicButton.setOnClickListener(v -> startActivity(new Intent(this, AppleMusicActivity.class)));
        LinearLayout.LayoutParams musicParams = new LinearLayout.LayoutParams(-2, -2);
        musicParams.setMargins(0, 0, dp(8), 0);
        row.addView(musicButton, musicParams);

        Button codexButton = new Button(this);
        codexButton.setText("Codex 控制台");
        codexButton.setTextSize(11);
        codexButton.setTextColor(CYAN);
        codexButton.setAllCaps(false);
        codexButton.setMinHeight(0);
        codexButton.setMinWidth(0);
        codexButton.setPadding(dp(12), dp(7), dp(12), dp(7));
        codexButton.setBackground(roundRect(Color.rgb(18, 23, 33), BORDER, 11));
        codexButton.setOnClickListener(v -> startActivity(new Intent(this, CodexActivity.class)));
        LinearLayout.LayoutParams codexParams = new LinearLayout.LayoutParams(-2, -2);
        codexParams.setMargins(0, 0, dp(8), 0);
        row.addView(codexButton, codexParams);

        connectionStatus = text("● USB 连接中", 12, ORANGE, Typeface.BOLD);
        connectionStatus.setPadding(dp(12), dp(8), dp(12), dp(8));
        connectionStatus.setBackground(roundRect(Color.rgb(18, 23, 33), BORDER, 11));
        row.addView(connectionStatus);
        return row;
    }

    private GridLayout grid(int columns) {
        GridLayout grid = new GridLayout(this);
        grid.setColumnCount(columns);
        grid.setAlignmentMode(GridLayout.ALIGN_BOUNDS);
        grid.setUseDefaultMargins(false);
        grid.setPadding(0, 0, 0, dp(2));
        return grid;
    }

    private void addCard(GridLayout grid, String id, String label, String subtitle, int accent) {
        addCard(grid, id, label, subtitle, accent, true, 126);
    }

    private void addCard(GridLayout grid, String id, String label, String subtitle, int accent, boolean showChart) {
        addCard(grid, id, label, subtitle, accent, showChart, 126);
    }

    private void addCard(GridLayout grid, String id, String label, String subtitle, int accent, boolean showChart, int heightDp) {
        MetricCard card = new MetricCard(label, subtitle, accent, showChart, heightDp < 120);
        GridLayout.LayoutParams params = new GridLayout.LayoutParams();
        params.width = 0;
        params.height = dp(heightDp);
        params.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1, 1f);
        params.setMargins(dp(4), dp(4), dp(4), dp(4));
        grid.addView(card, params);
        cards.put(id, card);
    }

    private void addPanel(GridLayout grid, View panel, int columnSpan, int heightDp) {
        GridLayout.LayoutParams params = new GridLayout.LayoutParams();
        params.width = 0;
        params.height = dp(heightDp);
        params.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, columnSpan, (float) columnSpan);
        params.setMargins(dp(4), dp(4), dp(4), dp(4));
        grid.addView(panel, params);
    }

    private TextView sectionLabel(String value) {
        TextView label = text(value, 11, MUTED, Typeface.BOLD);
        label.setLetterSpacing(.08f);
        label.setPadding(dp(5), dp(12), 0, dp(3));
        return label;
    }

    private void updateClock() {
        MetricCard clock = cards.get("clock");
        if (clock != null) {
            clock.setValue(new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date()), "");
            clock.setSubtitle(new SimpleDateFormat("yyyy/MM/dd E", Locale.getDefault()).format(new Date()));
        }
        mainHandler.postDelayed(this::updateClock, 1000);
    }

    private void loadMetrics() {
        try {
            JSONObject data = getJson(BASE_URL + "/api/metrics");
            mainHandler.post(() -> render(data));
        } catch (Exception error) {
            mainHandler.post(() -> {
                connectionStatus.setText("● 等待 USB");
                connectionStatus.setTextColor(RED);
            });
        }
    }

    private void render(JSONObject data) {
        connectionStatus.setText("● USB 已连接");
        connectionStatus.setTextColor(LIME);
        hostTitle.setText(data.optString("host", "Windows PC"));

        JSONObject cpu = data.optJSONObject("cpu");
        JSONObject memory = data.optJSONObject("memory");
        JSONObject gpu = data.optJSONObject("gpu");
        JSONObject network = data.optJSONObject("network");

        if (cpu != null) {
            update("cpu", round(cpu.optDouble("usage")), "%", cpu.optString("model"), cpu.optDouble("usage"));
        }
        if (memory != null) {
            update("memory", round(memory.optDouble("usage")), "%", formatGb(memory.optDouble("used")) + " / " + formatGb(memory.optDouble("total")), memory.optDouble("usage"));
        }
        if (gpu != null) {
            update("gpu", round(gpu.optDouble("usage")), "%", gpu.optString("name"), gpu.optDouble("usage"));
            update("temp", round(gpu.optDouble("temperature")), "°C", String.format(Locale.getDefault(), "%.1f W · %.1f / %.1f GB", gpu.optDouble("powerW"), gpu.optDouble("memoryUsedMb") / 1024, gpu.optDouble("memoryTotalMb") / 1024), gpu.optDouble("temperature"));
        }
        if (network != null) {
            double down = network.optDouble("downloadBps");
            double up = network.optDouble("uploadBps");
            JSONArray adapters = network.optJSONArray("adapters");
            String adapter = adapters != null && adapters.length() > 0 ? adapters.optString(0, "网络") : "网络";
            networkPanel.update(adapter, down, up);
        }
        update("uptime", formatDuration(data.optDouble("uptimeSeconds") * 1000), "", "本次 Windows 启动", 0);

        if (systemInfoPanel != null) {
            JSONArray addresses = data.optJSONArray("addresses");
            String address = addresses != null && addresses.length() > 0 ? addresses.optString(0, "--") : "--";
            systemInfoPanel.update(data.optString("platform", "Windows"), cpu == null ? 0 : cpu.optInt("cores", 0), address);
        }

        JSONArray disks = data.optJSONArray("disks");
        if (disks != null && diskPanel != null) diskPanel.update(disks);
    }

    private void update(String id, String value, String unit, String subtitle, double chartValue) {
        MetricCard card = cards.get(id);
        if (card == null) return;
        card.setValue(value, unit);
        card.setSubtitle(subtitle);
        card.push((float) chartValue);
    }

    private JSONObject getJson(String target) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(target).openConnection();
        connection.setConnectTimeout(1200);
        connection.setReadTimeout(1500);
        connection.setUseCaches(false);
        try { return new JSONObject(read(connection)); }
        finally { connection.disconnect(); }
    }
    private String read(HttpURLConnection connection) throws Exception {
        InputStream stream = connection.getResponseCode() >= 400 ? connection.getErrorStream() : connection.getInputStream();
        if (stream == null) return "{}";
        StringBuilder result = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) result.append(line);
        }
        return result.toString();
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
    private static String round(double value) { return String.valueOf(Math.round(value)); }
    private static String formatGb(double bytes) { return String.format(Locale.getDefault(), "%.1f GB", bytes / 1073741824d); }

    private static String formatRate(double bytes) {
        String[] units = {"B/s", "KB/s", "MB/s", "GB/s"};
        int unit = 0;
        while (bytes >= 1024 && unit < units.length - 1) { bytes /= 1024; unit++; }
        return String.format(Locale.getDefault(), bytes >= 100 ? "%.0f %s" : "%.1f %s", bytes, units[unit]);
    }

    private static String formatDuration(double millis) {
        if (millis < 0) millis = 0;
        long minutes = (long) (millis / 60000);
        long hours = minutes / 60;
        long days = hours / 24;
        if (days > 0) return days + "天 " + (hours % 24) + "时";
        if (hours > 0) return hours + "时 " + (minutes % 60) + "分";
        return Math.max(1, minutes) + "分钟";
    }

    @Override
    protected void onDestroy() {
        scheduler.shutdownNow();
        mainHandler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private class NetworkPanel extends LinearLayout {
        private final TextView subtitle;
        private final TextView downValue;
        private final TextView upValue;
        private final DualSparklineView chart;

        NetworkPanel() {
            super(MainActivity.this);
            setOrientation(VERTICAL);
            setPadding(dp(12), dp(10), dp(12), dp(8));
            setBackground(roundRect(PANEL, BORDER, 14));
            addView(text("实时网络速度", 12, TEXT, Typeface.BOLD));
            subtitle = text("等待网络数据", 9, MUTED, Typeface.NORMAL);
            addView(subtitle);

            LinearLayout values = new LinearLayout(MainActivity.this);
            values.setOrientation(HORIZONTAL);
            LinearLayout down = new LinearLayout(MainActivity.this);
            down.setOrientation(VERTICAL);
            down.addView(text("↓ 下载", 9, MUTED, Typeface.NORMAL));
            downValue = text("--", 25, CYAN, Typeface.BOLD);
            down.addView(downValue);
            values.addView(down, new LinearLayout.LayoutParams(0, -2, 1));
            LinearLayout up = new LinearLayout(MainActivity.this);
            up.setOrientation(VERTICAL);
            up.addView(text("↑ 上传", 9, MUTED, Typeface.NORMAL));
            upValue = text("--", 25, VIOLET, Typeface.BOLD);
            up.addView(upValue);
            values.addView(up, new LinearLayout.LayoutParams(0, -2, 1));
            addView(values);

            chart = new DualSparklineView();
            addView(chart, new LinearLayout.LayoutParams(-1, 0, 1));
        }

        void update(String adapter, double down, double up) {
            subtitle.setText(adapter);
            downValue.setText(formatRate(down));
            upValue.setText(formatRate(up));
            chart.push((float) down, (float) up);
        }
    }

    private class DiskPanel extends LinearLayout {
        private final LinearLayout[] rows = new LinearLayout[3];
        private final TextView[] names = new TextView[3];
        private final TextView[] freeValues = new TextView[3];
        private final ProgressBar[] bars = new ProgressBar[3];

        DiskPanel() {
            super(MainActivity.this);
            setOrientation(VERTICAL);
            setPadding(dp(12), dp(10), dp(12), dp(8));
            setBackground(roundRect(PANEL, BORDER, 14));
            addView(text("磁盘空间", 12, TEXT, Typeface.BOLD));
            addView(text("本地固定磁盘", 9, MUTED, Typeface.NORMAL));
            for (int i = 0; i < rows.length; i++) {
                LinearLayout row = new LinearLayout(MainActivity.this);
                row.setOrientation(VERTICAL);
                row.setPadding(0, dp(4), 0, 0);
                LinearLayout labels = new LinearLayout(MainActivity.this);
                labels.setOrientation(HORIZONTAL);
                names[i] = text("--", 9, TEXT, Typeface.BOLD);
                freeValues[i] = text("--", 9, MUTED, Typeface.NORMAL);
                labels.addView(names[i], new LinearLayout.LayoutParams(0, -2, 1));
                labels.addView(freeValues[i]);
                row.addView(labels);
                ProgressBar bar = new ProgressBar(MainActivity.this, null, android.R.attr.progressBarStyleHorizontal);
                bar.setMax(100);
                bar.setProgressTintList(ColorStateList.valueOf(i == 0 ? CYAN : i == 1 ? VIOLET : LIME));
                bar.setProgressBackgroundTintList(ColorStateList.valueOf(Color.rgb(38, 43, 56)));
                row.addView(bar, new LinearLayout.LayoutParams(-1, dp(5)));
                rows[i] = row;
                bars[i] = bar;
                addView(row, new LinearLayout.LayoutParams(-1, 0, 1));
            }
        }

        void update(JSONArray disks) {
            for (int i = 0; i < rows.length; i++) {
                JSONObject disk = i < disks.length() ? disks.optJSONObject(i) : null;
                rows[i].setVisibility(disk == null ? GONE : VISIBLE);
                if (disk == null) continue;
                String label = disk.optString("name", "磁盘");
                String volume = disk.optString("label", "");
                names[i].setText(volume.isEmpty() ? label : label + " · " + volume);
                freeValues[i].setText(formatGb(disk.optDouble("free")) + " 可用");
                bars[i].setProgress((int) Math.round(disk.optDouble("usedPercent")));
            }
        }
    }

    private class SystemInfoPanel extends LinearLayout {
        private final TextView platform;
        private final TextView threads;
        private final TextView address;

        SystemInfoPanel() {
            super(MainActivity.this);
            setOrientation(VERTICAL);
            setPadding(dp(12), dp(10), dp(12), dp(10));
            setBackground(roundRect(PANEL, BORDER, 14));
            addView(text("系统信息", 12, TEXT, Typeface.BOLD));
            addView(text("监控服务状态", 9, MUTED, Typeface.NORMAL));
            LinearLayout row = new LinearLayout(MainActivity.this);
            row.setOrientation(HORIZONTAL);
            TextView[] values = new TextView[3];
            row.addView(infoCell("操作系统", values, 0), new LinearLayout.LayoutParams(0, -1, 1));
            row.addView(infoCell("CPU 线程", values, 1), new LinearLayout.LayoutParams(0, -1, 1));
            row.addView(infoCell("本机地址", values, 2), new LinearLayout.LayoutParams(0, -1, 1));
            platform = values[0];
            threads = values[1];
            address = values[2];
            LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(-1, 0, 1);
            rowParams.topMargin = dp(8);
            addView(row, rowParams);
        }

        private View infoCell(String label, TextView[] values, int index) {
            LinearLayout cell = new LinearLayout(MainActivity.this);
            cell.setOrientation(VERTICAL);
            cell.setPadding(dp(8), dp(8), dp(8), dp(6));
            cell.setBackground(roundRect(Color.rgb(26, 30, 43), Color.rgb(26, 30, 43), 10));
            cell.addView(text(label, 8, MUTED, Typeface.NORMAL));
            values[index] = text("--", 13, TEXT, Typeface.BOLD);
            values[index].setSingleLine(true);
            cell.addView(values[index]);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -1);
            params.setMargins(dp(3), 0, dp(3), 0);
            cell.setLayoutParams(params);
            return cell;
        }

        void update(String os, int coreCount, String ip) {
            platform.setText(os);
            threads.setText(String.valueOf(coreCount));
            address.setText(ip);
        }
    }

    private class DualSparklineView extends View {
        private final Paint downPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint upPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final List<Float> downValues = new ArrayList<>();
        private final List<Float> upValues = new ArrayList<>();

        DualSparklineView() {
            super(MainActivity.this);
            downPaint.setColor(CYAN);
            downPaint.setStyle(Paint.Style.STROKE);
            downPaint.setStrokeWidth(dp(1.5f));
            upPaint.setColor(VIOLET);
            upPaint.setStyle(Paint.Style.STROKE);
            upPaint.setStrokeWidth(dp(1.5f));
        }

        void push(float down, float up) {
            downValues.add(Math.max(0, down));
            upValues.add(Math.max(0, up));
            if (downValues.size() > 50) downValues.remove(0);
            if (upValues.size() > 50) upValues.remove(0);
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (downValues.size() < 2) return;
            float max = 1f;
            for (float value : downValues) max = Math.max(max, value);
            for (float value : upValues) max = Math.max(max, value);
            canvas.drawPath(networkPath(downValues, max), downPaint);
            canvas.drawPath(networkPath(upValues, max), upPaint);
        }

        private Path networkPath(List<Float> values, float max) {
            Path path = new Path();
            for (int i = 0; i < values.size(); i++) {
                float x = i * getWidth() / (values.size() - 1f);
                float y = getHeight() - (values.get(i) / max) * Math.max(1, getHeight() - dp(2));
                if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
            }
            return path;
        }
    }

    private class MetricCard extends LinearLayout {
        private final TextView labelView;
        private final TextView subtitleView;
        private final TextView valueView;
        private final SparklineView sparkline;

        MetricCard(String label, String subtitle, int accent, boolean showChart, boolean compact) {
            super(MainActivity.this);
            setOrientation(VERTICAL);
            setPadding(dp(12), dp(10), dp(12), dp(9));
            setBackground(roundRect(PANEL, BORDER, 14));
            labelView = text(label, 12, TEXT, Typeface.BOLD);
            subtitleView = text(subtitle, 9, MUTED, Typeface.NORMAL);
            subtitleView.setSingleLine(true);
            valueView = text("--", compact ? 24 : 30, accent, Typeface.BOLD);
            sparkline = showChart ? new SparklineView(accent) : null;
            addView(labelView);
            addView(subtitleView);
            LinearLayout.LayoutParams valueParams = new LinearLayout.LayoutParams(-1, -2);
            valueParams.topMargin = dp(8);
            addView(valueView, valueParams);
            if (sparkline != null) {
                addView(sparkline, new LinearLayout.LayoutParams(-1, 0, 1));
            }
        }

        void setLabel(String label) { labelView.setText(label); }
        void setSubtitle(String subtitle) { subtitleView.setText(subtitle); }
        void setValue(String value, String unit) { valueView.setText(value + unit); }
        void push(float value) { if (sparkline != null) sparkline.push(value); }
    }

    private class SparklineView extends View {
        private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final List<Float> values = new ArrayList<>();

        SparklineView(int color) {
            super(MainActivity.this);
            linePaint.setColor(color);
            linePaint.setStyle(Paint.Style.STROKE);
            linePaint.setStrokeWidth(dp(1.6f));
            fillPaint.setColor(Color.argb(38, Color.red(color), Color.green(color), Color.blue(color)));
            fillPaint.setStyle(Paint.Style.FILL);
        }

        void push(float value) {
            values.add(Math.max(0, value));
            if (values.size() > 50) values.remove(0);
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (values.size() < 2) return;
            float width = getWidth();
            float height = getHeight();
            float max = 100f;
            for (float value : values) max = Math.max(max, value);
            Path line = new Path();
            for (int i = 0; i < values.size(); i++) {
                float x = i * width / (values.size() - 1f);
                float y = height - Math.min(1f, values.get(i) / max) * (height - dp(3));
                if (i == 0) line.moveTo(x, y); else line.lineTo(x, y);
            }
            Path fill = new Path(line);
            fill.lineTo(width, height);
            fill.lineTo(0, height);
            fill.close();
            canvas.drawPath(fill, fillPaint);
            canvas.drawPath(line, linePaint);
        }
    }
}
