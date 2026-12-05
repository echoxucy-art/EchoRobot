package com.aikeminit.robot;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.AssetFileDescriptor;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.media.AudioManager;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.MediaPlayer;
import android.media.ToneGenerator;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;
import android.text.InputType;
import android.view.Gravity;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.io.IOException;
import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Random;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

public final class MiniT extends Activity implements SensorEventListener, RobotCamera.Listener {
    private enum Mode { FACE, VOICE, FRONT, REAR, GAME }
    private static final int PERMISSION_REQUEST = 17;
    private static final int AMBER = 0xffffc15f;
    private static final String COMMANDS = "你好 · 笑一个 · 拍张照 · 打开后摄 · 晚安 · 醒一醒 · 玩游戏";
    private static final int FOLLOW_UP_WINDOW = 60000;
    private static final int CONTROLS_TIMEOUT = 7000;
    static final long MIN_COVER_MILLIS = 65;
    static final long LONG_COVER_MILLIS = 1400;
    static final long DOUBLE_COVER_MILLIS = 1250;
    private final Handler main = new Handler();
    private final Random random = new Random();
    private final float[] gravity = new float[3];
    private final float[] zero = new float[3];
    private final Runnable idle = this::drawRestingFace;
    private final Runnable blink = this::blink;
    private final Runnable hideControls = this::hideControls;
    private final Runnable updateLight = this::updateLight;
    private final Runnable triggerTilt = this::triggerTilt;
    private final Runnable gameSignal = this::gameSignal;
    private final Runnable cameraTick = this::cameraTick;
    private final Runnable stopEcho = this::stopEcho;
    private final Runnable monitorWake = this::monitorWake;
    private final Runnable wakeToCommand = this::beginDialogue;
    private final Runnable followUp = () -> {
        if (inDialogue()) startVoice();
        else scheduleWake();
    };
    private Mode mode = Mode.FACE;
    private FaceView face;
    private View touchArea;
    private FrameLayout root;
    private TextureView texture;
    private TextView caption;
    private ProgressBar voiceMeter;
    private View wakeLight;
    private LinearLayout actions;
    private TextView codexBadge;
    private SensorManager sensors;
    private Sensor proximity;
    private Sensor light;
    private Sensor accelerometer;
    private OfflineVoice voice;
    private RobotCamera camera;
    private SharedPreferences options;
    private MediaPlayer speaker;
    private File replyAudio;
    private AudioTrack echoTrack;
    private ToneGenerator tones;
    private Runnable permissionAction;
    private boolean active;
    private boolean wakeEnabled;
    private boolean monitoringWake;
    private boolean listening;
    private boolean wakePractice;
    private int wakePracticeCount;
    private int wakeFailures;
    private long conversationUntil;
    private long captionPinnedUntil;
    private final ArrayList<AiBridge.Reply> dialogue = new ArrayList<>();
    private AiBridge bridge;
    private DockScreen dockScreen;
    private boolean dockHome = true;
    private boolean muted;
    private boolean gestures;
    private boolean autoDim;
    private boolean dark;
    private boolean lightChangePending;
    private boolean asleep;
    private boolean proxStateKnown;
    private boolean near;
    private float proximityReading;
    private int proximityTransitions;
    private int diagnosticsStartedAt;
    private TextView diagnostics;
    private boolean diagnosticRecording;
    private ProgressBar diagnosticMeter;
    private TextView diagnosticAudio;
    private boolean tiltWasUp;
    private boolean tiltPending;
    private long handSince;
    private long lastCover;
    private long calibrateAfter;
    private long gameStart;
    private boolean gameRound;
    private float lux = Float.NaN;
    private float angle;
    private boolean calibrated;
    private boolean cameraReady;
    private boolean autoShot;
    private boolean cameraBusy;
    private int count;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        options = getSharedPreferences("mini-t", MODE_PRIVATE);
        muted = options.getBoolean("muted", false);
        gestures = options.getBoolean("hand", true);
        autoDim = options.getBoolean("autoDim", true);
        wakeEnabled = options.getBoolean("wake-enabled", false);
        if (options.getBoolean("ai-enabled", false)) {
            try { bridge = AiBridge.validated(options.getString("ai-address", ""), options.getString("ai-token", "")); }
            catch (IOException ignored) { }
        }
        voice = new OfflineVoice(this, main);
        sensors = (SensorManager) getSystemService(SENSOR_SERVICE);
        proximity = sensors.getDefaultSensor(Sensor.TYPE_PROXIMITY);
        light = sensors.getDefaultSensor(Sensor.TYPE_LIGHT);
        accelerometer = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        texture = new TextureView(this);
        texture.setVisibility(View.INVISIBLE);
        root.addView(texture, new FrameLayout.LayoutParams(-1, -1));
        face = new FaceView(this);
        root.addView(face, new FrameLayout.LayoutParams(-1, -1));
        touchArea = createTouchArea();
        root.addView(touchArea, new FrameLayout.LayoutParams(-1, -1));

        caption = label(15, 0xfff7eee0);
        caption.setGravity(Gravity.CENTER);
        caption.setPadding(dp(14), dp(7), dp(14), dp(7));
        caption.setBackground(pill(0xe5181c1d, 0xff3b4546));
        FrameLayout.LayoutParams heading = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        heading.setMargins(dp(12), dp(12), dp(12), 0);
        root.addView(caption, heading);

        voiceMeter = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        voiceMeter.setMax(100);
        voiceMeter.setVisibility(View.GONE);
        FrameLayout.LayoutParams meterPosition = new FrameLayout.LayoutParams(dp(120), dp(7), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        meterPosition.topMargin = dp(57);
        root.addView(voiceMeter, meterPosition);

        wakeLight = new View(this);
        wakeLight.setContentDescription("爱可正在等待唤醒词");
        wakeLight.setBackground(pill(0xff9fc5ba, 0xff9fc5ba));
        wakeLight.setVisibility(View.GONE);
        FrameLayout.LayoutParams lightPosition = new FrameLayout.LayoutParams(dp(5), dp(5), Gravity.TOP | Gravity.RIGHT);
        lightPosition.setMargins(0, dp(15), dp(15), 0);
        root.addView(wakeLight, lightPosition);

        actions = new LinearLayout(this);
        actions.setGravity(Gravity.CENTER);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setPadding(dp(6), dp(4), dp(6), dp(4));
        actions.setBackground(pill(0xe21a1e1f, 0xff384344));
        FrameLayout.LayoutParams buttons = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        buttons.bottomMargin = dp(10);
        root.addView(actions, buttons);

        codexBadge = label(12, 0xffa6d4c7);
        codexBadge.setText("桌搭");
        codexBadge.setGravity(Gravity.CENTER);
        codexBadge.setMinHeight(dp(42));
        codexBadge.setPadding(dp(8), 0, dp(8), 0);
        codexBadge.setBackground(pill(0xe21a1e1f, 0xff384344));
        codexBadge.setOnClickListener(view -> openCodex());
        FrameLayout.LayoutParams codexPosition = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.LEFT);
        codexPosition.leftMargin = dp(10);
        codexPosition.bottomMargin = dp(12);
        root.addView(codexBadge, codexPosition);
        dockScreen = new DockScreen(this, voice);
        setContentView(root);
        camera = new RobotCamera(this, texture, this);
        enterFace(false);
        applyBrightness();
        immersive();
        handlePairIntent(getIntent());
    }

    private View createTouchArea() {
        View surface = new View(this);
        surface.setContentDescription("小履带的脸");
        surface.setOnClickListener(view -> onTap());
        surface.setOnLongClickListener(view -> {
            if (mode == Mode.FACE) startVoice();
            return true;
        });
        GestureDetector detector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent event) {
                if (mode == Mode.GAME) surface.performClick();
                return true;
            }
            @Override public boolean onSingleTapConfirmed(MotionEvent event) {
                if (mode != Mode.GAME) surface.performClick();
                return true;
            }
            @Override public boolean onDoubleTap(MotionEvent event) {
                if (mode == Mode.FACE) {
                    showControls();
                    react(FaceView.Mood.WINK, 0, "给你眨个眼", 870);
                    beep(ToneGenerator.TONE_PROP_ACK, 110);
                }
                return true;
            }
            @Override public void onLongPress(MotionEvent event) { surface.performLongClick(); }
        });
        surface.setOnTouchListener((view, event) -> detector.onTouchEvent(event));
        return surface;
    }

    @Override protected void onResume() {
        super.onResume();
        active = true;
        if (proximity != null) sensors.registerListener(this, proximity, SensorManager.SENSOR_DELAY_NORMAL);
        if (light != null) sensors.registerListener(this, light, SensorManager.SENSOR_DELAY_NORMAL);
        if (accelerometer != null) sensors.registerListener(this, accelerometer, SensorManager.SENSOR_DELAY_UI);
        if (!calibrated) calibrateAfter = SystemClock.uptimeMillis() + 700;
        scheduleBlink();
        immersive();
        if (dockHome) main.post(this::showDockHome);
        else scheduleWake();
    }

    @Override protected void onPause() {
        active = false;
        dockScreen.pause();
        resetDialogue();
        wakePractice = false;
        stopMonitoringWake();
        sensors.unregisterListener(this);
        main.removeCallbacksAndMessages(null);
        diagnosticRecording = false;
        lightChangePending = false;
        voice.cancel();
        stopSpeaker();
        stopEcho();
        if (tones != null) { tones.release(); tones = null; }
        enterFace(false);
        proxStateKnown = false;
        near = false;
        handSince = 0;
        tiltPending = false;
        lastCover = 0;
        super.onPause();
    }

    @Override protected void onDestroy() {
        dockScreen.destroy();
        voice.close();
        camera.destroy();
        super.onDestroy();
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) {
            immersive();
            scheduleWake();
        } else if (wakeLight != null) {
            stopMonitoringWake();
            main.removeCallbacks(followUp);
            if (listening) {
                finishCommand();
                setupActions();
            }
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (Intent.ACTION_MAIN.equals(intent.getAction())) openCodex();
        handlePairIntent(intent);
    }

    @Override public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        if (mode == Mode.FRONT || mode == Mode.REAR) enterFace(false);
        immersive();
    }

    @Override public void onBackPressed() {
        if (wakePractice) stopWakePractice();
        else if (listening || inDialogue()) stopSpeechByUser();
        else if (mode != Mode.FACE) enterFace(true);
        else if (!dockHome) openCodex();
        else super.onBackPressed();
    }

    private void immersive() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    private void enterFace(boolean controls) {
        stopMonitoringWake();
        finishCommand();
        voice.cancel();
        voiceMeter.setVisibility(View.GONE);
        caption.setBackground(pill(0xe5181c1d, 0xff3b4546));
        camera.close();
        cameraReady = false;
        cameraBusy = false;
        gameRound = false;
        main.removeCallbacks(cameraTick);
        main.removeCallbacks(gameSignal);
        texture.setVisibility(View.INVISIBLE);
        face.setCamera(false);
        mode = Mode.FACE;
        drawRestingFace();
        setupActions();
        if (controls) showControls();
        else hideControls();
        scheduleWake();
    }

    private void onTap() {
        showControls();
        if (listening || wakePractice) return;
        if (mode == Mode.GAME) { playRound(); return; }
        if (mode == Mode.REAR && cameraReady && !cameraBusy) showCaption("后摄取景");
        if (mode != Mode.FACE) return;
        if (asleep) {
            asleep = false;
            applyBrightness();
        }
        react(FaceView.Mood.HAPPY, 0, "", 1100);
        beep(ToneGenerator.TONE_PROP_BEEP, 75);
    }

    private void drawRestingFace() {
        if (mode != Mode.FACE || listening || wakePractice) return;
        main.removeCallbacks(idle);
        face.show(asleep || dark ? FaceView.Mood.SLEEP : FaceView.Mood.IDLE, 0);
        showCaption("");
        scheduleBlink();
    }

    private void react(FaceView.Mood mood, float gaze, String text, int duration) {
        main.removeCallbacks(idle);
        main.removeCallbacks(blink);
        face.show(mood, gaze);
        showCaption(text);
        if (duration > 0 && mode == Mode.FACE) main.postDelayed(idle, duration);
    }

    private void scheduleBlink() {
        main.removeCallbacks(blink);
        if (active && mode == Mode.FACE && !listening && !wakePractice && !dark && !asleep && handSince == 0) {
            main.postDelayed(blink, 3500 + random.nextInt(3300));
        }
    }

    private void blink() {
        if (mode == Mode.FACE && !listening && !wakePractice && handSince == 0 && !asleep && !dark) {
            react(FaceView.Mood.BLINK, 0, "", 175);
        }
    }

    private void showControls() {
        actions.setVisibility(View.VISIBLE);
        codexBadge.setVisibility(mode == Mode.FACE ? View.VISIBLE : View.INVISIBLE);
        if (monitoringWake) wakeLight.setVisibility(View.VISIBLE);
        main.removeCallbacks(hideControls);
        main.postDelayed(hideControls, CONTROLS_TIMEOUT);
    }

    private void hideControls() {
        main.removeCallbacks(hideControls);
        actions.setVisibility(View.INVISIBLE);
        codexBadge.setVisibility(View.INVISIBLE);
        wakeLight.setVisibility(View.GONE);
        if ((mode == Mode.FRONT || mode == Mode.REAR) && !cameraBusy && !listening && speaker == null) {
            showCaption("");
        }
    }

    private void setupActions() {
        actions.removeAllViews();
        if (wakePractice) {
            action("结束测试", false, this::stopWakePractice);
        } else if (listening) {
            action(inDialogue() ? "结束对话" : "停止听", false, this::stopSpeechByUser);
            if (mode != Mode.FACE) action("返回脸部", false, () -> enterFace(true));
        } else if (mode == Mode.FACE) {
            action("说话", true, this::startVoice);
            action("合影", false, () -> openCamera(true, false));
            action("后摄", false, () -> openCamera(false, false));
            action("更多", false, this::openMenu);
        } else {
            action("返回脸部", false, () -> enterFace(true));
            if (mode == Mode.FRONT || mode == Mode.REAR) {
                action(cameraBusy ? "拍摄中" : mode == Mode.FRONT ? "倒数拍照" : "拍照", true, this::capture);
                actions.getChildAt(1).setEnabled(cameraReady && !cameraBusy);
                action("说话", false, this::startVoice);
            }
        }
        if (!listening && !wakePractice && mode != Mode.VOICE && inDialogue()) {
            action("结束对话", false, this::stopSpeechByUser);
        }
    }

    private void action(String text, boolean primary, Runnable onClick) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setText(text);
        button.setTextSize(14);
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        button.setTextColor(primary ? AMBER : 0xfff5ecdf);
        button.setMinimumWidth(0);
        button.setMinWidth(0);
        button.setMinimumHeight(dp(43));
        button.setMinHeight(dp(43));
        button.setPadding(dp(12), 0, dp(12), 0);
        StateListDrawable background = new StateListDrawable();
        int border = primary ? 0xff715331 : 0xff3b4546;
        background.addState(new int[]{android.R.attr.state_pressed}, pill(primary ? 0xff5d4529 : 0xff394445, border));
        background.addState(new int[0], pill(primary ? 0xff3a2d1c : 0xff252b2c, border));
        button.setBackground(background);
        button.setOnClickListener(view -> onClick.run());
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-2, -2);
        layout.setMargins(dp(3), 0, dp(3), 0);
        actions.addView(button, layout);
    }

    private void showCaption(String text) {
        if (!text.contentEquals(caption.getText())) caption.setText(text);
        caption.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private TextView label(int size, int color) {
        TextView text = new TextView(this);
        text.setTextSize(size);
        text.setTextColor(color);
        text.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        text.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        return text;
    }

    private GradientDrawable pill(int fill, int stroke) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setStroke(dp(1), stroke);
        shape.setCornerRadius(dp(13));
        return shape;
    }

    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private boolean voicePage() {
        return mode == Mode.FACE || mode == Mode.GAME || ((mode == Mode.FRONT || mode == Mode.REAR) && cameraReady && !cameraBusy);
    }

    private boolean audioAvailable() {
        return voice != null && active && !dockHome && (dockScreen == null || !dockScreen.isShowing())
                && hasWindowFocus() && voicePage() && !listening
                && speaker == null && echoTrack == null && diagnostics == null;
    }

    private boolean canMonitorWake() {
        return audioAvailable() && (wakeEnabled || wakePractice) && (!inDialogue() || mode == Mode.GAME)
                && voice.templates.knows(VoiceTemplates.WAKE_KEY)
                && (Build.VERSION.SDK_INT < 23 || checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED);
    }

    private void scheduleWake() {
        main.removeCallbacks(monitorWake);
        main.removeCallbacks(followUp);
        if (!audioAvailable() || monitoringWake) return;
        if (conversationUntil > 0 && !inDialogue()) {
            resetDialogue();
            setupActions();
        }
        if (inDialogue() && mode != Mode.GAME) main.postDelayed(followUp, 420);
        else if (canMonitorWake()) main.postDelayed(monitorWake, 280);
    }

    private void monitorWake() {
        if (!canMonitorWake() || monitoringWake) return;
        monitoringWake = true;
        voice.watchWake(wakePractice, new OfflineVoice.WakeListener() {
            @Override public void onReady() {
                if (actions.getVisibility() == View.VISIBLE) wakeLight.setVisibility(View.VISIBLE);
            }
            @Override public void onUnmatched() {
                if (wakePractice) showCaption("听到声音，暂未匹配 · 已唤醒 " + wakePracticeCount + " 次");
            }
            @Override public void onWake() {
                monitoringWake = false;
                wakeLight.setVisibility(View.GONE);
                if (!canMonitorWake()) return;
                wakeFailures = 0;
                if (wakePractice) {
                    react(FaceView.Mood.HAPPY, 0, "听到「爱可爱可」 · 已唤醒 " + ++wakePracticeCount + " 次", 0);
                    scheduleWake();
                    return;
                }
                wake();
                showControls();
                react(FaceView.Mood.SURPRISE, 0, "爱可在", 0);
                beep(ToneGenerator.TONE_PROP_ACK, 95);
                main.postDelayed(wakeToCommand, 210);
            }
            @Override public void onUnavailable() {
                monitoringWake = false;
                wakeLight.setVisibility(View.GONE);
                if (canMonitorWake()) {
                    if (wakeFailures == 0 || wakePractice) {
                        react(FaceView.Mood.CURIOUS, 0, "麦克风暂时断开 · 正在恢复监听", 2500);
                    }
                    main.postDelayed(monitorWake, 1200L * Math.min(++wakeFailures, 5));
                }
            }
        });
    }

    private void stopMonitoringWake() {
        main.removeCallbacks(monitorWake);
        if (!monitoringWake) return;
        monitoringWake = false;
        wakeLight.setVisibility(View.GONE);
        voice.cancel();
    }

    private void setWakeEnabled(boolean enabled) {
        wakeEnabled = enabled;
        wakeFailures = 0;
        options.edit().putBoolean("wake-enabled", enabled).apply();
        if (enabled) scheduleWake();
        else stopMonitoringWake();
    }

    private boolean inDialogue() { return conversationUntil > SystemClock.uptimeMillis(); }

    private void beginDialogue() {
        if (!voicePage() || !active || !hasWindowFocus()) return;
        conversationUntil = SystemClock.uptimeMillis() + FOLLOW_UP_WINDOW;
        dialogue.clear();
        startVoice();
    }

    private void renewDialogue() {
        if (conversationUntil > 0) conversationUntil = SystemClock.uptimeMillis() + FOLLOW_UP_WINDOW;
    }

    private void resetDialogue() {
        conversationUntil = 0;
        dialogue.clear();
        main.removeCallbacks(followUp);
    }

    private void stopSpeechByUser() {
        finishCommand();
        resetDialogue();
        stopSpeaker();
        setupActions();
        showControls();
        react(FaceView.Mood.IDLE, 0, "这轮对话已结束", 1900);
        scheduleWake();
    }

    private void finishCommand() {
        if (!listening) return;
        listening = false;
        voice.cancel();
        voiceMeter.setVisibility(View.GONE);
        caption.setBackground(pill(0xe5181c1d, 0xff3b4546));
    }

    private String conversationContext() {
        try {
            JSONObject context = new JSONObject();
            context.put("page", mode.name());
            JSONArray turns = new JSONArray();
            for (AiBridge.Reply turn : dialogue) {
                JSONObject exchange = new JSONObject();
                exchange.put("user", limit(turn.transcript, 140));
                exchange.put("answer", limit(turn.answer, 100));
                exchange.put("action", turn.action);
                turns.put(exchange);
            }
            context.put("turns", turns);
            return context.toString();
        } catch (JSONException error) { return ""; }
    }

    private static String limit(String text, int count) {
        return text.length() <= count ? text : text.substring(0, count);
    }

    private void startVoice() {
        if (!voicePage() || listening || wakePractice) return;
        withPermissions(() -> {
            int waitForSpeech = inDialogue() ? (int) (conversationUntil - SystemClock.uptimeMillis()) : 0;
            listening = true;
            stopMonitoringWake();
            stopEcho();
            stopSpeaker();
            if (mode == Mode.GAME && gameRound) {
                gameRound = false;
                main.removeCallbacks(gameSignal);
            }
            if (tones != null) tones.stopTone();
            react(FaceView.Mood.THINK, 0, "正在打开麦克风…", 0);
            setupActions();
            showControls();
            voice.start(new OfflineVoice.Listener() {
                @Override public void onReady(int sampleRate) {
                    listen(waitForSpeech > 0 ? "我在听 · 可以接着说" : bridge == null ? "我在听 · 说一句口令" : "我在听 · 说一句指令或问题");
                }
                @Override public void onLevel(double rms) { setLevel(voiceMeter, rms); }
                @Override public void onMatching() {
                    voiceMeter.setVisibility(View.GONE);
                    react(FaceView.Mood.THINK, 0, "收到声音 · 正在匹配口令…", 0);
                }
                @Override public void onBridge() { react(FaceView.Mood.THINK, 0, "爱可正在理解…", 0); }
                @Override public void onReply(AiBridge.Reply reply) {
                    if (listening) handleBridgeReply(reply);
                }
                @Override public void onResult(String keyword, String error) {
                    if (!listening) return;
                    finishCommand();
                    if (keyword != null) {
                        renewDialogue();
                        handleCommand(keyword);
                    } else react(FaceView.Mood.CURIOUS, 0, error, 2800);
                    setupActions();
                    showControls();
                    scheduleWake();
                    if (keyword == null && inDialogue() && mode != Mode.GAME) {
                        main.removeCallbacks(followUp);
                        main.postDelayed(followUp, 1550);
                    }
                }
                @Override public void onIdle() {
                    if (listening) stopSpeechByUser();
                }
            }, bridge, !muted, Math.max(0, waitForSpeech), conversationContext());
        }, Manifest.permission.RECORD_AUDIO);
    }

    private void startEcho() {
        if (muted) {
            react(FaceView.Mood.CURIOUS, 0, "先在「更多」里打开声音", 2700);
            return;
        }
        withPermissions(() -> {
            prepareVoice();
            voice.record(2200, new OfflineVoice.ClipListener() {
                @Override public void onReady(int rate) { listen("说一句短的 · 我会模仿你"); }
                @Override public void onLevel(double rms) { setLevel(voiceMeter, rms); }
                @Override public void onResult(short[] samples, double peak, String error) {
                    if (mode != Mode.VOICE) return;
                    enterFace(true);
                    if (samples == null || peak < 35) {
                        react(FaceView.Mood.CURIOUS, 0, error == null ? "刚才没听到声音" : error, 2600);
                        return;
                    }
                    playEcho(samples);
                }
            });
        }, Manifest.permission.RECORD_AUDIO);
    }

    private void prepareVoice() {
        resetDialogue();
        finishCommand();
        mode = Mode.VOICE;
        stopMonitoringWake();
        stopEcho();
        stopSpeaker();
        if (tones != null) tones.stopTone();
        voiceMeter.setVisibility(View.GONE);
        react(FaceView.Mood.THINK, 0, "正在打开麦克风…", 0);
        setupActions();
        showControls();
    }

    private void listen(String prompt) {
        caption.setBackground(pill(0xee142d32, 0xff53aebc));
        voiceMeter.setProgress(0);
        voiceMeter.setVisibility(View.VISIBLE);
        react(FaceView.Mood.LISTEN, 0, prompt, 0);
    }

    private static void setLevel(ProgressBar meter, double rms) {
        meter.setProgress(Math.max(0, Math.min(100, (dbfs(rms) + 64) * 2)));
    }

    private static int dbfs(double rms) {
        return Math.max(-96, (int) Math.round(20 * Math.log10(Math.max(0.5, rms) / 32768)));
    }

    private void showVoiceTraining() {
        String[] items = new String[VoiceTemplates.COMMANDS.length + 1];
        items[0] = "唤醒词「爱可爱可」" + (voice.templates.knows(VoiceTemplates.WAKE_KEY) ? " · 可重录" : " · 录三遍");
        for (int i = 0; i < VoiceTemplates.COMMANDS.length; i++) {
            items[i + 1] = "「" + VoiceTemplates.PHRASES[i] + "」"
                    + (voice.templates.knows(VoiceTemplates.COMMANDS[i]) ? " · 已学会，可重录" : " · 录两遍");
        }
        new AlertDialog.Builder(this).setTitle("教它认你的声音")
                .setItems(items, (dialog, index) -> {
                    if (index == 0) trainWake();
                    else withPermissions(() -> trainVoice(VoiceTemplates.COMMANDS[index - 1],
                            VoiceTemplates.PHRASES[index - 1]), Manifest.permission.RECORD_AUDIO);
                })
                .setNegativeButton("关闭", null).show();
    }

    private void trainWake() {
        withPermissions(() -> trainVoice(VoiceTemplates.WAKE_KEY, VoiceTemplates.WAKE_PHRASE),
                Manifest.permission.RECORD_AUDIO);
    }

    private void trainVoice(String command, String phrase, float[][]... previous) {
        boolean wakeWord = VoiceTemplates.WAKE_KEY.equals(command);
        int required = wakeWord ? 3 : 2;
        int attempt = previous.length + 1;
        prepareVoice();
        voice.train(wakeWord, new OfflineVoice.TrainingListener() {
            @Override public void onReady(int rate) {
                listen("请说「" + phrase + "」 · " + attempt + " / " + required);
            }
            @Override public void onLevel(double rms) { setLevel(voiceMeter, rms); }
            @Override public void onResult(float[][] features, String error) {
                voiceMeter.setVisibility(View.GONE);
                if (features == null) {
                    react(FaceView.Mood.CURIOUS, 0, error, 0);
                    action("重录", true, () -> trainVoice(command, phrase, previous));
                    return;
                }
                float[][][] samples = java.util.Arrays.copyOf(previous, attempt);
                samples[attempt - 1] = features;
                if (attempt < required) {
                    String prompt = wakeWord && attempt == 2 ? "录好了 · 最后一遍两声之间稍微停一下" : "录好了 · 再用平时的说法说一遍";
                    react(FaceView.Mood.HAPPY, 0, prompt, 0);
                    action(attempt == 1 ? "录第二遍" : "录第三遍", true, () -> trainVoice(command, phrase, samples));
                } else if (wakeWord ? voice.templates.saveWake(samples) : voice.templates.save(command, samples[0], samples[1])) {
                    enterFace(true);
                    if (wakeWord) setWakeEnabled(true);
                    react(FaceView.Mood.HAPPY, 0, "学会了「" + phrase + "」" + (wakeWord ? " · 现在可以喊我" : " · 点「说话」就能试"), 4000);
                } else {
                    react(FaceView.Mood.CURIOUS, 0, "录音差异有点大 · 请完整说出这一句", 0);
                    action("重录最后一遍", true, () -> trainVoice(command, phrase, previous));
                    if (wakeWord) action("从头录", false, () -> trainVoice(command, phrase));
                }
            }
        });
    }

    private void startWakePractice() {
        if (!voice.templates.knows(VoiceTemplates.WAKE_KEY)) { trainWake(); return; }
        withPermissions(() -> {
            finishCommand();
            resetDialogue();
            stopMonitoringWake();
            wakePractice = true;
            wakePracticeCount = 0;
            setupActions();
            showControls();
            react(FaceView.Mood.IDLE, 0, "喊一次「爱可爱可」 · 已唤醒 0 次", 0);
            scheduleWake();
        }, Manifest.permission.RECORD_AUDIO);
    }

    private void stopWakePractice() {
        wakePractice = false;
        stopMonitoringWake();
        setupActions();
        showControls();
        react(FaceView.Mood.IDLE, 0, "", 1200);
        scheduleWake();
    }

    private void playEcho(short[] samples) {
        stopMonitoringWake();
        final int squeakyRate = 19000;
        try {
            echoTrack = new AudioTrack(AudioManager.STREAM_MUSIC, squeakyRate, AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, samples.length * 2, AudioTrack.MODE_STATIC);
            if (echoTrack.write(samples, 0, samples.length) != samples.length) throw new IllegalStateException("Echo output unavailable");
            echoTrack.play();
            react(FaceView.Mood.HAPPY, 0, "学你说话", 1800);
            main.postDelayed(stopEcho, samples.length * 1000L / squeakyRate + 150);
        } catch (RuntimeException exception) {
            stopEcho();
            react(FaceView.Mood.CURIOUS, 0, "回声播放失败", 2200);
        }
    }

    private void stopEcho() {
        main.removeCallbacks(stopEcho);
        if (echoTrack == null) return;
        echoTrack.release();
        echoTrack = null;
        scheduleWake();
    }

    private void handleBridgeReply(AiBridge.Reply reply) {
        finishCommand();
        if (conversationUntil > 0 && !reply.transcript.isEmpty()) {
            renewDialogue();
            dialogue.add(reply);
            if (dialogue.size() > 3) dialogue.remove(0);
        }
        switch (reply.action) {
            case "hello": case "smile": case "photo": case "rear": case "sleep": case "wake": case "game": case "face":
                handleCommand(reply.action);
                break;
            case "end":
                stopSpeechByUser();
                return;
            case "codex":
                openCodex();
                return;
            default:
                String answer = reply.answer.isEmpty() ? "刚才没听清 · 可以继续说" : limit(reply.answer, 155);
                captionPinnedUntil = SystemClock.uptimeMillis() + 2400;
                react(FaceView.Mood.HAPPY, 0, answer, reply.audio == null ? 9500 : 14500);
                if (reply.audio != null && !muted) playBridgeSpeech(reply.audio);
                break;
        }
        setupActions();
        showControls();
        scheduleWake();
        if (speaker == null && inDialogue() && mode != Mode.GAME && reply.action.isEmpty()) {
            main.removeCallbacks(followUp);
            main.postDelayed(followUp, 2400);
        }
    }

    private void handleCommand(String keyword) {
        switch (keyword) {
            case "hello":
                wake();
                react(FaceView.Mood.HAPPY, 0, "嗨，我是爱可。", 2600);
                speak("hello");
                break;
            case "smile":
                wake();
                react(FaceView.Mood.HAPPY, 0, "嘿嘿！", 1950);
                speak("smile");
                break;
            case "photo": openCamera(true, true); break;
            case "rear": openCamera(false, false); break;
            case "sleep":
                asleep = true;
                applyBrightness();
                react(FaceView.Mood.SLEEP, 0, "晚安，明天见。", 2400);
                speak("sleep");
                break;
            case "wake":
                wake();
                react(FaceView.Mood.SURPRISE, 0, "我醒啦！", 2200);
                speak("wake");
                break;
            case "game": startGame(); break;
            case "face": enterFace(true); break;
            default: react(FaceView.Mood.CURIOUS, 0, "这句话我还没学会", 2100);
        }
    }

    private void wake() {
        asleep = false;
        applyBrightness();
    }

    private void openCamera(boolean front, boolean immediately) {
        String[] permissions = Build.VERSION.SDK_INT >= 23 && Build.VERSION.SDK_INT < 29
                ? new String[]{Manifest.permission.CAMERA, Manifest.permission.WRITE_EXTERNAL_STORAGE}
                : new String[]{Manifest.permission.CAMERA};
        withPermissions(() -> {
            stopMonitoringWake();
            finishCommand();
            mode = front ? Mode.FRONT : Mode.REAR;
            autoShot = immediately;
            cameraBusy = false;
            cameraReady = false;
            captionPinnedUntil = 0;
            wake();
            voice.cancel();
            main.removeCallbacks(blink);
            face.setCamera(true);
            texture.setVisibility(View.VISIBLE);
            showCaption(front ? "正在打开前摄…" : "正在打开后摄…");
            setupActions();
            showControls();
            camera.open(front);
        }, permissions);
    }

    @Override public void onCameraReady() {
        cameraReady = true;
        setupActions();
        if (actions.getVisibility() == View.VISIBLE) showCaption(mode == Mode.FRONT ? "前摄合影 · 看向镜头" : "后摄取景");
        if (autoShot) {
            autoShot = false;
            capture();
        } else scheduleWake();
    }

    @Override public void onCameraError(String message) {
        enterFace(true);
        react(FaceView.Mood.CURIOUS, 0, message, 3400);
    }

    @Override public void onFace(float position) {
        if (mode != Mode.FRONT || actions.getVisibility() != View.VISIBLE || cameraBusy || listening || speaker != null
                || SystemClock.uptimeMillis() < captionPinnedUntil) return;
        if (Float.isNaN(position)) showCaption("前摄合影 · 看向镜头");
        else if (position < -0.30f) showCaption("找到你啦 · 往画面中间一点 →");
        else if (position > 0.30f) showCaption("← 往画面中间一点 · 找到你啦");
        else showCaption("找到你啦 · 可以拍照了");
    }

    @Override public void onSaved(String filename) {
        if (mode == Mode.FRONT) {
            enterFace(true);
            react(FaceView.Mood.HAPPY, 0, "拍好啦 · 已存到相册 Mini T", 3000);
            speak("photo");
        } else if (mode == Mode.REAR) {
            cameraBusy = false;
            setupActions();
            showCaption("已存相册 · Mini T");
            scheduleWake();
        }
    }

    private void capture() {
        if (!cameraReady || cameraBusy || (mode != Mode.FRONT && mode != Mode.REAR)) return;
        stopMonitoringWake();
        finishCommand();
        cameraBusy = true;
        setupActions();
        if (mode == Mode.FRONT) {
            count = 3;
            cameraTick();
        } else {
            showCaption("拍摄中…");
            camera.snap();
        }
    }

    private void cameraTick() {
        if (mode != Mode.FRONT || !cameraBusy) return;
        if (count == 0) {
            showCaption("咔嚓！");
            camera.snap();
        } else {
            showCaption("看镜头 · " + count--);
            beep(ToneGenerator.TONE_PROP_BEEP, 110);
            main.postDelayed(cameraTick, 1000);
        }
    }

    void withPermissions(Runnable action, String... permissions) {
        ArrayList<String> missing = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 23) for (String permission : permissions) {
            if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) missing.add(permission);
        }
        if (missing.isEmpty()) action.run();
        else {
            permissionAction = action;
            requestPermissions(missing.toArray(new String[0]), PERMISSION_REQUEST);
        }
    }

    boolean hasPermission(String permission) {
        return Build.VERSION.SDK_INT < 23 || checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code != PERMISSION_REQUEST) return;
        Runnable action = permissionAction;
        permissionAction = null;
        boolean granted = results.length > 0;
        for (int result : results) granted &= result == PackageManager.PERMISSION_GRANTED;
        if (granted && action != null) {
            action.run();
        } else if (mode == Mode.FACE) {
            react(FaceView.Mood.CURIOUS, 0, "需要允许权限才能打开这项功能", 2900);
        } else {
            showCaption("相册权限未开启");
        }
    }

    private void startGame() {
        stopMonitoringWake();
        finishCommand();
        wake();
        stopSpeaker();
        mode = Mode.GAME;
        main.removeCallbacks(blink);
        setupActions();
        showControls();
        playRound();
        scheduleWake();
    }

    private void playRound() {
        if (!gameRound) {
            gameRound = true;
            gameStart = 0;
            react(FaceView.Mood.THINK, 0, "等眼睛变绿再点", 0);
            main.postDelayed(gameSignal, 1500 + random.nextInt(2200));
        } else {
            gameRound = false;
            long response = SystemClock.uptimeMillis() - gameStart;
            main.removeCallbacks(gameSignal);
            if (gameStart == 0) react(FaceView.Mood.SURPRISE, 0, "抢跑啦 · 点一下再玩", 0);
            else react(FaceView.Mood.HAPPY, 0, response + " 毫秒 · 点一下再玩", 0);
        }
    }

    private void gameSignal() {
        if (mode != Mode.GAME || !gameRound) return;
        gameStart = SystemClock.uptimeMillis();
        react(FaceView.Mood.READY, 0, "现在点！", 0);
        beep(ToneGenerator.TONE_PROP_ACK, 100);
    }

    @Override public void onSensorChanged(SensorEvent event) {
        switch (event.sensor.getType()) {
            case Sensor.TYPE_PROXIMITY:
                proximityReading = event.values[0];
                proximityChanged(proximityReading < event.sensor.getMaximumRange(), event.timestamp);
                renderDiagnostics();
                break;
            case Sensor.TYPE_LIGHT:
                lux = event.values[0];
                if (autoDim && (dark ? lux >= 25 : lux <= 7)) {
                    if (!lightChangePending) {
                        lightChangePending = true;
                        main.postDelayed(updateLight, 2200);
                    }
                } else if (lightChangePending) {
                    main.removeCallbacks(updateLight);
                    lightChangePending = false;
                }
                renderDiagnostics();
                break;
            case Sensor.TYPE_ACCELEROMETER:
                int oldAngle = Math.round(angle);
                angleChanged(event.values);
                if (oldAngle != Math.round(angle)) renderDiagnostics();
                break;
            default: break;
        }
    }

    private void updateLight() {
        main.removeCallbacks(updateLight);
        lightChangePending = false;
        dark = autoDim && (dark ? lux < 25 : lux <= 7);
        applyBrightness();
        if (mode == Mode.FACE && handSince == 0) drawRestingFace();
    }

    private void applyBrightness() {
        WindowManager.LayoutParams attributes = getWindow().getAttributes();
        attributes.screenBrightness = (dark || asleep) ? 0.12f : 0.49f;
        getWindow().setAttributes(attributes);
        face.setDim(dark || asleep);
    }

    private void proximityChanged(boolean value, long sensorTimeNanos) {
        if (!proxStateKnown) {
            near = value;
            proxStateKnown = true;
            if (value) handSince = 0;
            return;
        }
        if (value == near) return;
        proximityTransitions++;
        near = value;
        if (dockScreen.isShowing()) {
            handSince = 0;
            if (gestures) {
                long milliseconds = sensorTimeNanos > 0 ? sensorTimeNanos / 1000000L : SystemClock.elapsedRealtime();
                dockScreen.proximityChanged(value, milliseconds);
            }
            return;
        }
        if (!gestures || mode != Mode.FACE || listening || wakePractice) { handSince = 0; return; }
        long now = SystemClock.uptimeMillis();
        if (near) {
            handSince = now;
            if (!asleep) {
                float side = getWindowManager().getDefaultDisplay().getRotation() == Surface.ROTATION_90 ? -1 : 1;
                react(FaceView.Mood.CURIOUS, side, "", 0);
            }
        } else if (handSince != 0) {
            long duration = now - handSince;
            handSince = 0;
            if (duration > LONG_COVER_MILLIS) {
                asleep = !asleep;
                lastCover = 0;
                applyBrightness();
                react(asleep ? FaceView.Mood.SLEEP : FaceView.Mood.HAPPY, 0, "", 1150);
            } else if (duration >= MIN_COVER_MILLIS) {
                long interval = now - lastCover;
                if (lastCover != 0 && interval <= DOUBLE_COVER_MILLIS) {
                    lastCover = 0;
                    wake();
                    react(FaceView.Mood.WINK, 0, "", 900);
                    beep(ToneGenerator.TONE_PROP_ACK, 110);
                } else {
                    lastCover = now;
                    if (!asleep) react(FaceView.Mood.BLINK, 0, "", 180);
                }
            } else drawRestingFace();
        } else drawRestingFace();
    }

    private void angleChanged(float[] values) {
        for (int i = 0; i < gravity.length; i++) gravity[i] += (values[i] - gravity[i]) * 0.24f;
        double magnitude = Math.sqrt(gravity[0] * gravity[0] + gravity[1] * gravity[1] + gravity[2] * gravity[2]);
        if (magnitude < 7.9 || magnitude > 11.7) return;
        if (!calibrated) {
            if (SystemClock.uptimeMillis() < calibrateAfter) return;
            for (int i = 0; i < gravity.length; i++) zero[i] = (float) (gravity[i] / magnitude);
            calibrated = true;
            return;
        }
        double cosine = 0;
        for (int i = 0; i < gravity.length; i++) cosine += zero[i] * gravity[i] / magnitude;
        angle = (float) Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, cosine))));
        if (angle < 8 || mode != Mode.FACE || listening || wakePractice || handSince != 0 || asleep) {
            if (angle < 8) tiltWasUp = false;
            main.removeCallbacks(triggerTilt);
            tiltPending = false;
        } else if (angle >= 13 && !tiltPending && !tiltWasUp) {
            tiltPending = true;
            main.postDelayed(triggerTilt, 160);
        }
    }

    private void triggerTilt() {
        tiltPending = false;
        if (angle < 12 || mode != Mode.FACE || listening || wakePractice || handSince != 0 || asleep) return;
        tiltWasUp = true;
        react(FaceView.Mood.UP, 0, "", 1700);
    }

    @Override public void onAccuracyChanged(Sensor sensor, int accuracy) { }

    private void openMenu() {
        String[] items = {wakeEnabled ? "关闭语音唤醒" : "开启语音唤醒 · 爱可爱可",
                "唤醒测试", bridge == null ? "设置 AI 桥接" : "AI 桥接 · 已启用", "教它认你的声音", "装壳诊断",
                "回声模仿", "反应小游戏", muted ? "打开声音" : "静音", gestures ? "关闭手势" : "打开手势",
                autoDim ? "关闭夜间感应" : "打开夜间感应", "校准抬头", "玩法帮助"};
        new AlertDialog.Builder(this).setTitle("爱可").setItems(items, (dialog, choice) -> {
            switch (choice) {
                case 0:
                    if (wakeEnabled) setWakeEnabled(false);
                    else if (voice.templates.knows(VoiceTemplates.WAKE_KEY)) {
                        withPermissions(() -> setWakeEnabled(true), Manifest.permission.RECORD_AUDIO);
                    } else trainWake();
                    break;
                case 1: startWakePractice(); break;
                case 2: showBridgeSettings(null, null); break;
                case 3: showVoiceTraining(); break;
                case 4: showDiagnostics(); break;
                case 5: startEcho(); break;
                case 6: startGame(); break;
                case 7:
                    muted = !muted;
                    options.edit().putBoolean("muted", muted).apply();
                    if (muted) { stopSpeaker(); stopEcho(); }
                    break;
                case 8:
                    gestures = !gestures;
                    handSince = 0;
                    lastCover = 0;
                    options.edit().putBoolean("hand", gestures).apply();
                    drawRestingFace();
                    break;
                case 9:
                    autoDim = !autoDim;
                    options.edit().putBoolean("autoDim", autoDim).apply();
                    updateLight();
                    break;
                case 10:
                    calibrated = false;
                    tiltWasUp = false;
                    tiltPending = false;
                    main.removeCallbacks(triggerTilt);
                    calibrateAfter = SystemClock.uptimeMillis() + 650;
                    react(FaceView.Mood.THINK, 0, accelerometer == null ? "这台手机未报告加速度计" : "放平车身，保持静止，正在校准", 2000);
                    break;
                case 11: showHelp(); break;
                default: break;
            }
        }).show();
    }

    private void handlePairIntent(Intent intent) {
        if (intent == null || !Intent.ACTION_VIEW.equals(intent.getAction())) return;
        Uri data = intent.getData();
        if (data == null || !"aike".equals(data.getScheme()) || !"pair".equals(data.getHost())) return;
        String address = data.getQueryParameter("url"), token = data.getQueryParameter("key");
        if (address == null || token == null) return;
        setIntent(new Intent(this, MiniT.class));
        main.post(() -> {
            openCodex();
            showBridgeSettings(address, token);
        });
    }

    void openCodex() {
        dockHome = true;
        showDockHome();
    }

    private void showDockHome() {
        if (!active || !dockHome || dockScreen.isShowing()) return;
        if (mode != Mode.FACE) enterFace(false);
        finishCommand();
        resetDialogue();
        stopMonitoringWake();
        stopSpeaker();
        stopEcho();
        hideControls();
        dockScreen.show(bridge);
    }

    void showRobotFace() {
        dockHome = false;
        dockScreen.pause();
        enterFace(true);
    }

    void showDockPairing() {
        showBridgeSettings(null, null);
    }

    void trainDockWake() {
        if (!active) return;
        dockHome = false;
        trainWake();
    }

    void dockReadyTone() {
        beep(ToneGenerator.TONE_PROP_ACK, 95);
    }

    void dockWakeFallbackTone() {
        beep(ToneGenerator.TONE_PROP_BEEP2, 140);
    }

    private void showBridgeSettings(String suggestedAddress, String suggestedToken) {
        LinearLayout fields = new LinearLayout(this);
        fields.setOrientation(LinearLayout.VERTICAL);
        fields.setPadding(dp(20), dp(6), dp(20), 0);
        TextView explanation = label(13, 0xfff3eee4);
        explanation.setText("开启后，问答和没有匹配到个人口令的语音会发给配对的 AI 桥接。唤醒词留在手机里识别。");
        fields.addView(explanation);
        EditText address = new EditText(this);
        address.setHint("桥接地址，例如 http://192.168.1.8:8766");
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        address.setSingleLine();
        address.setText(suggestedAddress == null ? options.getString("ai-address", "") : suggestedAddress);
        fields.addView(address);
        EditText token = new EditText(this);
        token.setHint("配对密钥");
        token.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        token.setSingleLine();
        token.setText(suggestedToken == null ? options.getString("ai-token", "") : suggestedToken);
        fields.addView(token);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("AI 桥接").setView(fields)
                .setPositiveButton("保存并启用", null).setNegativeButton("取消", null)
                .setNeutralButton("关闭 AI", (closed, button) -> {
                    bridge = null;
                    options.edit().putBoolean("ai-enabled", false).apply();
                    if (dockHome) dockScreen.setBridge(null);
                }).create();
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        if (suggestedAddress != null) {
            address.setFocusable(false);
            token.setFocusable(false);
        }
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            try {
                AiBridge selected = AiBridge.validated(address.getText().toString(), token.getText().toString().trim());
                bridge = selected;
                options.edit().putString("ai-address", selected.address).putString("ai-token", selected.token)
                        .putBoolean("ai-enabled", true).apply();
                dialog.dismiss();
                if (dockHome) {
                    openCodex();
                    dockScreen.setBridge(selected);
                } else {
                    showControls();
                    react(FaceView.Mood.HAPPY, 0, "AI 桥接已启用 · 可以问爱可一个问题", 4500);
                }
            } catch (IOException | RuntimeException exception) {
                token.setError("请核对地址与配对密钥");
            }
        });
    }

    private void showDiagnostics() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(22), dp(10), dp(22), dp(10));
        diagnostics = label(16, 0xfff7eee0);
        diagnostics.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_NONE);
        panel.addView(diagnostics);
        diagnosticAudio = label(14, 0xfff7eee0);
        diagnosticAudio.setPadding(0, dp(12), 0, dp(3));
        diagnosticAudio.setText("手离开后靠近长槽，观察状态是否切换。点「试麦」后说话。");
        panel.addView(diagnosticAudio);
        diagnosticMeter = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        diagnosticMeter.setMax(100);
        panel.addView(diagnosticMeter, new LinearLayout.LayoutParams(-1, dp(9)));
        diagnosticsStartedAt = proximityTransitions;
        renderDiagnostics();
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("装壳诊断 · 实时读数").setView(panel)
                .setNeutralButton("试麦", null).setPositiveButton("关闭", null).create();
        dialog.setOnDismissListener(closed -> {
            if (diagnosticRecording) voice.cancel();
            diagnosticRecording = false;
            diagnostics = null;
            diagnosticMeter = null;
            diagnosticAudio = null;
        });
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(button -> withPermissions(
                this::testMicrophone, Manifest.permission.RECORD_AUDIO));
    }

    private void renderDiagnostics() {
        if (diagnostics == null) return;
        String distance = proximity == null ? "未检测到" : !proxStateKnown ? "等待读数" : near ? "靠近" : "离开";
        if (proxStateKnown && proximity != null) {
            distance += String.format(Locale.US, "  %.1f / %.1f cm", proximityReading, proximity.getMaximumRange());
        }
        String brightness = light == null ? "未检测到" : Float.isNaN(lux) ? "等待读数" : Math.round(lux) + " lux";
        String orientation = calibrated ? Math.round(angle) + "°" : "未校准";
        String reading = "接近  " + distance + "\n切换次数  " + (proximityTransitions - diagnosticsStartedAt)
                + "    手势" + (gestures ? "已开启" : "已关闭") + "\n光照  " + brightness + "    相对角度  " + orientation;
        if (!reading.contentEquals(diagnostics.getText())) diagnostics.setText(reading);
    }

    private void testMicrophone() {
        if (diagnostics == null || diagnosticRecording) return;
        diagnosticRecording = true;
        stopEcho();
        stopSpeaker();
        if (tones != null) tones.stopTone();
        diagnosticAudio.setText("正在打开麦克风…");
        diagnosticMeter.setProgress(0);
        voice.record(3000, new OfflineVoice.ClipListener() {
            @Override public void onReady(int rate) {
                if (diagnostics != null) diagnosticAudio.setText("现在说一句话 · 麦克风已打开（" + rate + " Hz）");
            }
            @Override public void onLevel(double rms) {
                if (diagnostics != null) setLevel(diagnosticMeter, rms);
            }
            @Override public void onResult(short[] samples, double peak, String error) {
                diagnosticRecording = false;
                if (diagnostics == null) return;
                setLevel(diagnosticMeter, peak);
                String summary = peak >= 35 ? "检测到声音" : "没有检测到明显声音";
                diagnosticAudio.setText(error == null ? summary + " · 峰值 " + dbfs(peak) + " dBFS" : error);
            }
        });
    }

    private void showHelp() {
        new AlertDialog.Builder(this).setTitle("玩法帮助")
                .setMessage("喊「爱可爱可」后等「我在听」，也可以点「说话」。每次答完会再等你 60 秒，可以直接追问。\n" + COMMANDS
                        + "\n\n在长槽靠感应端遮一下再移开。连续两次会眨单眼，盖住约 1.5 秒再移开会切换睡眠。"
                        + "\n\n放平车身后校准抬头。车身稳定仰起约 13° 会抬眼。"
                        + "\n\n装壳后可在「装壳诊断」检查接近传感器和麦克风。")
                .setPositiveButton("好", null).show();
    }

    private void beep(int tone, int length) {
        if (muted) return;
        try {
            if (tones == null) tones = new ToneGenerator(AudioManager.STREAM_MUSIC, 35);
            tones.startTone(tone, length);
        } catch (RuntimeException ignored) { }
    }

    private void speak(String clip) {
        if (muted) return;
        stopMonitoringWake();
        stopSpeaker();
        try (AssetFileDescriptor file = getAssets().openFd("audio/" + clip + ".mp3")) {
            speaker = new MediaPlayer();
            speaker.setAudioStreamType(AudioManager.STREAM_MUSIC);
            speaker.setDataSource(file.getFileDescriptor(), file.getStartOffset(), file.getLength());
            speaker.setOnCompletionListener(player -> { if (player == speaker) stopSpeaker(); });
            speaker.setOnErrorListener((player, what, extra) -> { if (player == speaker) stopSpeaker(); return true; });
            speaker.setOnPreparedListener(player -> { if (player == speaker) player.start(); });
            speaker.prepareAsync();
        } catch (IOException | RuntimeException exception) {
            stopSpeaker();
        }
    }

    private void playBridgeSpeech(byte[] audio) {
        stopSpeaker();
        stopMonitoringWake();
        try {
            replyAudio = File.createTempFile("aike-reply-", ".mp3", getCacheDir());
            try (FileOutputStream file = new FileOutputStream(replyAudio)) { file.write(audio); }
            speaker = new MediaPlayer();
            speaker.setAudioStreamType(AudioManager.STREAM_MUSIC);
            speaker.setDataSource(replyAudio.getAbsolutePath());
            speaker.setOnCompletionListener(player -> { if (player == speaker) stopSpeaker(); });
            speaker.setOnErrorListener((player, what, extra) -> { if (player == speaker) stopSpeaker(); return true; });
            speaker.setOnPreparedListener(player -> { if (player == speaker) player.start(); });
            speaker.prepareAsync();
        } catch (IOException | RuntimeException exception) {
            stopSpeaker();
        }
    }

    private void stopSpeaker() {
        if (speaker != null) {
            speaker.release();
            speaker = null;
            renewDialogue();
        }
        if (replyAudio != null) {
            replyAudio.delete();
            replyAudio = null;
        }
        scheduleWake();
    }
}
