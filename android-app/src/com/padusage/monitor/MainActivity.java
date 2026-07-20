package com.padusage.monitor;

import android.app.Activity;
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
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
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
    private TextView terminalOutput;
    private TextView terminalCwd;
    private EditText terminalInput;
    private Button terminalRun;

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
        addCard(hardware, "down", "下载速度", "USB 网络", CYAN);
        addCard(hardware, "up", "上传速度", "USB 网络", VIOLET);
        addCard(hardware, "uptime", "电脑运行时间", "本次 Windows 启动", LIME, false, 126);
        addCard(hardware, "clock", "当前时间", "本地时间", VIOLET, false, 126);
        content.addView(hardware);

        content.addView(sectionLabel("Codex 工作状态"));
        GridLayout codex = grid(6);
        addCard(codex, "codexStatus", "Codex 状态", "本机日志", CYAN, false, 108);
        addCard(codex, "weekly", "本周额度剩余", "7 天用量窗口", LIME, false, 108);
        addCard(codex, "reset", "额度重置倒计时", "等待配额数据", VIOLET, false, 108);
        addCard(codex, "runtime", "当前任务运行", "最近活动会话", CYAN, false, 108);
        addCard(codex, "context", "上下文余量", "当前模型窗口", ORANGE, false, 108);
        addCard(codex, "tasks", "活动任务", "最近 90 秒有更新", VIOLET, false, 108);
        content.addView(codex);

        content.addView(sectionLabel("磁盘空间"));
        GridLayout disks = grid(3);
        addCard(disks, "disk0", "磁盘", "等待数据", CYAN, false, 96);
        addCard(disks, "disk1", "磁盘", "等待数据", VIOLET, false, 96);
        addCard(disks, "disk2", "磁盘", "等待数据", LIME, false, 96);
        content.addView(disks);

        content.addView(sectionLabel("电脑 PowerShell"));
        content.addView(buildTerminal());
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

    private TextView sectionLabel(String value) {
        TextView label = text(value, 11, MUTED, Typeface.BOLD);
        label.setLetterSpacing(.08f);
        label.setPadding(dp(5), dp(12), 0, dp(3));
        return label;
    }

    private View buildTerminal() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(12), dp(10), dp(12), dp(12));
        panel.setBackground(roundRect(Color.rgb(11, 14, 22), BORDER, 14));

        LinearLayout toolbar = new LinearLayout(this);
        toolbar.setOrientation(LinearLayout.HORIZONTAL);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        terminalCwd = text("正在连接电脑…", 11, MUTED, Typeface.MONOSPACE.getStyle());
        terminalCwd.setTypeface(Typeface.MONOSPACE);
        toolbar.addView(terminalCwd, new LinearLayout.LayoutParams(0, -2, 1));
        Button clear = button("清屏", MUTED);
        clear.setOnClickListener(v -> terminalOutput.setText(""));
        toolbar.addView(clear);
        panel.addView(toolbar);

        ScrollView outputScroll = new ScrollView(this);
        terminalOutput = text("等待 USB 隧道…", 12, Color.rgb(220, 227, 241), Typeface.MONOSPACE.getStyle());
        terminalOutput.setTypeface(Typeface.MONOSPACE);
        terminalOutput.setTextIsSelectable(true);
        terminalOutput.setPadding(dp(4), dp(10), dp(4), dp(10));
        outputScroll.addView(terminalOutput, new ScrollView.LayoutParams(-1, -2));
        panel.addView(outputScroll, new LinearLayout.LayoutParams(-1, dp(210)));

        LinearLayout inputRow = new LinearLayout(this);
        inputRow.setOrientation(LinearLayout.HORIZONTAL);
        inputRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView prompt = text("PS>", 13, LIME, Typeface.BOLD);
        inputRow.addView(prompt);
        terminalInput = new EditText(this);
        terminalInput.setSingleLine(true);
        terminalInput.setTextColor(TEXT);
        terminalInput.setHintTextColor(MUTED);
        terminalInput.setHint("输入 PowerShell 命令");
        terminalInput.setTextSize(13);
        terminalInput.setTypeface(Typeface.MONOSPACE);
        terminalInput.setImeOptions(EditorInfo.IME_ACTION_SEND);
        terminalInput.setPadding(dp(10), dp(8), dp(10), dp(8));
        terminalInput.setBackground(roundRect(Color.rgb(17, 21, 31), CYAN, 10));
        inputRow.addView(terminalInput, new LinearLayout.LayoutParams(0, dp(44), 1));
        terminalRun = button("运行", CYAN);
        terminalRun.setTextColor(Color.rgb(7, 16, 23));
        terminalRun.setBackground(roundRect(CYAN, CYAN, 10));
        terminalRun.setOnClickListener(v -> executeTerminal());
        terminalInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND) { executeTerminal(); return true; }
            return false;
        });
        LinearLayout.LayoutParams runParams = new LinearLayout.LayoutParams(-2, dp(44));
        runParams.setMargins(dp(8), 0, 0, 0);
        inputRow.addView(terminalRun, runParams);
        panel.addView(inputRow);

        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.setMargins(dp(4), dp(4), dp(4), dp(8));
        panel.setLayoutParams(params);
        return panel;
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
        JSONObject codex = data.optJSONObject("codex");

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
            update("down", formatRate(down), "", "↓ 实时下载", down);
            update("up", formatRate(up), "", "↑ 实时上传", up);
        }
        update("uptime", formatDuration(data.optDouble("uptimeSeconds") * 1000), "", "本次 Windows 启动", 0);

        if (codex != null) {
            MetricCard status = cards.get("codexStatus");
            status.setValue(codex.optString("status", "--"), "");
            status.setSubtitle(codex.optString("plan", "").toUpperCase(Locale.ROOT) + " 计划 · 本机日志");
            double weekly = codex.optDouble("weeklyRemaining", -1);
            double context = codex.optDouble("contextRemaining", -1);
            update("weekly", weekly >= 0 ? round(weekly) : "--", "%", "7 天用量窗口", weekly);
            update("context", context >= 0 ? round(context) : "--", "%", "当前模型窗口", context);
            update("tasks", String.valueOf(codex.optInt("activeTasks", 0)), " 个", "最近 90 秒有更新", 0);
            long started = codex.optLong("sessionStartedAt", 0);
            update("runtime", started > 0 ? formatDuration(System.currentTimeMillis() - started) : "--", "", "最近活动会话", 0);
            long resetAt = codex.optLong("resetAt", 0);
            update("reset", resetAt > 0 ? formatDuration(resetAt - System.currentTimeMillis()) : "--", "", resetAt > 0 ? new SimpleDateFormat("MM/dd HH:mm", Locale.getDefault()).format(new Date(resetAt)) + " 重置" : "等待配额数据", 0);
        }

        JSONArray disks = data.optJSONArray("disks");
        if (disks != null) {
            for (int i = 0; i < Math.min(3, disks.length()); i++) {
                JSONObject disk = disks.optJSONObject(i);
                if (disk == null) continue;
                String id = "disk" + i;
                MetricCard card = cards.get(id);
                card.setLabel(disk.optString("name", "磁盘") + " · " + disk.optString("label", "Local Disk"));
                card.setValue(round(disk.optDouble("usedPercent")), "%");
                card.setSubtitle(formatGb(disk.optDouble("free")) + " 可用");
                card.push((float) disk.optDouble("usedPercent"));
            }
        }
    }

    private void update(String id, String value, String unit, String subtitle, double chartValue) {
        MetricCard card = cards.get(id);
        if (card == null) return;
        card.setValue(value, unit);
        card.setSubtitle(subtitle);
        card.push((float) chartValue);
    }

    private void executeTerminal() {
        String command = terminalInput.getText().toString().trim();
        if (command.isEmpty() || !terminalRun.isEnabled()) return;
        terminalInput.setText("");
        terminalRun.setEnabled(false);
        appendTerminal("\nPS " + terminalCwd.getText() + "> " + command, CYAN);
        scheduler.execute(() -> {
            try {
                JSONObject payload = new JSONObject().put("command", command);
                JSONObject result = postJson(BASE_URL + "/api/terminal", payload);
                mainHandler.post(() -> {
                    String output = result.optString("output", "");
                    String error = result.optString("error", "");
                    if (!output.isEmpty()) appendTerminal("\n" + output, TEXT);
                    if (!error.isEmpty()) appendTerminal("\n" + error, RED);
                    terminalCwd.setText(result.optString("cwd", terminalCwd.getText().toString()));
                    terminalRun.setEnabled(true);
                });
            } catch (Exception error) {
                mainHandler.post(() -> {
                    appendTerminal("\n终端连接失败：请检查 USB 调试和 adb reverse。", RED);
                    terminalRun.setEnabled(true);
                });
            }
        });
    }

    private void appendTerminal(String text, int color) {
        terminalOutput.append(text);
        terminalOutput.setTextColor(color == RED ? RED : Color.rgb(220, 227, 241));
    }

    private JSONObject getJson(String target) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(target).openConnection();
        connection.setConnectTimeout(1200);
        connection.setReadTimeout(1500);
        connection.setUseCaches(false);
        try { return new JSONObject(read(connection)); }
        finally { connection.disconnect(); }
    }

    private JSONObject postJson(String target, JSONObject payload) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(target).openConnection();
        connection.setConnectTimeout(2000);
        connection.setReadTimeout(32000);
        connection.setRequestMethod("POST");
        connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        connection.setDoOutput(true);
        try (OutputStream output = connection.getOutputStream()) {
            output.write(payload.toString().getBytes(StandardCharsets.UTF_8));
        }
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

    private Button button(String value, int color) {
        Button button = new Button(this);
        button.setText(value);
        button.setTextSize(11);
        button.setTextColor(color);
        button.setAllCaps(false);
        button.setMinHeight(0);
        button.setMinWidth(0);
        button.setPadding(dp(11), dp(6), dp(11), dp(6));
        button.setBackground(roundRect(Color.rgb(24, 28, 40), BORDER, 9));
        return button;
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
