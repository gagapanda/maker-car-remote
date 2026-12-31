package cn.makerbot.remote;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothSocket;
import android.content.Intent;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.InputType;
import android.text.style.ImageSpan;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.EditText;
import android.widget.ArrayAdapter;
import android.widget.ListView;
import android.widget.ImageView;
import android.widget.ScrollView;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicReference;

public final class MainActivity extends Activity implements SensorEventListener {
    private static final UUID SERIAL_SERVICE = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    private static final int BG = DriveStyle.BACKGROUND;
    private static final int PANEL = DriveStyle.PANEL;
    private static final int STROKE = DriveStyle.BORDER;
    private static final int TEXT = DriveStyle.TEXT;
    private static final int MUTED = DriveStyle.MUTED;
    private static final int MINT = DriveStyle.ACCENT;
    private static final int SOFT_GREEN = DriveStyle.SELECTED;
    private static final int COCKPIT = DriveStyle.INSET;
    private static final int COCKPIT_MUTED = DriveStyle.MUTED;
    private static final int AMBER = DriveStyle.WARNING;
    private static final int RED = DriveStyle.DANGER;
    private static final int ALARM_BG = DriveStyle.ALARM;
    private static final int ALARM_STROKE = DriveStyle.ALARM_BORDER;
    private static final long CONNECT_TIMEOUT_MS = 12000;
    private static final int RECONNECT_PERMISSION = 6;
    private static final int CONNECT_PERMISSION = 1;
    private static final int INSTALL_PERMISSION = 2;
    private static final int PICK_PHOTO = 3;
    private static final int SCAN_PERMISSION = 4;
    private static final int PICK_AUDIO = 5;
    private static final int EXPORT_CSV = 7;
    private static final long SCAN_TIMEOUT_MS = 18000;
    private static final long PAIR_TIMEOUT_MS = 45000;

    private DriveInput drive = new DriveInput();
    private TextView linkState, connectButton, driveState, imuState, avoidanceButton, stopButton, calibrateButton;
    private TextView carStatusLabel;
    private TextView warningState, speedLabel, modeButton, chassisButton;
    private TextView leftTurnButton, rightTurnButton, hornButton;
    private TextView updateButton, alarmButton, alarmDistanceLabel, alarmStatus, alarmShortcut;
    private LinearLayout alarmCard, avoidanceCell;
    private AlertDialog alarmDialog;
    private TextView musicButton, musicToggle, moreButton;
    private TextView danceShortcut, photoShortcut, tiltTool;
    private boolean probing, stopHeld;
    private final Runnable pulseUi = new Runnable() {
        @Override public void run() {
            if (!linked) return;
            long now = SystemClock.elapsedRealtime();
            guardScan(now);
            captureInput(now);
            if (tiltMode && joystick.hasTouch() && !tilt.active(now)) cancelTilt();
            if (drive.pulse(now)) {
                finishRecording();
                if (runner != null) finishProgram("界面响应超时 · 程序已停止");
                joystick.reset();
                bluetoothUi.removeCallbacks(refreshDance);
                if (session != null && session.automaticSpeed) session.restoreManualSpeed();
                updateDriveControls();
                driveState.setText("操作中断 · 请重新推杆");
            }
            bluetoothUi.postDelayed(this, DriveInput.UI_PULSE_MS);
        }
    };
    private LinearLayout toolPanel;
    private AlertDialog toolDialog;
    private ChassisDialog chassisDialog;
    private OledPhoto selectedPhoto;
    private OledPhotoStore photoStore;
    private MelodyStore melodyStore;
    private List<OledPhotoStore.Saved> savedPhotos = new ArrayList<>();
    private boolean pickerOpen;
    private boolean oledPhotoSupported;
    private boolean photoUploading;
    private View linkDot;
    private Joystick joystick;
    private SeekBar speed, alarmDistance;
    private ProgressBar danceProgress;
    private int alarmDistanceCm = DriveInput.ALARM_DEFAULT_CM;
    private boolean alarmDragging;
    private Session session;
    private final Handler bluetoothUi = new Handler(Looper.getMainLooper());
    private final CarStatus carStatus = new CarStatus();
    private final Runnable refreshCarStatus = new Runnable() {
        @Override public void run() {
            if (!linked) return;
            updateCarStatus(SystemClock.elapsedRealtime());
            bluetoothUi.postDelayed(this, CarStatus.RANGE_POLL_MS);
        }
    };
    private final Runnable refreshDance = new Runnable() {
        @Override public void run() {
            if (!linked) return;
            DriveInput.DanceState state = drive.danceState();
            long now = SystemClock.elapsedRealtime();
            String blocked = state == DriveInput.DanceState.RUNNING ? danceUnavailable() : null;
            if (state == DriveInput.DanceState.RUNNING && blocked == null) {
                long elapsed = drive.danceElapsed(now);
                danceProgress.setProgress((int)elapsed);
                driveState.setText("舞蹈进行中 · " + Math.min(24, 1 + elapsed / 1000) + " / 24 秒");
                bluetoothUi.postDelayed(this, 200);
            } else {
                String message = state == DriveInput.DanceState.COMPLETE ? "舞蹈结束，已发送停车指令"
                        : state == DriveInput.DanceState.INTERRUPTED ? "舞步发送中断，已停车"
                        : state == DriveInput.DanceState.RUNNING ? "舞蹈已停止 · " + blocked : null;
                if (message != null) finishDance(message);
            }
        }
    };
    private NearbySearch nearbySearch;
    private PendingPair pendingPair;
    private boolean foreground;
    private boolean linked;
    private boolean joystickSupported;
    private boolean alarmSupported;
    private boolean alarmDistanceSupported;
    private boolean musicSupported, carMelodyReady;
    private boolean musicSending;
    private boolean musicPlaying;
    private boolean musicStopping;
    private int musicStopSerial;
    private int audioRequest;
    private LinearLayout identity;
    private Melody pendingMelody;
    private String readyUpdate;
    private int speedLevel = 5;
    private boolean draggingSpeed;
    private int scanOriginalPwm;
    private SensorManager sensors;
    private Sensor orientationSensor, tiltSensor;
    private final TiltInput tilt = new TiltInput();
    private boolean tiltMode, immersive, scanning;
    private ScanPlot scanPlot;
    private long scanHoldAt;
    private int gearBeforeScan;
    private boolean customTurnSupported;
    private DriveAlerts alerts;
    private TextView hapticButton, driveTitle, immersiveSwitch, programHighlight;
    private ActionProgram runningPlan;
    private int highlightedStep = -1;
    private int previousOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED;
    private int tiltRotation = -1;
    private long restoreOrientationUntil;
    private LinearLayout header, metrics, cockpit, turns, speedCard, shortcuts, quickControls;
    private LinearLayout workspaces;
    private TextView labShortcut, scanShortcut, programShortcut, cockpitTitle;
    private TiltGauge tiltGauge;
    private LabPanel lab;
    private AlertDialog labDialog;
    private BlockEditor editor;
    private RouteDialog routes;
    private PlanExchange exchange;
    private MotionRecorder recording;
    private ProgramRunner runner;
    private boolean labSupported, turnHeartbeat;
    private long programFeedbackAt;
    private String exportText;
    private final float[] phoneMatrix = new float[9];
    private final float[] screenMatrix = new float[9];
    private boolean alignedMode;
    private boolean aligning;
    private long alignRequestedAt;
    private boolean carImuReady;
    private String imuHint;
    private HeadingFrame headingFrame;
    private int carYawTenths;
    private double phoneAzimuth, carArrow;
    private long phoneHeadingAt = -1, carHeadingAt = -1;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        alerts = new DriveAlerts(this);
        if (state != null) speedLevel = state.getInt("speedLevel", speedLevel);
        photoStore = new OledPhotoStore(new File(getFilesDir(), "oled_photos"));
        melodyStore = new MelodyStore(new File(getFilesDir(), "melody_last.bin"));
        savedPhotos = photoStore.list();
        pendingMelody = melodyStore.load();
        sensors = getSystemService(SensorManager.class);
        if (sensors != null) {
            tiltSensor = sensors.getDefaultSensor(Sensor.TYPE_GRAVITY);
            if (tiltSensor == null) tiltSensor = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
            orientationSensor = sensors.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR);
            if (orientationSensor == null) orientationSensor = sensors.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
        }
        int width = getResources().getConfiguration().screenWidthDp;
        int height = getResources().getConfiguration().screenHeightDp;
        float scale = getResources().getConfiguration().fontScale;
        int pane = Math.min(520, width >= 520 && width > height ? (width - 40) / 2 : width - 28);
        boolean narrow = pane < 310 * scale;
        header = createHeader(pane, scale);
        metrics = row();
        metrics.setBackground(card(PANEL, STROKE, 14));
        carStatusLabel = label("—", 21, TEXT, true);
        avoidanceButton = label("—", 15, MUTED, true);
        imuState = label("—", 15, MUTED, true);
        addMetric(metrics, "前方距离", carStatusLabel);
        addMetric(metrics, "防撞开关", avoidanceButton);
        addMetric(metrics, "IMU", imuState);

        cockpit = column();
        GradientDrawable face = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xff213229, COCKPIT});
        face.setCornerRadius(dp(18));
        face.setStroke(dp(1), STROKE);
        cockpit.setBackground(face);
        cockpit.setPadding(dp(8), dp(8), dp(8), dp(5));
        cockpitTitle = label("驾驶控制", 13, MUTED, true);
        cockpitTitle.setGravity(Gravity.CENTER);
        add(cockpit, cockpitTitle, -2, 0);
        driveState = label("", 14, MINT, true);
        warningState = label("", 14, AMBER, true);
        for (TextView status : new TextView[]{driveState, warningState}) {
            status.setGravity(Gravity.CENTER);
            status.setMinHeight(dp(24));
            status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            add(cockpit, status, -2, 0);
        }
        warningState.setVisibility(View.GONE);
        programHighlight = label("", 14, MINT, true);
        programHighlight.setSingleLine(true);
        programHighlight.setEllipsize(TextUtils.TruncateAt.END);
        programHighlight.setGravity(Gravity.CENTER);
        programHighlight.setBackground(card(SOFT_GREEN, MINT, 10));
        programHighlight.setPadding(dp(6), dp(7), dp(6), dp(7));
        programHighlight.setVisibility(View.GONE);
        add(cockpit, programHighlight, -2, 4);
        joystick = new Joystick();
        tiltGauge = new TiltGauge(this);
        scanPlot = new ScanPlot(this);
        LinearLayout instruments = row();
        instruments.addView(joystick, new LinearLayout.LayoutParams(0, -1, 1));
        instruments.addView(tiltGauge, new LinearLayout.LayoutParams(0, -1, 1));
        instruments.addView(scanPlot, new LinearLayout.LayoutParams(0, -1, 1));
        cockpit.addView(instruments, new LinearLayout.LayoutParams(-1, -2, 1));

        turns = row();
        leftTurnButton = button("左转 90°", TEXT, PANEL, () -> requestTurn('L'));
        rightTurnButton = button("右转 90°", TEXT, PANEL, () -> requestTurn('R'));
        if (!narrow) {
            addSymbol(leftTurnButton, ControlIcon.LEFT);
            addSymbol(rightTurnButton, ControlIcon.RIGHT);
        }
        modeButton = button("固定摇杆", MINT, SOFT_GREEN, this::chooseMode);
        for (TextView tile : new TextView[]{leftTurnButton, modeButton, rightTurnButton}) {
            tile.setPadding(dp(3), 0, dp(3), 0);
            addTile(turns, tile);
        }

        speedCard = row();
        speedCard.setBackground(card(PANEL, STROKE, 12));
        speedCard.setPadding(dp(14), 0, dp(14), 0);
        speedCard.addView(label("速度档位", 13, MUTED, true));
        speedLabel = label(speedLevel + " 档", 16, MINT, true);
        speedLabel.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        speed = new SeekBar(this);
        speed.setMax(9);
        speed.setProgress(speedLevel);
        speed.setContentDescription("速度档位");
        speed.setProgressTintList(ColorStateList.valueOf(MINT));
        speed.setThumbTintList(ColorStateList.valueOf(MINT));
        speed.setProgressBackgroundTintList(ColorStateList.valueOf(STROKE));
        speed.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                speedLevel = value;
                speedLabel.setText(value + " 档");
                if (fromUser && linked && session != null) {
                    if (value == 0) {
                        finishRecording();
                        joystick.reset();
                        drive.stop();
                    }
                    session.requestSpeed(value);
                    updateDriveControls();
                    if (!joystick.hasTouch()) driveState.setText(idleMessage());
                }
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { draggingSpeed = true; }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                draggingSpeed = false;
                if (linked && session != null && !busy()) {
                    session.requestSpeed(speedLevel);
                    updateDriveControls();
                }
            }
        });
        speedCard.addView(speed, new LinearLayout.LayoutParams(0, -1, 1));
        danceProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        danceProgress.setProgressTintList(ColorStateList.valueOf(MINT));
        danceProgress.setMax(DanceRoutine.DURATION_MS);
        danceProgress.setContentDescription("舞蹈进度");
        danceProgress.setPadding(dp(16), 0, dp(16), 0);
        speedCard.addView(danceProgress, new LinearLayout.LayoutParams(0, -2, 1));
        speedCard.addView(speedLabel);


        workspaces = row();
        labShortcut = workspaceButton("实验中心", this::openLab);
        scanShortcut = workspaceButton("环境扫描", this::explainScan);
        programShortcut = workspaceButton("动作编程", () -> editor.show());

        shortcuts = row();
        shortcuts.setBackground(card(COCKPIT, STROKE, 12));
        danceShortcut = shortcut(shortcuts, "舞蹈", ControlIcon.DANCE, this::openDance);
        photoShortcut = shortcut(shortcuts, narrow ? "照片" : "OLED 照片", ControlIcon.PHOTO, this::openPhotoMenu);
        photoShortcut.setContentDescription("OLED 照片");
        musicToggle = shortcut(shortcuts, "音乐", ControlIcon.MUSIC, this::toggleMusicPlayback);
        alarmShortcut = shortcut(shortcuts, "报警", ControlIcon.BELL, this::openAlarm);

        stopButton = button("停车", 0xffffffff, RED, this::stopNow);
        // Touch stops on DOWN, even if the finger slides off the button.
        // Keep the ordinary click path for keyboard and accessibility actions.
        stopButton.setOnTouchListener((view, event) -> {
            if (!linked) return false;
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    stopHeld = true;
                    view.setPressed(true);
                    stopNow();
                    updateDriveControls();
                    view.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY);
                    break;
                case MotionEvent.ACTION_CANCEL:
                case MotionEvent.ACTION_UP:
                    stopHeld = false;
                    view.setPressed(false);
                    updateDriveControls();
                    break;
            }
            return true;
        });
        stopButton.setTextSize(20);
        addSymbol(stopButton, ControlIcon.STOP);
        hornButton = button("鸣笛", TEXT, PANEL, () -> {
            Session current = session;
            if (linked && !photoUploading && current != null) current.actions.offer('H');
        });
        if (!narrow) addSymbol(hornButton, ControlIcon.HORN);
        quickControls = row();
        quickControls.setPadding(0, dp(1), 0, 0);


        immersiveSwitch = button("切换体感", MINT, SOFT_GREEN, this::switchImmersiveInput);
        createAlarmCard();
        lab = new LabPanel(this, this::exportCsv, this::updateSampling);
        Object retained = getLastNonConfigurationInstance();
        if (retained instanceof Object[]) {
            Object[] previous = (Object[])retained;
            lab.restoreData(previous[0]);
            exportText = (String)previous[1];
        }
        editor = new BlockEditor(this, new BlockEditor.Listener() {
            public void run(ActionProgram plan) { confirmProgram(plan); }
            public void drawRoute() {
                routes = new RouteDialog(MainActivity.this, editor::showPlan);
                routes.show();
            }
            public void recordDrive() { offerRecording(); }
            public void share(ActionProgram plan) { exchange.share(plan); }
            public void importPlan() { exchange.open(); }
        });
        exchange = new PlanExchange(this, editor, () -> pickerOpen = true);
        if (state != null) exchange.pending = state.getString("planFile");
        toolPanel = column();
        toolPanel.setPadding(dp(16), dp(8), dp(16), dp(8));
        hapticButton = button(alerts.label(), MINT, SOFT_GREEN, () -> {
            alerts.toggle();
            hapticButton.setText(alerts.label());
        });
        hapticButton.setTextSize(13);
        hapticButton.setPadding(dp(2), 0, dp(2), 0);
        enable(hapticButton, alerts.available());
        TextView full = toolButton("沉浸驾驶", this::enterImmersive);
        styleButton(full, BG, MINT);
        add(toolPanel, label("驾驶与实验", 14, MINT, true), -2, 2);
        addTools(full, hapticButton);
        TextView experiments = toolButton("实验中心", this::openLab);
        styleButton(experiments, MINT, SOFT_GREEN);
        addTools(experiments, toolButton("环境扫描", this::explainScan));
        tiltTool = toolButton("体感遥控", this::explainTilt);
        addTools(toolButton("动作编程", editor::show), tiltTool);
        add(toolPanel, label("校准与维护", 14, MINT, true), -2, 18);
        add(toolPanel, label("校准前请把小车放稳", 13, MUTED, false), -2, 3);
        calibrateButton = toolButton("静止校准 IMU", () -> requestStoppedAction('C'));
        chassisButton = toolButton("底盘校准", this::openChassisSettings);
        addTools(calibrateButton, chassisButton);
        add(toolPanel, label("媒体与应用", 14, MINT, true), -2, 18);
        musicButton = toolButton("选择音乐", this::openMusicMenu);
        updateButton = toolButton("检查更新", this::checkForUpdate);
        addTools(musicButton, updateButton);
        tiltMode = state != null && state.getBoolean("tiltMode") && tiltSensor != null;
        immersive = state != null && state.getBoolean("immersive");
        if (drivingLayout()) previousOrientation = state.getInt("previousOrientation", ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        layoutDashboard();
        setLinked(false);
        if (state != null) readyUpdate = state.getString("readyUpdate");
    }

    // Only move the control groups. Keep the existing Bluetooth session, views and listeners.
    private void layoutDashboard() {
        for (View group : new View[]{header, metrics, cockpit, turns, speedCard, workspaces, shortcuts, quickControls,
                immersiveSwitch, hornButton, stopButton}) {
            ViewGroup parent = (ViewGroup)group.getParent();
            if (parent != null) parent.removeView(group);
        }
        int width = getResources().getConfiguration().screenWidthDp;
        int height = getResources().getConfiguration().screenHeightDp;
        float scale = getResources().getConfiguration().fontScale;
        boolean wide = width >= 520 && width > height;
        boolean small = height < (wide ? 390 : 665);
        boolean shortScreen = height < (wide ? 340 : 610);
        int gap = shortScreen && wide ? 3 : shortScreen ? 4 : small ? 6 : 10;
        int extra = wide ? Math.max(0, Math.min(30, (height - 360) / 7)) : 0;
        int gutter = Math.max(small ? 12 : 16, (width - (wide ? 1040 : 540)) / 2);
        int rightWeight = immersive ? (width < 650 ? 39 : 35) : tiltMode && width >= 620 ? 46 : 50;
        applyFullScreen();
        driveTitle.setText(scanning ? "环境扫描" : immersive ? "沉浸驾驶" : "创客小车");
        cockpitTitle.setText(scanning ? "方向控制与测距" : tiltMode ? "体感控制" : "驾驶控制");
        cockpitTitle.setVisibility(wide && shortScreen ? View.GONE : View.VISIBLE);
        tiltGauge.setVisibility(drivingLayout() && !scanning ? View.VISIBLE : View.GONE);
        scanPlot.setVisibility(scanning ? View.VISIBLE : View.GONE);
        updateSampling();
        int controlWidth = wide ? (width - 2 * gutter - 12) * rightWeight / 100 : width - 2 * gutter;
        boolean tight = controlWidth < 270 * scale;
        modeButton.setTextSize(tight ? 13 : 14);
        modeButton.setCompoundDrawables(null, null, !tiltMode && !tight ?
                new ControlIcon(ControlIcon.MODE, MINT, dp(16)) : null, null);
        LinearLayout root = wide ? row() : column();
        root.setBackgroundColor(BG);
        root.setPadding(dp(gutter), dp(gap), dp(gutter), dp(gap));
        root.setMotionEventSplittingEnabled(true);
        alerts.attach(root);
        if (immersive && wide) {
            layoutImmersive(root, rightWeight, gap, height, scale);
            return;
        }
        addTile(quickControls, hornButton);
        LinearLayout.LayoutParams stop = new LinearLayout.LayoutParams(0, -1, 2.5f);
        stop.leftMargin = dp(8);
        quickControls.addView(stopButton, stop);

        // The stop bar never participates in scrolling. In landscape the whole
        // left pane belongs to the joystick and connection controls.
        LinearLayout left = wide ? column() : root;
        LinearLayout right = wide ? column() : root;
        if (wide) {
            root.addView(left, new LinearLayout.LayoutParams(0, -1, 100 - rightWeight));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -1, rightWeight);
            params.leftMargin = dp(12);
            root.addView(right, params);
        }
        add(left, header, -2, 0);
        LinearLayout controls = column();
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        scroll.addView(controls);
        LinearLayout.LayoutParams fill = new LinearLayout.LayoutParams(-1, 0, 1);
        fill.topMargin = dp(wide ? 0 : gap);
        right.addView(scroll, fill);

        metrics.setPadding(0, dp(extra / 2), 0, dp(extra / 2));
        add(controls, metrics, -2, 0);
        if (wide) addFlexibleSpace(controls);

        joystick.setMinimumHeight(dp(wide ? 120 : shortScreen ? 124 : 168));
        LinearLayout.LayoutParams dial = new LinearLayout.LayoutParams(-1, wide ? 0 : -2, 1);
        dial.topMargin = dp(gap);
        (wide ? left : controls).addView(cockpit, dial);
        add(controls, turns, Math.max(small ? 48 : 54, (int)(38 * scale)) + extra, gap);
        if (wide) addFlexibleSpace(controls);
        add(controls, speedCard, (small ? 48 : 54) + extra, gap);
        if (wide) addFlexibleSpace(controls);
        if (!drivingLayout()) add(controls, workspaces, Math.max(48, (int)(32 * scale)), gap);
        if (!immersive) {
            add(controls, shortcuts, Math.max(small ? 56 : 62, (int)(34 + 20 * scale)), gap);
        }
        add(right, quickControls, (shortScreen && wide ? 52 : small ? 58 : 66) + extra, gap);
        setContentView(root);
    }

    private void layoutImmersive(LinearLayout root, int rightWeight, int gap, int height, float scale) {
        LinearLayout left = column();
        root.addView(left, new LinearLayout.LayoutParams(0, -1, 100 - rightWeight));
        add(left, header, -2, 0);
        joystick.setMinimumHeight(dp(128));
        LinearLayout.LayoutParams dashboard = new LinearLayout.LayoutParams(-1, 0, 1);
        dashboard.topMargin = dp(gap);
        left.addView(cockpit, dashboard);
        LinearLayout right = column();
        LinearLayout.LayoutParams rail = new LinearLayout.LayoutParams(0, -1, rightWeight);
        rail.leftMargin = dp(10);
        root.addView(right, rail);

        // Keep the stop target outside the scrollable portion even in split screen.
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        right.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout stack = column();
        scroll.addView(stack);
        metrics.setPadding(0, dp(5), 0, dp(5));
        add(stack, metrics, -2, 0);
        addFlexibleSpace(stack);
        add(stack, speedCard, Math.max(50, Math.min(84, height / 6)), gap);
        addFlexibleSpace(stack);
        LinearLayout actions = row();
        immersiveSwitch.setPadding(dp(2), 0, dp(2), 0);
        immersiveSwitch.setTextSize(scale > 1.15f ? 13 : 14);
        actions.addView(immersiveSwitch, new LinearLayout.LayoutParams(0, -1, 1.25f));
        addTile(actions, hornButton);
        add(stack, actions, Math.max(52, Math.min(84, height / 6)), gap);
        add(right, stopButton, Math.max(62, Math.min(110, height / 4)), gap);
        setContentView(root);
    }

    private void applyFullScreen() {
        getWindow().getDecorView().setSystemUiVisibility(immersive
                ? View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY : View.SYSTEM_UI_FLAG_VISIBLE);
    }

    private void addFlexibleSpace(LinearLayout panel) {
        panel.addView(new View(this), new LinearLayout.LayoutParams(-1, 0, 1));
    }

    private LinearLayout createHeader(int pane, float fontScale) {
        LinearLayout header = row();
        if (pane >= 318 * fontScale) {
            ImageView emblem = new ImageView(this);
            emblem.setImageResource(getApplicationInfo().icon);
            emblem.setBackground(card(PANEL, 0, 12));
            emblem.setClipToOutline(true);
            LinearLayout.LayoutParams icon = new LinearLayout.LayoutParams(dp(38), dp(38));
            icon.rightMargin = dp(9);
            header.addView(emblem, icon);
        }
        identity = column();
        identity.setMinimumHeight(dp(48));
        identity.setGravity(Gravity.CENTER_VERTICAL);
        identity.setOnClickListener(v -> reconnect());
        driveTitle = label("创客小车", pane < 300 ? 18 : 23, TEXT, true);
        driveTitle.setMaxLines(1);
        driveTitle.setEllipsize(TextUtils.TruncateAt.END);
        identity.addView(driveTitle);
        LinearLayout connection = row();
        linkDot = new View(this);
        LinearLayout.LayoutParams dot = new LinearLayout.LayoutParams(dp(7), dp(7));
        dot.rightMargin = dp(6);
        connection.addView(linkDot, dot);
        linkState = label("未连接", 13, MUTED, true);
        linkState.setSingleLine(true);
        linkState.setEllipsize(TextUtils.TruncateAt.END);
        connection.addView(linkState, new LinearLayout.LayoutParams(0, -2, 1));
        add(identity, connection, -2, 1);
        identity.setPadding(0, 0, dp(4), 0);
        header.addView(identity, new LinearLayout.LayoutParams(0, -2, 1));
        connectButton = button("连接蓝牙", BG, MINT, this::connectOrDisconnect);
        header.addView(connectButton, new LinearLayout.LayoutParams(-2, dp(48)));
        if (pane >= 300 * fontScale) {
            connectButton.setCompoundDrawables(new ControlIcon(ControlIcon.BLUETOOTH, BG, dp(19)), null, null, null);
            connectButton.setCompoundDrawablePadding(dp(3));
        }
        moreButton = button("工具", TEXT, PANEL, () -> {
            if (recording != null) stopNow();
            else if (immersive) exitImmersive();
            else showTools();
        });
        moreButton.setMinWidth(dp(52));
        LinearLayout.LayoutParams more = new LinearLayout.LayoutParams(-2, dp(48));
        more.leftMargin = dp(7);
        header.addView(moreButton, more);
        return header;
    }

    private void addMetric(LinearLayout parent, String title, TextView reading) {
        if (parent.getChildCount() > 0) {
            View divider = new View(this);
            divider.setBackgroundColor(STROKE);
            parent.addView(divider, new LinearLayout.LayoutParams(dp(1), dp(30)));
        }
        LinearLayout cell = column();
        cell.setPadding(0, dp(4), 0, dp(4));
        cell.setMinimumHeight(dp(50));
        TextView caption = label(title, 12, MUTED, false);
        caption.setGravity(Gravity.CENTER);
        reading.setGravity(Gravity.CENTER);
        reading.setMinHeight(dp(24));
        add(cell, caption, -2, 0);
        add(cell, reading, -2, 1);
        if (reading == avoidanceButton) {
            cell.setOnClickListener(v -> requestStoppedAction('V'));
            cell.setBackground(new RippleDrawable(ColorStateList.valueOf(0x335ceaca), null, card(TEXT, 0, 12)));
            cell.setContentDescription("切换防撞");
            avoidanceCell = cell;
        }
        parent.addView(cell, new LinearLayout.LayoutParams(0, -2, 1));
    }

    private TextView shortcut(LinearLayout parent, String title, int icon, Runnable action) {
        TextView tile = button(title, TEXT, 0, action);
        tile.setPadding(0, dp(8), 0, dp(4));
        tile.setTextSize(13);
        tile.setCompoundDrawables(null, new ControlIcon(icon, MINT, dp(22)), null, null);
        tile.setCompoundDrawablePadding(dp(4));
        addTile(parent, tile);
        return tile;
    }

    private TextView workspaceButton(String title, Runnable action) {
        TextView tile = button(title, MINT, SOFT_GREEN, () -> {
            if (busy() || recording != null) return;
            if (linked) stopNow();
            action.run();
        });
        tile.setPadding(dp(2), 0, dp(2), 0);
        addTile(workspaces, tile);
        return tile;
    }

    private void createAlarmCard() {
        alarmButton = button("开启报警", BG, MINT, this::toggleAlarm);
        alarmCard = column();
        alarmCard.setBackground(card(PANEL, STROKE, 18));
        alarmCard.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout alarmHeader = row();
        alarmHeader.addView(label("报警距离", 14, TEXT, true));
        alarmDistanceLabel = label(alarmDistanceCm + " cm", 16, MINT, true);
        alarmDistanceLabel.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        alarmDistanceLabel.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        alarmDistance = new SeekBar(this);
        alarmDistance.setMax(DriveInput.ALARM_MAX_CM - DriveInput.ALARM_MIN_CM);
        alarmDistance.setProgress(alarmDistanceCm - DriveInput.ALARM_MIN_CM);
        alarmDistance.setContentDescription("报警距离");
        alarmDistance.setProgressTintList(ColorStateList.valueOf(MINT));
        alarmDistance.setThumbTintList(ColorStateList.valueOf(MINT));
        alarmDistance.setProgressBackgroundTintList(ColorStateList.valueOf(STROKE));
        alarmDistance.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                alarmDistanceCm = DriveInput.ALARM_MIN_CM + value;
                alarmDistanceLabel.setText(alarmDistanceSupported ? alarmDistanceCm + " cm" : "--");
                if (fromUser && linked && alarmSupported && alarmDistanceSupported &&
                        !busy() && !alarmDragging) {
                    drive.setAlarmDistance(alarmDistanceCm);
                }
                if (alarmStatus != null) updateAlarmStatus();
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { alarmDragging = true; }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                alarmDragging = false;
                if (linked && alarmSupported && alarmDistanceSupported && !busy()) {
                    drive.setAlarmDistance(alarmDistanceCm);
                }
            }
        });
        alarmHeader.addView(alarmDistanceLabel, new LinearLayout.LayoutParams(0, -2, 1));
        alarmCard.addView(alarmHeader);
        add(alarmCard, alarmDistance, 48, 0);
        alarmStatus = label("报警未开启", 13, MUTED, true);
        alarmStatus.setGravity(Gravity.CENTER_VERTICAL);
        alarmStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        alarmStatus.setPadding(0, 0, 0, dp(4));
        alarmCard.addView(alarmStatus);
        add(alarmCard, alarmButton, 48, 5);
        ScrollView scroll = new ScrollView(this);
        scroll.setPadding(dp(16), dp(8), dp(16), dp(8));
        scroll.addView(alarmCard);
        alarmDialog = new AlertDialog.Builder(this).setTitle("近距报警")
                .setView(scroll).setNegativeButton("关闭面板", null).create();
    }

    private boolean busy() {
        return runner != null || drive.isDancing() || photoUploading || musicSending;
    }

    private String idleMessage() {
        if (!linked) return "连接蓝牙后可驾驶";
        if (!speedReady()) return "正在读取车端速度…";
        if (!joystickSupported) return probing ? "正在检测小车功能…" : "未检测到摇杆 · 请检查固件";
        if (!carImuReady) return imuHint;
        if (speedLevel == 0) return "速度为 0 · 请调高档位";
        if (scanning) return "左右推杆原地转 · 松手停稳采样";
        if (tiltMode) return "按住左侧圆盘 · 倾斜手机驾驶";
        if (alignedMode && headingFrame == null) return "点「对齐车头」重新对齐";
        return "拖动摇杆 · 松手停车";
    }

    private void offerRecording() {
        if (!manualReady() || scanning) {
            new AlertDialog.Builder(this).setTitle("暂时无法录制")
                    .setMessage("请先连接小车，确认机身已解锁、IMU 就绪，并选择非零档位。")
                    .setPositiveButton("返回编辑", (d,w) -> editor.show()).show();
            return;
        }
        new AlertDialog.Builder(this).setTitle(tiltMode ? "录制体感驾驶" : "录制固定摇杆")
                .setMessage("将在驾驶页实际控制小车，请留出空间。记录方向、力度、档位与停顿，最多 45 秒或 24 块。点「结束录制」或停车后另存为方案，不自动执行。回放是近似动作，请先预演。")
                .setPositiveButton("开始录制", (d,w) -> startRecording())
                .setNegativeButton("返回编辑", (d,w) -> editor.show()).show();
    }

    private void startRecording() {
        if (!manualReady() || !foreground || scanning || recording != null) return;
        stopNow();
        if (alignedMode) selectDriveMode(false);
        recording = new MotionRecorder(SystemClock.elapsedRealtime());
        workspaces.setVisibility(View.GONE);
        shortcuts.setVisibility(View.GONE);
        turns.setVisibility(View.GONE);
        updateSampling();
        updateDriveControls();
        driveState.setText(tiltMode ? "录制中 · 按住圆盘后倾斜" : "录制中 · 推杆开始");
    }

    private void captureInput(long now) {
        if (recording == null) return;
        boolean moving = drive.isMoving() && joystick.hasTouch();
        if (!recording.sample(now, moving ? joystick.x : 0, moving ? joystick.y : 0, speedLevel)) {
            stopNow();
            return;
        }
        String title = "● 录制  " + ((now - recording.started) / 1000) + " s   ·   已生成 " + recording.count() + " 块";
        if (!title.contentEquals(programHighlight.getText())) programHighlight.setText(title);
        programHighlight.setVisibility(View.VISIBLE);
    }

    private void finishRecording() {
        if (recording == null) return;
        MotionRecorder take = recording;
        recording = null;
        drive.stop();
        joystick.reset();
        workspaces.setVisibility(View.VISIBLE);
        shortcuts.setVisibility(View.VISIBLE);
        turns.setVisibility(View.VISIBLE);
        ActionProgram result = take.finish(SystemClock.elapsedRealtime());
        programHighlight.setVisibility(View.GONE);
        updateSampling();
        updateDriveControls();
        if (result != null) editor.saveRecording(result);
        else toast("未录到有效移动，未保存方案");
    }

    private void stopNow() {
        finishRecording();
        audioRequest++;
        joystick.reset();
        tiltGauge.brake();
        if (runner != null) {
            finishProgram("程序已中止 · 已请求停车");
            return;
        }
        if (drive.isDancing()) {
            finishDance("舞蹈已停止 · 已发停车指令");
            return;
        }
        drive.stop();
        if (photoUploading && session != null) {
            session.cancelPhoto = true;
            driveState.setText("正在取消传图…");
        } else if (musicSending && session != null) {
            session.cancelMusic = true;
            driveState.setText("正在取消音乐发送…");
        } else {
            driveState.setText("已发停车指令");
        }
    }

    private void openAlarm() {
        if (busy()) return;
        if (linked) stopNow();
        alarmDialog.show();
    }

    private void chooseMode() {
        if (busy()) return;
        if (linked) stopNow();
        if (immersive) { switchImmersiveInput(); return; }
        if (tiltMode) {
            selectDriveMode(false);
            return;
        }
        new AlertDialog.Builder(this).setTitle("驾驶模式")
                .setItems(new String[]{"固定摇杆", "对齐车头", "体感遥控", "沉浸驾驶"}, (dialog, which) -> {
                    if (which == 3) enterImmersive();
                    else if (which == 2) explainTilt();
                    else if (which == 0) selectDriveMode(false);
                    else new AlertDialog.Builder(this).setTitle("对齐车头")
                            .setMessage("请放平手机，让手机顶部与车头朝向一致，沿圆盘中的箭头推杆前进。")
                            .setPositiveButton("对齐车头", (d, w) -> selectDriveMode(true))
                            .setNegativeButton("取消", null).show();
                }).setNegativeButton("取消", null).show();
    }

    private void explainTilt() {
        if (busy()) return;
        if (tiltSensor == null) {
            new AlertDialog.Builder(this).setTitle("无法启用体感")
                    .setMessage("这台手机没有可用的重力或加速度传感器。")
                    .setPositiveButton("知道了", null).show();
            return;
        }
        if (tiltMode) {
            selectDriveMode(false);
            return;
        }
        new AlertDialog.Builder(this).setTitle("横屏体感遥控")
                .setMessage("横握手机，屏幕朝上。按住左侧圆盘校准，压低屏幕上沿前进，抬高倒车，左右倾斜转向。松手或滑出圆盘停车。建议先用低档。")
                .setPositiveButton("进入横屏", (d, w) -> enterTilt())
                .setNegativeButton("取消", null).show();
    }

    private boolean drivingLayout() { return tiltMode || immersive; }

    private void enterTilt() {
        if (!busy() && !tiltMode && tiltSensor != null) setDrivingLayout(immersive, true);
    }

    private void enterImmersive() {
        if (!busy() && !immersive) setDrivingLayout(true, tiltMode);
    }

    private void explainScan() {
        String issue = !linked ? "请先连接小车。" : !labSupported ?
                "环境扫描需要 1.28 或更新的车端实验固件。" : !carImuReady ? imuHint :
                carStatus.motionBlockReason(SystemClock.elapsedRealtime(), false);
        if (issue != null) {
            new AlertDialog.Builder(this).setTitle("暂时无法扫描").setMessage(issue)
                    .setPositiveButton("知道了", null).show();
            return;
        }
        Session owner = session;
        new AlertDialog.Builder(this).setTitle("手控超声波扫描")
                .setMessage("请在平地留出旋转空间。左右推杆短转，每次最多 3 秒、最高 4 档，松手停稳后采样。初始车头向上，空白代表未知。履带打滑和陀螺漂移会影响方位，图示仅供实验参考。")
                .setPositiveButton("进入扫描", (d,w) -> {
                    if (session == owner && linked && !busy() && carImuReady && labSupported) enterScan();
                }).setNegativeButton("取消", null).show();
    }

    private void enterScan() {
        scanning = true;
        scanPlot.clear();
        gearBeforeScan = speedLevel;
        scanOriginalPwm = session.gears.manualPwm();
        speed.setMax(4);
        speed.setProgress(Math.min(gearBeforeScan, 4));
        session.requestSpeed(speed.getProgress());
        setDrivingLayout(true, false);
    }

    private void guardScan(long now) {
        if (!scanning || !joystick.hasTouch()) return;
        if (now - scanHoldAt >= 3000 || !scanPlot.scan.canTurn(now)
                || carStatus.motionBlockReason(now, false) != null) {
            stopNow();
            driveState.setText("扫描暂停 · 停稳后再推杆");
        }
    }

    private void switchImmersiveInput() {
        if (scanning) {
            stopNow();
            scanPlot.clear();
            driveState.setText("已清空 · 等待停稳");
            return;
        }
        if (immersive && !busy()) setDrivingLayout(true, !tiltMode);
    }

    private void exitImmersive() {
        if (busy()) return;
        if (scanning) {
            stopNow();
            scanning = false;
            scanPlot.clear();
            speed.setMax(9);
            speed.setProgress(gearBeforeScan);
            if (session != null) session.gears.restoreManual(scanOriginalPwm);
        }
        setDrivingLayout(false, false);
    }

    private void setDrivingLayout(boolean full, boolean motion) {
        if (motion && tiltSensor == null) { toast("本机没有可用的体感传感器"); return; }
        boolean wasWide = drivingLayout();
        if (!wasWide) previousOrientation = getRequestedOrientation();
        stopNow();
        if (session != null) session.pollHeading = false;
        alignedMode = false;
        drive.setHeadingMode(false);
        clearAlignment();
        if (sensors != null && tiltSensor != null) sensors.unregisterListener(this, tiltSensor);
        tilt.reset();
        tiltRotation = -1;
        tiltGauge.level(0, 0, false);
        immersive = full;
        tiltMode = motion;
        if (drivingLayout()) registerTilt();
        layoutDashboard();
        updateDriveControls();
        driveState.setText(idleMessage());
        if (drivingLayout() && !wasWide) {
            boolean landscape = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
            setRequestedOrientation(landscape ? ActivityInfo.SCREEN_ORIENTATION_LOCKED :
                    ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
        } else if (wasWide && !drivingLayout()) {
            restoreOrientationUntil = SystemClock.elapsedRealtime() + 1500;
            setRequestedOrientation(previousOrientation);
        }
    }

    @Override public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        if (!drivingLayout() && SystemClock.elapsedRealtime() > restoreOrientationUntil) {
            // Preserve the original disconnect-on-rotation behaviour outside tilt transitions.
            recreate();
            return;
        }
        if (linked) stopNow();
        joystick.reset();
        tilt.reset();
        tiltRotation = -1;
        phoneHeadingAt = -1;
        stopHeld = false;
        stopButton.setPressed(false);
        layoutDashboard();
        updateDriveControls();
        driveState.setText(idleMessage());
    }

    @Override public void onBackPressed() {
        if (recording != null) { stopNow(); return; }
        if (immersive) { exitImmersive(); return; }
        if (!tiltMode) {
            super.onBackPressed();
            return;
        }
        if (linked) stopNow();
        if (!busy()) selectDriveMode(false);
    }

    private void registerTilt() {
        tilt.reset();
        if (foreground && drivingLayout() && tiltSensor != null &&
                !sensors.registerListener(this, tiltSensor, SensorManager.SENSOR_DELAY_GAME)) {
            tiltMode = false;
            toast("体感传感器不可用 · 已切回摇杆");
        }
    }

    private void cancelTilt() {
        finishRecording();
        joystick.reset();
        drive.stop();
        driveState.setText("体感中断 · 放平后重新按住");
    }

    private void selectDriveMode(boolean enabled) {
        if (busy()) return;
        if (enabled && orientationSensor == null) {
            driveState.setText("手机没有可用的方向传感器");
            return;
        }
        if (drivingLayout()) setDrivingLayout(false, false);
        alignedMode = enabled;
        drive.setHeadingMode(enabled);
        if (session != null) session.pollHeading = enabled;
        clearAlignment();
        if (enabled) alignHeading();
        else driveState.setText(idleMessage());
    }

    private void alignHeading() {
        if (!linked || !joystickSupported || !carImuReady || session == null) {
            driveState.setText("连接小车并等待 IMU 就绪");
            return;
        }
        if (!freshHeading(phoneHeadingAt, SystemClock.elapsedRealtime())) {
            driveState.setText("请将手机放平，顶部指向车头");
            return;
        }
        drive.stop();
        clearAlignment();
        aligning = true;
        alignRequestedAt = SystemClock.elapsedRealtime();
        driveState.setText("正在对齐车头…");
        long request = alignRequestedAt;
        driveState.postDelayed(() -> {
            if (aligning && alignRequestedAt == request) {
                aligning = false;
                driveState.setText("未收到新航向，请重新对齐");
            }
        }, 1500);
    }

    private static boolean freshHeading(long sampleAt, long now) {
        return sampleAt >= 0 && now - sampleAt < DriveInput.HEADING_MAX_AGE_MS;
    }

    private void clearAlignment() {
        headingFrame = null;
        aligning = false;
        drive.invalidateHeading();
        joystick.reset();
        updateDriveControls();
    }

    private boolean headingReady(long now) {
        return headingFrame != null && freshHeading(phoneHeadingAt, now) && freshHeading(carHeadingAt, now);
    }

    private void refreshHeading() {
        if (!alignedMode || headingFrame == null) return;
        long now = SystemClock.elapsedRealtime();
        if (!headingReady(now)) {
            drive.invalidateHeading();
            if (joystick.hasTouch()) {
                joystick.reset();
                driveState.setText("航向数据中断，已停车");
            }
        } else {
            if (joystick.hasTouch() && !drive.isMoving() && joystick.outsideReleaseZone()) {
                joystick.reset();
                driveState.setText("航向已恢复，请重新推摇杆");
            }
            carArrow = headingFrame.clockwiseDegrees(phoneAzimuth, carYawTenths);
            drive.updateHeading(carArrow, Math.min(phoneHeadingAt, carHeadingAt), now);
            resetRejectedGesture();
        }
        joystick.invalidate();
    }

    @Override public void onSensorChanged(SensorEvent event) {
        if (event.sensor == tiltSensor) {
            if (drivingLayout() && foreground) {
                long now = SystemClock.elapsedRealtime();
                tiltSample(event.values[0], event.values[1], event.values[2],
                        getWindowManager().getDefaultDisplay().getRotation(), event.timestamp / 1000000L, now);
            }
            return;
        }
        SensorManager.getRotationMatrixFromVector(phoneMatrix, event.values);
        int rotation = getWindowManager().getDefaultDisplay().getRotation();
        int x = SensorManager.AXIS_X, y = SensorManager.AXIS_Y;
        if (rotation == Surface.ROTATION_90) { x = SensorManager.AXIS_Y; y = SensorManager.AXIS_MINUS_X; }
        else if (rotation == Surface.ROTATION_180) { x = SensorManager.AXIS_MINUS_X; y = SensorManager.AXIS_MINUS_Y; }
        else if (rotation == Surface.ROTATION_270) { x = SensorManager.AXIS_MINUS_Y; y = SensorManager.AXIS_X; }
        if (!SensorManager.remapCoordinateSystem(phoneMatrix, x, y, screenMatrix)) return;
        boolean horizontalHeading = Math.hypot(screenMatrix[1], screenMatrix[4]) > 0.4;
        phoneHeadingAt = horizontalHeading ? event.timestamp / 1_000_000L : -1;
        if (horizontalHeading) phoneAzimuth = Math.toDegrees(Math.atan2(screenMatrix[1], screenMatrix[4]));
        refreshHeading();
    }

    private void tiltSample(float x, float y, float z, int rotation, long at, long now) {
        if (rotation != tiltRotation) {
            if (tiltMode && joystick.hasTouch()) cancelTilt();
            tilt.reset();
            tiltRotation = rotation;
        }
        tilt.sample(x, y, z, rotation, at, now);
        tiltGauge.level(tilt.rollDegrees(), tilt.pitchDegrees(), tilt.fresh(now));
        if (tiltMode && joystick.hasTouch()) {
            if (!manualReady() || !tilt.active(now)) cancelTilt();
            else joystick.steer(tilt.x(), tilt.y());
        }
    }

    @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {}

    private void checkForUpdate() {
        if (session != null) disconnect("已停车并断开蓝牙");
        updateButton.setEnabled(false);
        updateButton.setText("正在检查…");
        moreButton.setText("检查中");
        new Thread(() -> {
            try {
                String version = AppUpdate.check(getApplicationContext());
                runOnUiThread(() -> {
                    if (!finishUpdateCheck()) return;
                    readyUpdate = version;
                    if (version == null) showUpdateMessage("当前已经是最新版。");
                    else new AlertDialog.Builder(this).setTitle("发现新版 " + version)
                            .setMessage("安装包已下载并校验。")
                            .setPositiveButton("安装", (dialog, which) -> installUpdate())
                            .setNegativeButton("稍后", null).show();
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (!finishUpdateCheck()) return;
                    String detail = e instanceof IOException ? e.getLocalizedMessage() : null;
                    showUpdateMessage(detail == null ? "无法检查更新，请稍后再试。" : detail);
                });
            }
        }, "github-app-update").start();
    }

    private boolean finishUpdateCheck() {
        if (isFinishing() || isDestroyed()) return false;
        updateButton.setText("检查更新");
        updateButton.setEnabled(true);
        updateSampling();
        return true;
    }

    private void showUpdateMessage(String message) {
        new AlertDialog.Builder(this).setTitle("App 更新").setMessage(message)
                .setNeutralButton("发布页", (dialog, which) -> {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(AppUpdate.RELEASES_PAGE)));
                    } catch (ActivityNotFoundException ignored) {
                        linkState.setText("请用浏览器打开 GitHub 发布页");
                    }
                }).setPositiveButton("确定", null).show();
    }

    private void installUpdate() {
        if (readyUpdate == null) return;
        try {
            if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
                Intent settings = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.fromParts("package", getPackageName(), null));
                startActivityForResult(settings, INSTALL_PERMISSION);
                return;
            }
            Intent installer = new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(UpdateFileProvider.APK_URI, UpdateFileProvider.APK_TYPE)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(installer);
        } catch (ActivityNotFoundException | SecurityException e) {
            showUpdateMessage("无法打开系统安装器，可从 GitHub 发布页安装。");
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == PlanExchange.OPEN || request == PlanExchange.SAVE) {
            pickerOpen = false;
            exchange.result(request, result == RESULT_OK && data != null ? data.getData() : null);
            return;
        }
        if (request == EXPORT_CSV) {
            pickerOpen = false;
            saveCsv(result == RESULT_OK && data != null ? data.getData() : null);
            return;
        }
        if (request == PICK_PHOTO || request == PICK_AUDIO) pickerOpen = false;
        if (request == INSTALL_PERMISSION && Build.VERSION.SDK_INT >= 26
                && getPackageManager().canRequestPackageInstalls()) installUpdate();
        if (request == PICK_PHOTO && result == RESULT_OK && data != null && data.getData() != null) {
            Uri uri = data.getData();
            new Thread(() -> {
                try {
                    OledPhoto photo = OledPhoto.load(getContentResolver(), uri);
                    OledPhotoStore.Saved stored = null;
                    try { stored = photoStore.add(displayName(uri), photo.pixels); } catch (IOException ignored) {}
                    final OledPhotoStore.Saved saved = stored;
                    runOnUiThread(() -> {
                        if (isDestroyed() || isFinishing()) return;
                        savedPhotos = photoStore.list();
                        selectedPhoto = saved != null ? OledPhoto.fromPixels(saved.pixels) : photo;
                        if (selectedPhoto == null) selectedPhoto = photo;
                        if (busy()) return;
                        driveState.setText(saved == null ? "照片已就绪" : "照片已保存在手机里");
                        showPhotoPreview();
                    });
                } catch (IOException | RuntimeException e) {
                    runOnUiThread(() -> {
                        if (!isDestroyed() && !isFinishing()) driveState.setText("无法读取所选照片");
                    });
                }
            }, "oled-photo-decode").start();
        }
        if (request == PICK_AUDIO && result == RESULT_OK && data != null && data.getData() != null) {
            Uri uri = data.getData();
            String sourceName = displayName(uri);
            final int requestId = ++audioRequest;
            final Session owner = session;
            driveState.setText("正在解码音频…");
            new Thread(() -> {
                try {
                    AudioPcm.Pcm pcm = AudioPcm.decodeMono(getApplicationContext(), uri);
                    runOnUiThread(() -> {
                        if (!isDestroyed() && !isFinishing() && requestId == audioRequest)
                            driveState.setText("正在提取主旋律…");
                    });
                    byte[] notes = PitchAnalyzer.extract(pcm.samples, pcm.sampleRate, Melody.MAX_NOTES);
                    int count = notes.length / 2;
                    if (count == 0) throw new IOException("没有识别到旋律");
                    Melody melody = new Melody(melodyName(sourceName), notes);
                    melodyStore.save(melody);
                    runOnUiThread(() -> {
                        if (isDestroyed() || isFinishing()) return;
                        pendingMelody = melody;
                        updateMusicButton();
                        if (requestId != audioRequest || session != owner || busy()) return;
                        if (linked && musicSupported && !drive.isMoving()) {
                            startMusicUpload(melody);
                        } else if (linked && musicSupported) {
                            driveState.setText("旋律已保存 · 可点播录音");
                        } else if (linked) {
                            driveState.setText("已提取 " + count + " 个音符并保存，需更新固件才能播放");
                        } else {
                            driveState.setText("已提取 " + count + " 个音符并保存，连车后可直接播放");
                        }
                    });
                } catch (IOException | RuntimeException e) {
                    runOnUiThread(() -> {
                        if (!isDestroyed() && !isFinishing() && requestId == audioRequest) {
                            driveState.setText("无法提取旋律，请换一段单音清晰的音频");
                        }
                    });
                }
            }, "music-extract").start();
        }
    }

    // Picker results only grant read access through the temporary Uri; keep a
    // readable display name for the saved copy instead.
    private String displayName(Uri uri) {
        String name = null;
        try (Cursor cursor = getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) name = cursor.getString(0);
        } catch (RuntimeException ignored) {}
        if (name == null || name.trim().isEmpty()) name = uri.getLastPathSegment();
        if (name == null || name.trim().isEmpty()) return "照片";
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        return slash >= 0 ? name.substring(slash + 1) : name;
    }

    private static String melodyName(String fileName) {
        if (fileName == null) return Melody.PHONE_AUDIO_NAME;
        String name = fileName.trim();
        int dot = name.lastIndexOf('.');
        if (dot > 0) name = name.substring(0, dot);
        if (name.trim().isEmpty()) return Melody.PHONE_AUDIO_NAME;
        return name.length() > 16 ? name.substring(0, 16) + "…" : name;
    }

    private static String shortName(String name, int max) {
        if (name == null || name.isEmpty()) return "未命名";
        return name.length() <= max ? name : name.substring(0, Math.max(1, max - 1)) + "…";
    }

    private void openMusicMenu() {
        if (busy()) return;
        if (linked) stopNow();
        if (!linked || session == null) {
            driveState.setText("请先连接小车再播放音乐");
            return;
        }
        if (!musicSupported) {
            new AlertDialog.Builder(this).setTitle("音乐播放")
                    .setMessage("音乐播放需要新版固件（car_m3_music.hex），请先更新小车固件。")
                    .setPositiveButton("确定", null).show();
            return;
        }
        List<String> choices = new ArrayList<>();
        if (pendingMelody != null) {
            choices.add("播放：" + pendingMelody.name + "（" + pendingMelody.count() + " 个音符）");
        }
        choices.add("选择手机中的音频文件…");
        for (Melody preset : Melody.PRESETS) choices.add("预设：" + preset.name);
        choices.add("停止播放");
        final String[] labels = choices.toArray(new String[0]);
        new AlertDialog.Builder(this).setTitle("音乐播放").setItems(labels, (dialog, which) -> {
            String choice = labels[which];
            if (choice.startsWith("播放：")) {
                startMusicUpload(pendingMelody);
            } else if (choice.equals("选择手机中的音频文件…")) {
                confirmPickAudio();
            } else if (choice.startsWith("预设：")) {
                for (Melody preset : Melody.PRESETS) {
                    if (choice.equals("预设：" + preset.name)) startMusicUpload(preset);
                }
            } else if (choice.equals("停止播放")) {
                stopMusicPlayback();
            }
        }).setNegativeButton("取消", null).show();
    }

    private void confirmPickAudio() {
        new AlertDialog.Builder(this).setTitle("选择音频文件")
                .setMessage("从手机中选择一段音频，App 会提取前 30 秒的主旋律发给小车蜂鸣器演奏"
                        + "（单音旋律或清唱效果最好）。选择文件时蓝牙保持连接，返回后会自动上传并播放；"
                        + "提取的旋律会保存在手机里，下次打开 App 可直接播放，不用重新选择。")
                .setPositiveButton("选择文件", (dialog, which) -> {
                    Intent picker = new Intent(Intent.ACTION_GET_CONTENT).setType("audio/*")
                            .addCategory(Intent.CATEGORY_OPENABLE);
                    try {
                        joystick.reset();
                        drive.stop();
                        pickerOpen = true;
                        startActivityForResult(picker, PICK_AUDIO);
                    } catch (ActivityNotFoundException e) {
                        pickerOpen = false;
                        driveState.setText("手机没有可用的音频选择器");
                    }
                }).setNegativeButton("取消", null).show();
    }

    private void startMusicUpload(Melody melody) {
        Session current = session;
        if (melody == null || melody.count() == 0 || !linked || !musicSupported ||
                current == null || busy() || chassisDialog != null) return;
        joystick.reset();
        drive.stop();
        audioRequest++;
        musicSending = true;
        carMelodyReady = false;
        musicPlaying = false;
        musicStopping = false;
        driveState.setText("正在发送旋律：" + melody.name);
        updateDriveControls();
        current.startMusic(melody);
    }

    private void toggleMusicPlayback() {
        Session current = session;
        if (!linked || !musicSupported || current == null || photoUploading || musicSending) return;
        if (musicPlaying) {
            stopMusicPlayback();
            return;
        }
        if (pendingMelody != null) startMusicUpload(pendingMelody);
        else openMusicMenu();
    }

    private void stopMusicPlayback() {
        Session current = session;
        if (current == null) return;
        final int serial = ++musicStopSerial;
        musicStopping = true;
        updateMusicButton();
        current.stopMusicRequested = true;
        driveState.setText("正在停止音乐…");
        musicToggle.postDelayed(() -> {
            if (musicStopping && serial == musicStopSerial) {
                musicStopping = false;
                updateMusicButton();
                if (linked && !musicPlaying) driveState.setText("已停止播放");
            }
        }, 1500);
    }

    private void endMusic(String message) {
        musicSending = false;
        if (message.startsWith("正在播放")) {
            carMelodyReady = true;
            musicPlaying = true;
            musicStopping = false;
        }
        updateDriveControls();
        driveState.setText(message);
    }

    private void updateMusicButton() {
        boolean supported = linked && musicSupported;
        boolean enabled = supported && !photoUploading && !musicSending && !musicStopping &&
                (runner == null && !drive.isDancing() || musicPlaying);
        String title = !linked ? "音乐" : !musicSupported ? (probing ? "检测中" : "无音乐")
                : musicSending ? "发送中" : musicStopping ? "停止中"
                : musicPlaying ? "停音乐" : pendingMelody != null ? "播录音" : "音乐";
        enable(musicToggle, enabled && recording == null);
        musicToggle.setText(title);
        musicToggle.setContentDescription(!supported ? (!linked ? "连接后播放音乐" : probing ?
                "正在检测音乐功能" : "未检测到音乐功能") : musicPlaying ? "停止播放音乐" : title);
        styleButton(musicToggle, musicPlaying ? MINT : TEXT, musicPlaying ? SOFT_GREEN : 0);
    }

    private void openPhotoMenu() {
        if (busy() || pickerOpen) return;
        if (linked) stopNow();
        savedPhotos = photoStore.list();
        boolean canRestore = linked && oledPhotoSupported;
        List<String> choices = new ArrayList<>();
        choices.add("选择新照片");
        for (OledPhotoStore.Saved saved : savedPhotos) {
            choices.add("已保存：" + shortName(saved.name, 18));
        }
        if (canRestore) choices.add("恢复仪表盘");
        new AlertDialog.Builder(this).setTitle("OLED 照片")
                .setItems(choices.toArray(new String[0]), (dialog, which) -> {
                    String choice = choices.get(which);
                    if (choice.startsWith("已保存：")) {
                        OledPhotoStore.Saved saved = savedPhotos.get(which - 1);
                        selectedPhoto = OledPhoto.fromPixels(saved.pixels);
                        showPhotoPreview();
                    } else if (choice.equals("恢复仪表盘")) {
                        if (session != null) session.restoreDashboard = true;
                    } else {
                        // Keep the Bluetooth link while the system picker covers the app:
                        // the car is stopped and no touch input can reach the joystick.
                        Intent picker = new Intent(Intent.ACTION_GET_CONTENT).setType("image/*")
                                .addCategory(Intent.CATEGORY_OPENABLE);
                        try {
                            joystick.reset();
                            drive.stop();
                            pickerOpen = true;
                            startActivityForResult(picker, PICK_PHOTO);
                        } catch (ActivityNotFoundException e) {
                            pickerOpen = false;
                            driveState.setText("手机没有可用的照片选择器");
                        }
                    }
                }).setNegativeButton("取消", null).show();
    }

    private void showPhotoPreview() {
        if (selectedPhoto == null || busy() || !foreground) return;
        if (linked) stopNow();
        LinearLayout content = column();
        content.setPadding(dp(16), dp(8), dp(16), 0);
        ImageView preview = new ImageView(this);
        preview.setImageBitmap(selectedPhoto.preview);
        preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        preview.setContentDescription("128×64 黑白照片预览");
        add(content, preview, 132, 0);
        boolean ready = linked && oledPhotoSupported && !photoUploading;
        TextView status = label(ready ? "发送后显示在小车 OLED 上"
                : linked ? "需要支持照片的固件和正常连接的 OLED" : "照片已保存在手机里，连车后从「照片」直接发送", 14, MUTED, false);
        add(content, status, -2, 8);
        AlertDialog.Builder dialog = new AlertDialog.Builder(this).setTitle("OLED 预览").setView(content);
        if (ready) dialog.setPositiveButton("发送到小车", (d, w) -> uploadPhoto());
        dialog.setNegativeButton(ready ? "取消" : "确定", null).show();
    }

    private void uploadPhoto() {
        Session current = session;
        if (current == null || selectedPhoto == null || !linked || !oledPhotoSupported || busy()) return;
        joystick.reset();
        drive.stop();
        photoUploading = true;
        updateDriveControls();
        driveState.setText("正在发送照片 0%");
        current.startPhoto(selectedPhoto.pixels);
    }

    private void endPhoto(String message) {
        photoUploading = false;
        updateDriveControls();
        driveState.setText(message);
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putString("readyUpdate", readyUpdate);
        state.putString("planFile", exchange.pending);
        state.putInt("speedLevel", scanning ? gearBeforeScan : speedLevel);
        state.putBoolean("tiltMode", tiltMode);
        state.putBoolean("immersive", immersive && !scanning);
        state.putInt("previousOrientation", previousOrientation);
        super.onSaveInstanceState(state);
    }

    private void requestStoppedAction(char command) {
        if (!linked || session == null || busy() || scanning) return;
        joystick.reset();
        drive.stop();
        driveState.setText(idleMessage());
        if (!session.actions.offer(command)) {
            driveState.setText("指令队列已满，请重试");
            return;
        }
        if (command == 'C') {
            reportImuIssue("校准中", "校准中 · 请保持静止");
        }
    }

    private void requestTurn(char direction) {
        if (!manualReady() || scanning) return;
        joystick.reset();
        audioRequest++;
        drive.turn(direction);
        driveState.setText(direction == 'L' ? "已请求左转 90°" : "已请求右转 90°");
    }

    private void toggleAlarm() {
        if (!linked || !alarmSupported || busy()) return;
        joystick.reset();
        drive.stop();
        boolean next = !drive.isAlarmOn();
        drive.setAlarm(next);
        driveState.setText(next ? "已请求开启报警" : "已请求关闭报警");
        updateAlarmButton();
    }

    private void updateAlarmButton() {
        boolean enabled = linked && alarmSupported && !busy();
        alarmButton.setEnabled(enabled);
        alarmButton.setAlpha(enabled ? 1f : 0.68f);
        boolean alarmReady = linked && alarmSupported;
        boolean distanceReady = alarmReady && alarmDistanceSupported;
        boolean distanceEnabled = distanceReady && !busy();
        alarmDistance.setEnabled(distanceEnabled);
        alarmDistance.setAlpha(distanceEnabled ? 1f : 0.55f);
        alarmDistanceLabel.setAlpha(distanceReady ? 1f : 0.55f);
        alarmDistanceLabel.setText(distanceReady ? alarmDistanceCm + " cm" : "--");
        boolean alarmOn = drive.isAlarmOn();
        boolean hit = alarmOn && drive.isAlarmHit();
        int hitCm = drive.alarmHitDistanceCm();
        String title = !linked ? "请先连接小车" : !alarmSupported ? (probing ? "检测中…" : "未检测到报警功能")
                : alarmOn ? "关闭报警" : "开启报警";
        alarmButton.setText(title);
        styleButton(alarmButton, hit ? TEXT : BG, hit ? RED : MINT);
        String state = hit ? "报警中" : alarmOn ? "报警开" : "报警";
        alarmShortcut.setText(state);
        int color = hit ? 0xffffa9b1 : alarmOn ? MINT : TEXT;
        alarmShortcut.setTextColor(color);
        alarmShortcut.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33ffffff),
                card(hit ? ALARM_BG : alarmOn ? SOFT_GREEN : 0, 0, 13), null));
        alarmShortcut.setContentDescription(hit && hitCm >= 0 ? "正在报警，前方 " + hitCm + " 厘米" : state);
        updateCarStatus(SystemClock.elapsedRealtime());
        updateAlarmStatus();
    }

    // Show the live state pushed by the car: ALARM_HIT=1 while the measured
    // distance is inside the threshold, ALARM_DIST=<cm> on every repeated beep.
    private void updateAlarmStatus() {
        if (alarmStatus == null) return;
        boolean alarmOn = drive.isAlarmOn();
        boolean hit = alarmOn && drive.isAlarmHit();
        String range = alarmDistanceSupported ? alarmDistanceCm + " cm" : "设定距离";
        if (!alarmOn) {
            alarmStatus.setText(linked && alarmSupported ? "报警未开启" : "开启后，小车靠近障碍时会蜂鸣");
            alarmStatus.setTextColor(MUTED);
            alarmCard.setBackground(card(PANEL, STROKE, 18));
        } else if (hit) {
            int hitCm = drive.alarmHitDistanceCm();
            alarmStatus.setText("报警中" + (hitCm >= 0 ? " · 前方 " + hitCm + " cm" : " · 前方有障碍")
                    + "（阈值 " + range + "）");
            alarmStatus.setTextColor(0xffffa9b1);
            alarmCard.setBackground(card(ALARM_BG, ALARM_STROKE, 18));
        } else {
            alarmStatus.setText("报警已开启 · 前方进入 " + range + " 内会提示");
            alarmStatus.setTextColor(MINT);
            alarmCard.setBackground(card(PANEL, STROKE, 18));
        }
    }

    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private void updateSampling() {
        if (session != null) session.sampleLab = labSupported &&
                (drivingLayout() || lab.recording() || (labDialog != null && labDialog.isShowing()) || runner != null);
        if (recording != null) {
            moreButton.setText(header.getWidth() < dp(264 * getResources().getConfiguration().fontScale)
                    ? "结束" : "结束录制");
            moreButton.setContentDescription("停车并结束录制");
        } else {
            moreButton.setContentDescription(null);
            moreButton.setText(scanning ? "退出扫描" : immersive ? "退出沉浸" : lab.recording() ? "记录中" : "工具");
        }
    }

    private void openLab() {
        if (busy()) return;
        if (labDialog == null) {
            labDialog = new AlertDialog.Builder(this).setTitle("实验中心")
                    .setView(lab.view()).setNegativeButton("返回驾驶", null).create();
            labDialog.setOnDismissListener(d -> updateSampling());
        }
        labDialog.show();
        updateSampling();
    }

    @Override public Object onRetainNonConfigurationInstance() {
        return new Object[]{lab.retainData(), exportText};
    }

    private void exportCsv() {
        if (lab.recording() || pickerOpen || busy()) return;
        if (linked) stopNow();
        exportText = lab.csv();
        Intent file = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("text/csv").putExtra(Intent.EXTRA_TITLE, "maker-car-" + System.currentTimeMillis() + ".csv");
        try {
            pickerOpen = true;
            startActivityForResult(file, EXPORT_CSV);
        } catch (ActivityNotFoundException | SecurityException e) {
            exportText = null;
            pickerOpen = false;
            toast("无法打开文件保存面板");
        }
    }

    private void toast(String text) {
        android.widget.Toast.makeText(getApplicationContext(), text, android.widget.Toast.LENGTH_SHORT).show();
    }

    private void saveCsv(Uri destination) {
        final String snapshot = exportText;
        exportText = null;
        if (destination == null) return;
        if (snapshot == null) {
            toast("记录已失效，请重新采集");
            return;
        }
        new Thread(() -> {
            try (OutputStream stream = getContentResolver().openOutputStream(destination, "wt")) {
                if (stream == null) throw new IOException();
                stream.write(snapshot.getBytes(StandardCharsets.UTF_8));
            } catch (IOException | RuntimeException e) {
                runOnUiThread(() -> toast("保存失败，请更换位置重试"));
                return;
            }
            runOnUiThread(() -> toast("已导出 CSV"));
        }, "lab-export").start();
    }

    private String programBlockReason(ActionProgram plan) {
        if (!foreground || !linked || session == null || !joystickSupported) return "请先连接支持摇杆的小车";
        if (!speedReady()) return "请等待车端速度同步";
        if (busy() || stopHeld || speedLevel == 0) return "请结束当前操作、松开停车键，并调高档位";
        if (!carImuReady) return imuHint;
        if (ProgramRunner.needsCustomTurn(plan) && !customTurnSupported)
            return "此方案含自定义角度，需要升级至 1.30 车端固件。";
        if (ProgramRunner.needsTurnFeedback(plan) && !(labSupported && turnHeartbeat))
            return "此方案含 90° 转向，需要支持转向完成回执的实验版固件。";
        for (ActionProgram.Step step : plan.steps) {
            if (step.kind == ActionProgram.Kind.MUSIC_PLAY && (!musicSupported || !carMelodyReady))
                return "请先从首页向小车播放一首曲目，再使用重播音乐积木。";
            if (step.kind == ActionProgram.Kind.MUSIC_STOP && !musicSupported)
                return "未检测到车端音乐功能。";
            if (step.kind == ActionProgram.Kind.OLED_RESTORE && !oledPhotoSupported)
                return "未检测到 OLED 仪表功能。";
        }
        return carStatus.motionBlockReason(SystemClock.elapsedRealtime(),
                ProgramRunner.waitsBeforeMotion(plan, 0));
    }

    private void confirmProgram(ActionProgram plan) {
        String reason = programBlockReason(plan);
        if (reason != null) {
            new AlertDialog.Builder(this).setTitle("暂时无法运行").setMessage(reason)
                    .setPositiveButton("返回编辑", (d,w) -> editor.show()).setNegativeButton("关闭", null).show();
            return;
        }
        Session owner = session;
        new AlertDialog.Builder(this).setTitle("运行这组动作？")
                .setMessage(plan.summary() + "。请确认前后都有足够空间。前进和后退按时间执行，转向等待车端确认。随时按停车可中止。")
                .setNegativeButton("返回编辑", (d,w) -> editor.show())
                .setPositiveButton("开始运行", (d,w) -> {
                    String issue = programBlockReason(plan);
                    if (issue != null || owner != session) {
                        toast(issue != null ? issue : "连接已变化，请重试");
                        return;
                    }
                    startProgram(plan);
                }).show();
    }

    private void startProgram(ActionProgram plan) {
        audioRequest++;
        joystick.reset();
        drive.setHeadingMode(false);
        clearAlignment();
        programFeedbackAt = SystemClock.elapsedRealtime();
        runningPlan = plan;
        highlightedStep = -1;
        session.automaticSpeed = true;
        runner = new ProgramRunner(plan, drive, session, speedLevel, programFeedbackAt);
        updateSampling();
        updateDriveControls();
        programTick.run();
    }

    private final Runnable programTick = new Runnable() {
        @Override public void run() {
            if (runner == null) return;
            long now = SystemClock.elapsedRealtime();
            String reason = !linked || !foreground || !carImuReady || stopHeld ? "车况变化 · 程序已停止"
                    : labSupported && now - programFeedbackAt >= 1000 ? "车况回传中断 · 程序已停止"
                    : runner.tick(now, carStatus);
            if (reason != null) {
                finishProgram(reason);
                return;
            }
            if (highlightedStep != runner.sourceIndex()) {
                highlightedStep = runner.sourceIndex();
                if (highlightedStep >= 0 && highlightedStep < runningPlan.steps.size()) {
                    programHighlight.setText("▶  第 " + (highlightedStep + 1) + " 块    "
                            + runningPlan.steps.get(highlightedStep).label());
                    programHighlight.setVisibility(View.VISIBLE);
                }
            }
            if (danceProgress.getProgress() != runner.position()) {
                danceProgress.setProgress(runner.position());
            }
            String progress = runner.label();
            if (!progress.contentEquals(driveState.getText())) driveState.setText(progress);
            String gear = runner.level + " 档";
            if (!gear.contentEquals(speedLabel.getText())) speedLabel.setText(gear);
            bluetoothUi.postDelayed(this, 25);
        }
    };

    private void finishProgram(String reason) {
        if (runner == null) return;
        bluetoothUi.removeCallbacks(programTick);
        if (session != null) session.programEffect.set(null);
        runner.cancel(reason);
        if (session != null) session.restoreManualSpeed();
        runner = null;
        runningPlan = null;
        programHighlight.setVisibility(View.GONE);
        drive.setHeadingMode(alignedMode);
        updateSampling();
        updateDriveControls();
        driveState.setText(reason);
    }

    private String danceUnavailable() {
        if (!linked || session == null) return "请先连接蓝牙小车";
        if (!joystickSupported) return probing ? "正在检测摇杆，请稍后再试" : "未检测到摇杆，请检查小车固件";
        if (!speedReady()) return "请等待车端速度同步";
        if (stopHeld || speedLevel == 0) return "请松开停车键并将速度调到 1 档以上，再开始舞蹈。";
        if (!carImuReady) return imuHint;
        if (photoUploading || musicSending) return "请等待传输完成";
        return carStatus.danceBlockReason(SystemClock.elapsedRealtime());
    }

    private void showDanceBlock(String reason) {
        driveState.setText(reason);
        new AlertDialog.Builder(this).setTitle("暂时无法开始舞蹈")
                .setMessage(reason).setPositiveButton("知道了", null).show();
    }

    private void openDance() {
        if (busy()) return;
        if (linked) stopNow();
        String unavailable = danceUnavailable();
        if (unavailable != null) {
            showDanceBlock(unavailable);
            return;
        }
        new AlertDialog.Builder(this).setTitle("自动舞蹈 · 24 秒")
                .setMessage("以 " + DanceRoutine.SPEED_LEVEL +
                        " 档连续执行蛇形、摆尾和旋转。一轮结束自动停车。请把小车放在空旷地面，途中可按「停车」。")
                .setPositiveButton("开始舞蹈", (dialog, which) -> {
                    String blocked = danceUnavailable();
                    if (blocked != null) {
                        showDanceBlock(blocked);
                        return;
                    }
                    joystick.reset();
                    session.automaticSpeed = true;
                    session.speed(DanceRoutine.SPEED_LEVEL);
                    drive.startDance();
                    updateDriveControls();
                    bluetoothUi.removeCallbacks(refreshDance);
                    refreshDance.run();
                })
                .setNegativeButton("取消", null).show();
    }

    private void finishDance(String message) {
        bluetoothUi.removeCallbacks(refreshDance);
        if (session != null) session.restoreManualSpeed();
        drive.stop();
        updateDriveControls();
        if (message != null) driveState.setText(message);
    }

    private void openChassisSettings() {
        if (!linked || session == null || photoUploading || musicSending) {
            driveState.setText(linked ? "请结束传输后再校准底盘" : "连接小车后可校准底盘");
            return;
        }
        joystick.reset();
        drive.stop();
        chassisDialog = new ChassisDialog(session);
        chassisDialog.show();
    }

    private final class ChassisDialog {
        private final Session owner;
        private final ChassisSettings.Field[] fields = ChassisSettings.Field.values();
        private final EditText[] inputs = new EditText[fields.length];
        private final TextView[] titles = new TextView[fields.length];
        private boolean split;
        private final TextView hint;
        private final TextView status;
        private final TextView defaults, read;
        private final AlertDialog dialog;
        private ChassisSettings.Reply reply;
        private ChassisSettings requested;
        private boolean loaded, save, saving, busy;
        private final Runnable timeout = () -> finish("车端回复超时，请重新读取参数");

        ChassisDialog(Session owner) {
            this.owner = owner;
            LinearLayout body = column();
            body.setPadding(dp(18), dp(6), dp(18), dp(12));
            status = label("正在读取小车参数…", 13, MUTED, false);
            add(body, status, -2, 4);
            hint = label("", 13, MINT, false);
            add(body, hint, -2, 6);
            for (ChassisSettings.Field field : fields) {
                TextView title = label(field.label + "（" + field.min + " 至 " + field.max + "）", 14, TEXT, true);
                titles[field.ordinal()] = title;
                add(body, title, -2, 12);
                EditText input = new EditText(MainActivity.this);
                input.setSingleLine();
                input.setTextSize(16);
                input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED);
                input.setContentDescription(field.label);
                if (field.ordinal() >= ChassisSettings.Field.TURN_OFFSET.ordinal()) {
                    input.setHint("正数多转，负数少转");
                    title.setVisibility(View.GONE);
                    input.setVisibility(View.GONE);
                }
                inputs[field.ordinal()] = input;
                add(body, input, -2, 0);
            }
            LinearLayout options = row();
            defaults = button("填入默认值", MINT, SOFT_GREEN, () -> {
                for (ChassisSettings.Field field : fields) {
                    inputs[field.ordinal()].setText(Integer.toString(field.defaultValue));
                }
                status.setText("已填入默认值，点「试用」或「保存到小车」生效");
            });
            read = button("重新读取", TEXT, PANEL, this::readSettings);
            addTile(options, defaults);
            addTile(options, read);
            add(body, options, 48, 8);
            ScrollView scroll = new ScrollView(MainActivity.this);
            scroll.addView(body);
            dialog = new AlertDialog.Builder(MainActivity.this).setTitle("底盘校准")
                    .setView(scroll).setPositiveButton("保存到小车", null)
                    .setNeutralButton("试用", null).setNegativeButton("关闭", null).create();
            dialog.setOnDismissListener(ignored -> {
                bluetoothUi.removeCallbacks(timeout);
                if (chassisDialog == this) chassisDialog = null;
            });
        }

        void show() {
            dialog.show();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> apply(true));
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> apply(false));
            readSettings();
        }

        private void readSettings() {
            loaded = false;
            requested = null;
            save = false;
            query("@?\n", "正在读取小车参数…");
        }

        private void apply(boolean persist) {
            int[] values = new int[split ? fields.length : 4];
            for (ChassisSettings.Field field : fields) {
                if (!field.visible(split)) continue;
                EditText input = inputs[field.ordinal()];
                try {
                    values[field.ordinal()] = field.parse(input.getText().toString());
                } catch (IllegalArgumentException ignored) {
                    input.setError("请输入 " + field.min + " 至 " + field.max + " 的整数");
                    input.requestFocus();
                    return;
                }
            }
            requested = new ChassisSettings(values);
            save = persist;
            query(requested.applyCommand(), "正在写入并核对小车参数…");
        }

        private void query(String commands, String message) {
            if (session != owner || owner.closing) {
                finish("连接已断开");
                return;
            }
            reply = new ChassisSettings.Reply();
            saving = false;
            send(commands, message);
        }

        private void send(String commands, String message) {
            status.setText(message);
            setBusy(true);
            owner.chassisCommand.set(commands);
            bluetoothUi.removeCallbacks(timeout);
            bluetoothUi.postDelayed(timeout, 2800);
        }

        void receive(String message) {
            if (!busy) return;
            if (message.startsWith("TUNE INVALID")) {
                loaded = false;
                finish("车端未接受参数，请重新读取");
            } else if (message.equals("TUNE: STOP FIRST")) {
                finish("小车在运动，请停车后重新读取");
            } else if (saving) {
                if (message.equals("TUNE SAVED")) finish("已保存到小车，重启后仍生效");
                else if (message.equals("TUNE SAVE ERROR")) finish("保存失败，当前值仅供试用");
            } else if (!reply.accept(message) &&
                    (message.equals("TUNE SAVED") || message.equals("TUNE NOT SAVED"))) {
                ChassisSettings result = reply.result();
                if (result == null) {
                    finish("参数回复不完整，请重新读取");
                    return;
                }
                split = result.split();
                hint.setText((split ? "左右独立标定" : "旧固件仅支持共用补偿，升级至 1.31 可分开设置")
                        + "。建议各测 3 次。新补偿 = 原补偿 + 90° − 平均实测角，取整后先试用。");
                for (ChassisSettings.Field field : fields) {
                    int visibility = field.visible(split) ? View.VISIBLE : View.GONE;
                    titles[field.ordinal()].setVisibility(visibility);
                    inputs[field.ordinal()].setVisibility(visibility);
                    if (!field.visible(split)) continue;
                    inputs[field.ordinal()].setText(Integer.toString(result.get(field)));
                }
                loaded = true;
                if (requested == null) {
                    finish(message.equals("TUNE SAVED") ? "已读取，当前参数已保存" : "已读取，当前参数未保存");
                } else if (!requested.sameAs(result)) {
                    finish("回读值与输入不同，请检查后重试");
                } else if (save) {
                    saving = true;
                    send("@W\n", "正在保存到小车…");
                } else {
                    finish("试用参数已生效，关闭后可试车");
                }
            }
        }

        private void finish(String message) {
            bluetoothUi.removeCallbacks(timeout);
            owner.chassisCommand.set(null);
            status.setText(message);
            setBusy(false);
        }

        private void setBusy(boolean value) {
            busy = value;
            boolean editable = loaded && !value;
            for (EditText input : inputs) input.setEnabled(editable);
            defaults.setEnabled(editable);
            read.setEnabled(!value);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(editable);
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(editable);
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(!value);
            dialog.setCancelable(!value);
        }
    }

    private TextView toolButton(String title, Runnable action) {
        TextView tile = button(title, TEXT, PANEL, () -> {
            if (toolDialog != null) toolDialog.dismiss();
            action.run();
        });
        return tile;
    }

    private void addTools(TextView first, TextView second) {
        LinearLayout pair = row();
        addTile(pair, first);
        addTile(pair, second);
        add(toolPanel, pair, Math.max(52, (int)(40 * getResources().getConfiguration().fontScale)), 8);
    }

    private void showTools() {
        if (busy()) return;
        if (linked) stopNow();
        enable(hapticButton, alerts.available());
        hapticButton.setText(alerts.label());
        if (toolDialog == null) {
            ScrollView toolScroll = new ScrollView(this);
            toolScroll.addView(toolPanel);
            toolDialog = new AlertDialog.Builder(this)
                    .setTitle("小车工具")
                    .setView(toolScroll)
                    .setNegativeButton("关闭", null)
                    .create();
        }
        toolDialog.show();
        toolPanel.post(() -> ((ScrollView)toolPanel.getParent()).scrollTo(0, 0));
    }

    private LinearLayout column() {
        LinearLayout view = new LinearLayout(this);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    private LinearLayout row() {
        LinearLayout view = new LinearLayout(this);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    private void addTile(LinearLayout container, TextView tile) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -1, 1);
        if (container.getChildCount() > 0) params.leftMargin = dp(7);
        container.addView(tile, params);
    }

    private void add(LinearLayout container, View view, int height, int marginTop) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, height < 0 ? height : dp(height));
        params.topMargin = dp(marginTop);
        container.addView(view, params);
    }

    private TextView label(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setGravity(Gravity.CENTER_VERTICAL);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    private TextView button(String title, int color, int background, Runnable onClick) {
        TextView view = label(title, 14, color, true);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(9), 0, dp(9), 0);
        styleButton(view, color, background);
        view.setOnClickListener(v -> onClick.run());
        view.setFocusable(true);
        return view;
    }

    private void addSymbol(TextView button, int kind) {
        String title = button.getText().toString();
        SpannableString text = new SpannableString("\uFFFC " + title);
        ControlIcon icon = new ControlIcon(kind, button.getCurrentTextColor(),
                dp(kind == ControlIcon.LEFT || kind == ControlIcon.RIGHT ? 17 : 20));
        text.setSpan(new ImageSpan(icon, ImageSpan.ALIGN_BOTTOM), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        button.setContentDescription(title);
        button.setText(text);
    }

    private void styleButton(TextView button, int color, int background) {
        button.setTextColor(color);
        int line = background == PANEL || background == SOFT_GREEN ? STROKE : 0;
        button.setBackground(DriveStyle.button(background, line, dp(12), dp(1)));
    }

    private GradientDrawable card(int fill, int border, int radius) {
        return DriveStyle.surface(fill, border, dp(radius), dp(1));
    }

    private void setLinked(boolean value) {
        linked = value;
        draggingSpeed = false;
        bluetoothUi.removeCallbacks(refreshCarStatus);
        bluetoothUi.removeCallbacks(pulseUi);
        stopHeld = false;
        stopButton.setPressed(false);
        carStatus.reset();
        labSupported = turnHeartbeat = customTurnSupported = false;
        tiltGauge.setLink(value, false);
        if (!value) {
            alerts.silence();
            scanPlot.clear();
        }
        lab.setLink(value, false);
        probing = value;
        driveState.setTextColor(MINT);
        hideReconnect();
        linkDot.setBackground(card(value ? MINT : MUTED, 0, 8));
        linkState.setTextColor(value ? MINT : MUTED);
        styleButton(connectButton, BG, value ? 0xffb7ccdb : MINT);
        stopButton.setEnabled(value);
        stopButton.setAlpha(value ? 1f : 0.78f);
        imuHint = "等待 IMU 就绪 · 请保持小车静止";
        imuState.setText(value ? "检测中" : "—");
        imuState.setTextColor(MUTED);
        avoidanceCell.setContentDescription(value ? "切换防撞" : "防撞待连接");
        avoidanceButton.setText(value ? "检测中" : "—");
        avoidanceButton.setTextColor(MUTED);
        if (!value) {
            drive.setProtectedTurns(false);
            joystickSupported = false;
            alarmSupported = false;
            alarmDistanceSupported = false;
            musicSupported = false;
            carMelodyReady = false;
            audioRequest++;
            showDisconnected();
            musicSending = false;
            musicPlaying = false;
            musicStopping = false;
            musicStopSerial++;
            alarmDistanceCm = DriveInput.ALARM_DEFAULT_CM;
            drive.markAlarm(false);
            drive.resetAlarmDistanceSync();
            alarmDragging = false;
            alarmDistance.setProgress(alarmDistanceCm - DriveInput.ALARM_MIN_CM);
            carImuReady = false;
            carHeadingAt = -1;
            clearAlignment();
            oledPhotoSupported = false;
            photoUploading = false;
        }
        updateDriveControls();
        driveState.setText(idleMessage());
        if (value) {
            pulseUi.run();
            bluetoothUi.postDelayed(refreshCarStatus, CarStatus.RANGE_POLL_MS);
        }
    }

    private void updateCarStatus(long now) {
        drive.setForwardBlocked(linked && carStatus.blocksForward(now));
        resetRejectedGesture();
        String distance = linked ? carStatus.distance(now) : "—";
        if (!distance.contentEquals(carStatusLabel.getText())) carStatusLabel.setText(distance);
        String warning = linked ? carStatus.warning(now) : null;
        boolean hit = linked && drive.isAlarmOn() && drive.isAlarmHit();
        boolean obstacle = linked && carStatus.obstacle(now);
        alerts.update(obstacle || hit, foreground, now);
        if (warning == null && hit) {
            int cm = drive.alarmHitDistanceCm();
            warning = cm >= 0 ? "报警中 · 前方 " + cm + " cm" : "报警中 · 前方有障碍";
        }
        if (obstacle && warning == null) warning = "前方有障碍 · 请检查距离";
        carStatusLabel.setTextColor(warning != null ? AMBER : linked && !carStatus.stale(now) ? MINT : MUTED);
        if (warning != null && !warning.contentEquals(warningState.getText())) warningState.setText(warning);
        warningState.setVisibility(warning == null ? View.GONE : View.VISIBLE);
        driveState.setVisibility(warning == null || busy()
                ? View.VISIBLE : View.GONE);
    }

    private void enable(View view, boolean enabled) {
        view.setEnabled(enabled);
        view.setAlpha(enabled ? 1f : 0.60f);
    }

    private boolean resetRejectedGesture() {
        if (!drive.takeRejectedGesture()) return false;
        finishRecording();
        joystick.reset();
        driveState.setText("前进已取消 · 请重新推杆");
        return true;
    }

    private boolean manualReady() {
        return linked && speedReady() && joystickSupported && carImuReady && !carStatus.locked()
                && speedLevel > 0 && !busy() && !stopHeld;
    }

    private void updateDriveControls() {
        boolean dancing = drive.isDancing();
        boolean available = !busy() && recording == null;
        boolean automatic = dancing || runner != null;
        boolean enabled = manualReady();
        enable(leftTurnButton, enabled && !scanning && recording == null);
        enable(rightTurnButton, enabled && !scanning && recording == null);
        boolean stickEnabled = enabled && (!alignedMode || headingFrame != null);
        joystick.setEnabled(stickEnabled);
        joystick.setAlpha(stickEnabled ? 1f : 0.86f);
        enable(modeButton, available);
        tiltTool.setText(tiltMode ? "退出体感" : "体感遥控");
        tiltGauge.setReady(drivingLayout() && stickEnabled);
        immersiveSwitch.setText(scanning ? "清空扫描" : tiltMode ? "切换摇杆" : "切换体感");
        enable(immersiveSwitch, available && (scanning || tiltSensor != null));
        modeButton.setText(scanning ? "清空扫描" : immersive ? (tiltMode ? "切换摇杆" : "切换体感") : tiltMode ? "退出体感" : !alignedMode ? "固定摇杆" : headingFrame == null ? "对齐车头" : "已对齐");
        joystick.setContentDescription(tiltMode ? "体感圆盘，按住倾斜控制，松手停车" : "驾驶摇杆");
        enable(danceShortcut, available);
        danceShortcut.setText(dancing ? "舞蹈中" : "舞蹈");
        enable(photoShortcut, available);
        enable(alarmShortcut, available);
        enable(labShortcut, available);
        enable(scanShortcut, available);
        enable(programShortcut, available);
        enable(moreButton, available || recording != null);
        enable(hornButton, linked && !photoUploading && recording == null);
        enable(musicButton, linked && available && (!probing || musicSupported));
        enable(speed, linked && !busy() && speedReady());
        int displayed = runner != null ? runner.level : dancing ? DanceRoutine.SPEED_LEVEL : speedLevel;
        int pwm = linked && session != null && !automatic ? session.gears.manualPwm() : SpeedSync.pwm(displayed);
        boolean approx = linked && SpeedSync.pwm(displayed) != pwm;
        speedLabel.setTextSize(approx ? 12 : 16);
        speedLabel.setText(!linked || speedReady() ? (approx ? "约 " + displayed + " 档\nPWM " + pwm : displayed + " 档") : "同步中");
        speed.setVisibility(automatic ? View.GONE : View.VISIBLE);
        danceProgress.setMax(runner != null ? runner.count() : DanceRoutine.DURATION_MS);
        danceProgress.setContentDescription(runner != null ? "程序进度" : "舞蹈进度");
        if (!automatic) danceProgress.setProgress(0);
        danceProgress.setVisibility(automatic ? View.VISIBLE : View.GONE);
        avoidanceCell.setEnabled(linked && available && !scanning);
        enable(calibrateButton, linked && available);
        enable(chassisButton, linked && available);
        updateMusicButton();
        updateAlarmButton();
    }

    private void hideReconnect() {
        identity.setClickable(false);
        identity.setFocusable(false);
        identity.setContentDescription(null);
    }

    private void showDisconnected() {
        String name = getPreferences(MODE_PRIVATE).getString("carName", null);
        boolean saved = name != null;
        identity.setClickable(saved);
        identity.setFocusable(saved);
        identity.setContentDescription(saved ? "重连上次的小车 " + name : null);
        linkState.setText(saved ? "重连 " + name + " ›" : "未连接");
        linkState.setTextColor(saved ? MINT : MUTED);
    }

    private void reconnect() {
        if (session != null || pendingPair != null || nearbySearch != null) return;
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, RECONNECT_PERMISSION);
            return;
        }
        String address = getPreferences(MODE_PRIVATE).getString("carAddress", null);
        BluetoothAdapter adapter = bluetoothAdapter();
        try {
            if (adapter != null && adapter.isEnabled()) {
                for (BluetoothDevice device : adapter.getBondedDevices()) {
                    if (device.getAddress().equals(address)) {
                        pairOrConnect(device);
                        return;
                    }
                }
                getPreferences(MODE_PRIVATE).edit().remove("carAddress").remove("carName").apply();
                showLinkIssue("上次的小车已取消配对，请重新选择");
            }
            pickDevice();
        } catch (SecurityException denied) {
            showLinkIssue("请允许附近设备权限");
        }
    }

    private void showLinkIssue(String message) {
        showDisconnected();
        driveState.setText(message);
        driveState.setTextColor(AMBER);
    }

    private void connectOrDisconnect() {
        driveState.setTextColor(MINT);
        if (!linked) driveState.setText(idleMessage());
        if (pendingPair != null) {
            pendingPair.finish(null, "已取消本次连接");
            return;
        }
        if (session != null) {
            disconnect("已断开");
            return;
        }
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] {Manifest.permission.BLUETOOTH_CONNECT}, CONNECT_PERMISSION);
            return;
        }
        pickDevice();
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == RECONNECT_PERMISSION) {
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) reconnect();
            else showLinkIssue("重连需要附近设备权限");
        } else if (request == CONNECT_PERMISSION && results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
            pickDevice();
        } else if (request == CONNECT_PERMISSION) {
            showLinkIssue("连接需要“附近设备”权限");
        } else if (request == SCAN_PERMISSION) {
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED && !isFinishing()) {
                searchNearby();
            } else {
                showLinkIssue("搜索需要蓝牙扫描权限");
            }
        }
    }

    private BluetoothAdapter bluetoothAdapter() {
        BluetoothManager manager = getSystemService(BluetoothManager.class);
        return manager == null ? null : manager.getAdapter();
    }

    private void pickDevice() {
        BluetoothAdapter adapter = bluetoothAdapter();
        if (adapter == null) { showLinkIssue("手机不支持经典蓝牙"); return; }
        try {
            if (!adapter.isEnabled()) {
                new AlertDialog.Builder(this).setMessage("请先打开手机蓝牙。")
                        .setPositiveButton("打开设置", (dialog, which) -> openBluetoothSettings())
                        .setNegativeButton("取消", null).show();
                return;
            }
            List<BluetoothDevice> devices = new ArrayList<>(adapter.getBondedDevices());
            sortBluetoothDevices(devices);
            AlertDialog.Builder picker = new AlertDialog.Builder(this).setTitle("连接蓝牙小车")
                    .setNeutralButton("搜索附近小车", (dialog, which) -> searchNearby())
                    .setNegativeButton("取消", null);
            if (devices.isEmpty()) picker.setMessage("还没有已配对的小车，可以搜索附近的 DLD。");
            else picker.setItems(deviceLabels(devices), (dialog, index) -> pairOrConnect(devices.get(index)));
            picker.show();
        } catch (SecurityException e) { showLinkIssue("请允许附近设备权限"); }
    }

    private void openBluetoothSettings() {
        startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS));
    }

    private void searchNearby() {
        if (nearbySearch != null || pendingPair != null || session != null) return;
        BluetoothAdapter adapter = bluetoothAdapter();
        if (adapter == null) return;
        String permission = Build.VERSION.SDK_INT >= 31 ? Manifest.permission.BLUETOOTH_SCAN
                : Manifest.permission.ACCESS_FINE_LOCATION;
        if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] {permission}, SCAN_PERMISSION);
            return;
        }
        try {
            if (!adapter.isEnabled()) { pickDevice(); return; }
            nearbySearch = new NearbySearch(adapter);
            nearbySearch.start();
        } catch (SecurityException e) {
            if (nearbySearch != null) nearbySearch.close();
            showLinkIssue("请允许蓝牙扫描权限");
        }
    }

    private void sortBluetoothDevices(List<BluetoothDevice> devices) {
        Collections.sort(devices, (a, b) -> {
            String aName = deviceName(a);
            String bName = deviceName(b);
            int carFirst = Boolean.compare("DLD".equalsIgnoreCase(bName), "DLD".equalsIgnoreCase(aName));
            return carFirst != 0 ? carFirst : aName.compareToIgnoreCase(bName);
        });
    }

    private String[] deviceLabels(List<BluetoothDevice> devices) {
        String[] labels = new String[devices.size()];
        for (int i = 0; i < labels.length; i++) {
            BluetoothDevice device = devices.get(i);
            labels[i] = deviceName(device) + "  ·  " + device.getAddress()
                    + (device.getBondState() == BluetoothDevice.BOND_BONDED ? "（已配对）" : "");
        }
        return labels;
    }

    private void registerBluetoothReceiver(BroadcastReceiver receiver, IntentFilter filter) {
        // Bluetooth broadcasts may originate from a privileged app outside the system UID.
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
        else registerReceiver(receiver, filter);
    }

    private String deviceName(BluetoothDevice device) {
        String name = device.getName();
        return name == null || name.isEmpty() ? "蓝牙设备" : name;
    }

    private final class NearbySearch extends BroadcastReceiver {
        final BluetoothAdapter adapter;
        final List<BluetoothDevice> devices = new ArrayList<>();
        final ListView results = new ListView(MainActivity.this);
        final ArrayAdapter<String> labels = new ArrayAdapter<>(MainActivity.this,
                android.R.layout.simple_list_item_1, new ArrayList<>());
        final TextView status = label("正在搜索，请确认小车已开机…", 14, MUTED, false);
        final Runnable timeout = () -> finishScan(true);
        AlertDialog dialog;
        boolean registered;
        boolean scanning;

        NearbySearch(BluetoothAdapter adapter) { this.adapter = adapter; }

        void start() {
            LinearLayout content = column();
            content.setPadding(dp(16), dp(6), dp(16), 0);
            add(content, status, -2, 0);
            add(content, results, 232, 6);
            results.setAdapter(labels);
            results.setOnItemClickListener((parent, view, index, id) -> {
                BluetoothDevice device = devices.get(index);
                close();
                pairOrConnect(device);
            });
            dialog = new AlertDialog.Builder(MainActivity.this).setTitle("搜索附近小车")
                    .setView(content).setPositiveButton("再搜一次", null)
                    .setNeutralButton("蓝牙设置", (d, w) -> openBluetoothSettings())
                    .setNegativeButton("取消", null).create();
            dialog.setOnDismissListener(d -> close());
            dialog.show();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> scan());
            IntentFilter filter = new IntentFilter(BluetoothDevice.ACTION_FOUND);
            filter.addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED);
            registerBluetoothReceiver(this, filter);
            registered = true;
            scan();
        }

        private void scan() {
            if (scanning) return;
            devices.clear();
            labels.clear();
            status.setText("正在搜索，请确认小车已开机…");
            try {
                scanning = adapter.startDiscovery();
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(!scanning);
                if (scanning) bluetoothUi.postDelayed(timeout, SCAN_TIMEOUT_MS);
                else status.setText("暂时无法开始搜索，请确认蓝牙已开启。");
            } catch (SecurityException e) {
                status.setText("请允许蓝牙扫描权限");
            }
        }

        @Override public void onReceive(Context context, Intent intent) {
            if (nearbySearch != this || !scanning) return;
            if (BluetoothAdapter.ACTION_DISCOVERY_FINISHED.equals(intent.getAction())) {
                if (!adapter.isDiscovering()) finishScan(false);
            } else if (BluetoothDevice.ACTION_FOUND.equals(intent.getAction())) {
                BluetoothDevice device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                if (device == null || device.getType() == BluetoothDevice.DEVICE_TYPE_LE) return;
                if (!devices.contains(device)) devices.add(device);
                sortBluetoothDevices(devices);
                labels.clear();
                labels.addAll(deviceLabels(devices));
                status.setText("已找到 " + devices.size() + " 台设备，请选择小车。");
            }
        }

        private void finishScan(boolean cancel) {
            if (!scanning) return;
            scanning = false;
            bluetoothUi.removeCallbacks(timeout);
            if (cancel) {
                try { adapter.cancelDiscovery(); } catch (SecurityException ignored) {}
            }
            if (dialog == null || !dialog.isShowing()) return;
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
            status.setText(devices.isEmpty() ? "没有搜到小车。请确认 DLD 已开机、未被其他手机占用。"
                    : "搜索完成，请选择小车。");
        }

        void close() {
            if (nearbySearch != this) return;
            nearbySearch = null;
            finishScan(true);
            if (registered) unregisterReceiver(this);
            if (dialog != null && dialog.isShowing()) dialog.dismiss();
        }
    }

    private void pairOrConnect(BluetoothDevice device) {
        if (pendingPair != null || session != null) return;
        try {
            if (device.getBondState() == BluetoothDevice.BOND_BONDED) {
                connect(device);
            } else {
                pendingPair = new PendingPair(device);
                pendingPair.start();
            }
        } catch (SecurityException e) {
            if (pendingPair != null) pendingPair.finish(null, "请允许附近设备权限");
            else showLinkIssue("请允许附近设备权限");
        }
    }

    private final class PendingPair extends BroadcastReceiver {
        final BluetoothDevice device;
        final Runnable timeout = () -> finish(null, "配对等待超时，请重新搜索并连接");
        boolean registered;

        PendingPair(BluetoothDevice device) { this.device = device; }

        void start() {
            IntentFilter filter = new IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
            registerBluetoothReceiver(this, filter);
            registered = true;
            hideReconnect();
            linkState.setText("正在配对");
            driveState.setText("请在系统弹窗确认配对");
            connectButton.setText("取消连接");
            bluetoothUi.postDelayed(timeout, PAIR_TIMEOUT_MS);
            int state = device.getBondState();
            if (state == BluetoothDevice.BOND_BONDED) resumeIfPaired();
            else if (state == BluetoothDevice.BOND_NONE && !device.createBond()) {
                finish(null, "未能发起配对，请重新搜索或打开蓝牙设置");
            }
        }

        @Override public void onReceive(Context context, Intent intent) {
            BluetoothDevice changed = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
            if (pendingPair != this || !device.equals(changed)) return;
            int state = device.getBondState();
            if (state == BluetoothDevice.BOND_BONDED) resumeIfPaired();
            else if (state == BluetoothDevice.BOND_NONE &&
                    intent.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, BluetoothDevice.ERROR)
                            == BluetoothDevice.BOND_BONDING) finish(null, "配对已取消或失败，请重试");
        }

        void resumeIfPaired() {
            if (foreground && device.getBondState() == BluetoothDevice.BOND_BONDED) {
                finish(device, "配对成功");
            }
        }

        void finish(BluetoothDevice paired, String status) {
            if (pendingPair != this) return;
            pendingPair = null;
            bluetoothUi.removeCallbacks(timeout);
            if (registered) unregisterReceiver(this);
            if (paired == null) showLinkIssue(status);
            connectButton.setText("连接蓝牙");
            if (paired != null) connect(paired);
        }
    }

    private void connect(BluetoothDevice device) {
        drive = new DriveInput();
        drive.setHeadingMode(alignedMode);
        final Session next = new Session(device, deviceName(device), speedLevel);
        next.pollHeading = alignedMode;
        drive.stop();
        session = next;
        hideReconnect();
        driveState.setTextColor(MINT);
        bluetoothUi.postDelayed(next.connectTimeout, CONNECT_TIMEOUT_MS);
        connectButton.setText("取消连接");
        linkState.setText("正在连接 " + next.name);
        driveState.setText("正在连接 · " + next.name);
        new Thread(next::run, "car-bluetooth-writer").start();
    }

    private void disconnect(String status) {
        finishRecording();
        finishProgram("连接断开 · 程序已停止");
        Session old = session;
        session = null;
        bluetoothUi.removeCallbacks(refreshDance);
        if (chassisDialog != null) chassisDialog.dialog.dismiss();
        drive.stop();
        if (old != null) {
            bluetoothUi.removeCallbacks(old.connectTimeout);
            old.shutdown();
        }
        setLinked(false);
        driveState.setText(status);
        if (status.contains("失败") || status.contains("连接已断开") || status.contains("超时"))
            driveState.setTextColor(AMBER);
        connectButton.setText("连接蓝牙");
    }

    @Override protected void onResume() {
        super.onResume();
        foreground = true;
        pickerOpen = false;
        if (pendingPair != null) pendingPair.resumeIfPaired();
        if (orientationSensor != null) sensors.registerListener(this, orientationSensor, SensorManager.SENSOR_DELAY_GAME);
        if (drivingLayout()) {
            registerTilt();
            if (drivingLayout() && getRequestedOrientation() == ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED)
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
        }
        if (alignedMode && linked && headingFrame == null) driveState.setText("已恢复连接，请重新对齐车头");
    }

    @Override protected void onPause() {
        foreground = false;
        alerts.silence();
        if (nearbySearch != null) nearbySearch.close();
        tilt.reset();
        if (sensors != null) sensors.unregisterListener(this);
        phoneHeadingAt = -1;
        if (session != null) {
            if (pickerOpen) {
                // The system file picker is on top: keep the link, stop the wheels and
                // drop any heading alignment because the phone may be moved meanwhile.
                joystick.reset();
                drive.stop();
                clearAlignment();
            } else {
                disconnect("已断开，回到 App 后可重连");
            }
        }
        super.onPause();
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused && immersive) applyFullScreen();
        if (!focused && linked) {
            finishRecording();
            if (runner != null) finishProgram("失去焦点 · 程序已停止");
            else if (joystick.hasTouch()) stopNow();
        }
    }

    @Override protected void onDestroy() {
        if (pendingPair != null) pendingPair.finish(null, "已取消本次连接");
        if (session != null) disconnect("已断开");
        if (toolDialog != null) toolDialog.dismiss();
        if (labDialog != null) labDialog.dismiss();
        editor.dismiss();
        if (routes != null) routes.dismiss();
        alarmDialog.dismiss();
        super.onDestroy();
    }

    private final class Session implements ProgramRunner.Output {
        volatile boolean sampleLab;
        volatile long labSentAt = -1;
        @Override public void speed(int level) { gears.temporary(level); }
        void restoreManualSpeed() {
            gears.restore();
            automaticSpeed = false;
        }
        @Override public boolean horn() { return actions.offer('H'); }
        final AtomicReference<String> programEffect = new AtomicReference<>();
        @Override public boolean effect(String ascii) {
            boolean allowed = "X".equals(ascii) || ("@M1\n".equals(ascii) && musicSupported && carMelodyReady)
                    || ("@M0\n".equals(ascii) && musicSupported) || ("@PD\n".equals(ascii) && oledPhotoSupported);
            return allowed && !closing && programEffect.compareAndSet(null, ascii);
        }

        final BluetoothDevice device;
        final String name;
        final DriveInput input = drive;
        final Runnable connectTimeout = () -> {
            if (session == this && !linked) disconnect("连接超时 · 请确认小车已开机且未被占用");
        };
        final ArrayBlockingQueue<Character> actions = new ArrayBlockingQueue<>(4);
        volatile BluetoothSocket socket;
        volatile boolean closing;
        volatile boolean pollHeading;
        volatile boolean awaitingImuReady = true;
        final SpeedSync gears;
        volatile boolean automaticSpeed;
        volatile byte[] pendingPhoto;
        volatile boolean cancelPhoto;
        volatile boolean restoreDashboard;
        final AtomicReference<String> chassisCommand = new AtomicReference<>();
        volatile Melody pendingMusic;
        volatile boolean cancelMusic;
        volatile boolean stopMusicRequested;
        volatile MusicTransfer musicTransfer;
        volatile String musicName = "";
        final ArrayBlockingQueue<String> photoReplies = new ArrayBlockingQueue<>(8);
        final ArrayBlockingQueue<String> musicReplies = new ArrayBlockingQueue<>(8);

        Session(BluetoothDevice device, String name, int initialSpeed) {
            this.device = device;
            this.name = name;
            gears = new SpeedSync(initialSpeed);
        }

        void requestSpeed(int value) { gears.select(value); }

        void startPhoto(byte[] pixels) {
            pendingPhoto = pixels;
        }

        void startMusic(Melody melody) {
            musicName = melody.name;
            pendingMusic = melody;
        }

        void shutdown() {
            closing = true;
            // The writer sends S before closing when connected. Close a stuck socket independently.
            new Thread(() -> {
                SystemClock.sleep(220);
                closeSocket();
            }, "car-bluetooth-close").start();
        }

        void run() {
            try {
                socket = device.createInsecureRfcommSocketToServiceRecord(SERIAL_SERVICE);
                if (closing) return;
                socket.connect();
                OutputStream out = socket.getOutputStream();
                if (closing) { out.write('S'); return; }
                out.write('S');
                gears.probe();
                out.write("@V?\n".getBytes(StandardCharsets.US_ASCII));
                out.write('D');
                out.write('G');
                out.write('K');
                out.write("@Q?\n".getBytes(StandardCharsets.US_ASCII));
                out.write("@J?\n".getBytes(StandardCharsets.US_ASCII));
                out.write("@B?\n".getBytes(StandardCharsets.US_ASCII));
                out.write("@M?\n".getBytes(StandardCharsets.US_ASCII));
                out.write("@P?\n".getBytes(StandardCharsets.US_ASCII));
                out.write("@E?\n".getBytes(StandardCharsets.US_ASCII));
                runOnUiThread(() -> {
                    if (session != this || closing) return;
                    bluetoothUi.removeCallbacks(connectTimeout);
                    setLinked(true);
                    linkState.setText("已连接 · " + name);
                    connectButton.setText("断开连接");
                    driveState.postDelayed(() -> {
                        if (session == this && linked) {
                            probing = false;
                            if (gears.legacyFallback() && joystickSupported) driveState.setText(idleMessage());
                            if ("检测中".contentEquals(imuState.getText()))
                                reportImuIssue("未响应", "未收到 IMU 状态 · 请检查连接");
                            if ("检测中".contentEquals(avoidanceButton.getText())) avoidanceButton.setText("未知");
                            updateDriveControls();
                            if (!joystickSupported && !busy()) driveState.setText(idleMessage());
                        }
                    }, 1800);
                });
                new Thread(this::read, "car-bluetooth-reader").start();
                long imuPollAt = 0;
                long lastHeadingPoll = SystemClock.elapsedRealtime();
                long lastRangePoll = lastHeadingPoll;
                long lastLockPoll = lastHeadingPoll;
                long lastLabPoll = -1;
                PhotoTransfer transfer = null;
                int lastMusicPercent = -1;
                while (!closing) {
                    if (cancelPhoto) {
                        cancelPhoto = false;
                        pendingPhoto = null;
                        transfer = null;
                        out.write('S');
                        reportPhoto("已取消传图");
                    }
                    String command, speedCommand;
                    synchronized (input) {
                        long tick = SystemClock.elapsedRealtime();
                        command = input.next(tick);
                        speedCommand = gears.next(tick, !automaticSpeed && transfer == null && musicTransfer == null);
                    }
                    if ("S".equals(command)) {
                        out.write('S');
                        command = null;
                    }
                    if (speedCommand != null) out.write(speedCommand.getBytes(StandardCharsets.US_ASCII));
                    if (command != null) out.write(command.getBytes(StandardCharsets.US_ASCII));
                    if (closing) break;
                    byte[] image = pendingPhoto;
                    if (image != null) {
                        pendingPhoto = null;
                        photoReplies.clear();
                        actions.clear();
                        transfer = new PhotoTransfer(image);
                    }
                    if (transfer != null) {
                        try {
                            String reply = photoReplies.poll();
                            if (reply != null && transfer.accept(reply)) {
                                transfer = null;
                                reportPhoto("照片已发送到 OLED");
                            } else if (reply != null && transfer.sentBlocks() % 8 == 0) {
                                int progress = transfer.sentBlocks() * 100 / PhotoTransfer.BLOCKS;
                                runOnUiThread(() -> {
                                    if (session == this && photoUploading) driveState.setText("正在发送照片 " + progress + "%");
                                });
                            }
                            if (transfer != null) {
                                String packet = transfer.packet(SystemClock.elapsedRealtime());
                                if (packet != null) out.write(packet.getBytes(StandardCharsets.US_ASCII));
                            }
                        } catch (IOException e) {
                            transfer = null;
                            out.write('S');
                            reportPhoto("传图未完成，请确认小车已停车、OLED 已连接");
                        }
                        SystemClock.sleep(10);
                        continue;
                    }
                    if (cancelMusic) {
                        cancelMusic = false;
                        pendingMusic = null;
                        musicTransfer = null;
                        out.write('S');
                        reportMusic("已取消音乐上传");
                    }
                    if (stopMusicRequested) {
                        stopMusicRequested = false;
                        out.write("@M0\n".getBytes(StandardCharsets.US_ASCII));
                    }
                    Melody melody = pendingMusic;
                    if (melody != null && musicTransfer == null) {
                        pendingMusic = null;
                        musicReplies.clear();
                        musicTransfer = new MusicTransfer(melody.notes);
                        lastMusicPercent = -1;
                    }
                    MusicTransfer sending = musicTransfer;
                    if (sending != null) {
                        try {
                            String reply = musicReplies.poll();
                            if (reply != null && sending.accept(reply)) {
                                musicTransfer = null;
                                sending = null;
                                reportMusic("正在播放：" + musicName);
                            }
                            if (sending != null) {
                                String packet = sending.packet(SystemClock.elapsedRealtime());
                                if (packet != null) out.write(packet.getBytes(StandardCharsets.US_ASCII));
                                int percent = sending.percent();
                                if (percent != lastMusicPercent) {
                                    lastMusicPercent = percent;
                                    reportMusicProgress(percent);
                                }
                            }
                        } catch (IOException e) {
                            musicTransfer = null;
                            pendingMusic = null;
                            reportMusic("音乐发送失败，请重试");
                        }
                        SystemClock.sleep(10);
                        continue;
                    }
                    String effect = programEffect.getAndSet(null);
                    if (effect != null) out.write(effect.getBytes(StandardCharsets.US_ASCII));
                    String tuning = chassisCommand.getAndSet(null);
                    if (tuning != null) {
                        out.write(tuning.getBytes(StandardCharsets.US_ASCII));
                    }
                    if (restoreDashboard) {
                        restoreDashboard = false;
                        out.write("@PD\n".getBytes(StandardCharsets.US_ASCII));
                    }
                    Character action = actions.poll();
                    if (action != null) {
                        out.write(action);
                        if (action == 'C') imuPollAt = SystemClock.elapsedRealtime() + 2600;
                    }
                    long now = SystemClock.elapsedRealtime();
                    // Keep at most one compact sample outstanding. While it is fresh it
                    // replaces the verbose G/D/K replies on the 9600-baud serial link.
                    if (sampleLab && now - lastLabPoll >= 200 &&
                            (labSentAt < 0 || now - labSentAt >= 750)) {
                        lastLabPoll = labSentAt = now;
                        out.write("@E\n".getBytes(StandardCharsets.US_ASCII));
                    } else if ((imuPollAt != 0 && now >= imuPollAt) ||
                            (pollHeading && !sampleLab && now - lastHeadingPoll >= 130) ||
                            (awaitingImuReady && now - lastHeadingPoll >= 1000)) {
                        out.write('G');
                        lastHeadingPoll = now;
                        if (now >= imuPollAt) imuPollAt = 0;
                    } else if (!sampleLab && now - lastRangePoll >= CarStatus.RANGE_POLL_MS) {
                        out.write('D');
                        lastRangePoll = now;
                    } else if (!sampleLab && now - lastLockPoll >= CarStatus.LOCK_POLL_MS) {
                        out.write('K');
                        lastLockPoll = now;
                    }
                    SystemClock.sleep(input.isMoving() ? 10 : 18);
                }
                out.write('S');
            } catch (IOException | SecurityException e) {
                reportClosed();
            } finally { closeSocket(); }
        }

        void read() {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII))) {
                String line;
                while (!closing && (line = reader.readLine()) != null) {
                    if (line.equals("PIC=BEGIN") || line.startsWith("PIC=ACK ") || line.equals("PIC=SHOWN")
                            || line.equals("PIC=BUSY") || line.equals("PIC=ABORT")) {
                        photoReplies.offer(line);
                        continue;
                    }
                    if (line.startsWith("MUSIC=") && musicTransfer != null) {
                        musicReplies.offer(line);
                        continue;
                    }
                    String message = line;
                    long receivedAt = SystemClock.elapsedRealtime();
                    runOnUiThread(() -> { if (session == this && linked) receive(message, receivedAt); });
                }
            } catch (IOException ignored) {
                // Reading ends when the peer disconnects or the socket is closed.
            } finally {
                if (!closing) { closeSocket(); reportClosed(); }
            }
        }

        void reportPhoto(String status) {
            runOnUiThread(() -> { if (session == this && photoUploading) endPhoto(status); });
        }

        void reportMusicProgress(int percent) {
            runOnUiThread(() -> {
                if (session == this && musicSending && linked) driveState.setText("正在发送旋律 " + percent + "%");
            });
        }

        void reportMusic(String status) {
            runOnUiThread(() -> { if (session == this) endMusic(status); });
        }

        void reportClosed() {
            runOnUiThread(() -> {
                if (session == this) disconnect(linked ? "蓝牙连接已断开" : "连接失败，请关闭其他蓝牙串口 App 后重试");
            });
        }

        void closeSocket() {
            BluetoothSocket active = socket;
            if (active != null) {
                try { active.close(); } catch (IOException ignored) {}
            }
        }
    }

    private void applySample(LabSample s) {
        lab.accept(s);
        tiltGauge.accept(s);
        long time = s.receivedAt;
        if (runner != null && time > programFeedbackAt) programFeedbackAt = time;
        if (scanning) {
            scanPlot.accept(s);
            if (s.has(LabSample.AUTO)) stopNow();
        }
        if (s.has(LabSample.AUTO) && runner != null) finishProgram("机身自动模式启动 · 已中止程序");
        if (s.has(LabSample.IMU) != carImuReady) receive(s.has(LabSample.IMU) ? "imu=READY" : "imu=FAULT", time);
        if (alignedMode && carImuReady) receive("yaw_deg10=" + s.yaw10, time);
        boolean wasLocked = carStatus.locked();
        carStatus.accept(s);
        guardScan(SystemClock.elapsedRealtime());
        applyStatus(wasLocked);
        displayAvoidance(s.has(LabSample.AVOIDANCE));
    }

    private void applyStatus(boolean wasLocked) {
        if (wasLocked != carStatus.locked()) {
            if (carStatus.locked()) interruptMotion("机身停车键已锁定");
            else if (!busy()) driveState.setText("已解锁 · 请重新推杆");
            updateDriveControls();
        }
        updateCarStatus(SystemClock.elapsedRealtime());
    }

    private void displayAvoidance(boolean enabled) {
        String label = enabled ? "已开启" : "已关闭";
        if (label.contentEquals(avoidanceButton.getText())) return;
        avoidanceButton.setText(label);
        avoidanceButton.setTextColor(enabled ? MINT : AMBER);
        avoidanceCell.setContentDescription(enabled ? "防撞已开启，点按关闭" : "防撞已关闭，点按开启");
    }

    private boolean speedReady() { return session != null && session.gears.ready(); }

    private void syncSpeed(String message, int raw, long now) {
        Session owner = session;
        if (owner == null || !linked) return;
        boolean external = message.startsWith("manual_speed=");
        if (draggingSpeed && raw != 0 && !(scanning && raw > SpeedSync.pwm(4))) return;
        if (owner.automaticSpeed && !external) return;
        int before = owner.gears.manualPwm();
        boolean first = !owner.gears.ready();
        synchronized (drive) {
            if (external && owner.automaticSpeed) {
                if (runner != null) finishProgram("机身调速 · 已停止程序");
                else finishDance("机身调速 · 已停止舞蹈");
            }
            if (!owner.gears.accept(message, raw, now)) return;
            if (!first && !external && raw == before) return;
            if (raw == 0 || (scanning && raw > SpeedSync.pwm(4))) {
                finishRecording();
                joystick.reset();
                drive.stop();
                if (scanning) {
                    gearBeforeScan = 0;
                    scanOriginalPwm = 0;
                    if (raw > 0) {
                        owner.gears.select(0);
                        raw = 0;
                    }
                }
            }
        }
        speedLevel = SpeedSync.gear(raw);
        speed.setProgress(speedLevel);
        updateDriveControls();
        if (!busy() && !joystick.hasTouch() && (first || raw == 0 || before == 0)) driveState.setText(idleMessage());
    }

    private void receive(String message, long receivedAt) {
        int raw = SpeedSync.parse(message);
        if (raw >= 0) {
            syncSpeed(message, raw, receivedAt);
            return;
        }
        if (message.equals("LAB=1")) {
            labSupported = true;
            lab.setLink(linked, true);
            tiltGauge.setLink(linked, true);
            updateSampling();
            return;
        }
        if (message.startsWith("TEL=")) {
            if (labSupported && session != null) {
                long sent = session.labSentAt;
                session.labSentAt = -1;
                LabSample sample = LabSample.parse(message, receivedAt,
                        sent >= 0 && receivedAt >= sent ? receivedAt - sent : -1);
                if (sample != null) applySample(sample);
            }
            return;
        }
        if (runner == null && message.equals("TURN DONE")) {
            drive.finishTurn();
            if (!busy() && !joystick.hasTouch()) driveState.setText("转向完成");
            return;
        }
        if (runner != null && message.startsWith("TURN ")) {
            runner.reply(message, receivedAt);
            return;
        }
        if (chassisDialog != null) chassisDialog.receive(message);
        boolean wasLocked = carStatus.locked();
        if (carStatus.accept(message, receivedAt)) applyStatus(wasLocked);
        if (message.startsWith("HEADING STOP:") || message.startsWith("OBSTACLE:") ||
                message.startsWith("BLOCKED") || message.startsWith("RANGE FAULT")) {
            interruptMotion(message.startsWith("HEADING STOP:") ?
                    "偏航过大 · 已取消操作" : "前进已取消 · 请重新推杆");
        }
        if (message.equals("PIC=1")) {
            oledPhotoSupported = true;
        } else if (message.equals("PIC=DASH")) {
            driveState.setText("已恢复 OLED 仪表盘");
        } else if (message.startsWith("yaw_deg10=")) {
            if (!alignedMode || !carImuReady) return;
            try {
                carYawTenths = Integer.parseInt(message.substring("yaw_deg10=".length()).trim());
            } catch (NumberFormatException ignored) { return; }
            carHeadingAt = receivedAt;
            long now = SystemClock.elapsedRealtime();
            if (aligning && receivedAt >= alignRequestedAt &&
                    freshHeading(phoneHeadingAt, now) && freshHeading(carHeadingAt, now)) {
                headingFrame = new HeadingFrame(phoneAzimuth, carYawTenths);
                aligning = false;
                updateDriveControls();
                driveState.setText("已对齐 · 沿车头箭头前进");
            }
            refreshHeading();
        } else if (message.equals("JOY=1")) {
            // Only remember a verified car, not any device accepting an RFCOMM socket.
            if (!joystickSupported && session != null && session.device != null) {
                getPreferences(MODE_PRIVATE).edit().putString("carAddress", session.device.getAddress())
                        .putString("carName", session.name).apply();
            }
            joystickSupported = true;
            updateDriveControls();
            if (!busy()) driveState.setText(idleMessage());
        } else if (message.equals("TURN_ANGLE=1")) {
            customTurnSupported = true;
        } else if (message.equals("TURN_HEARTBEAT=1")) {
            turnHeartbeat = true;
            drive.setProtectedTurns(true);
        } else if (message.equals("ALARM=1")) {
            alarmSupported = true;
            updateAlarmButton();
        } else if (message.equals("ALARM=ON") || message.equals("ALARM=OFF")) {
            drive.markAlarm(message.endsWith("ON"));
            if (alarmDialog.isShowing() && !busy()) {
                driveState.setText(drive.isAlarmOn() ? "近距报警已开启" : "近距报警已关闭");
            }
            updateAlarmButton();
        } else if (message.startsWith("ALARM_CM=")) {
            try {
                int cm = Integer.parseInt(message.substring("ALARM_CM=".length()).trim());
                if (cm >= DriveInput.ALARM_MIN_CM && cm <= DriveInput.ALARM_MAX_CM) {
                    alarmDistanceSupported = true;
                    if (!alarmDragging) {
                        boolean accepted = drive.markAlarmDistance(cm);
                        alarmDistanceCm = drive.alarmDistance();
                        if (accepted) alarmDistance.setProgress(alarmDistanceCm - DriveInput.ALARM_MIN_CM);
                        updateAlarmButton();
                    }
                }
            } catch (NumberFormatException ignored) {}
        } else if (message.equals("ALARM_HIT=1") || message.equals("ALARM_HIT=0")) {
            drive.markAlarmHit(message.endsWith("1"));
            updateAlarmButton();
        } else if (message.startsWith("ALARM_DIST=")) {
            try {
                int cm = Integer.parseInt(message.substring("ALARM_DIST=".length()).trim());
                if (cm >= 0 && cm <= 1000) {
                    drive.markAlarmHitDistance(cm);
                    updateAlarmButton();
                }
            } catch (NumberFormatException ignored) {}
        } else if (message.equals("MUSIC=1")) {
            musicSupported = true;
            updateDriveControls();
        } else if (message.startsWith("MUSIC_NOTES=")) {
            try { carMelodyReady = Integer.parseInt(message.substring("MUSIC_NOTES=".length()).trim()) > 0; }
            catch (NumberFormatException invalid) { carMelodyReady = false; }
        } else if (message.equals("MUSIC=EMPTY")) {
            carMelodyReady = false;
            if (runner != null) finishProgram("小车没有已上传的曲目 · 程序已停止");
        } else if (message.equals("MUSIC=DONE")) {
            musicPlaying = false;
            musicStopping = false;
            updateMusicButton();
            if (!busy()) driveState.setText("音乐播放完毕");
        } else if (message.equals("MUSIC=STOPPED")) {
            musicPlaying = false;
            musicStopping = false;
            updateMusicButton();
            if (!busy()) driveState.setText("已停止播放");
        } else if (message.startsWith("MUSIC_STATE=")) {
            boolean playing = message.endsWith("PLAYING");
            if (musicPlaying != playing || (!playing && musicStopping)) {
                musicPlaying = playing;
                if (!playing) musicStopping = false;
                updateMusicButton();
            }
        } else if (message.startsWith("MUSIC=PLAY")) {
            carMelodyReady = true;
            musicPlaying = true;
            musicSending = false;
            musicStopping = false;
            updateDriveControls();
            if (!busy()) driveState.setText("正在播放音乐");
        } else if (message.equals("avoidance=ON") || message.equals("avoidance=OFF")) {
            displayAvoidance(message.endsWith("ON"));
        }
        else if (message.equals("imu=READY") || message.equals("IMU READY")) {
            boolean justReady = !carImuReady;
            carImuReady = true;
            if (session != null) session.awaitingImuReady = false;
            imuState.setTextColor(MINT);
            imuState.setText("已就绪");
            if (justReady) {
                updateDriveControls();
                if (!busy()) driveState.setText(idleMessage());
            }
        }
        else if (message.startsWith("IMU CAL:") || message.equals("imu=CAL")) {
            reportImuIssue("校准中", "校准中 · 请保持静止");
        } else if (message.equals("imu=KEEP STILL")) {
            reportImuIssue("未校准", "请放稳小车 · 在工具中重新校准");
        } else if (message.startsWith("IMU MISSING") || message.equals("imu=MISSING")) {
            reportImuIssue("未检测到", "请检查 IMU 接线后重新校准");
        } else if (message.equals("imu=FAULT")) {
            reportImuIssue("读取异常", "IMU 读取异常 · 请检查传感器连接");
        } else if (message.startsWith("IMU STOP") || message.startsWith("IMU NOT READY") ||
                message.startsWith("imu=")) {
            reportImuIssue("未就绪", "IMU 未就绪 · 可在工具中校准");
        }
        else if (message.equals("TURN LINK LOST")) {
            driveState.setText("转向心跳中断，已停车");
        } else if (message.startsWith("TURN STOP:")) {
            driveState.setText("转向中止，请检查履带或校准 IMU");
        } else if (message.equals("TURN SPEED ZERO")) {
            driveState.setText("当前速度为 0，请先调高档位");
        } else if (message.startsWith("TURN REJECTED:")) {
            driveState.setText("无法转向，请检查 IMU 或机身锁定");
        }
        else if (message.equals("TURN BUSY")) driveState.setText("本次转向仍在进行");
    }

    private void interruptMotion(String reason) {
        finishRecording();
        joystick.reset();
        if (runner != null) finishProgram("程序已停止 · " + reason);
        else if (drive.isDancing()) finishDance("舞蹈已停止 · " + reason);
        else if (!photoUploading && !musicSending) {
            drive.stop();
            driveState.setText(reason);
        }
    }

    private void reportImuIssue(String status, String hint) {
        invalidateCarHeading();
        imuHint = hint;
        imuState.setTextColor(status.equals("校准中") ? MUTED : AMBER);
        imuState.setText(status);
        if (!busy() && joystickSupported && !hint.contentEquals(driveState.getText()))
            driveState.setText(hint);
    }

    private void invalidateCarHeading() {
        if (carImuReady) {
            carImuReady = false;
            if (runner != null || drive.isDancing() || joystick.hasTouch()) interruptMotion("IMU 未就绪");
            else if (!busy()) drive.stop();
            updateDriveControls();
        }
        if (session != null) session.awaitingImuReady = true;
        carHeadingAt = -1;
        updateCarStatus(SystemClock.elapsedRealtime());
        if (alignedMode && (headingFrame != null || aligning)) {
            clearAlignment();
            driveState.setText("等待 IMU 就绪后重新对齐");
        }
    }

    private final class Joystick extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private Shader knobFill, dialFill;
        private float x, y;
        private int pointer = -1;

        Joystick() { super(MainActivity.this); setContentDescription("驾驶摇杆"); }

        private float radius() { return Math.max(1f, Math.min(getWidth(), getHeight()) / 2f - dp(9)); }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            setMeasuredDimension(MeasureSpec.getSize(widthSpec), resolveSize(getSuggestedMinimumHeight(), heightSpec));
        }

        @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
            float grip = radius() * (tiltMode ? 0.48f : 0.33f);
            knobFill = new LinearGradient(-grip, -grip, grip, grip,
                    0xffe1ffba, 0xffa3d373, Shader.TileMode.CLAMP);
            dialFill = new RadialGradient(width / 2f, height / 2f, radius(),
                    0xff2f4937, BG, Shader.TileMode.CLAMP);
        }

        void reset() {
            tilt.release();
            if (drivingLayout()) tiltGauge.input(false, 0, 0);
            pointer = -1;
            x = y = 0;
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
            invalidate();
        }

        boolean hasTouch() { return pointer != -1; }
        boolean outsideReleaseZone() { return Math.hypot(x, y) >= 0.20; }

        @Override protected void onDraw(Canvas canvas) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f, radius = radius();
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0x3576977d);
            float pitch = Math.max(dp(14), radius / 5f);
            for (float y = cy % pitch; y < getHeight(); y += pitch) {
                for (float x = cx % pitch; x < getWidth(); x += pitch) {
                    canvas.drawCircle(x, y, dp(1), paint);
                }
            }
            paint.setColor(PANEL);
            canvas.drawCircle(cx, cy, radius + dp(4), paint);
            paint.setShader(dialFill);
            canvas.drawCircle(cx, cy, radius, paint);
            paint.setShader(null);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(1));
            paint.setColor(0xff65806b);
            canvas.drawCircle(cx, cy, radius, paint);
            paint.setColor(STROKE);
            canvas.drawCircle(cx, cy, radius * 0.63f, paint);
            canvas.drawLine(cx - radius * 0.62f, cy, cx + radius * 0.62f, cy, paint);
            canvas.drawLine(cx, cy - radius * 0.62f, cx, cy + radius * 0.62f, paint);
            canvas.save();
            for (int tick = 0; tick < 48; tick++) {
                boolean major = tick % 6 == 0;
                paint.setColor(major ? COCKPIT_MUTED : 0xff637e69);
                canvas.drawLine(cx, cy - radius * 0.96f, cx, cy - radius * (major ? 0.89f : 0.93f), paint);
                canvas.rotate(7.5f, cx, cy);
            }
            canvas.restore();
            float inset = radius * 0.76f;
            float arrowSize = Math.min(dp(8), radius * 0.074f);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(dp(2));
            if (!alignedMode) {
                paint.setColor(MINT);
                canvas.drawArc(cx - radius, cy - radius, cx + radius, cy + radius, -100, 20, false, paint);
            }
            canvas.save();
            if (!alignedMode) {
                for (int direction = 0; direction < 4; direction++) {
                    paint.setColor(direction == 0 ? MINT : COCKPIT_MUTED);
                    drawChevron(canvas, cx, cy - inset, arrowSize);
                    canvas.rotate(90, cx, cy);
                }
            } else if (headingReady(SystemClock.elapsedRealtime())) {
                canvas.rotate((float) carArrow, cx, cy);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(MINT);
                canvas.drawCircle(cx, cy - inset, arrowSize * 1.75f, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setColor(COCKPIT);
                drawChevron(canvas, cx, cy - inset, arrowSize);
                canvas.drawLine(cx, cy - inset - arrowSize / 2, cx, cy - inset + arrowSize, paint);
            }
            canvas.restore();
            float dx = x * radius * 0.59f, dy = y * radius * 0.59f;
            if (x != 0 || y != 0) {
                float angle = (float) Math.toDegrees(Math.atan2(y, x));
                paint.setColor(MINT);
                paint.setStrokeWidth(dp(4));
                canvas.drawArc(cx - radius, cy - radius, cx + radius, cy + radius,
                        angle - 16, 32, false, paint);
                canvas.drawLine(cx, cy, cx + dx, cy + dy, paint);
            }
            paint.setStyle(Paint.Style.FILL);
            canvas.save();
            canvas.translate(tiltMode ? cx : cx + dx, tiltMode ? cy : cy + dy);
            float grip = radius * (tiltMode ? 0.48f : 0.33f);
            paint.setColor(0x90101810);
            canvas.drawCircle(0, dp(4), grip + dp(3), paint);
            paint.setColor(0x25c9f78c);
            canvas.drawCircle(0, 0, grip + dp(9), paint);
            paint.setColor(0x66c9f78c);
            canvas.drawCircle(0, 0, grip + dp(3), paint);
            paint.setAlpha(255);
            paint.setShader(knobFill);
            canvas.drawCircle(0, 0, grip, paint);
            paint.setShader(null);
            paint.setColor(0xff283e25);
            paint.setStyle(Paint.Style.FILL);
            if (tiltMode) {
                paint.setTextSize(Math.min(dp(16), grip * 0.49f));
                paint.setTextAlign(Paint.Align.CENTER);
                paint.setTypeface(Typeface.DEFAULT_BOLD);
                canvas.drawText(hasTouch() ? "松手停" : "按住", 0, -(paint.ascent() + paint.descent()) / 2, paint);
                canvas.restore();
                return;
            }
            for (int row = -1; row <= 1; row++) {
                for (int col = -1; col <= 1; col++) {
                    canvas.drawCircle(col * grip * 0.24f, row * grip * 0.24f, grip * 0.055f, paint);
                }
            }
            canvas.restore();
        }

        private void drawChevron(Canvas canvas, float cx, float cy, float size) {
            canvas.drawLine(cx - size, cy + size / 2, cx, cy - size / 2, paint);
            canvas.drawLine(cx, cy - size / 2, cx + size, cy + size / 2, paint);
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (!isEnabled() || !manualReady()) return false;
            int index = event.getActionIndex();
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (alignedMode && !headingReady(SystemClock.elapsedRealtime())) {
                        driveState.setText("请放平手机，等待车头箭头");
                        return false;
                    }
                    if (scanning) {
                        scanHoldAt = SystemClock.elapsedRealtime();
                        if (!scanPlot.scan.canTurn(scanHoldAt) || carStatus.motionBlockReason(scanHoldAt, false) != null) {
                            driveState.setText("请等待车况就绪并保持车身静止");
                            return false;
                        }
                    }
                    float dx = event.getX() - getWidth() / 2f;
                    float dy = event.getY() - getHeight() / 2f;
                    if (Math.hypot(dx, dy) > radius()) return false;
                    if (tiltMode) {
                        if (!tilt.begin(SystemClock.elapsedRealtime())) {
                            driveState.setText("请放平手机后重新按住");
                            return false;
                        }
                        drive.stop();
                        driveState.setText("体感已就绪 · 倾斜控制");
                    }
                    audioRequest++;
                    pointer = event.getPointerId(index);
                    getParent().requestDisallowInterceptTouchEvent(true);
                    if (!tiltMode) track(event.getX(index), event.getY(index));
                    else {
                        tiltGauge.input(true, 0, 0);
                        performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY);
                        invalidate();
                    }
                    return true;
                case MotionEvent.ACTION_MOVE:
                    int active = event.findPointerIndex(pointer);
                    if (active >= 0) {
                        if (!tiltMode) track(event.getX(active), event.getY(active));
                        else if (Math.hypot(event.getX(active) - getWidth() / 2f,
                                event.getY(active) - getHeight() / 2f) > radius()) {
                            drive.stop();
                            reset();
                            driveState.setText(idleMessage());
                        }
                    } else if (hasTouch()) {
                        drive.stop();
                        reset();
                    }
                    return true;
                case MotionEvent.ACTION_POINTER_UP:
                    if (pointer != event.getPointerId(index)) return true;
                    // Fall through when the active finger lifts.
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (pointer == -1) return true;
                    if (drivingLayout()) tiltGauge.brake();
                    if (tiltMode) drive.stop();
                    else drive.release();
                    captureInput(SystemClock.elapsedRealtime());
                    reset();
                    driveState.setText(idleMessage());
                    return true;
                default: return true;
            }
        }

        private void track(float touchX, float touchY) {
            float dx = (touchX - getWidth() / 2f) / radius();
            float dy = (touchY - getHeight() / 2f) / radius();
            float scale = Math.max(1f, (float) Math.hypot(dx, dy));
            if (scanning) {
                // Scanning never generates translation, even for diagonal touches.
                steer(Math.abs(dx) < 0.3f ? 0 : Math.max(-.65f, Math.min(.65f, dx)), 0);
            } else steer(dx / scale, dy / scale);
        }

        private void steer(float horizontal, float vertical) {
            x = horizontal;
            y = vertical;
            drive.moveOnScreen(x, y, SystemClock.elapsedRealtime());
            if (resetRejectedGesture()) return;
            captureInput(SystemClock.elapsedRealtime());
            if (drivingLayout()) tiltGauge.input(true, x, y);
            String message = scanning ? (drive.isMoving() ? "手控旋转 · 松手停稳后采样" : idleMessage())
                    : tiltMode ? (drive.isMoving() ? "体感控制中 · 松手停车" : "体感已就绪 · 倾斜控制")
                    : drive.isMoving() ? "摇杆控制中 · 松手停车" : idleMessage();
            if (!message.contentEquals(driveState.getText())) driveState.setText(message);
            invalidate();
        }
    }
}
