package com.gugugu.autoclicker;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 设置页：所有"前提条件、使用说明、诊断"都收在这里，首页只留功能。
 */
public class SettingsActivity extends Activity {

    private static final int COLOR_OK = 0xFF35E0B0;
    private static final int COLOR_BAD = 0xFFFF5C5C;
    private static final int COLOR_WARN = 0xFFF5A623;

    private TextView tvAccessState;
    private TextView tvAccessSub;
    private TextView tvOverlayState;
    private TextView tvOverlaySub;
    private TextView tvBatteryState;
    private TextView tvBatterySub;
    private TextView tvVersion;
    private TextView tvDevice;
    private TextView tvResetSub;
    private TextView tvLpProbeSub;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);

        tvAccessState = findViewById(R.id.tv_access_state);
        tvAccessSub = findViewById(R.id.tv_access_sub);
        tvOverlayState = findViewById(R.id.tv_overlay_state);
        tvOverlaySub = findViewById(R.id.tv_overlay_sub);
        tvBatteryState = findViewById(R.id.tv_battery_state);
        tvBatterySub = findViewById(R.id.tv_battery_sub);
        tvVersion = findViewById(R.id.tv_version);
        tvDevice = findViewById(R.id.tv_device);
        tvResetSub = findViewById(R.id.tv_reset_sub);
        tvLpProbeSub = findViewById(R.id.tv_lp_probe_sub);

        findViewById(R.id.btn_back).setOnClickListener(v -> finish());
        findViewById(R.id.row_access).setOnClickListener(v -> openAccessibilitySettings());
        findViewById(R.id.row_overlay).setOnClickListener(v -> requestOverlayPermission());
        findViewById(R.id.row_battery).setOnClickListener(v -> requestIgnoreBattery());
        findViewById(R.id.row_export_log).setOnClickListener(v -> exportLog());
        findViewById(R.id.row_reset_floor).setOnClickListener(v -> confirmResetFloor());
        findViewById(R.id.row_lp_probe).setOnClickListener(v -> showLongPressProbeDialog());

        tvVersion.setText("v" + versionName());
        tvDevice.setText(Build.MANUFACTURER + " " + Build.MODEL + " · Android "
                + Build.VERSION.RELEASE + " · 界面 " + Build.VERSION.SDK_INT);
        refreshState();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshState();
    }

    private void refreshState() {
        boolean accessibility = MainActivity.isAccessibilityEnabled(this);
        tvAccessState.setText(accessibility ? "已开" : "未开");
        tvAccessState.setTextColor(accessibility ? COLOR_OK : COLOR_BAD);
        tvAccessSub.setText(accessibility ? "已开启，可以注入点击" : "点这一行去系统设置里允许");
        tvAccessSub.setTextColor(accessibility ? COLOR_OK : 0xFF5E6B78);
        tvAccessSub.setAlpha(accessibility ? 0.85f : 1f);

        boolean overlay = Settings.canDrawOverlays(this);
        tvOverlayState.setText(overlay ? "已授" : "未授");
        tvOverlayState.setTextColor(overlay ? COLOR_OK : COLOR_BAD);
        tvOverlaySub.setText(overlay ? "可以显示悬浮球、准星和面板" : "点这一行去授权");
        tvOverlaySub.setAlpha(overlay ? 0.85f : 1f);

        boolean batteryFree = isIgnoringBattery(this);
        tvBatteryState.setText(batteryFree ? "未限制" : "受限制");
        tvBatteryState.setTextColor(batteryFree ? COLOR_OK : COLOR_WARN);
        tvBatterySub.setText(batteryFree ? "后台长跑不会被清理" : "点这一行去关掉电池限制");
        tvBatterySub.setAlpha(batteryFree ? 0.85f : 1f);

        int floor = AppConfig.getDeviceFloor(this);
        tvResetSub.setText("当前运行下限 " + floor + " ms，点这里恢复成 5 ms 重新自适应");
        if (tvLpProbeSub != null) {
            tvLpProbeSub.setText(probeText());
        }
    }

    /** 「长按边界」摘要：系统阈值 + 实测（最快~最慢，抖动） → 长按边界 → 复现长按下限。 */
    private String probeText() {
        int sys = ViewConfiguration.getLongPressTimeout();
        int max = AppConfig.getLongPressMeasuredMs(this);
        int min = AppConfig.getLongPressMeasuredMinMs(this);
        int jit = ClickLogic.longPressJitter(min, max);
        int th = ClickLogic.longPressThreshold(sys, max);
        int floor = ClickLogic.longPressSafeMin(ClickLogic.longPressFloorBase(th, jit));
        String measuredText;
        if (max <= 0) {
            measuredText = " · 实测未测";
        } else if (min == max) {
            measuredText = " · 实测 " + max + " ms" + (jit > 0 ? "（抖动 " + jit + "）" : "");
        } else {
            measuredText = " · 实测 " + min + "~" + max + " ms（抖动 " + jit + "）";
        }
        return "系统阈值 " + sys + " ms" + measuredText
                + " → 长按边界 " + th + " ms · 复现长按下限 " + floor + " ms";
    }

    /**
     * 长按边界测算：按住探针不放，系统判定为「长按」那一刻的耗时就是实测的长按反应。
     * 多测几次：最慢的一次（上界）和系统阈值取大者作为长按边界，最快~最慢之差作为抖动幅度叠进安全下限的余量；
     * 复现时长按按住时长永不低于「边界 + 100 ms + 抖动，且 ≥ 500 ms」。
     */
    private void showLongPressProbeDialog() {
        final int sys = ViewConfiguration.getLongPressTimeout();
        final float d = getResources().getDisplayMetrics().density;
        final int pad = (int) (20 * d);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, (int) (10 * d), pad, 0);

        TextView info = new TextView(this);
        info.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        info.setTextColor(0xFF93A1AE);
        info.setLineSpacing(0f, 1.15f);
        info.setText("系统长按阈值 " + sys + " ms。\n按住下面的区域不动，系统判定「长按」的那一刻会显示本次耗时；多测几次：最慢的一次当「长按边界」（第三方应用的反应只会比它更慢），最快~最慢之差当「抖动」叠进余量。\n复现时长按按住时长永不低于：长按边界 + 100 ms + 抖动，且不低于 500 ms；按住期间目标应用还没响应的话，还会继续按着最多 0.8 秒等它响应，一响应立刻松手。");
        box.addView(info);

        final TextView result = new TextView(this);
        result.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        result.setTextColor(0xFF35E0B0);
        result.setPadding(0, (int) (10 * d), 0, 0);
        result.setText(probeText());
        box.addView(result);

        final TextView probe = new TextView(this);
        probe.setGravity(Gravity.CENTER);
        probe.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        probe.setTextColor(0xFF0E1518);
        probe.setTypeface(Typeface.DEFAULT_BOLD);
        probe.setBackgroundResource(R.drawable.bg_btn_primary);
        probe.setText("按住这里测长按");
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, (int) (56 * d));
        plp.topMargin = (int) (12 * d);
        probe.setLayoutParams(plp);
        box.addView(probe);

        final boolean[] fired = new boolean[1];
        final long[] downAt = new long[1];
        probe.setOnTouchListener((v, e) -> {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                fired[0] = false;
                downAt[0] = SystemClock.uptimeMillis();
                probe.setText("继续按住…");
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                probe.setText("按住这里测长按");
                if (!fired[0]) {
                    long held = SystemClock.uptimeMillis() - downAt[0];
                    result.setText("按住 " + held + " ms 就松手了，还没到长按（系统阈值 " + sys + " ms）——再按久一点");
                }
            }
            return false;
        });
        probe.setOnLongClickListener(v -> {
            fired[0] = true;
            long got = Math.max(1L, SystemClock.uptimeMillis() - downAt[0]);
            probe.setText("按住这里测长按");
            int gotI = (int) Math.max(1L, got);
            int oldMax = AppConfig.getLongPressMeasuredMs(this);
            int oldMin = AppConfig.getLongPressMeasuredMinMs(this);
            int newMax = oldMax > 0 ? Math.max(oldMax, gotI) : gotI;
            int newMin = oldMin > 0 ? Math.min(oldMin, gotI) : gotI;
            AppConfig.setLongPressMeasuredRange(this, newMin, newMax);
            int jit = ClickLogic.longPressJitter(newMin, newMax);
            int th = ClickLogic.longPressThreshold(sys, newMax);
            int floor = ClickLogic.longPressSafeMin(ClickLogic.longPressFloorBase(th, jit));
            result.setText("本次 " + gotI + " ms · 实测 " + newMin + "~" + newMax + " ms（抖动 " + jit
                    + "）→ 长按边界 " + th + " ms → 复现长按下限 " + floor + " ms");
            EventLog.add("长按边界", "本次 " + gotI + " ms · 实测 " + newMin + "~" + newMax + " ms（抖动 " + jit
                    + "）· 系统阈值 " + sys + " ms → 长按边界 " + th + " ms · 复现长按下限 " + floor + " ms");
            refreshState();
            return true;
        });

        try {
            new AlertDialog.Builder(this)
                    .setTitle("长按边界测算")
                    .setView(box)
                    .setNegativeButton("关闭", null)
                    .show();
        } catch (Throwable t) {
            Toast.makeText(this, "打不开测算窗口", Toast.LENGTH_SHORT).show();
        }
    }

    private void confirmResetFloor() {
        try {
            new AlertDialog.Builder(this)
                    .setTitle("清除本机校准")
                    .setMessage("把运行下限恢复成 5 ms。下次连点会从最小间隔重新自适应，"
                            + "前期可能出现几拍掉拍，属于正常收敛过程。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("清除", (d, w) -> {
                        AppConfig.setDeviceFloor(this, ClickLogic.INTERVAL_MIN);
                        AppConfig.clearTestResult(this);
                        FloatingPanelService svc = FloatingPanelService.getInstance();
                        if (svc != null) {
                            svc.onFloorMeasured(ClickLogic.INTERVAL_MIN);
                        }
                        refreshState();
                        Toast.makeText(this, "已恢复为 5 ms", Toast.LENGTH_SHORT).show();
                    })
                    .show();
        } catch (Throwable ignored) {
        }
    }

    private void openAccessibilitySettings() {
        try {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            Toast.makeText(this, "在列表里找到「连点器」并打开开关", Toast.LENGTH_LONG).show();
        } catch (Throwable t) {
            Toast.makeText(this, "无法打开无障碍设置，请到系统设置里手动开启", Toast.LENGTH_LONG).show();
        }
    }

    private void requestOverlayPermission() {
        if (Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "悬浮窗权限已授予", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
        } catch (Throwable t) {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION));
            } catch (Throwable t2) {
                Toast.makeText(this, "无法打开悬浮窗设置，请手动授权", Toast.LENGTH_LONG).show();
            }
        }
    }

    @SuppressWarnings("BatteryLife")
    private void requestIgnoreBattery() {
        if (isIgnoringBattery(this)) {
            Toast.makeText(this, "已不受电池优化限制", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName())));
        } catch (Throwable t) {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Throwable t2) {
                Toast.makeText(this, "请到系统设置 → 电池 → 电池优化里把连点器设为「不限制」",
                        Toast.LENGTH_LONG).show();
            }
        }
    }

    static boolean isIgnoringBattery(Context ctx) {
        try {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(ctx.getPackageName());
        } catch (Throwable t) {
            return false;
        }
    }

    private void exportLog() {
        StringBuilder sb = new StringBuilder();
        sb.append("连点器诊断日志 v").append(versionName()).append('\n');
        sb.append("设备: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append(" · Android ").append(Build.VERSION.RELEASE).append('\n');
        sb.append("前提: 无障碍 ").append(MainActivity.isAccessibilityEnabled(this) ? "已开" : "未开")
                .append(" · 悬浮窗 ").append(Settings.canDrawOverlays(this) ? "已授" : "未授")
                .append(" · 电池 ").append(isIgnoringBattery(this) ? "未限制" : "受限制")
                .append('\n');
        sb.append("配置: 目标间隔 ").append(AppConfig.getInterval(this))
                .append(" ms · 当前运行下限 ").append(AppConfig.getDeviceFloor(this))
                .append(" · 模式 ").append(AppConfig.getStableMode(this) ? "稳定" : "自适应")
                .append(" · 过载上调 ").append(AppConfig.getAutoRaiseInStable(this) ? "开" : "关")
                .append('\n');
        LatencyTrace t = LatencyTrace.shared();
        if (t != null && t.size() >= 2) {
            sb.append("最近间隔: ").append(t.periodSamples()).append(" 拍 · 当前 ").append(t.current())
                    .append(" ms · 平均 ").append(t.average()).append(" ms · P95 ").append(t.p95())
                    .append(" ms · 峰值 ").append(t.max()).append(" ms · 掉拍 ").append(t.dropTotal())
                    .append(" · 系统开销P95 ").append(t.overheadP95()).append(" ms\n");
        }
        sb.append("---- 事件日志 ----\n").append(EventLog.exportText(120));
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("连点器日志", sb.toString()));
                Toast.makeText(this, "诊断日志已复制到剪贴板", Toast.LENGTH_SHORT).show();
                return;
            }
        } catch (Throwable ignored) {
        }
        Toast.makeText(this, "复制失败", Toast.LENGTH_SHORT).show();
    }

    private String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Throwable t) {
            return "4.2.0";
        }
    }
}
