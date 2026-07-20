package com.padusage.monitor;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.inputmethod.EditorInfo;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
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

public class CodexActivity extends Activity {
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
    private final ScheduledExecutorService executor = Executors.newScheduledThreadPool(2);
    private final List<String> threadIds = new ArrayList<>();
    private final List<String> modelIds = new ArrayList<>();
    private Spinner threadSpinner;
    private Spinner modelSpinner;
    private TextView connectionStatus;
    private TextView threadInfo;
    private TextView usageInfo;
    private LinearLayout messageList;
    private ScrollView messageScroll;
    private LinearLayout approvalPanel;
    private TextView approvalTitle;
    private TextView approvalDetail;
    private Button approveOnce;
    private Button approveSession;
    private Button decline;
    private Button stopButton;
    private Button sendButton;
    private EditText composer;
    private boolean updatingSpinners;
    private boolean requestInFlight;
    private String currentApprovalId;
    private String lastMessageFingerprint = "";
    private String lastThreadFingerprint = "";
    private String lastModelFingerprint = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        setContentView(buildUi());
        getWindow().getDecorView().post(this::enterImmersiveMode);
        executor.scheduleAtFixedRate(this::pollState, 0, 1, TimeUnit.SECONDS);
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
                View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION |
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            );
        }
    }

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(12), dp(9), dp(12), dp(10));
        root.setBackgroundColor(BG);
        root.addView(buildHeader());
        root.addView(buildControls());

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);
        body.setBaselineAligned(false);
        LinearLayout.LayoutParams bodyParams = new LinearLayout.LayoutParams(-1, 0, 1);
        bodyParams.topMargin = dp(8);
        root.addView(body, bodyParams);

        LinearLayout conversation = new LinearLayout(this);
        conversation.setOrientation(LinearLayout.VERTICAL);
        conversation.setPadding(dp(10), dp(8), dp(10), dp(9));
        conversation.setBackground(roundRect(PANEL, BORDER, 14));
        threadInfo = text("正在读取对话…", 10, MUTED, Typeface.NORMAL);
        conversation.addView(threadInfo);
        messageScroll = new ScrollView(this);
        messageScroll.setFillViewport(true);
        messageList = new LinearLayout(this);
        messageList.setOrientation(LinearLayout.VERTICAL);
        messageList.setPadding(0, dp(4), 0, dp(4));
        messageScroll.addView(messageList, new ScrollView.LayoutParams(-1, -2));
        conversation.addView(messageScroll, new LinearLayout.LayoutParams(-1, 0, 1));
        conversation.addView(buildComposer());
        body.addView(conversation, new LinearLayout.LayoutParams(0, -1, 3f));

        approvalPanel = buildApprovalPanel();
        LinearLayout.LayoutParams approvalParams = new LinearLayout.LayoutParams(0, -1, 1f);
        approvalParams.leftMargin = dp(8);
        body.addView(approvalPanel, approvalParams);
        return root;
    }

    private View buildHeader() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        Button back = button("‹ 监控面板", MUTED, false);
        back.setOnClickListener(v -> finish());
        row.addView(back);

        LinearLayout identity = new LinearLayout(this);
        identity.setOrientation(LinearLayout.VERTICAL);
        identity.setPadding(dp(10), 0, 0, 0);
        TextView title = text("CODEX 控制台", 20, TEXT, Typeface.BOLD);
        TextView subtitle = text("对话 · 模型 · 审批", 9, MUTED, Typeface.NORMAL);
        identity.addView(title);
        identity.addView(subtitle);
        row.addView(identity, new LinearLayout.LayoutParams(0, -2, 1));

        usageInfo = text("额度 -- · 上下文 --", 10, MUTED, Typeface.BOLD);
        row.addView(usageInfo);
        connectionStatus = text("● 正在连接", 11, ORANGE, Typeface.BOLD);
        connectionStatus.setPadding(dp(12), dp(7), dp(12), dp(7));
        connectionStatus.setBackground(roundRect(Color.rgb(18, 23, 33), BORDER, 10));
        LinearLayout.LayoutParams statusParams = new LinearLayout.LayoutParams(-2, -2);
        statusParams.leftMargin = dp(10);
        row.addView(connectionStatus, statusParams);
        return row;
    }

    private View buildControls() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(7), 0, 0);

        threadSpinner = spinner();
        threadSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onNothingSelected(AdapterView<?> parent) {}
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (!updatingSpinners && position >= 0 && position < threadIds.size()) {
                    postAction("/api/codex/control/thread", json("threadId", threadIds.get(position)), false);
                }
            }
        });
        row.addView(threadSpinner, new LinearLayout.LayoutParams(0, dp(44), 2f));

        modelSpinner = spinner();
        modelSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onNothingSelected(AdapterView<?> parent) {}
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (!updatingSpinners && position >= 0 && position < modelIds.size()) {
                    postAction("/api/codex/control/model", json("model", modelIds.get(position)), false);
                }
            }
        });
        LinearLayout.LayoutParams modelParams = new LinearLayout.LayoutParams(0, dp(44), 1f);
        modelParams.leftMargin = dp(7);
        row.addView(modelSpinner, modelParams);

        Button newThread = button("＋ 新对话", CYAN, false);
        newThread.setOnClickListener(v -> postAction("/api/codex/control/new", new JSONObject(), true));
        LinearLayout.LayoutParams buttonParams = new LinearLayout.LayoutParams(-2, dp(42));
        buttonParams.leftMargin = dp(7);
        row.addView(newThread, buttonParams);
        Button refresh = button("刷新", MUTED, false);
        refresh.setOnClickListener(v -> postAction("/api/codex/control/refresh", new JSONObject(), false));
        LinearLayout.LayoutParams refreshParams = new LinearLayout.LayoutParams(-2, dp(42));
        refreshParams.leftMargin = dp(7);
        row.addView(refresh, refreshParams);
        return row;
    }

    private View buildComposer() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        composer = new EditText(this);
        composer.setTextColor(TEXT);
        composer.setHintTextColor(MUTED);
        composer.setHint("给 Codex 发送消息…");
        composer.setTextSize(12);
        composer.setSingleLine(false);
        composer.setMaxLines(3);
        composer.setImeOptions(EditorInfo.IME_ACTION_SEND);
        composer.setPadding(dp(10), dp(8), dp(10), dp(8));
        composer.setBackground(roundRect(Color.rgb(13, 17, 26), BORDER, 10));
        composer.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND) { sendMessage(); return true; }
            return false;
        });
        row.addView(composer, new LinearLayout.LayoutParams(0, dp(48), 1));
        stopButton = button("停止", RED, false);
        stopButton.setVisibility(View.GONE);
        stopButton.setOnClickListener(v -> postAction("/api/codex/control/interrupt", new JSONObject(), true));
        LinearLayout.LayoutParams stopParams = new LinearLayout.LayoutParams(-2, dp(46));
        stopParams.leftMargin = dp(7);
        row.addView(stopButton, stopParams);
        sendButton = button("发送", CYAN, true);
        sendButton.setOnClickListener(v -> sendMessage());
        LinearLayout.LayoutParams sendParams = new LinearLayout.LayoutParams(-2, dp(46));
        sendParams.leftMargin = dp(7);
        row.addView(sendButton, sendParams);
        return row;
    }

    private LinearLayout buildApprovalPanel() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(12), dp(10), dp(12), dp(10));
        panel.setBackground(roundRect(PANEL, BORDER, 14));
        panel.addView(text("审批中心", 13, TEXT, Typeface.BOLD));
        TextView hint = text("仅处理从本窗口发起的 Codex 回合", 9, MUTED, Typeface.NORMAL);
        hint.setPadding(0, 0, 0, dp(10));
        panel.addView(hint);
        approvalTitle = text("暂无待审批操作", 12, LIME, Typeface.BOLD);
        panel.addView(approvalTitle);
        approvalDetail = text("Codex 请求运行命令或修改文件时，会在这里等待你的决定。", 10, MUTED, Typeface.NORMAL);
        approvalDetail.setTextIsSelectable(true);
        approvalDetail.setPadding(0, dp(7), 0, dp(8));
        ScrollView detailScroll = new ScrollView(this);
        detailScroll.addView(approvalDetail, new ScrollView.LayoutParams(-1, -2));
        panel.addView(detailScroll, new LinearLayout.LayoutParams(-1, 0, 1));

        approveOnce = button("允许一次", LIME, true);
        approveOnce.setOnClickListener(v -> answerApproval("accept"));
        panel.addView(approveOnce, new LinearLayout.LayoutParams(-1, dp(42)));
        approveSession = button("本次会话允许", CYAN, false);
        approveSession.setOnClickListener(v -> answerApproval("acceptForSession"));
        LinearLayout.LayoutParams sessionParams = new LinearLayout.LayoutParams(-1, dp(42));
        sessionParams.topMargin = dp(6);
        panel.addView(approveSession, sessionParams);
        decline = button("拒绝", RED, false);
        decline.setOnClickListener(v -> answerApproval("decline"));
        LinearLayout.LayoutParams declineParams = new LinearLayout.LayoutParams(-1, dp(42));
        declineParams.topMargin = dp(6);
        panel.addView(decline, declineParams);
        setApprovalButtons(false);
        return panel;
    }

    private void sendMessage() {
        String value = composer.getText().toString().trim();
        if (value.isEmpty() || requestInFlight) return;
        composer.setText("");
        postAction("/api/codex/control/prompt", json("text", value), true);
    }

    private void answerApproval(String decision) {
        if (currentApprovalId == null) return;
        JSONObject body = new JSONObject();
        try {
            body.put("requestId", currentApprovalId);
            body.put("decision", decision);
        } catch (Exception ignored) {}
        postAction("/api/codex/control/approval", body, true);
    }

    private void pollState() {
        if (requestInFlight) return;
        try {
            JSONObject state = getJson(BASE_URL + "/api/codex/control/state");
            JSONObject metrics = getJson(BASE_URL + "/api/metrics");
            mainHandler.post(() -> render(state, metrics));
        } catch (Exception error) {
            mainHandler.post(() -> {
                connectionStatus.setText("● 离线");
                connectionStatus.setTextColor(RED);
            });
        }
    }

    private void render(JSONObject state, JSONObject metrics) {
        boolean connected = state.optBoolean("connected", false);
        connectionStatus.setText(connected ? "● Codex 已连接" : "● Codex 离线");
        connectionStatus.setTextColor(connected ? LIME : RED);
        JSONObject selectedThread = state.optJSONObject("selectedThread");
        threadInfo.setText(selectedThread == null ? "请选择对话" : selectedThread.optString("name", "对话") + "  ·  " + selectedThread.optString("cwd", ""));

        JSONObject codexUsage = metrics.optJSONObject("codex");
        if (codexUsage != null) {
            double weekly = codexUsage.optDouble("weeklyRemaining", -1);
            double context = codexUsage.optDouble("contextRemaining", -1);
            usageInfo.setText("额度 " + percent(weekly) + " · 上下文 " + percent(context));
        }

        renderThreads(state.optJSONArray("threads"), state.optString("selectedThreadId", null));
        renderModels(state.optJSONArray("models"), state.optString("selectedModel", null));
        renderMessages(state.optJSONArray("messages"));
        renderApprovals(state.optJSONArray("approvals"));

        boolean running = !state.isNull("activeTurnId") && !state.optString("activeTurnId", "").isEmpty();
        stopButton.setVisibility(running ? View.VISIBLE : View.GONE);
        sendButton.setEnabled(connected && !requestInFlight && !running);
        sendButton.setAlpha(sendButton.isEnabled() ? 1f : .55f);
    }

    private void renderThreads(JSONArray threads, String selectedId) {
        if (threads == null) return;
        StringBuilder fingerprint = new StringBuilder(selectedId == null ? "" : selectedId);
        for (int i = 0; i < threads.length(); i++) {
            JSONObject thread = threads.optJSONObject(i);
            if (thread != null) fingerprint.append('|').append(thread.optString("id")).append(':').append(thread.optString("name"));
        }
        if (fingerprint.toString().equals(lastThreadFingerprint)) return;
        lastThreadFingerprint = fingerprint.toString();
        updatingSpinners = true;
        threadIds.clear();
        List<String> labels = new ArrayList<>();
        int selected = 0;
        for (int i = 0; i < threads.length(); i++) {
            JSONObject thread = threads.optJSONObject(i);
            if (thread == null) continue;
            String id = thread.optString("id");
            threadIds.add(id);
            String name = thread.optString("name", "未命名对话").replace('\n', ' ').trim();
            labels.add(name.length() > 48 ? name.substring(0, 48) + "…" : name);
            if (id.equals(selectedId)) selected = threadIds.size() - 1;
        }
        threadSpinner.setAdapter(new DarkAdapter(labels));
        if (!labels.isEmpty()) threadSpinner.setSelection(selected, false);
        updatingSpinners = false;
    }

    private void renderModels(JSONArray models, String selectedId) {
        if (models == null) return;
        StringBuilder fingerprint = new StringBuilder(selectedId == null ? "" : selectedId);
        for (int i = 0; i < models.length(); i++) {
            JSONObject model = models.optJSONObject(i);
            if (model != null) fingerprint.append('|').append(model.optString("id"));
        }
        if (fingerprint.toString().equals(lastModelFingerprint)) return;
        lastModelFingerprint = fingerprint.toString();
        updatingSpinners = true;
        modelIds.clear();
        List<String> labels = new ArrayList<>();
        int selected = 0;
        for (int i = 0; i < models.length(); i++) {
            JSONObject model = models.optJSONObject(i);
            if (model == null) continue;
            String id = model.optString("id");
            modelIds.add(id);
            labels.add(model.optString("name", id));
            if (id.equals(selectedId)) selected = modelIds.size() - 1;
        }
        modelSpinner.setAdapter(new DarkAdapter(labels));
        if (!labels.isEmpty()) modelSpinner.setSelection(selected, false);
        updatingSpinners = false;
    }

    private void renderMessages(JSONArray messages) {
        if (messages == null) return;
        JSONObject last = messages.optJSONObject(Math.max(0, messages.length() - 1));
        String fingerprint = messages.length() + ":" + (last == null ? "" : last.optString("id") + ':' + last.optString("text").hashCode());
        if (fingerprint.equals(lastMessageFingerprint)) return;
        lastMessageFingerprint = fingerprint;
        messageList.removeAllViews();
        int start = Math.max(0, messages.length() - 50);
        for (int i = start; i < messages.length(); i++) {
            JSONObject message = messages.optJSONObject(i);
            if (message == null) continue;
            messageList.addView(messageBubble(message), new LinearLayout.LayoutParams(-1, -2));
        }
        messageScroll.post(() -> messageScroll.fullScroll(View.FOCUS_DOWN));
    }

    private View messageBubble(JSONObject message) {
        String role = message.optString("role", "assistant");
        String kind = message.optString("kind", "message");
        String value = message.optString("text", "");
        boolean user = role.equals("user");
        boolean tool = role.equals("tool");
        LinearLayout outer = new LinearLayout(this);
        outer.setGravity(user ? Gravity.END : Gravity.START);
        outer.setPadding(0, dp(3), 0, dp(3));
        LinearLayout bubble = new LinearLayout(this);
        bubble.setOrientation(LinearLayout.VERTICAL);
        bubble.setPadding(dp(10), dp(7), dp(10), dp(8));
        int fill = user ? Color.rgb(24, 47, 60) : tool ? Color.rgb(32, 34, 43) : Color.rgb(27, 30, 43);
        int stroke = user ? CYAN : tool ? ORANGE : BORDER;
        bubble.setBackground(roundRect(fill, stroke, 11));
        TextView label = text(user ? "你" : tool ? (kind.equals("file") ? "文件变更" : "命令") : (kind.equals("commentary") ? "Codex · 进度" : "Codex"), 8, user ? CYAN : tool ? ORANGE : VIOLET, Typeface.BOLD);
        TextView body = text(value, 11, TEXT, Typeface.NORMAL);
        body.setTextIsSelectable(true);
        body.setPadding(0, dp(3), 0, 0);
        bubble.addView(label);
        bubble.addView(body);
        outer.addView(bubble, new LinearLayout.LayoutParams(0, -2, tool ? .95f : .84f));
        return outer;
    }

    private void renderApprovals(JSONArray approvals) {
        JSONObject approval = approvals == null ? null : approvals.optJSONObject(0);
        if (approval == null) {
            currentApprovalId = null;
            approvalTitle.setText("暂无待审批操作");
            approvalTitle.setTextColor(LIME);
            approvalDetail.setText("Codex 请求运行命令、修改文件或扩展权限时，会在这里等待你的决定。");
            setApprovalButtons(false);
            return;
        }
        currentApprovalId = approval.optString("requestId", null);
        approvalTitle.setText(approval.optString("title", "Codex 请求审批"));
        approvalTitle.setTextColor(ORANGE);
        String detail = approval.optString("detail", "") + (approval.optString("cwd", "").isEmpty() ? "" : "\n\n目录：" + approval.optString("cwd"));
        approvalDetail.setText(detail);
        setApprovalButtons(true);
    }

    private void setApprovalButtons(boolean enabled) {
        approveOnce.setEnabled(enabled);
        approveSession.setEnabled(enabled);
        decline.setEnabled(enabled);
        approveOnce.setAlpha(enabled ? 1f : .4f);
        approveSession.setAlpha(enabled ? 1f : .4f);
        decline.setAlpha(enabled ? 1f : .4f);
    }

    private void postAction(String path, JSONObject body, boolean showErrors) {
        if (requestInFlight) return;
        requestInFlight = true;
        executor.execute(() -> {
            try {
                postJson(BASE_URL + path, body);
                mainHandler.post(() -> {
                    requestInFlight = false;
                    executor.execute(this::pollState);
                });
            } catch (Exception error) {
                mainHandler.post(() -> {
                    requestInFlight = false;
                    if (showErrors) Toast.makeText(this, error.getMessage(), Toast.LENGTH_LONG).show();
                    connectionStatus.setText("● 操作失败");
                    connectionStatus.setTextColor(RED);
                });
            }
        });
    }

    private JSONObject getJson(String target) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(target).openConnection();
        connection.setConnectTimeout(1800);
        connection.setReadTimeout(5000);
        connection.setUseCaches(false);
        try { return new JSONObject(read(connection)); }
        finally { connection.disconnect(); }
    }

    private JSONObject postJson(String target, JSONObject payload) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(target).openConnection();
        connection.setConnectTimeout(2500);
        connection.setReadTimeout(35000);
        connection.setRequestMethod("POST");
        connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        connection.setDoOutput(true);
        try (OutputStream output = connection.getOutputStream()) {
            output.write(payload.toString().getBytes(StandardCharsets.UTF_8));
        }
        String response = read(connection);
        JSONObject result = new JSONObject(response);
        if (connection.getResponseCode() >= 400) throw new Exception(result.optString("error", "请求失败"));
        connection.disconnect();
        return result;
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

    private Spinner spinner() {
        Spinner spinner = new Spinner(this);
        spinner.setPadding(dp(8), 0, dp(8), 0);
        spinner.setBackground(roundRect(Color.rgb(18, 23, 33), BORDER, 10));
        spinner.setPopupBackgroundDrawable(roundRect(Color.rgb(18, 23, 33), BORDER, 8));
        return spinner;
    }

    private TextView text(String value, int size, int color, int style) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setTypeface(Typeface.DEFAULT, style);
        return view;
    }

    private Button button(String value, int color, boolean primary) {
        Button button = new Button(this);
        button.setText(value);
        button.setTextSize(10);
        button.setTextColor(primary ? Color.rgb(7, 16, 23) : color);
        button.setAllCaps(false);
        button.setMinHeight(0);
        button.setMinWidth(0);
        button.setPadding(dp(11), dp(6), dp(11), dp(6));
        button.setBackground(roundRect(primary ? color : Color.rgb(24, 28, 40), primary ? color : BORDER, 9));
        return button;
    }

    private GradientDrawable roundRect(int fill, int stroke, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(fill);
        drawable.setCornerRadius(dp(radius));
        drawable.setStroke(dp(1), stroke);
        return drawable;
    }

    private JSONObject json(String key, String value) {
        JSONObject object = new JSONObject();
        try { object.put(key, value); } catch (Exception ignored) {}
        return object;
    }

    private String percent(double value) {
        return value < 0 ? "--" : String.format(Locale.getDefault(), "%.0f%%", value);
    }

    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    @Override
    protected void onDestroy() {
        executor.shutdownNow();
        mainHandler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private class DarkAdapter extends ArrayAdapter<String> {
        DarkAdapter(List<String> values) { super(CodexActivity.this, android.R.layout.simple_spinner_item, values); }

        @Override
        public View getView(int position, View convertView, android.view.ViewGroup parent) {
            TextView view = (TextView) super.getView(position, convertView, parent);
            view.setTextColor(TEXT);
            view.setTextSize(10);
            view.setSingleLine(true);
            return view;
        }

        @Override
        public View getDropDownView(int position, View convertView, android.view.ViewGroup parent) {
            TextView view = (TextView) super.getDropDownView(position, convertView, parent);
            view.setTextColor(TEXT);
            view.setTextSize(11);
            view.setPadding(dp(12), dp(10), dp(12), dp(10));
            view.setBackgroundColor(Color.rgb(18, 23, 33));
            return view;
        }
    }
}
