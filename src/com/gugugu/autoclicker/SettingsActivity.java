package com.gugugu.autoclicker;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.View;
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

        findViewById(R.id.btn_back).setOnClickListener(v -> finish());
        findViewById(R.id.row_access).setOnClickListener(v -> openAccessibilitySettings());
        findViewById(R.id.row_overlay).setOnClickListener(v -> requestOverlayPermission());
        findViewById(R.id.row_battery).setOnClickListener(v -> requestIgnoreBattery());
        findViewById(R.id.row_export_log).setOnClickListener(v -> exportLog());
        findViewById(R.id.row_reset_floor).setOnClickListener(v -> confirmResetFloor());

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
            return "3.0.2";
        }
    }
}
