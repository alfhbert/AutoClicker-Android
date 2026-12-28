package com.gugugu.autoclicker;

import android.content.Context;
import android.content.SharedPreferences;

/** 配置持久化。 */
public final class AppConfig {

    private static final String FILE = "autoclicker";
    private static final String K_INTERVAL = "interval";
    private static final String K_LIMIT = "limit";
    private static final String K_CROSS_X = "cross_x";
    private static final String K_CROSS_Y = "cross_y";
    private static final String K_DEVICE_FLOOR = "device_floor";
    private static final String K_STABLE_MODE = "stable_mode";
    private static final String K_TESTED_FLOOR = "tested_floor";
    private static final String K_TESTED_DETAIL = "tested_detail";
    private static final String K_TESTED_AT = "tested_at";
    private static final String K_AUTO_RAISE = "auto_raise_stable";
    private static final String K_DROP_AUTO_STOP = "drop_auto_stop";
    private static final String K_RECORD_SCRIPT = "record_script";
    private static final String K_RECORD_REPEAT = "record_repeat";
    private static final String K_RECORD_SPEED = "record_speed";
    private static final String K_RUN_MODE = "run_mode";
    private static final String K_RATE_COLLAPSED = "rate_collapsed";
    private static final String K_LP_MEASURED = "lp_measured_ms";
    private static final String K_LP_MEASURED_MIN = "lp_measured_min_ms";

    /** 模式：连点（悬浮准星连点） */
    public static final int MODE_CLICK = 0;
    /** 模式：录制（录一段操作，按次数/倍率复现） */
    public static final int MODE_RECORD = 1;

    private AppConfig() {
    }

    /** 供界面注册变更监听使用。 */
    public static SharedPreferences prefs(Context c) {
        return sp(c);
    }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public static int getInterval(Context c) {
        return ClickLogic.clampInterval(sp(c).getInt(K_INTERVAL, ClickLogic.INTERVAL_DEFAULT));
    }

    public static void setInterval(Context c, int v) {
        sp(c).edit().putInt(K_INTERVAL, ClickLogic.clampInterval(v)).apply();
    }

    public static int getLimit(Context c) {
        return Math.max(0, sp(c).getInt(K_LIMIT, 0));
    }

    public static void setLimit(Context c, int v) {
        sp(c).edit().putInt(K_LIMIT, Math.max(0, v)).apply();
    }

    /** 准星中心点坐标，-1 表示尚未保存过。 */
    public static float getCrossX(Context c) {
        return sp(c).getFloat(K_CROSS_X, -1f);
    }

    public static float getCrossY(Context c) {
        return sp(c).getFloat(K_CROSS_Y, -1f);
    }

    public static void setCross(Context c, float x, float y) {
        sp(c).edit().putFloat(K_CROSS_X, x).putFloat(K_CROSS_Y, y).apply();
    }

    /** 当前运行下限（ms），测试或运行时都会更新这一项——唯一数据源。 */
    public static int getDeviceFloor(Context c) {
        int v = sp(c).getInt(K_DEVICE_FLOOR, ClickLogic.INTERVAL_MIN);
        if (v < ClickLogic.INTERVAL_MIN) {
            v = ClickLogic.INTERVAL_MIN;
        }
        if (v > PacingEngine.MAX_FLOOR) {
            v = PacingEngine.MAX_FLOOR;
        }
        return v;
    }

    public static boolean hasDeviceFloor(Context c) {
        return sp(c).contains(K_DEVICE_FLOOR);
    }

    public static void setDeviceFloor(Context c, int v) {
        sp(c).edit().putInt(K_DEVICE_FLOOR, v).apply();
    }

    /** 上次手动测试得到的值（与运行下限分开保存，方便对照）。 */
    public static boolean hasTestedFloor(Context c) {
        return sp(c).contains(K_TESTED_FLOOR);
    }

    public static int getTestedFloor(Context c) {
        return sp(c).getInt(K_TESTED_FLOOR, ClickLogic.INTERVAL_MIN);
    }

    public static String getTestedDetail(Context c) {
        return sp(c).getString(K_TESTED_DETAIL, "");
    }

    public static long getTestedAt(Context c) {
        return sp(c).getLong(K_TESTED_AT, 0L);
    }

    public static void setTestResult(Context c, int floor, String detail, long at) {
        sp(c).edit()
                .putInt(K_TESTED_FLOOR, floor)
                .putString(K_TESTED_DETAIL, detail)
                .putLong(K_TESTED_AT, at)
                .apply();
    }

    public static void clearTestResult(Context c) {
        sp(c).edit()
                .remove(K_TESTED_FLOOR)
                .remove(K_TESTED_DETAIL)
                .remove(K_TESTED_AT)
                .apply();
    }

    /** 稳定运行模式开关，默认关闭。 */
    public static boolean getStableMode(Context c) {
        return sp(c).getBoolean(K_STABLE_MODE, false);
    }

    public static void setStableMode(Context c, boolean on) {
        sp(c).edit().putBoolean(K_STABLE_MODE, on).apply();
    }

    /** 稳定模式下过载是否自动上调下限，默认关闭（真锁死）。 */
    public static boolean getAutoRaiseInStable(Context c) {
        return sp(c).getBoolean(K_AUTO_RAISE, false);
    }

    public static void setAutoRaiseInStable(Context c, boolean on) {
        sp(c).edit().putBoolean(K_AUTO_RAISE, on).apply();
    }

    /** 稳定模式下频繁掉拍是否自动停止，默认开启。 */
    public static boolean getDropAutoStop(Context c) {
        return sp(c).getBoolean(K_DROP_AUTO_STOP, true);
    }

    public static void setDropAutoStop(Context c, boolean on) {
        sp(c).edit().putBoolean(K_DROP_AUTO_STOP, on).apply();
    }

    // ---------------------------------------------------------------- 录制 / 复现

    /** 录制脚本的原始文本（未解析）；没有录制过返回 null。 */
    public static String getRecordScriptRaw(Context c) {
        return sp(c).getString(K_RECORD_SCRIPT, null);
    }

    public static RecordedScript getRecordScript(Context c) {
        String raw = getRecordScriptRaw(c);
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        return RecordedScript.parse(raw);
    }

    public static void setRecordScript(Context c, RecordedScript script) {
        if (script == null) {
            sp(c).edit().remove(K_RECORD_SCRIPT).apply();
        } else {
            sp(c).edit().putString(K_RECORD_SCRIPT, script.toText()).apply();
        }
    }

    /** 复现重复次数（档位见 ClickLogic.REPEAT_STEPS，0 表示无限循环），默认 1。 */
    public static int getRecordRepeat(Context c) {
        return ClickLogic.clampRepeat(sp(c).getInt(K_RECORD_REPEAT, 1));
    }

    public static void setRecordRepeat(Context c, int v) {
        sp(c).edit().putInt(K_RECORD_REPEAT, ClickLogic.clampRepeat(v)).apply();
    }

    /** 复现播放倍率（百分比整数，1 = 0.01×，范围见 ClickLogic.SPEED_MIN/SPEED_MAX），默认 100 = 1×。 */
    public static int getRecordSpeed(Context c) {
        return ClickLogic.clampSpeed(sp(c).getInt(K_RECORD_SPEED, ClickLogic.SPEED_DEFAULT));
    }

    public static void setRecordSpeed(Context c, int v) {
        sp(c).edit().putInt(K_RECORD_SPEED, ClickLogic.clampSpeed(v)).apply();
    }

    /** 设置页「长按边界测算」实测出来的长按反应耗时：多次里最慢的一次（ms）；没测过是 0。 */
    public static int getLongPressMeasuredMs(Context c) {
        return Math.max(0, sp(c).getInt(K_LP_MEASURED, 0));
    }

    /** 同上，多次里最快的一次（ms）；没测过/旧版本只存了一个数时返回与最慢相同（抖动=0）。 */
    public static int getLongPressMeasuredMinMs(Context c) {
        int max = getLongPressMeasuredMs(c);
        if (max <= 0) {
            return 0;
        }
        int v = sp(c).getInt(K_LP_MEASURED_MIN, 0);
        if (v <= 0) {
            return max;
        }
        return Math.min(v, max);
    }

    /** 一次写入实测区间：最快 minMs ~ 最慢 maxMs（最慢当长按边界，二者之差当抖动）。 */
    public static void setLongPressMeasuredRange(Context c, int minMs, int maxMs) {
        int hi = Math.max(0, maxMs);
        int lo = Math.max(0, Math.min(minMs, hi));
        sp(c).edit().putInt(K_LP_MEASURED, hi).putInt(K_LP_MEASURED_MIN, lo).apply();
    }

    /** 单值写入（既是最好也是最慢，抖动 0）；保留给旧调用。 */
    public static void setLongPressMeasuredMs(Context c, int v) {
        int hi = Math.max(0, v);
        sp(c).edit().putInt(K_LP_MEASURED, hi).putInt(K_LP_MEASURED_MIN, hi).apply();
    }

    /** 当前模式：MODE_CLICK（连点模式）或 MODE_RECORD（录制模式），默认连点模式。 */
    public static int getRunMode(Context c) {
        return sp(c).getInt(K_RUN_MODE, MODE_CLICK) == MODE_RECORD ? MODE_RECORD : MODE_CLICK;
    }

    public static void setRunMode(Context c, int mode) {
        sp(c).edit().putInt(K_RUN_MODE, mode == MODE_RECORD ? MODE_RECORD : MODE_CLICK).apply();
    }

    /** 悬浮面板的「频率」大块是否收起；默认收起（v3.0 起悬浮窗精简，需要看频率时点「频率 ▸」展开）。 */
    public static boolean isRateCollapsed(Context c) {
        return sp(c).getBoolean(K_RATE_COLLAPSED, true);
    }

    public static void setRateCollapsed(Context c, boolean v) {
        sp(c).edit().putBoolean(K_RATE_COLLAPSED, v).apply();
    }

}