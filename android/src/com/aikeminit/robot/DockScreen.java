package com.aikeminit.robot;

import android.Manifest;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Handler;
import android.os.SystemClock;
import android.text.InputFilter;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.TextureView;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

final class DockScreen implements DockLiveVoice.Listener {
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final int FOREGROUND = 0xfff4ede3;
    private static final int MUTED = 0xffaaa7ba;
    private static final int ACCENT = 0xffebc88c;
    private static final int CONTROLS_TIMEOUT = 7000;
    private static final int VOICE_IDLE_MS = 60000;
    private static final Pattern VISION_QUESTION = Pattern.compile(
            "看一眼|看一下|看下|看看|看到|看见|画面|镜头里|眼前|面前|我手里|我拿|我穿|"
                    + "这是什么|这是啥|什么颜色|几根手指|我在做什么|变了没|变了吗|有什么变化|左边那个|右边那个|放下了吗");
    private static final Pattern VISION_FOLLOW_UP = Pattern.compile("(那)?(现在呢|这样呢|这个呢|那个呢|这边呢)");
    private final MiniT activity;
    private final OfflineVoice voice;
    private final SharedPreferences preferences;
    private final Handler main = new Handler();
    private final ExecutorService feedWorker = Executors.newSingleThreadExecutor();
    private final ExecutorService voiceWorker = Executors.newSingleThreadExecutor();
    private final Runnable poll = this::refresh;
    private final Runnable hideControls = this::hideControls;
    private final Runnable watchWake = this::startWake;
    private final Runnable voiceIdle = this::endIdleVoice;
    private final Runnable quietFox = () -> updateSpeechLevel(0);
    private final Runnable quietInput = this::finishInputMeter;
    private final Runnable visionTimeout = this::lookTimedOut;
    private final Runnable liveFrameTick = this::sampleLiveFrame;
    private final Runnable frameTimeout = this::recoverLiveFrame;
    private final Map<String, String> drafts = new HashMap<>();
    private final Map<String, String> submittedPrompts = new HashMap<>();

    private AiBridge bridge;
    private Dialog screen;
    private FrameLayout chrome;
    private LinearLayout cameraPanel;
    private TextView cameraStatus;
    private TextView sceneCaption;
    private RobotCamera camera;
    private DockPetView pet;
    private LinearLayout bubble;
    private TextView title, phase, latest, heard, connection, bubbleTitle;
    private Button choose, type, previous, next, messages, nativeTalk, cameraToggle;
    private String agent = "codex";
    private String pinned = "";
    private String focus = "";
    private JSONArray sessions = new JSONArray();
    private JSONObject turns = new JSONObject();
    private boolean ready;
    private boolean connected;
    private boolean fetching;
    private boolean sending;
    private volatile int voiceGeneration;
    private String waitingTurn = "";
    private String watchedSession = "", watchedState = "";
    private String watchedPreview = "";
    private long watchedUpdate;
    private long bubbleUntil;
    private long infraredSince;
    private long lastInfraredWave;
    private String note = "";
    private String transcript = "";
    private DockLiveVoice nativeVoice;
    private String nativePhase = "", nativeHeard = "", nativeReply = "";
    private String queuedLook = "";
    private MediaPlayer wakeGreeting;
    private boolean greetingPlaying, bridgeReady, microphoneOpen, voiceFailed, heardInput;
    private int speechLevel;
    private boolean wakeListening, cameraReady, cameraFront, visionPending, visionAnswered;
    private boolean frameInFlight;
    private int cameraRevision, frameAttempt;
    private long visualReplyAt;

    DockScreen(MiniT activity, OfflineVoice voice) {
        this.activity = activity;
        this.voice = voice;
        preferences = activity.getSharedPreferences("dock", Context.MODE_PRIVATE);
    }

    void show(AiBridge selected) {
        if (screen != null) return;
        bridge = selected;
        screen = new Dialog(activity, android.R.style.Theme_Holo_NoActionBar_Fullscreen) {
            @Override public boolean dispatchTouchEvent(MotionEvent event) {
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN && controlsVisible()) showControls();
                return super.dispatchTouchEvent(event);
            }

            @Override public void onBackPressed() {
                activity.moveTaskToBack(true);
            }
        };
        screen.requestWindowFeature(Window.FEATURE_NO_TITLE);
        screen.setVolumeControlStream(AudioManager.STREAM_MUSIC);
        FrameLayout stage = new FrameLayout(activity);
        stage.setBackgroundColor(0xff211a38);
        pet = new DockPetView(activity, this::moveSession);
        pet.setOnClickListener(view -> showControls());
        stage.addView(pet, new FrameLayout.LayoutParams(-1, -1));
        chrome = new FrameLayout(activity);

        LinearLayout header = new LinearLayout(activity);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView heading = label("爱可桌搭", 19, FOREGROUND);
        heading.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        header.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(button("唤醒", this::showWakeSettings), headerControl());
        header.addView(button("助手", this::chooseAgent), headerControl());
        FrameLayout.LayoutParams headerPosition = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        headerPosition.setMargins(dp(10), dp(7), dp(10), 0);
        chrome.addView(header, headerPosition);

        LinearLayout stageHeader = column();
        stageHeader.setPadding(dp(9), dp(5), dp(9), dp(5));
        stageHeader.setBackground(box(0xaa19182a));
        connection = label("", 12, MUTED);
        stageHeader.addView(connection);
        title = label("", 18, FOREGROUND);
        title.setSingleLine();
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        stageHeader.addView(title);
        FrameLayout.LayoutParams stageHeaderPosition = new FrameLayout.LayoutParams(
                Math.min(dp(330), activity.getResources().getDisplayMetrics().widthPixels / 2), -2, Gravity.TOP | Gravity.RIGHT);
        stageHeaderPosition.setMargins(0, dp(49), dp(10), 0);
        chrome.addView(stageHeader, stageHeaderPosition);

        bubble = column();
        bubble.setBackground(new BubbleBackground(dp(9), dp(12)));
        bubble.setPadding(dp(19), dp(9), dp(10), dp(9));
        bubbleTitle = label("", 13, FOREGROUND);
        bubbleTitle.setSingleLine();
        bubbleTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        bubbleTitle.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        bubble.addView(bubbleTitle);
        phase = label("", 13, ACCENT);
        bubble.addView(phase);
        latest = label("", 14, FOREGROUND);
        latest.setMaxLines(3);
        latest.setEllipsize(android.text.TextUtils.TruncateAt.END);
        latest.setPadding(0, dp(4), 0, dp(4));
        bubble.addView(latest);
        heard = label("", 13, MUTED);
        heard.setMaxLines(2);
        heard.setEllipsize(android.text.TextUtils.TruncateAt.END);
        bubble.addView(heard);
        bubble.setOnClickListener(view -> {
            if (controlsVisible()) showMessages();
            else showControls();
        });
        FrameLayout.LayoutParams bubblePosition = new FrameLayout.LayoutParams(
                Math.min(dp(254), activity.getResources().getDisplayMetrics().widthPixels * 2 / 5), -2,
                Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        bubblePosition.setMargins(0, 0, dp(17), 0);
        stage.addView(bubble, bubblePosition);

        cameraPanel = column();
        cameraPanel.setBackground(box(0xee19182a));
        cameraStatus = label("", 12, FOREGROUND);
        cameraStatus.setGravity(Gravity.CENTER);
        cameraPanel.addView(cameraStatus, new LinearLayout.LayoutParams(-1, dp(22)));
        TextureView preview = new TextureView(activity);
        preview.setContentDescription("实时镜头预览，点一下让爱可看看");
        preview.setOnClickListener(view -> lookNow());
        cameraPanel.addView(preview, new LinearLayout.LayoutParams(dp(128), dp(88)));
        sceneCaption = label("", 11, FOREGROUND);
        sceneCaption.setMaxLines(2);
        sceneCaption.setEllipsize(android.text.TextUtils.TruncateAt.END);
        sceneCaption.setPadding(dp(5), dp(2), dp(5), dp(3));
        cameraPanel.addView(sceneCaption, new LinearLayout.LayoutParams(-1, -2));
        sceneCaption.setVisibility(View.GONE);
        FrameLayout.LayoutParams cameraPosition = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.LEFT);
        cameraPosition.setMargins(dp(10), dp(53), 0, 0);
        stage.addView(cameraPanel, cameraPosition);
        cameraPanel.setVisibility(View.GONE);
        camera = new RobotCamera(activity, preview, new RobotCamera.Listener() {
            @Override public void onCameraReady() {
                cameraReady = true;
                updateCameraStatus();
                checkQueuedLook();
                scheduleLiveFrame(0);
            }
            @Override public void onCameraError(String message) {
                closeCamera();
                note = message;
                render();
            }
            @Override public void onFace(float position) { }
            @Override public void onSaved(String filename) { }
        }, false);

        LinearLayout sessionsBar = new LinearLayout(activity);
        previous = button("‹", () -> moveSession(-1));
        previous.setContentDescription("上一条会话");
        next = button("›", () -> moveSession(1));
        next.setContentDescription("下一条会话");
        choose = button("选择会话", this::chooseSession);
        messages = button("消息", this::showMessages);
        sessionsBar.addView(previous, new LinearLayout.LayoutParams(dp(43), dp(36)));
        sessionsBar.addView(choose, headerControl());
        sessionsBar.addView(next, new LinearLayout.LayoutParams(dp(43), dp(36)));
        sessionsBar.addView(messages, headerControl());
        FrameLayout.LayoutParams barPosition = new FrameLayout.LayoutParams(-2, -2, Gravity.RIGHT | Gravity.BOTTOM);
        barPosition.setMargins(0, 0, dp(10), dp(55));
        chrome.addView(sessionsBar, barPosition);

        LinearLayout controls = new LinearLayout(activity);
        type = button("打字", this::typePrompt);
        nativeTalk = button("跟爱可说话", this::toggleNativeVoice);
        style(nativeTalk, true);
        cameraToggle = button("镜头", this::chooseCamera);
        addControl(controls, nativeTalk, 1.6f);
        addControl(controls, cameraToggle, 1f);
        addControl(controls, type, 1f);
        FrameLayout.LayoutParams controlsPosition = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        controlsPosition.setMargins(dp(10), 0, dp(10), dp(8));
        chrome.addView(controls, controlsPosition);
        stage.addView(chrome, new FrameLayout.LayoutParams(-1, -1));
        hideControls();

        screen.setContentView(stage);
        screen.setOnDismissListener(closed -> {
            screen = null;
            main.removeCallbacks(poll);
            main.removeCallbacks(hideControls);
            stopConversation();
            releaseGreeting();
            stopWake();
            closeCamera();
            camera.destroy();
            camera = null;
            waitingTurn = "";
            connected = false;
            ready = false;
            watchedSession = "";
            watchedState = "";
            watchedPreview = "";
            watchedUpdate = 0;
            bubbleUntil = 0;
            infraredSince = 0;
            lastInfraredWave = 0;
            sessions = new JSONArray();
            turns = new JSONObject();
        });
        Window window = screen.getWindow();
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        screen.show();
        prepareGreeting();
        window.setLayout(-1, -1);
        window.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        note = "";
        render();
        refresh();
        scheduleWake();
    }

    void setBridge(AiBridge selected) {
        if (bridge == selected) return;
        stopConversation();
        bridge = selected;
        connected = ready = false;
        pinned = focus = "";
        sessions = new JSONArray();
        turns = new JSONObject();
        if (screen != null) {
            render();
            refresh();
        }
    }

    void pause() {
        if (screen != null) screen.dismiss();
    }

    void destroy() {
        pause();
        feedWorker.shutdownNow();
        voiceWorker.shutdownNow();
    }

    private LinearLayout column() {
        LinearLayout value = new LinearLayout(activity);
        value.setOrientation(LinearLayout.VERTICAL);
        return value;
    }

    private TextView label(String text, int size, int color) {
        TextView view = new TextView(activity);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    private Button button(String text, Runnable action) {
        Button button = new Button(activity);
        button.setAllCaps(false);
        button.setText(text);
        button.setTextSize(14);
        button.setMinHeight(0);
        button.setMinimumHeight(0);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setPadding(dp(8), 0, dp(8), 0);
        style(button, false);
        button.setOnClickListener(view -> action.run());
        return button;
    }

    private void style(Button button, boolean primary) {
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{-android.R.attr.state_enabled}, box(primary ? 0xff49403e : 0xff1b192b));
        states.addState(new int[]{android.R.attr.state_pressed}, box(primary ? 0xffffdc9c : 0xff423951));
        states.addState(new int[]{}, box(primary ? ACCENT : 0xff302940));
        button.setBackground(states);
        button.setTextColor(new ColorStateList(new int[][]{{-android.R.attr.state_enabled}, {}},
                new int[]{0xff888397, primary ? 0xff281e28 : FOREGROUND}));
    }

    private void addControl(LinearLayout bar, Button button, float weight) {
        LinearLayout.LayoutParams position = new LinearLayout.LayoutParams(0, dp(41), weight);
        if (bar.getChildCount() != 0) position.leftMargin = dp(6);
        bar.addView(button, position);
    }

    private LinearLayout.LayoutParams headerControl() {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, dp(36));
        params.leftMargin = dp(5);
        return params;
    }
    private GradientDrawable box(int color) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(12));
        return shape;
    }

    private int dp(int size) { return Math.round(size * activity.getResources().getDisplayMetrics().density); }

    boolean isShowing() { return screen != null; }

    private boolean controlsVisible() { return chrome != null && chrome.getVisibility() == View.VISIBLE; }

    private void showControls() {
        chrome.setVisibility(View.VISIBLE);
        main.removeCallbacks(hideControls);
        main.postDelayed(hideControls, CONTROLS_TIMEOUT);
    }

    private void hideControls() {
        chrome.setVisibility(View.GONE);
    }

    private static final class BubbleBackground extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF body = new RectF();
        private final Path pointer = new Path();
        private final int tail;
        private final int radius;

        BubbleBackground(int tail, int radius) {
            this.tail = tail;
            this.radius = radius;
            paint.setColor(0xff292337);
        }

        @Override public void draw(Canvas canvas) {
            body.set(getBounds());
            body.left += tail;
            float center = body.centerY();
            canvas.drawRoundRect(body, radius, radius, paint);
            pointer.reset();
            pointer.moveTo(body.left + 1, center - tail);
            pointer.lineTo(body.left - tail, center + tail * .25f);
            pointer.lineTo(body.left + 1, center + tail * .55f);
            pointer.close();
            canvas.drawPath(pointer, paint);
        }

        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    void proximityChanged(boolean near, long now) {
        if (screen == null) return;
        if (near) {
            infraredSince = now;
            return;
        }
        if (infraredSince == 0) return;
        long duration = now - infraredSince;
        infraredSince = 0;
        if (duration < MiniT.MIN_COVER_MILLIS || duration > MiniT.LONG_COVER_MILLIS) return;
        if (lastInfraredWave != 0 && now - lastInfraredWave <= MiniT.DOUBLE_COVER_MILLIS) {
            pet.play(DockPetView.Pose.JUMP);
            lastInfraredWave = 0;
        } else {
            pet.play(DockPetView.Pose.WAVE);
            lastInfraredWave = now;
        }
    }

    private void refresh() {
        main.removeCallbacks(poll);
        if (screen == null || bridge == null || fetching) return;
        final Dialog current = screen;
        final AiBridge selected = bridge;
        final String requestedAgent = agent;
        final String requestedSession = pinned;
        fetching = true;
        feedWorker.execute(() -> {
            JSONObject snapshot = fetch(selected, "/dock/state?agent=" + Uri.encode(requestedAgent)
                    + "&sessionId=" + Uri.encode(requestedSession), 5000);
            main.post(() -> {
                fetching = false;
                if (screen == null) return;
                if (screen != current || bridge != selected || !agent.equals(requestedAgent)) {
                    refresh();
                    return;
                }
                connected = !snapshot.has("error");
                if (connected) {
                    ready = snapshot.optBoolean("ready");
                    sessions = snapshot.optJSONArray("sessions");
                    turns = snapshot.optJSONObject("turns");
                    updateFocus();
                    recoverDrafts();
                    finishReply();
                }
                render();
                if (!connected) updateText(connection, snapshot.optString("error"));
                main.postDelayed(poll, connected ? 1100 : 2700);
            });
        });
    }

    private void updateFocus() {
        if (!pinned.isEmpty()) {
            focus = pinned;
            return;
        }
        JSONObject first = sessions.optJSONObject(0);
        if (first != null) focus = first.optString("id");
        else focus = "";
    }

    private JSONObject focusedSession() {
        if ("new".equals(focus)) {
            return objectWithIdentity("new", "新 Codex 会话");
        }
        for (int i = 0; i < sessions.length(); i++) {
            JSONObject row = sessions.optJSONObject(i);
            if (row != null && focus.equals(row.optString("id"))) return row;
        }
        return new JSONObject();
    }

    private JSONObject focusedTurn() {
        if ("new".equals(focus) && waitingTurn.isEmpty()) return new JSONObject();
        JSONObject turn = turns.optJSONObject(focus);
        return turn == null ? new JSONObject() : turn;
    }

    private static JSONObject objectWithIdentity(String id, String title) {
        JSONObject row = new JSONObject();
        try {
            row.put("id", id);
            row.put("title", title);
        } catch (JSONException ignored) { }
        return row;
    }

    private void recoverDrafts() {
        for (java.util.Iterator<String> ids = turns.keys(); ids.hasNext();) {
            String session = ids.next();
            JSONObject turn = turns.optJSONObject(session);
            String receipt = turn.optString("id");
            if ("failed".equals(turn.optString("state"))) {
                String text = submittedPrompts.remove(receipt);
                if (text != null && "writer_locked".equals(turn.optString("reason"))) drafts.put(session, text);
            } else if ("completed".equals(turn.optString("state"))) {
                submittedPrompts.remove(receipt);
            }
        }
    }

    private static boolean busy(String state) {
        return "working".equals(state) || "thinking".equals(state) || "tool_running".equals(state)
                || "speaking".equals(state) || "waiting_user".equals(state)
                || "starting".equals(state) || "running".equals(state);
    }

    private static String phaseName(String state) {
        switch (state) {
            case "working": return "处理中";
            case "thinking": return "思考中";
            case "tool_running": return "执行工具中";
            case "speaking": return "正在回复";
            case "waiting_user": return "等待你在 Mac 上确认";
            case "reply_complete": case "done": return "已回复";
            case "attention": return "有新进展";
            case "error": return "运行出错";
            default: return "等待下一句";
        }
    }

    private static String agentName(String id) {
        switch (id) {
            case "claude-code": return "Claude";
            case "mimocode": return "MiMoCode";
            case "workbuddy": return "WorkBuddy";
            case "openclaw": return "OpenClaw";
            case "deepseek-harness": return "DeepSeek Harness";
            default: return "Codex";
        }
    }

    private boolean hasVoiceTarget() {
        return connected && ready && "codex".equals(agent) && focusedSession().has("id");
    }

    private boolean canTalk() {
        return hasVoiceTarget() && !busy(focusedSession().optString("state")) && !busy(focusedTurn().optString("state"));
    }

    private static void updateText(TextView view, String text) {
        if (!text.contentEquals(view.getText())) view.setText(text);
    }

    private void render() {
        if (screen == null) return;
        JSONObject row = focusedSession();
        JSONObject turn = focusedTurn();
        String state = row.optString("state");
        String ownState = turn.optString("state");
        String draft = drafts.get(focus);
        updateText(connection, bridge == null ? "尚未配对 Mac" : "Mac mini  /  " + agentName(agent)
                + (connected ? "  /  " + (pinned.isEmpty() ? "自动跟随" : "已锁定会话") : "  /  连接中"));
        updateText(title, row.optString("title", bridge == null ? "配对后可跟爱可说话"
                : connected ? "等待桌面会话" : "正在连接 Mac…"));
        String visiblePhase = phaseName(state);
        if (!connected) visiblePhase = "等待连接";
        else if (sending) visiblePhase = "正在发送";
        else if (busy(ownState)) visiblePhase = "正在等 Codex 回复";
        else if (!row.has("id")) visiblePhase = "等待会话";
        boolean nativeActive = nativeVoice != null;
        if (voiceFailed) visiblePhase = "语音连接失败";
        else if (greetingPlaying) visiblePhase = "听到「爱可爱可」了";
        else if (nativeActive) visiblePhase = voicePhase();
        updateText(phase, visiblePhase);
        choose.setEnabled(connected && ("codex".equals(agent) || sessions.length() > 0));
        messages.setEnabled(connected && row.has("id") && !"new".equals(focus));
        previous.setEnabled(connected && sessions.length() > 1);
        next.setEnabled(connected && sessions.length() > 1);
        type.setEnabled(!nativeActive && canTalk() && !sending);
        nativeTalk.setEnabled(nativeActive || !sending);
        updateText(nativeTalk, nativeActive ? "结束对话" : bridge == null ? "配对 Mac" : "跟爱可说话");
        updateText(cameraToggle, cameraPanel.getVisibility() == View.VISIBLE ? "镜头已开" : "镜头");
        String currentTurn = turn.optString("text");
        String content = row.optString("content");
        boolean latestTurn = turn.optLong("updatedAt") >= row.optLong("updatedAt") && !currentTurn.isEmpty();
        String output = busy(ownState) || latestTurn || (content.isEmpty() && !busy(state)) ? currentTurn : content;
        if (nativeActive) output = nativeReply;
        updateText(latest, output);
        latest.setVisibility(output.isEmpty() ? View.GONE : View.VISIBLE);
        String line = draft != null ? "草稿 · " + draft : sending || busy(ownState) ? transcript : "";
        if (nativeActive) line = nativeHeard.isEmpty() ? "" : "你 · " + nativeHeard;
        if (!note.isEmpty()) line = note + (line.isEmpty() ? "" : "\n" + line);
        if (line.length() > 132) line = line.substring(0, 128) + "…";
        updateText(heard, line);
        heard.setVisibility(line.isEmpty() ? View.GONE : View.VISIBLE);
        updateText(bubbleTitle, nativeActive ? "爱可 · Codex" : row.optString("title", agentName(agent)));
        DockPetView.Pose mood = "waiting_user".equals(state) ? DockPetView.Pose.WAIT
                : "speaking".equals(state) ? DockPetView.Pose.REVIEW
                : sending || busy(state) || busy(ownState) ? DockPetView.Pose.WORK
                : "error".equals(state) || "failed".equals(ownState) ? DockPetView.Pose.FAILED : DockPetView.Pose.IDLE;
        if (voiceFailed) mood = DockPetView.Pose.FAILED;
        else if (greetingPlaying) mood = DockPetView.Pose.GREET;
        else if (nativeActive) mood = voicePose();
        pet.showPose(mood);
        long updatedAt = row.optLong("updatedAt");
        boolean completed = "reply_complete".equals(state) || "done".equals(state);
        boolean newPreview = updatedAt > watchedUpdate && !content.isEmpty() && !content.equals(watchedPreview);
        if (connected && !focus.isEmpty() && focus.equals(watchedSession) && completed
                && (busy(watchedState) || newPreview)) {
            bubbleUntil = SystemClock.uptimeMillis() + 9000;
        }
        boolean live = nativeActive || greetingPlaying || sending || (connected && (busy(state) || busy(ownState)))
                || bubbleUntil > SystemClock.uptimeMillis() || draft != null || !note.isEmpty();
        bubble.setVisibility(live ? View.VISIBLE : View.GONE);
        watchedSession = focus;
        watchedState = state;
        watchedUpdate = updatedAt;
        watchedPreview = content;
    }

    private String voicePhase() {
        if (!microphoneOpen) {
            if (bridgeReady) return "正在打开麦克风…";
            if ("codex".equals(nativePhase)) return "正在加载 Codex…";
            if ("audio".equals(nativePhase)) return "正在接通 Codex 原声…";
            return "正在连接 Mac…";
        }
        if (visionPending) return "正在看此刻的画面";
        if (speechLevel > 0) return "爱可正在回答";
        if (heardInput) return "听到声音，正在识别";
        if ("hearing".equals(nativePhase)) return "正在听你说";
        if ("thinking".equals(nativePhase) || "speaking".equals(nativePhase)) return "Codex 正在想…";
        return "可以说话 · 爱可在听";
    }

    private DockPetView.Pose voicePose() {
        if (!microphoneOpen) return DockPetView.Pose.CONNECT;
        if (visionPending) return cameraFront ? DockPetView.Pose.LOOK_FRONT : DockPetView.Pose.LOOK_REAR;
        if (speechLevel > 0) return DockPetView.Pose.SPEAK;
        if ("thinking".equals(nativePhase) || "speaking".equals(nativePhase)) return DockPetView.Pose.THINK;
        return DockPetView.Pose.WAIT;
    }

    private void moveSession(int direction) {
        if (sessions.length() < 2) return;
        int current = 0;
        while (current < sessions.length() && !focus.equals(sessions.optJSONObject(current).optString("id"))) current++;
        int selected = (current + direction + sessions.length()) % sessions.length();
        selectSession(sessions.optJSONObject(selected).optString("id"));
    }

    private void selectSession(String id) {
        stopConversation();
        pinned = id;
        waitingTurn = "";
        bubbleUntil = 0;
        transcript = "";
        updateFocus();
        render();
        refresh();
    }

    private void chooseSession() {
        stopConversation();
        final Dialog current = screen;
        final AiBridge selected = bridge;
        final String selectedAgent = agent;
        feedWorker.execute(() -> {
            JSONObject result = fetch(selected, "/dock/sessions?agent=" + Uri.encode(selectedAgent), 6000);
            main.post(() -> {
                if (screen != current || !agent.equals(selectedAgent)) return;
                JSONArray loaded = result.optJSONArray("sessions");
                showSessionChoices(loaded == null ? sessions : loaded, "codex".equals(selectedAgent));
            });
        });
    }

    private void showSessionChoices(JSONArray choices, boolean canCreate) {
        int extras = canCreate ? 2 : 1;
        String[] labels = new String[choices.length() + extras];
        if (canCreate) labels[0] = "＋ 新增会话";
        labels[extras - 1] = "自动跟随最新活跃会话";
        for (int i = 0; i < choices.length(); i++) {
            JSONObject row = choices.optJSONObject(i);
            labels[i + extras] = row.optString("title") + " · " + phaseName(row.optString("state"));
        }
        new AlertDialog.Builder(activity).setTitle("选择会话").setItems(labels, (dialog, choice) -> {
            if (choice == extras - 1) selectSession("");
            else if (choice < extras) selectSession("new");
            else selectSession(choices.optJSONObject(choice - extras).optString("id"));
            if ("new".equals(pinned)) {
                note = "喊「爱可爱可」或打字就能开启新会话。";
                render();
            }
        }).setNegativeButton("关闭", null).show();
    }

    private void showMessages() {
        if (focus.isEmpty() || "new".equals(focus)) return;
        if (!"codex".equals(agent)) {
            showMessage(agentName(agent), latest.getText().toString(), null);
            return;
        }
        loadMessages(focus, focusedSession().optString("title", "Codex 消息"), "");
    }

    private void loadMessages(String session, String sessionTitle, String before) {
        final Dialog current = screen;
        final AiBridge selected = bridge;
        final String target = "/dock/history?sessionId=" + Uri.encode(session) + "&before=" + Uri.encode(before);
        feedWorker.execute(() -> {
            JSONObject result = fetch(selected, target, 7000);
            main.post(() -> {
                if (screen != current) return;
                JSONArray entries = result.optJSONArray("messages");
                String older = result.isNull("before") ? "" : result.optString("before", "");
                if (entries == null) {
                    showMessage(sessionTitle, result.optString("error", "暂时读不到历史。"), null);
                    return;
                }
                showMessageList(session, sessionTitle, before, older, entries);
            });
        });
    }

    private void showMessageList(String session, String sessionTitle, String before, String older, JSONArray entries) {
        AlertDialog.Builder sheet = new AlertDialog.Builder(activity).setTitle(sessionTitle)
                .setNegativeButton("关闭", null);
        if (!older.isEmpty()) sheet.setNeutralButton("更早消息", (dialog, button) -> loadMessages(session, sessionTitle, older));
        if (!before.isEmpty()) sheet.setPositiveButton("回到最新", (dialog, button) -> loadMessages(session, sessionTitle, ""));
        if (entries.length() == 0) {
            sheet.setMessage("这一页没有文字消息").show();
            return;
        }
        String[] previews = new String[entries.length()];
        for (int i = 0; i < entries.length(); i++) {
            JSONObject entry = entries.optJSONObject(i);
            String text = entry.optString("text").replaceAll("\\s+", " ").trim();
            previews[i] = speakerName(entry) + " · " + (text.length() <= 65 ? text : text.substring(0, 65) + "…");
        }
        sheet.setItems(previews, (dialog, choice) -> {
            JSONObject entry = entries.optJSONObject(choice);
            showMessage(speakerName(entry), entry.optString("text"),
                    () -> showMessageList(session, sessionTitle, before, older, entries));
        }).show();
    }

    private static String speakerName(JSONObject entry) {
        return "user".equals(entry.optString("role")) ? "你" : "Codex";
    }

    private void showMessage(String author, String text, Runnable back) {
        TextView body = label(text, 16, FOREGROUND);
        body.setTextIsSelectable(true);
        body.setPadding(dp(18), dp(10), dp(18), dp(10));
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(body);
        AlertDialog.Builder detail = new AlertDialog.Builder(activity).setTitle(author).setView(scroll)
                .setPositiveButton("关闭", null);
        if (back != null) detail.setNegativeButton("返回消息", (dialog, button) -> back.run());
        detail.show();
    }

    private void chooseAgent() {
        String[] choices = {"切换到小眼睛", "跟随其他助手", "配对 Mac"};
        new AlertDialog.Builder(activity).setTitle("助手").setItems(choices, (dialog, index) -> {
            if (index == 0) activity.showRobotFace();
            else if (index == 1) chooseFollowAgent();
            else activity.showDockPairing();
        }).setNegativeButton("关闭", null).show();
    }

    private void chooseFollowAgent() {
        if (bridge == null) {
            activity.showDockPairing();
            return;
        }
        stopConversation();
        final Dialog current = screen;
        final AiBridge selected = bridge;
        feedWorker.execute(() -> {
            JSONObject result = fetch(selected, "/dock/agents", 4500);
            main.post(() -> {
                if (screen != current) return;
                JSONArray available = result.optJSONArray("agents");
                if (available == null || available.length() == 0) {
                    note = result.optString("error", "哈基米还没有可跟随的助手。");
                    render();
                    return;
                }
                String[] names = new String[available.length()];
                for (int i = 0; i < names.length; i++) names[i] = agentName(available.optString(i));
                new AlertDialog.Builder(activity).setTitle("跟随哪个助手").setItems(names, (dialog, choice) -> {
                    agent = available.optString(choice);
                    pinned = "";
                    focus = "";
                    waitingTurn = "";
                    transcript = "";
                    note = "";
                    sessions = new JSONArray();
                    turns = new JSONObject();
                    connected = false;
                    render();
                    refresh();
                }).setNegativeButton("关闭", null).show();
            });
        });
    }

    private void showWakeSettings() {
        boolean enabled = preferences.getBoolean("dock-wake", true);
        boolean trained = voice.templates.knows(VoiceTemplates.WAKE_KEY);
        String[] choices = {enabled && trained ? "关闭桌搭唤醒" : "开启桌搭唤醒", "重新录制「爱可爱可」"};
        new AlertDialog.Builder(activity).setTitle("桌搭唤醒").setItems(choices, (dialog, choice) -> {
            if (choice == 1 || !trained) {
                preferences.edit().putBoolean("dock-wake", true).apply();
                screen.dismiss();
                main.postDelayed(activity::trainDockWake, 250);
                return;
            }
            preferences.edit().putBoolean("dock-wake", !enabled).apply();
            if (enabled) stopWake();
            else scheduleWake();
            note = enabled ? "桌搭唤醒已关闭" : "桌搭正在等「爱可爱可」";
            render();
        }).setNegativeButton("关闭", null).show();
    }

    private boolean canWake() {
        return screen != null && screen.isShowing() && nativeVoice == null && !sending
                && !greetingPlaying && activity.hasPermission(Manifest.permission.RECORD_AUDIO)
                && preferences.getBoolean("dock-wake", true) && voice.templates.knows(VoiceTemplates.WAKE_KEY);
    }

    private void scheduleWake() {
        main.removeCallbacks(watchWake);
        if (!wakeListening && canWake()) main.postDelayed(watchWake, 450);
    }

    private void startWake() {
        if (!canWake() || wakeListening) return;
        wakeListening = true;
        voice.watchWake(false, new OfflineVoice.WakeListener() {
            @Override public void onReady() { }
            @Override public void onUnmatched() { }
            @Override public void onWake() { onWakeRecognized(); }
            @Override public void onUnavailable() {
                wakeListening = false;
                if (canWake()) main.postDelayed(watchWake, 2000);
            }
        });
    }

    private void onWakeRecognized() {
        wakeListening = false;
        if (canWake()) startNativeVoice(true);
    }

    private void stopWake() {
        main.removeCallbacks(watchWake);
        if (!wakeListening) return;
        wakeListening = false;
        voice.cancel();
    }

    private void toggleNativeVoice() {
        if (nativeVoice == null) startNativeVoice();
        else stopConversation();
    }

    private void startNativeVoice() {
        if (bridge == null) {
            activity.showDockPairing();
            return;
        }
        activity.withPermissions(() -> {
            activity.openCodex();
            startNativeVoice(false);
        }, Manifest.permission.RECORD_AUDIO);
    }

    private void startNativeVoice(boolean hotword) {
        if (screen == null || nativeVoice != null || sending) return;
        stopWake();
        voiceFailed = false;
        nativePhase = "";
        bridgeReady = microphoneOpen = false;
        note = hotword ? "你好，我在。" : "";
        if (hotword) playGreeting();
        if (bridge == null) {
            note = "听到你了。点「配对 Mac」后就能跟 Codex 说话。";
            render();
            if (!greetingPlaying) scheduleWake();
            return;
        }
        if (!"codex".equals(agent)) {
            agent = "codex";
            pinned = focus = "";
            sessions = new JSONArray();
            turns = new JSONObject();
            refresh();
        }
        String requested = pinned.matches("[a-f0-9-]{36}") ? pinned : "";
        nativeVoice = new DockLiveVoice(activity, bridge, main, this);
        nativeVoice.start(requested);
        render();
    }

    private void prepareGreeting() {
        try {
            wakeGreeting = MediaPlayer.create(activity, R.raw.codex_wake);
            if (wakeGreeting == null) return;
            wakeGreeting.setOnCompletionListener(player -> finishGreeting());
            wakeGreeting.setOnErrorListener((player, what, extra) -> {
                releaseGreeting();
                finishGreeting();
                return true;
            });
        } catch (RuntimeException ignored) {
            releaseGreeting();
        }
    }

    private void playGreeting() {
        pet.play(DockPetView.Pose.GREET);
        if (wakeGreeting != null) {
            try {
                wakeGreeting.seekTo(0);
                wakeGreeting.start();
                greetingPlaying = true;
                return;
            } catch (RuntimeException ignored) {
                releaseGreeting();
            }
        }
        activity.dockWakeFallbackTone();
    }

    private void finishGreeting() {
        greetingPlaying = false;
        if (screen == null) return;
        enableNativeMicrophone();
        render();
        scheduleWake();
    }

    private void releaseGreeting() {
        if (wakeGreeting != null) wakeGreeting.release();
        wakeGreeting = null;
        greetingPlaying = false;
    }

    private void enableNativeMicrophone() {
        if (nativeVoice == null || !bridgeReady || greetingPlaying || screen == null) return;
        screen.setVolumeControlStream(AudioManager.STREAM_VOICE_CALL);
        nativeVoice.enableMicrophone();
    }

    private void resetVoiceTimeout() {
        main.removeCallbacks(voiceIdle);
        main.postDelayed(voiceIdle, VOICE_IDLE_MS);
    }

    private void endIdleVoice() {
        if (nativeVoice == null) return;
        if (cameraReady || visionPending || speechLevel > 0 || "speaking".equals(nativePhase)) {
            resetVoiceTimeout();
            return;
        }
        stopConversation();
    }

    private void chooseCamera() {
        String[] choices = {"实时前摄 · 看我", "实时后摄 · 看另一侧", "关闭镜头"};
        new AlertDialog.Builder(activity).setTitle("桌搭镜头")
                .setItems(choices, (dialog, index) -> {
                    if (index == 2) closeCamera();
                    else openCamera(index == 0);
                    render();
                }).setNegativeButton("取消", null).show();
    }

    private void openCamera(boolean front) {
        activity.withPermissions(() -> {
            if (screen == null || !screen.isShowing()) return;
            clearLiveFrames();
            cameraFront = front;
            cameraReady = false;
            cameraPanel.setVisibility(View.VISIBLE);
            updateText(cameraStatus, front ? "正在打开前摄" : "正在打开后摄");
            camera.open(front);
            render();
        }, Manifest.permission.CAMERA);
    }

    private void closeCamera() {
        cameraReady = false;
        clearLiveFrames();
        if (camera != null) camera.close();
        if (cameraPanel != null) cameraPanel.setVisibility(View.GONE);
    }

    private void clearLiveFrames() {
        queuedLook = "";
        visionPending = false;
        visionAnswered = false;
        visualReplyAt = 0;
        main.removeCallbacks(visionTimeout);
        main.removeCallbacks(liveFrameTick);
        main.removeCallbacks(frameTimeout);
        frameInFlight = false;
        frameAttempt++;
        int revision = ++cameraRevision;
        if (nativeVoice != null) {
            nativeVoice.releaseVisionSpeech();
            nativeVoice.closeCamera(revision);
        }
        // The next start uses a higher number than the closing marker.
        cameraRevision++;
        if (sceneCaption != null) sceneCaption.setVisibility(View.GONE);
    }

    private void updateCameraStatus() {
        updateText(cameraStatus, (cameraFront ? "前摄" : "后摄") + (microphoneOpen ? " · 实时" : " · 预览"));
    }

    private void scheduleLiveFrame(long delay) {
        main.removeCallbacks(liveFrameTick);
        if (cameraReady && microphoneOpen && nativeVoice != null) {
            main.postDelayed(liveFrameTick, delay);
        }
    }

    private void recoverLiveFrame() {
        frameInFlight = false;
        frameAttempt++;
        scheduleLiveFrame(600);
    }

    private void sampleLiveFrame() {
        if (!cameraReady || !microphoneOpen || nativeVoice == null || frameInFlight) return;
        frameInFlight = true;
        final int attempt = ++frameAttempt;
        final int revision = cameraRevision;
        final DockLiveVoice source = nativeVoice;
        main.postDelayed(frameTimeout, 2200);
        camera.liveFrame(jpeg -> {
            if (nativeVoice != source || attempt != frameAttempt || revision != cameraRevision) return;
            main.removeCallbacks(frameTimeout);
            frameInFlight = false;
            if (jpeg != null && jpeg.length <= 250 * 1024) {
                source.streamFrame(revision, jpeg);
                if (visionPending && !queuedLook.isEmpty()) {
                    String question = queuedLook;
                    queuedLook = "";
                    main.removeCallbacks(visionTimeout);
                    source.look(revision, question.length() > 400 ? question.substring(0, 400) : question, jpeg);
                    main.postDelayed(visionTimeout, 50000);
                }
            }
            scheduleLiveFrame(1000);
        });
    }

    private void lookNow() {
        String question = "请看一下镜头现在的画面，简短说出最明显的东西。";
        if (nativeVoice == null) {
            queuedLook = question;
            startNativeVoice();
        } else look(question);
    }

    private void look(String question) {
        if (visionPending || nativeVoice == null) return;
        if (!cameraReady) {
            if (cameraPanel.getVisibility() == View.VISIBLE) queuedLook = question;
            else note = "要看眼前画面，请先打开桌搭「镜头」。";
            render();
            return;
        }
        if (!microphoneOpen) {
            queuedLook = question;
            return;
        }
        visionPending = true;
        visionAnswered = false;
        nativeReply = "";
        note = "";
        queuedLook = question;
        nativeVoice.holdSpeechForVision(cameraRevision);
        main.postDelayed(visionTimeout, 4000);
        scheduleLiveFrame(0);
        render();
    }

    private void lookTimedOut() {
        visionPending = false;
        queuedLook = "";
        if (nativeVoice != null) nativeVoice.releaseVisionSpeech();
        note = "这次没有读到画面，请再说一次「看一眼」。";
        render();
    }

    private void checkQueuedLook() {
        if (!queuedLook.isEmpty() && cameraReady && nativeVoice != null && microphoneOpen) {
            String question = queuedLook;
            queuedLook = "";
            look(question);
        }
    }

    private void handleVisualSpeech(String text) {
        String command = text.replaceAll("[\\s，,。！!？?、：:]", "");
        if (command.matches("(爱可)?(不聊了|结束对话|结束语音)(吧)?")) {
            stopConversation();
        } else if (command.matches("(请|帮我)?(关掉|关闭)(镜头|摄像头|相机|前摄|后摄)(吧)?")) {
            closeCamera();
        } else if (command.matches("(请|帮我)?(打开|开启|切到|切换到)(前摄|前置|前置摄像头|镜头|摄像头|相机)(吧)?")) {
            openCamera(true);
        } else if (command.matches("(请|帮我)?(打开|开启|切到|切换到)(后摄|后置|后置摄像头)(吧)?")) {
            openCamera(false);
        } else if (VISION_QUESTION.matcher(command).find() || (cameraReady && visualReplyAt != 0
                && SystemClock.uptimeMillis() - visualReplyAt < 25000 && VISION_FOLLOW_UP.matcher(command).matches())) {
            look(text);
        }
    }

    @Override public void onEvent(DockLiveVoice source, JSONObject event) {
        if (source != nativeVoice || screen == null) return;
        switch (event.optString("kind")) {
            case "ready":
                bridgeReady = true;
                enableNativeMicrophone();
                String thread = event.optString("threadId");
                if (!thread.isEmpty()) {
                    pinned = thread;
                    updateFocus();
                    refresh();
                }
                break;
            case "startup":
                if (!bridgeReady) nativePhase = event.optString("value");
                break;
            case "phase":
                if (microphoneOpen) nativePhase = event.optString("value");
                break;
            case "transcript":
                resetVoiceTimeout();
                if ("user".equals(event.optString("role"))) {
                    nativeHeard = event.optString("text");
                    if (microphoneOpen) nativePhase = event.optBoolean("final") ? "thinking" : "hearing";
                    if (!visionPending) nativeReply = "";
                    if (event.optBoolean("final")) {
                        clearInputMeter();
                        note = "";
                        visionAnswered = false;
                        handleVisualSpeech(nativeHeard);
                    }
                } else if ("assistant".equals(event.optString("role")) && !visionPending && !visionAnswered) {
                    nativeReply = event.optString("text");
                }
                break;
            case "vision":
                if (event.optInt("revision", cameraRevision) != cameraRevision) break;
                resetVoiceTimeout();
                String visualState = event.optString("state");
                if (!"speaking".equals(visualState)) {
                    main.removeCallbacks(visionTimeout);
                    visionPending = false;
                }
                if ("error".equals(visualState)) note = event.optString("text");
                else {
                    visionAnswered = true;
                    nativeReply = event.optString("text");
                    if ("complete".equals(visualState)) {
                        visualReplyAt = SystemClock.uptimeMillis();
                        pet.play(DockPetView.Pose.NOD);
                    }
                }
                break;
            case "scene":
                if (cameraReady && cameraRevision == event.optInt("revision", -1)) {
                    String observed = event.optString("text");
                    updateText(sceneCaption, observed);
                    sceneCaption.setVisibility(observed.isEmpty() ? View.GONE : View.VISIBLE);
                }
                break;
            default: break;
        }
        render();
    }

    @Override public void onMicrophoneReady(DockLiveVoice source) {
        if (source != nativeVoice || screen == null) return;
        microphoneOpen = true;
        nativePhase = "listening";
        note = "";
        resetVoiceTimeout();
        activity.dockReadyTone();
        checkQueuedLook();
        if (cameraReady) updateCameraStatus();
        scheduleLiveFrame(0);
        render();
    }

    @Override public void onVoiceLevel(DockLiveVoice source, int level) {
        if (source != nativeVoice || screen == null || level == 0) return;
        main.removeCallbacks(quietFox);
        updateSpeechLevel(level);
        main.postDelayed(quietFox, 1100);
    }

    private void updateSpeechLevel(int level) {
        int previous = speechLevel;
        speechLevel = level;
        if (screen == null) return;
        if ((previous == 0) != (level == 0)) render();
    }

    @Override public void onInputSound(DockLiveVoice source) {
        if (source != nativeVoice || !microphoneOpen || speechLevel > 0
                || !"listening".equals(nativePhase) && !"hearing".equals(nativePhase)) return;
        main.removeCallbacks(quietInput);
        main.postDelayed(quietInput, 2100);
        if (!heardInput) {
            heardInput = true;
            note = "";
            render();
        }
    }

    private void finishInputMeter() {
        if (heardInput && ("listening".equals(nativePhase) || "hearing".equals(nativePhase))) {
            nativePhase = "listening";
            note = "听到声音，暂时没有识别出文字。";
        }
        heardInput = false;
        render();
    }

    private void clearInputMeter() {
        main.removeCallbacks(quietInput);
        heardInput = false;
    }

    @Override public void onClosed(DockLiveVoice source, String reason) {
        if (source != nativeVoice || screen == null) return;
        endConversation(false);
        voiceFailed = !reason.isEmpty();
        note = reason;
        render();
    }

    private void stopConversation() {
        endConversation(true);
    }

    private void endConversation(boolean stopGreeting) {
        main.removeCallbacks(voiceIdle);
        main.removeCallbacks(quietFox);
        if (stopGreeting && greetingPlaying) {
            try { wakeGreeting.pause(); } catch (RuntimeException ignored) { }
            greetingPlaying = false;
        }
        if (nativeVoice != null) {
            DockLiveVoice old = nativeVoice;
            nativeVoice = null;
            old.close();
            nativePhase = nativeHeard = nativeReply = "";
            closeCamera();
            if (screen != null) screen.setVolumeControlStream(AudioManager.STREAM_MUSIC);
        }
        microphoneOpen = bridgeReady = voiceFailed = false;
        clearInputMeter();
        updateSpeechLevel(0);
        voiceGeneration++;
        sending = false;
        waitingTurn = "";
        note = "";
        render();
        scheduleWake();
    }

    private boolean current(int generation) { return screen != null && voiceGeneration == generation; }

    private void typePrompt() {
        stopConversation();
        final String session = focus;
        EditText field = new EditText(activity);
        field.setHint("发送到这条 Codex 会话");
        String draft = drafts.get(session);
        if (draft != null) field.setText(draft);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(4000)});
        new AlertDialog.Builder(activity).setTitle(focusedSession().optString("title"))
                .setView(field).setPositiveButton("发送", (dialog, button) -> {
                    String text = field.getText().toString().trim();
                    if (!text.isEmpty()) {
                        pinned = session;
                        transcript = text;
                        submit(session, text, voiceGeneration);
                    }
                }).setNegativeButton("取消", null).show();
    }

    private void submit(String session, String text, int generation) {
        sending = true;
        note = "";
        render();
        final AiBridge selected = bridge;
        voiceWorker.execute(() -> {
            if (voiceGeneration != generation) return;
            JSONObject result;
            try {
                byte[] data = new JSONObject().put("sessionId", session).put("text", text).toString().getBytes(UTF8);
                result = request(selected, "/dock/send", data, "application/json", 9000);
            } catch (IOException | JSONException error) {
                result = failure("提交结果未确认，请先查看 Mac 上的会话。");
            }
            final JSONObject receipt = result;
            main.post(() -> {
                if (!current(generation)) return;
                sending = false;
                if (receipt.has("error")) {
                    if (receipt.optBoolean("busy")) drafts.put(session, text);
                    stopConversation();
                    note = receipt.optString("error");
                } else {
                    drafts.remove(session);
                    waitingTurn = receipt.optString("id");
                    submittedPrompts.put(waitingTurn, text);
                    note = "已交给当前会话";
                }
                render();
                scheduleWake();
                refresh();
            });
        });
    }

    private void finishReply() {
        if (waitingTurn.isEmpty()) return;
        JSONObject turn = focusedTurn();
        if (!waitingTurn.equals(turn.optString("id"))) return;
        if ("failed".equals(turn.optString("state"))) {
            waitingTurn = "";
            stopConversation();
            note = turn.optString("text");
        } else if ("completed".equals(turn.optString("state"))) {
            waitingTurn = "";
            String resolved = turn.optString("sessionId");
            if ("new".equals(focus) && !resolved.isEmpty()) {
                pinned = resolved;
                updateFocus();
            }
            bubbleUntil = SystemClock.uptimeMillis() + 9000;
            note = "";
        }
    }

    private static JSONObject fetch(AiBridge bridge, String path, int timeout) {
        try {
            return request(bridge, path, null, null, timeout);
        } catch (IOException | JSONException error) {
            return failure("Mac mini 桥接未响应");
        }
    }

    private static JSONObject failure(String message) {
        JSONObject value = new JSONObject();
        try { value.put("error", message); } catch (JSONException ignored) { }
        return value;
    }

    private static JSONObject request(AiBridge bridge, String path, byte[] data, String kind, int timeout)
            throws IOException, JSONException {
        HttpURLConnection call = (HttpURLConnection) new URL(bridge.address + path).openConnection();
        try {
            call.setConnectTimeout(3500);
            call.setReadTimeout(timeout);
            call.setInstanceFollowRedirects(false);
            call.setRequestProperty("Authorization", "Bearer " + bridge.token);
            if (data != null) {
                call.setRequestMethod("POST");
                call.setRequestProperty("Content-Type", kind);
                call.setDoOutput(true);
                call.setFixedLengthStreamingMode(data.length);
                try (OutputStream output = call.getOutputStream()) { output.write(data); }
            }
            int code = call.getResponseCode();
            try (InputStream input = code >= 400 ? call.getErrorStream() : call.getInputStream();
                 ByteArrayOutputStream result = new ByteArrayOutputStream()) {
                if (input == null) throw new IOException("No dock reply");
                byte[] chunk = new byte[4096];
                int count;
                while ((count = input.read(chunk)) != -1) {
                    if (result.size() + count > 512 * 1024) throw new IOException("Dock reply too large");
                    result.write(chunk, 0, count);
                }
                return new JSONObject(new String(result.toByteArray(), UTF8));
            }
        } finally {
            call.disconnect();
        }
    }
}
