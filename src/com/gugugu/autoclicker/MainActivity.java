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
import android.text.TextUtils;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;
import android.widget.Toast;

public class MainActivity extends Activity {

    private static final int REQ_NOTIFICATION = 11;
    private static final int COLOR_OK = 0xFF35E0B0;
    private static final int COLOR_BAD = 0xFFFF5C5C;
    private static final int COLOR_WARN = 0xFFF5A623;
    private static final int COLOR_FAINT = 0xFF5E6B78;
    private static final int COLOR_DIM = 0xFF93A1AE;
    private static final long UI_REFRESH_MS = 300L;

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

        chartMain.setTrace(trace);
        chartMain.setActive(false);

        btnSettings.setOnClickListener(v ->
                startActivity(new Intent(this, SettingsActivity.class)));
        btnFloating.setOnClickListener(v -> toggleFloatingPanel());
        btnCalibrateMain.setOnClickListener(v -> startCalibration());

        refreshReadiness();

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
        refreshReadiness();
        refreshFloatingButton();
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
            return "2.0.2";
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