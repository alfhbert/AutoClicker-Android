package com.gugugu.autoclicker;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.InputType;
import android.text.TextUtils;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

public class MainActivity extends Activity {

    private static final int REQ_NOTIFICATION = 11;
    private static final int COLOR_OK = 0xFF35E0B0;
    private static final int COLOR_BAD = 0xFFFF5C5C;
    private static final int COLOR_WARN = 0xFFF5A623;
    private static final int COLOR_FAINT = 0xFF5E6B78;
    private static final int COLOR_DIM = 0xFF93A1AE;
    private static final long UI_REFRESH_MS = 300L;
    /** 从首页点录制/复现：先退到后台，等用户切到目标应用再开始。 */
    private static final long SWITCH_DELAY_MS = 5000L;
    private static final int DELAY_NONE = 0;
    private static final int DELAY_POWER = 1;
    private static final int DELAY_RERECORD = 2;
    private static final int DELAY_CLICK_START = 3;

    private View scroll;
    private TextView tvFloorState;
    private TextView tvFloorUnit;
    private TextView tvFloorRate;
    private TextView tvTestDetail;
    private TextView tvRunNote;

    private TextView btnFloating;
    private TextView btnCalibrateMain;
    private TextView btnSettings;
    private TextView tvChartStats;
    private LatencyChartView chartMain;

    private TextView tvRecordState;
    private TextView btnHomeModeClick;
    private TextView btnHomeModeRecord;
    private TextView btnPower;
    private TextView btnRerecord;
    private TextView tvRepeat;
    private TextView tvSpeed;
    private View rowRepeat;
    private View rowSpeed;
    /** 倍率 −/＋ 按住连发：长按 420 ms 后每 70 ms 走一步 0.05×；短按仍由 OnClickListener 走一步。 */
    private static final long SPEED_REPEAT_DELAY_MS = 420L;
    private static final long SPEED_REPEAT_INTERVAL_MS = 70L;
    private int speedRepeatDir;
    private boolean speedRepeatFired;
    private int pendingAction = DELAY_NONE;
    /** 倒计时期间要显示的动作名：连点 / 录制 / 复现。 */
    private String pendingLabel = "";
    private long pendingEndAt;
    private String scriptRawCache;
    private RecordedScript scriptCache;
    /** 上一次画到主开关上的样式（0 开启 / 1 停止中），避免 300 ms 刷新反复重设背景。 */
    private int powerStyle = -1;

    private final Runnable pendingActionTask = new Runnable() {
        @Override
        public void run() {
            int action = pendingAction;
            pendingAction = DELAY_NONE;
            pendingLabel = "";
            if (action == DELAY_POWER) {
                FloatingPanelService.startRecordMode(MainActivity.this);
            } else if (action == DELAY_RERECORD) {
                FloatingPanelService.startNewRecording(MainActivity.this);
            } else if (action == DELAY_CLICK_START) {
                FloatingPanelService.startClickingAction(MainActivity.this);
            }
            refreshRecordUi();
        }
    };

    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final LatencyTrace trace = LatencyTrace.shared();

    private final SharedPreferences.OnSharedPreferenceChangeListener prefListener =
            new SharedPreferences.OnSharedPreferenceChangeListener() {
                @Override
                public void onSharedPreferenceChanged(SharedPreferences sharedPreferences, String key) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (!isFinishing()) {
                                refreshFloorLabel();
                            }
                        }
                    });
                }
            };

    /** 首页数值跟着运行时走：每 300 ms 刷一次下限、曲线和统计。 */
    private final Runnable uiTick = new Runnable() {
        @Override
        public void run() {
            refreshReadiness();
            refreshFloatingButton();
            refreshRecordUi();
            updateChartStats();
            chartMain.invalidate();
            uiHandler.postDelayed(this, UI_REFRESH_MS);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        scroll = findViewById(R.id.scroll);
        tvFloorState = findViewById(R.id.tv_floor_state);
        tvFloorUnit = findViewById(R.id.tv_floor_unit);
        tvFloorRate = findViewById(R.id.tv_floor_rate);
        tvTestDetail = findViewById(R.id.tv_test_detail);
        tvRunNote = findViewById(R.id.tv_run_note);
        tvChartStats = findViewById(R.id.tv_chart_stats);
        btnSettings = findViewById(R.id.btn_settings);
        chartMain = findViewById(R.id.chart_main);
        btnFloating = findViewById(R.id.btn_start);
        btnCalibrateMain = findViewById(R.id.btn_calibrate_main);
        tvRecordState = findViewById(R.id.tv_record_state);
        btnHomeModeClick = findViewById(R.id.btn_home_mode_click);
        btnHomeModeRecord = findViewById(R.id.btn_home_mode_record);
        btnPower = findViewById(R.id.btn_power);
        btnRerecord = findViewById(R.id.btn_rerecord);
        tvRepeat = findViewById(R.id.tv_repeat);
        tvSpeed = findViewById(R.id.tv_speed);
        rowRepeat = findViewById(R.id.row_repeat);
        rowSpeed = findViewById(R.id.row_speed);

        chartMain.setTrace(trace);
        chartMain.setActive(false);

        btnSettings.setOnClickListener(v ->
                startActivity(new Intent(this, SettingsActivity.class)));
        btnFloating.setOnClickListener(v -> toggleFloatingPanel());
        btnCalibrateMain.setOnClickListener(v -> startCalibration());
        btnHomeModeClick.setOnClickListener(v -> switchHomeMode(AppConfig.MODE_CLICK));
        btnHomeModeRecord.setOnClickListener(v -> switchHomeMode(AppConfig.MODE_RECORD));
        btnPower.setOnClickListener(v -> onPowerClicked());
        btnRerecord.setOnClickListener(v -> onRerecordClicked());
        findViewById(R.id.btn_repeat_minus).setOnClickListener(v -> changeRepeat(-1));
        findViewById(R.id.btn_repeat_plus).setOnClickListener(v -> changeRepeat(1));
        findViewById(R.id.btn_speed_minus).setOnClickListener(v -> {
            if (!speedRepeatFired) {
                changeSpeed(-1);
            }
        });
        findViewById(R.id.btn_speed_plus).setOnClickListener(v -> {
            if (!speedRepeatFired) {
                changeSpeed(1);
            }
        });
        findViewById(R.id.btn_speed_minus).setOnTouchListener(speedHoldTouch(-1));
        findViewById(R.id.btn_speed_plus).setOnTouchListener(speedHoldTouch(1));
        tvSpeed.setOnClickListener(v -> showSpeedDialog());

        refreshReadiness();
        refreshRecordUi();

        if (Build.VERSION.SDK_INT >= 33) {
            try {
                requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"},
                        REQ_NOTIFICATION);
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        AppConfig.prefs(this).registerOnSharedPreferenceChangeListener(prefListener);
    }

    @Override
    protected void onStop() {
        AppConfig.prefs(this).unregisterOnSharedPreferenceChangeListener(prefListener);
        super.onStop();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (pendingAction != DELAY_NONE) {
            // 5 秒内回到本页：视为取消
            cancelPendingAction("已取消，未开始");
        }
        refreshReadiness();
        refreshFloatingButton();
        refreshRecordUi();
        updateChartStats();
        chartMain.invalidate();
        chartMain.setActive(FloatingPanelService.isAlive());
        uiHandler.removeCallbacks(uiTick);
        uiHandler.postDelayed(uiTick, UI_REFRESH_MS);
    }

    @Override
    protected void onPause() {
        super.onPause();
        uiHandler.removeCallbacks(uiTick);
        uiHandler.removeCallbacks(speedRepeatTask);
    }

    // ---------------------------------------------------------------- 状态与下限显示

    /**
     * 首页不再摆权限胶囊：只把"能不能用"这件事做成一条可点的提示，
     * 具体开关统一去设置页。
     */
    private void refreshReadiness() {
        refreshFloorLabel();
        boolean accessibility = isAccessibilityEnabled(this);
        boolean overlay = Settings.canDrawOverlays(this);
        if (!accessibility || !overlay) {
            tvRunNote.setVisibility(View.VISIBLE);
            tvRunNote.setTextColor(COLOR_WARN);
            tvRunNote.setText(!accessibility
                    ? "还没开无障碍服务，点这行去设置开启"
                    : "还没给悬浮窗权限，点这行去设置授权");
            tvRunNote.setOnClickListener(v ->
                    startActivity(new Intent(this, SettingsActivity.class)));
        } else {
            tvRunNote.setVisibility(View.GONE);
            tvRunNote.setOnClickListener(null);
        }
    }

    /**
     * 首页的校准入口：启动服务并发校准。校准本体在服务里，和连点共用一条发拍链路，
     * 没有第二套测法，跑满 15 秒自动停。
     */
    private void startCalibration() {
        if (!isAccessibilityEnabled(this)) {
            Toast.makeText(this, "请先在设置里开启无障碍服务", Toast.LENGTH_SHORT).show();
            startActivity(new Intent(this, SettingsActivity.class));
            return;
        }
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "请先在设置里授予悬浮窗权限", Toast.LENGTH_SHORT).show();
            startActivity(new Intent(this, SettingsActivity.class));
            return;
        }
        FloatingPanelService svc = FloatingPanelService.getInstance();
        if (svc != null && svc.isCalibratingForUi()) {
            Toast.makeText(this, "正在校准，请等它跑完", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!FloatingPanelService.isAlive()) {
            try {
                startService(new Intent(this, FloatingPanelService.class));
            } catch (Throwable t) {
                Toast.makeText(this, "启动失败：" + t.getMessage(), Toast.LENGTH_LONG).show();
                return;
            }
        }
        FloatingPanelService.calibrate(this);
        Toast.makeText(this, "校准中：15 秒后自动写回下限", Toast.LENGTH_SHORT).show();
        refreshFloatingButton();
    }

    // ---------------------------------------------------------------- 录制 / 复现

    /** 缓存解析结果：300 ms 的 uiTick 不必每次都把脚本文本重新解析一遍。 */
    private RecordedScript cachedScript() {
        String raw = AppConfig.getRecordScriptRaw(this);
        if (raw == null || raw.isEmpty()) {
            scriptRawCache = null;
            scriptCache = null;
            return null;
        }
        if (scriptRawCache == null || !scriptRawCache.equals(raw)) {
            scriptRawCache = raw;
            scriptCache = RecordedScript.parse(raw);
        }
        return scriptCache;
    }

    private boolean readyForGestureAction() {
        if (!isAccessibilityEnabled(this)) {
            Toast.makeText(this, "请先在设置里开启无障碍服务", Toast.LENGTH_SHORT).show();
            startActivity(new Intent(this, SettingsActivity.class));
            return false;
        }
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "请先在设置里授予悬浮窗权限", Toast.LENGTH_SHORT).show();
            startActivity(new Intent(this, SettingsActivity.class));
            return false;
        }
        return true;
    }

    private boolean ensureServiceStarted() {
        if (FloatingPanelService.isAlive()) {
            return true;
        }
        try {
            startService(new Intent(this, FloatingPanelService.class));
            return true;
        } catch (Throwable t) {
            Toast.makeText(this, "启动悬浮服务失败：" + t.getMessage(), Toast.LENGTH_LONG).show();
            return false;
        }
    }

    /** 切模式：只在没在连点/录制/复现时允许，写本机配置后刷新卡片。 */
    private void switchHomeMode(int mode) {
        FloatingPanelService svc = FloatingPanelService.getInstance();
        boolean busy = svc != null && (svc.isRunningForUi() || svc.isRecordingForUi() || svc.isReplayingForUi());
        if (busy || pendingAction != DELAY_NONE) {
            Toast.makeText(this, "先停止再切换模式", Toast.LENGTH_SHORT).show();
            return;
        }
        AppConfig.setRunMode(this, mode == AppConfig.MODE_RECORD ? AppConfig.MODE_RECORD : AppConfig.MODE_CLICK);
        refreshRecordUi();
    }

    /** 唯一主开关：连点模式开/停连点；录制模式无脚本开录、有脚本开复现，运行中为停止。 */
    private void onPowerClicked() {
        if (pendingAction != DELAY_NONE) {
            cancelPendingAction("已取消，未开始");
            return;
        }
        FloatingPanelService svc = FloatingPanelService.getInstance();
        int mode = AppConfig.getRunMode(this);
        if (mode == AppConfig.MODE_CLICK) {
            if (svc != null && svc.isRunningForUi()) {
                FloatingPanelService.stopClickingAction(this);
                return;
            }
            if (!readyForGestureAction() || !ensureServiceStarted()) {
                return;
            }
            startDelayedSwitch(DELAY_CLICK_START, "连点", "5 秒后开始连点，请切到要连点的界面");
            return;
        }
        if (svc != null && svc.isRecordingForUi()) {
            FloatingPanelService.stopRecording(this);
            return;
        }
        if (svc != null && svc.isReplayingForUi()) {
            FloatingPanelService.stopReplay(this);
            Toast.makeText(this, "已停止复现", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!readyForGestureAction() || !ensureServiceStarted()) {
            return;
        }
        RecordedScript s = cachedScript();
        if (s == null || s.count() == 0) {
            startDelayedSwitch(DELAY_RERECORD, "录制", "5 秒后开始录制，请切到要录制的界面");
        } else {
            startDelayedSwitch(DELAY_POWER, "复现", "5 秒后开始复现，请切到要操作的界面");
        }
    }

    private void onRerecordClicked() {
        if (pendingAction != DELAY_NONE) {
            cancelPendingAction("已取消，未开始");
            return;
        }
        FloatingPanelService svc = FloatingPanelService.getInstance();
        if (svc != null && (svc.isRecordingForUi() || svc.isReplayingForUi())) {
            Toast.makeText(this, "正在录制/复现，先停止再重新录制", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!readyForGestureAction() || !ensureServiceStarted()) {
            return;
        }
        startDelayedSwitch(DELAY_RERECORD, "录制", "5 秒后重新录制，请切到要录制的界面");
    }

    private void changeRepeat(int dir) {
        int r = ClickLogic.stepRepeat(AppConfig.getRecordRepeat(this), dir);
        AppConfig.setRecordRepeat(this, r);
        refreshRecordUi();
    }

    /** −/＋ 每次 0.05×（0.50×～5.00×）；要 1.12× 这种细调点倍率数值直接输。 */
    private void changeSpeed(int dir) {
        int sp = ClickLogic.stepSpeed(AppConfig.getRecordSpeed(this), dir);
        AppConfig.setRecordSpeed(this, sp);
        refreshRecordUi();
    }

    private final Runnable speedRepeatTask = new Runnable() {
        @Override
        public void run() {
            speedRepeatFired = true;
            AppConfig.setRecordSpeed(MainActivity.this, AppConfig.getRecordSpeed(MainActivity.this)
                    + speedRepeatDir * ClickLogic.SPEED_STEP);
            refreshRecordUi();
            uiHandler.postDelayed(this, SPEED_REPEAT_INTERVAL_MS);
        }
    };

    /** −/＋ 按住连发（返回 false 让按钮自己继续派发点击：短按 = 普通点击走一步）。 */
    private View.OnTouchListener speedHoldTouch(int dir) {
        return (v, e) -> {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                speedRepeatFired = false;
                speedRepeatDir = dir;
                uiHandler.removeCallbacks(speedRepeatTask);
                uiHandler.postDelayed(speedRepeatTask, SPEED_REPEAT_DELAY_MS);
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                uiHandler.removeCallbacks(speedRepeatTask);
            }
            return false;
        };
    }

    /** 点倍率数值：弹窗精确输入（如 1.12），范围 0.50×～5.00×。 */
    private void showSpeedDialog() {
        final EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        et.setHint("0.50 ~ 5.00，如 1.12");
        et.setText(String.format(Locale.US, "%.2f", AppConfig.getRecordSpeed(this) / 100.0));
        et.setSelectAllOnFocus(true);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        FrameLayout box = new FrameLayout(this);
        box.setPadding(pad, pad / 2, pad, 0);
        box.addView(et);
        try {
            new AlertDialog.Builder(this)
                    .setTitle("复现倍率（0.50×～5.00×）")
                    .setView(box)
                    .setPositiveButton("确定", (d, w) -> {
                        int sp = ClickLogic.parseSpeed(et.getText().toString());
                        if (sp <= 0) {
                            Toast.makeText(this, "倍率填 0.50～5.00 之间的数，如 1.12", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        AppConfig.setRecordSpeed(this, sp);
                        refreshRecordUi();
                    })
                    .setNegativeButton("取消", null)
                    .show();
        } catch (Throwable t) {
            Toast.makeText(this, "打不开倍率输入框", Toast.LENGTH_SHORT).show();
        }
    }

    /** 先退到后台（回到上一个应用/桌面），SWITCH_DELAY_MS 后再让服务按动作开始连点/录制/复现。 */
    private void startDelayedSwitch(int action, String label, String message) {
        pendingAction = action;
        pendingLabel = label;
        pendingEndAt = SystemClock.uptimeMillis() + SWITCH_DELAY_MS;
        uiHandler.removeCallbacks(pendingActionTask);
        uiHandler.postDelayed(pendingActionTask, SWITCH_DELAY_MS);
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        moveTaskToBack(true);
        refreshRecordUi();
    }

    private void cancelPendingAction(String message) {
        if (pendingAction == DELAY_NONE) {
            return;
        }
        pendingAction = DELAY_NONE;
        pendingLabel = "";
        uiHandler.removeCallbacks(pendingActionTask);
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
        refreshRecordUi();
    }

    /** 首页「录制与复现」卡片：模式分段、唯一主开关、次数/倍率、重新录制都从服务实时状态 + 配置读。 */
    private void refreshRecordUi() {
        if (tvRecordState == null) {
            return;
        }
        FloatingPanelService svc = FloatingPanelService.getInstance();
        boolean recording = svc != null && svc.isRecordingForUi();
        boolean replaying = svc != null && svc.isReplayingForUi();
        boolean running = svc != null && svc.isRunningForUi();
        boolean recMode = AppConfig.getRunMode(this) == AppConfig.MODE_RECORD;
        RecordedScript script = cachedScript();
        boolean has = script != null && script.count() > 0;
        int repeat = AppConfig.getRecordRepeat(this);
        int speed = AppConfig.getRecordSpeed(this);
        boolean active = recMode ? (recording || replaying) : running;

        if (btnHomeModeClick != null && btnHomeModeRecord != null) {
            btnHomeModeClick.setBackgroundResource(recMode ? R.drawable.bg_seg_off : R.drawable.bg_seg_on);
            btnHomeModeClick.setTextColor(recMode ? COLOR_DIM : COLOR_OK);
            btnHomeModeRecord.setBackgroundResource(recMode ? R.drawable.bg_seg_on : R.drawable.bg_seg_off);
            btnHomeModeRecord.setTextColor(recMode ? COLOR_OK : COLOR_DIM);
        }
        int vis = recMode ? View.VISIBLE : View.GONE;
        if (rowRepeat != null) {
            rowRepeat.setVisibility(vis);
        }
        if (rowSpeed != null) {
            rowSpeed.setVisibility(vis);
        }
        if (btnRerecord != null) {
            btnRerecord.setVisibility(recMode && has && !recording && !replaying ? View.VISIBLE : View.GONE);
        }
        if (tvRepeat != null) {
            tvRepeat.setText(ClickLogic.formatRepeat(repeat));
        }
        if (tvSpeed != null) {
            tvSpeed.setText(ClickLogic.formatSpeed(speed));
        }

        // 状态行
        if (pendingAction != DELAY_NONE) {
            long left = Math.max(0L, pendingEndAt - SystemClock.uptimeMillis());
            long sec = (left + 999L) / 1000L;
            tvRecordState.setTextColor(COLOR_WARN);
            tvRecordState.setText(pendingLabel + "将在 " + sec + " 秒后开始 · 请切到目标界面（回到本页即取消）");
        } else if (recMode) {
            if (recording) {
                tvRecordState.setTextColor(COLOR_WARN);
                tvRecordState.setText("录制中（不拦触摸，直接操作）· 已录 " + (svc == null ? 0 : svc.recordedStepsForUi())
                        + " 步 · 点屏幕顶部「完成并复现」结束并开始复现");
            } else if (replaying) {
                tvRecordState.setTextColor(COLOR_OK);
                int total = Math.max(1, svc.replayTotalForUi());
                int cur = Math.min(svc.replayIndexForUi() + 1, total);
                tvRecordState.setText("复现中 · 第 " + (svc.replayLoopForUi() + 1) + " 轮"
                        + (repeat > 0 ? " / " + repeat : "（∞）")
                        + " · 第 " + cur + "/" + total + " 步 · " + svc.replayStepLabelForUi()
                        + " · " + ClickLogic.formatSpeed(speed));
            } else if (has) {
                tvRecordState.setTextColor(COLOR_DIM);
                tvRecordState.setText("已录制 " + script.summary() + " · 重复 "
                        + ClickLogic.formatRepeat(repeat) + " · 倍率 " + ClickLogic.formatSpeed(speed)
                        + " · 点「开启」复现");
            } else {
                tvRecordState.setTextColor(COLOR_DIM);
                tvRecordState.setText("还没有录制 · 点「开启」录一段（单指点击 / 长按 / 滑动）");
            }
        } else {
            if (running) {
                tvRecordState.setTextColor(COLOR_OK);
                tvRecordState.setText("连点中 · 点「停止」结束；点击位置 = 准星位置");
            } else {
                tvRecordState.setTextColor(COLOR_DIM);
                tvRecordState.setText("连点模式 · 点「开启」后 5 秒开始连点（点击位置 = 准星）· 需要调整准星/面板时点下方「启动悬浮面板」");
            }
        }

        // 主开关
        if (btnPower != null) {
            int want = active ? 1 : 0;
            String text;
            if (recMode) {
                text = recording ? "停止录制" : (replaying ? "停止复现" : "开启");
            } else {
                text = running ? "停止" : "开启";
            }
            btnPower.setText(text);
            if (powerStyle != want) {
                btnPower.setBackgroundResource(active ? R.drawable.bg_btn_danger : R.drawable.bg_btn_primary);
                btnPower.setTextColor(active ? COLOR_WARN : 0xFF062018);
                powerStyle = want;
            }
        }
    }

    /**
     * 首页只显示一个数：<b>当前运行下限</b>。它由运行时引擎实测收敛得出，
     * 不再有"测试值"这第二个数，也就不存在两个数互相打架。
     */
    private void refreshFloorLabel() {
        if (tvFloorState == null) {
            return;
        }
        boolean has = AppConfig.hasDeviceFloor(this);
        int cur = AppConfig.getDeviceFloor(this);
        boolean running = false;
        FloatingPanelService svc = FloatingPanelService.getInstance();
        if (svc != null && svc.isRunningForUi()) {
            running = true;
        }
        if (has) {
            tvFloorState.setText(String.valueOf(cur));
            tvFloorState.setTextColor(COLOR_OK);
            tvFloorUnit.setText("ms");
            tvFloorRate.setText("≈ " + Math.round(1000f / Math.max(1, cur)) + " 次/秒");
            tvFloorRate.setTextColor(COLOR_OK);
        } else {
            tvFloorState.setText("未开始");
            tvFloorState.setTextColor(COLOR_FAINT);
            tvFloorUnit.setText("");
            tvFloorRate.setText("≈ — 次/秒");
            tvFloorRate.setTextColor(COLOR_FAINT);
        }

        int n = trace.size();
        String stat = n < 2
                ? "还没有运行数据"
                : "实测间隔 " + trace.current() + " ms · 平均 " + trace.average()
                + " ms · 峰值 " + trace.max() + " ms · 掉拍 " + trace.dropTotal();
        boolean calibrating = false;
        long calibLeftMs = 0L;
        if (svc != null && svc.isCalibratingForUi()) {
            calibrating = true;
            calibLeftMs = svc.calibrateLeftMsForUi();
        }
        if (btnCalibrateMain != null) {
            btnCalibrateMain.setText(calibrating
                    ? ("校准中 · 剩 " + Math.max(0L, calibLeftMs / 1000L) + " 秒")
                    : "就地校准 15 秒");
            btnCalibrateMain.setTextColor(calibrating ? COLOR_WARN : COLOR_OK);
        }

        if (!has) {
            tvTestDetail.setText("点底部「启动悬浮面板」，开始连点后会自动从 5 ms 收敛到本机的稳定值");
        } else if (calibrating) {
            tvTestDetail.setText("校准中 · 剩 " + Math.max(0L, calibLeftMs / 1000L) + " 秒 · " + stat);
        } else if (running) {
            tvTestDetail.setText("运行中 · " + stat + " · 撑不住会自动抬高，稳定后会继续往下探");
        } else {
            tvTestDetail.setText("上次运行收敛到 " + cur + " ms · " + stat);
        }

        if (has) {
            chartMain.setThresholdMs(Math.max(AppConfig.getInterval(this), cur));
        } else {
            chartMain.setThresholdMs(-1);
        }
    }

    private void updateChartStats() {
        if (tvChartStats == null) {
            return;
        }
        int n = trace.size();
        if (n < 2 || trace.periodSamples() < 1) {
            tvChartStats.setText("当前间隔 — · 平均 — · 峰值 — · 掉拍 " + trace.dropTotal());
            return;
        }
        int curEff = -1;
        FloatingPanelService svc = FloatingPanelService.getInstance();
        if (svc != null && svc.isRunningForUi()) {
            curEff = svc.effectiveIntervalForUi();
        }
        String head = curEff > 0 ? ("生效间隔 " + curEff + " ms · ")
                : "";
        tvChartStats.setText(head + "当前间隔 " + trace.current() + " ms · 平均 " + trace.average()
                + " ms · 峰值 " + trace.max() + " ms · 掉拍 " + trace.dropTotal());
    }

    // ---------------------------------------------------------------- 权限入口

    /** 主按钮语义随服务状态切换：没开时是「启动」，开着时是「关闭」。 */
    private void toggleFloatingPanel() {
        if (FloatingPanelService.isAlive()) {
            FloatingPanelService.shutdown(this);
            Toast.makeText(this, "已关闭悬浮窗", Toast.LENGTH_SHORT).show();
            watchFloatingState(false, 0);
            return;
        }
        startFloatingPanel();
    }

    private void refreshFloatingButton() {
        if (btnFloating == null) {
            return;
        }
        boolean alive = FloatingPanelService.isAlive();
        btnFloating.setText(alive ? "关闭悬浮窗" : "启动悬浮面板");
        btnFloating.setBackgroundResource(alive ? R.drawable.bg_btn_ghost : R.drawable.bg_btn_primary);
        btnFloating.setTextColor(alive ? COLOR_DIM : 0xFF062018);
    }

    private void startFloatingPanel() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "请先在设置里授予悬浮窗权限", Toast.LENGTH_SHORT).show();
            startActivity(new Intent(this, SettingsActivity.class));
            return;
        }
        if (!isAccessibilityEnabled(this)) {
            Toast.makeText(this, "请先在设置里开启无障碍服务", Toast.LENGTH_SHORT).show();
            startActivity(new Intent(this, SettingsActivity.class));
            return;
        }
        try {
            // 只启动服务：悬浮球和面板直接浮在屏幕上，App 本身留在原地，不主动退到桌面
            startService(new Intent(this, FloatingPanelService.class));
            Toast.makeText(this, "已启动，悬浮球已显示", Toast.LENGTH_SHORT).show();
            watchFloatingState(true, 0);
        } catch (Throwable t) {
            Toast.makeText(this, "启动失败：" + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    /**
     * 服务起来/停下要一点时间：按"期望状态"轮询，等到真正切过去再停。
     *
     * <p>以前这里比的是"按钮文字和服务状态是否一致"——刚点启动的那一瞬间服务还没起来，
     * 文字本来就还是「启动悬浮面板」，一比较就判定"已正确"直接退出，于是按钮永远不变。
     */
    private void watchFloatingState(boolean expectAlive, int attempt) {
        if (btnFloating == null) {
            return;
        }
        boolean alive = FloatingPanelService.isAlive();
        refreshFloatingButton();
        if (alive == expectAlive || attempt >= 10 || isFinishing()) {
            return;
        }
        btnFloating.postDelayed(() -> watchFloatingState(expectAlive, attempt + 1), 200);
    }

    private String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Throwable t) {
            return "4.1.0";
        }
    }

    /** 判断无障碍服务是否已开启（含服务是否已连接）。 */
    public static boolean isAccessibilityEnabled(Context ctx) {
        if (ClickAccessibilityService.getInstance() != null) {
            return true;
        }
        String expected = ctx.getPackageName() + "/" + ClickAccessibilityService.class.getName();
        String shortName = ctx.getPackageName() + "/.ClickAccessibilityService";
        String enabled;
        try {
            enabled = Settings.Secure.getString(ctx.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        } catch (Throwable t) {
            return false;
        }
        if (TextUtils.isEmpty(enabled)) {
            return false;
        }
        for (String item : enabled.split(":")) {
            if (item == null) {
                continue;
            }
            String v = item.trim();
            if (v.equalsIgnoreCase(expected) || v.equalsIgnoreCase(shortName)) {
                return true;
            }
        }
        return false;
    }
}