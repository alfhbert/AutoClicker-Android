package com.gugugu.autoclicker;

import java.util.Locale;

/**
 * 纯逻辑层：不依赖任何 Android API，便于在编译机上直接做单元自测。
 */
public final class ClickLogic {

    public static final int INTERVAL_MIN = 5;
    public static final int INTERVAL_MAX = 10000;
    public static final int INTERVAL_DEFAULT = 200;

    /** 点击次数上限可选的刻度，0 表示不限次数。 */
    static final int[] LIMIT_STEPS = {0, 10, 30, 50, 100, 300, 500, 1000, 3000, 5000, 10000, 30000};

    private ClickLogic() {
    }

    public static int clampInterval(int v) {
        if (v < INTERVAL_MIN) {
            return INTERVAL_MIN;
        }
        if (v > INTERVAL_MAX) {
            return INTERVAL_MAX;
        }
        return v;
    }

    /** 按当前档位增减间隔：5 ms 起步细调，大值粗调。 */
    public static int stepInterval(int current, int dir) {
        int v = clampInterval(current);
        int step;
        if (v < 50) {
            step = 5;
        } else if (v < 100) {
            step = 10;
        } else if (v < 500) {
            step = 50;
        } else if (v < 2000) {
            step = 100;
        } else {
            step = 500;
        }
        int next = dir >= 0 ? v + step : v - step;
        return clampInterval(next);
    }

    /**
     * 单次按下时长：必须明显小于间隔，否则两次手势会重叠。
     * 间隔越短按下越干脆，5 ms 档只用 1 ms；长间隔保持 36 ms 以保证应用能识别。
     */
    public static long tapDurationMs(int intervalMs) {
        int v = clampInterval(intervalMs);
        if (v <= 10) {
            return 1;
        }
        if (v <= 40) {
            long d = v / 5L;
            return d < 2 ? 2 : d;
        }
        long d = v / 4L;
        if (d < 4) {
            d = 4;
        }
        return Math.min(20, d);
    }

    /**
     * 下一次点击相对于本次点击起点的目标时刻偏移；若设备已经落后，
     * 直接跳到「现在 + 间隔」，避免补发积压的点击形成突发连击。
     */
    public static long nextDelay(long now, long targetTick, int intervalMs) {
        long step = Math.max(INTERVAL_MIN, intervalMs);
        long tick = targetTick + step;
        if (tick < now) {
            tick = now + step;
        }
        return Math.max(0, tick - now);
    }

    public static String formatInterval(int ms) {
        if (ms < 1000) {
            return ms + " ms";
        }
        if (ms % 1000 == 0) {
            return (ms / 1000) + " s";
        }
        String s = String.format(java.util.Locale.US, "%.1f", ms / 1000.0);
        if (s.endsWith(".0")) {
            s = s.substring(0, s.length() - 2);
        }
        return s + " s";
    }

    public static String formatLimit(int limit) {
        return limit <= 0 ? "不限" : String.valueOf(limit);
    }

    public static int nextLimit(int current, int dir) {
        int idx = indexOfExact(current);
        if (idx < 0) {
            // 非刻度值（例如旧版本遗留）：先归位到最近的刻度，不额外跳档
            return LIMIT_STEPS[firstAtLeast(current)];
        }
        int n = dir >= 0 ? idx + 1 : idx - 1;
        if (n < 0) {
            n = 0;
        }
        if (n >= LIMIT_STEPS.length) {
            n = LIMIT_STEPS.length - 1;
        }
        return LIMIT_STEPS[n];
    }

    private static int indexOfExact(int cur) {
        for (int i = 0; i < LIMIT_STEPS.length; i++) {
            if (LIMIT_STEPS[i] == cur) {
                return i;
            }
        }
        return -1;
    }

    private static int firstAtLeast(int cur) {
        for (int i = 0; i < LIMIT_STEPS.length; i++) {
            if (LIMIT_STEPS[i] >= cur) {
                return i;
            }
        }
        return LIMIT_STEPS.length - 1;
    }

    /** 达到设定上限就应停止；limit<=0 表示不限。 */
    public static boolean shouldStop(int done, int limit) {
        return limit > 0 && done >= limit;
    }

    // ---------------------------------------------------------------- 复现重复次数

    /** 复现重复次数可选刻度，0 表示无限循环。 */
    static final int[] REPEAT_STEPS = {1, 2, 3, 5, 10, 20, 50, 0};

    public static int clampRepeat(int v) {
        for (int s : REPEAT_STEPS) {
            if (s == v) {
                return v;
            }
        }
        return 1;
    }

    /** 在刻度间循环切换：+1 到下一档（∞ 之后回到 ×1），-1 反方向。 */
    public static int stepRepeat(int current, int dir) {
        int idx = 0;
        for (int i = 0; i < REPEAT_STEPS.length; i++) {
            if (REPEAT_STEPS[i] == current) {
                idx = i;
                break;
            }
        }
        int n = REPEAT_STEPS.length;
        int next = dir >= 0 ? (idx + 1) % n : (idx - 1 + n) % n;
        return REPEAT_STEPS[next];
    }

    public static String formatRepeat(int v) {
        return v <= 0 ? "∞" : ("×" + v);
    }

    // ---------------------------------------------------------------- 复现倍率

    /**
     * 复现播放倍率（百分比整数，1 个单位 = 0.01×）：支持 0.50× ～ 5.00× 之间任意 0.01× 的取值，
     * 可以细调成 1.12× 这种（不再只有 0.5×/1×/1.5×/2×/3×/5× 几档粗刻度——倍率一大，
     * 长按被安全下限一抬，整条时间轴的比例就对不上了）。
     */
    public static final int SPEED_MIN = 50;
    public static final int SPEED_MAX = 500;
    public static final int SPEED_DEFAULT = 100;
    /** −/＋ 按钮一次的步进：0.05×；要更细（如 1.12×）直接点倍率数值输入。 */
    public static final int SPEED_STEP = 5;

    public static int clampSpeed(int v) {
        if (v <= 0) {
            return SPEED_DEFAULT;
        }
        if (v < SPEED_MIN) {
            return SPEED_MIN;
        }
        if (v > SPEED_MAX) {
            return SPEED_MAX;
        }
        return v;
    }

    /** −/＋ 调倍率：每次 ±SPEED_STEP（0.05×），到 0.50× / 5.00× 边界停住。 */
    public static int stepSpeed(int current, int dir) {
        int cur = clampSpeed(current);
        return clampSpeed(dir >= 0 ? cur + SPEED_STEP : cur - SPEED_STEP);
    }

    /** 倍率文本：100→「1×」、150→「1.5×」、112→「1.12×」、105→「1.05×」（最多两位小数）。 */
    public static String formatSpeed(int v) {
        int sp = clampSpeed(v);
        if (sp % 100 == 0) {
            return (sp / 100) + "×";
        }
        if (sp % 10 == 0) {
            return String.format(Locale.US, "%.1f×", sp / 100.0);
        }
        return String.format(Locale.US, "%.2f×", sp / 100.0);
    }

    /**
     * 解析用户输入的倍率文字（「1.12」「1.12×」「1.12x」）→ 百分比整数（112）。
     * 非法或超出 0.50×～5.00× 返回 -1。
     */
    public static int parseSpeed(String text) {
        if (text == null) {
            return -1;
        }
        String s = text.trim();
        if (s.endsWith("×") || s.endsWith("x") || s.endsWith("X")) {
            s = s.substring(0, s.length() - 1).trim();
        }
        if (s.isEmpty()) {
            return -1;
        }
        try {
            double v = Double.parseDouble(s);
            if (Double.isNaN(v) || Double.isInfinite(v) || v <= 0) {
                return -1;
            }
            long pct = Math.round(v * 100.0);
            if (pct < SPEED_MIN || pct > SPEED_MAX) {
                return -1;
            }
            return (int) pct;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** 按倍率缩放一条手势的时长（ms）：倍率越高越短，最少 1 ms。 */
    public static int scaleDuration(int ms, int speedPercent) {
        int sp = clampSpeed(speedPercent);
        long scaled = (Math.max(1, ms) * 100L + sp / 2L) / sp;
        return (int) Math.max(1L, scaled);
    }

    // ---------------------------------------------------------------- 长按与复现时长

    /** 录到的按住时长达到这个值（ms）才可能是长按（系统默认长按时长 500 ms）。 */
    public static final int LONG_PRESS_MIN_MS = 500;
    /** 不知道设备真实长按阈值时（ViewConfiguration.getLongPressTimeout() 拿不到）的估算值。 */
    public static final int LONG_PRESS_TIMEOUT_FALLBACK_MS = 400;
    /**
     * 长按复现的安全余量（ms）：按住时长必须 ≥ 系统长按阈值 + 这个余量，目标应用才会稳定把它认成长按。
     * 正好等于阈值是临界值（DOWN→UP 与长按计时器赛跑），会时灵时不灵（一轮成功、下一轮变点击），所以必须留余量。
     */
    public static final int LONG_PRESS_SAFE_MARGIN_MS = 100;
    /**
     * 长按复现的绝对最低按住时长（ms）：不管系统报的长按阈值多小，按住时长都不低于它。
     * 有些机型/系统设置会把 ViewConfiguration.getLongPressTimeout() 报成 300 ms 甚至更小，
     * 但目标应用自己的长按判定可能仍是 400~500 ms（自定义阈值）：只按「阈值+余量」算出来的 0.4s
     * 会正好卡在目标应用长按判定的边缘——一轮碰巧触发、下一轮就变点击（图片被点开、二级菜单出不来）。
     * 500 ms 是实测在这类机型上「操作都能成」的稳定值，所以作为固定保底。
     */
    public static final int LONG_PRESS_MIN_SAFE_MS = 500;
    /** 长按判定允许的最大偏移（px）：按住时的轻微抖动不算移动。 */
    public static final int LONG_PRESS_SLOP_PX = 16;

    /**
     * 是否是一条「按住不动」的长按手势：持续 ≥ LONG_PRESS_MIN_MS，且所有采样点离按下点都不超过 LONG_PRESS_SLOP_PX。
     * 长按必须保持按住时长，按倍率把它缩短后目标应用不会再把它当成长按。
     */
    public static boolean isLongPress(int durationMs, int[] xs, int[] ys) {
        return isLongPress(durationMs, xs, ys, LONG_PRESS_SLOP_PX);
    }

    /**
     * 同上，但用调用方给的偏移容差 slopPx：回放时传设备真实的 touch slop——
     * 只要按住期间手指没超过它，目标应用就不会把这次按住当滑动，长按一定会触发。
     */
    public static boolean isLongPress(int durationMs, int[] xs, int[] ys, int slopPx) {
        return isLongPress(durationMs, xs, ys, slopPx, LONG_PRESS_MIN_MS);
    }

    /**
     * 同上，并指定「按住多久才算长按」的边界 minDurationMs（见 {@link #longPressDetectMin}）：
     * 录到的手势只要按住时长 ≥ 长按边界就按长按记，复现时按长按的安全下限注入，不会退化成点击。
     */
    public static boolean isLongPress(int durationMs, int[] xs, int[] ys, int slopPx, int minDurationMs) {
        if (durationMs < minDurationMs || xs == null || ys == null
                || xs.length == 0 || xs.length != ys.length) {
            return false;
        }
        int x0 = xs[0];
        int y0 = ys[0];
        long slop = Math.max(1, slopPx);
        long slopSq = slop * slop;
        for (int i = 1; i < xs.length; i++) {
            long dx = xs[i] - x0;
            long dy = ys[i] - y0;
            if (dx * dx + dy * dy > slopSq) {
                return false;
            }
        }
        return true;
    }

    /**
     * 本机「长按边界」的有效阈值（ms）：系统长按阈值 ViewConfiguration.getLongPressTimeout()
     * 与设置页「长按边界测算」实测出来的长按反应耗时（measuredMs，没测过传 0）取大者；
     * 系统值取不到（<=0）时按 LONG_PRESS_TIMEOUT_FALLBACK_MS 估。
     */
    public static int longPressThreshold(int systemThresholdMs, int measuredMs) {
        int th = systemThresholdMs > 0 ? systemThresholdMs : LONG_PRESS_TIMEOUT_FALLBACK_MS;
        return Math.max(th, Math.max(0, measuredMs));
    }

    /**
     * 录制时「这一条按住算不算长按」的边界（ms）：按住时长 ≥ 它就算长按。
     * 取长按阈值（到了这个时长目标应用已经会弹长按），封顶 LONG_PRESS_MIN_MS（500）。
     * 例：阈值 400 ms 的机器上按了 430 ms —— 目标应用其实已经触发长按了，这里也必须按长按记，
     * 复现时才会按「不低于安全下限」的按住时长注入，而不是被倍率缩成一次点击。
     */
    public static int longPressDetectMin(int thresholdMs) {
        int th = thresholdMs > 0 ? thresholdMs : LONG_PRESS_TIMEOUT_FALLBACK_MS;
        return Math.min(th, LONG_PRESS_MIN_MS);
    }

    /**
     * 长按复现的安全下限（ms）：max(长按边界 thresholdMs + 安全余量, 绝对最低时长 {@link #LONG_PRESS_MIN_SAFE_MS})。
     * thresholdMs 传有效长按边界（见 {@link #longPressThreshold}：系统阈值与实测取大者）；取不到（<=0）时按 LONG_PRESS_TIMEOUT_FALLBACK_MS 估。
     * 光看系统阈值不够：有的系统把阈值报成 300 ms，而目标应用自己的长按判定仍是 400~500 ms，
     * 只算「阈值+余量」会落在目标应用的判定边缘（一轮成、下一轮败）。所以再加一个固定 500 ms 保底。
     */
    public static int longPressSafeMin(int thresholdMs) {
        int th = thresholdMs > 0 ? thresholdMs : LONG_PRESS_TIMEOUT_FALLBACK_MS;
        return Math.max(th + LONG_PRESS_SAFE_MARGIN_MS, LONG_PRESS_MIN_SAFE_MS);
    }

    /**
     * 抖动余量的上限（ms）：设置页多次实测里「最慢 - 最快」的差就是目标/系统长按反应的抖动幅度，
     * 叠进安全下限的余量里；差再大也只加这么多（防止一次异常卡顿把下限撑到离谱）。
     */
    public static final int LONG_PRESS_JITTER_MAX_MS = 300;

    /**
     * 长按反应的抖动幅度（ms）= 实测最慢 - 实测最快（截到 LONG_PRESS_JITTER_MAX_MS）。
     * 第三方应用的长按判定是它主线程上的延时回调，每次真正触发的时间会随当时负载抖（这次 420、下次 620）：
     * 只拿一个固定数字贴边跑，总有几轮会被抖出去变成点击。把抖动幅度算进余量里，下限就压过最慢那次。
     */
    public static int longPressJitter(int minMs, int maxMs) {
        if (minMs <= 0 || maxMs <= 0 || maxMs <= minMs) {
            return 0;
        }
        return Math.min(maxMs - minMs, LONG_PRESS_JITTER_MAX_MS);
    }

    /**
     * 算安全下限用的「有效边界」= 长按边界 + 抖动余量（见 {@link #longPressJitter}）。
     * 把它（而不是裸边界）传给 {@link #longPressSafeMin(int)} / {@link #replayDuration}，
     * 安全下限就 = max(边界 + 100 + 抖动, 500)，把第三方应用的抖动也盖住。
     */
    public static int longPressFloorBase(int thresholdMs, int jitterMs) {
        int th = thresholdMs > 0 ? thresholdMs : LONG_PRESS_TIMEOUT_FALLBACK_MS;
        return th + Math.max(0, jitterMs);
    }

    // ---------------------------------------------------------------- 长按「按住直到界面响应」

    /**
     * 长按「按住直到目标应用响应才松手」的额外等待上限（ms）：按满原本该按的时长后，
     * 如果还没看到目标应用任何界面事件（弹出菜单 / 内容变化 / 新窗口），继续按住最多这么久；
     * 一看到响应就立刻松手。第三方应用这次 420ms、下次 600ms 才认出来，都能等它认出来再松。
     */
    public static final long LONG_PRESS_REACT_WAIT_MS = 800L;
    /** 按住等响应时每一段续笔（continueStroke）的时长（ms）：每段结束看一眼有没有响应。 */
    public static final long LONG_PRESS_HOLD_SLICE_MS = 80L;

    /** 「按住等响应」的按住上限 = 原本该按的时长 + LONG_PRESS_REACT_WAIT_MS。 */
    public static long longPressHoldMax(long minHoldMs) {
        return Math.max(1L, minHoldMs) + LONG_PRESS_REACT_WAIT_MS;
    }

    /**
     * 每一段按住（续笔）结束时判断：还应该继续按着，还是可以松手了。
     * ① 还没到原本该按的时长 minHoldMs → 继续按（绝不比固定时长方案松得早）；
     * ② 到了之后：已经看到目标应用界面响应 reacted → 松手；
     * ③ 还没看到响应 → 继续按着等，直到 holdMaxMs；到 holdMaxMs → 松手。
     */
    public static boolean holdShouldContinue(long elapsedMs, long minHoldMs, long holdMaxMs, boolean reacted) {
        if (elapsedMs < minHoldMs) {
            return true;
        }
        if (reacted) {
            return false;
        }
        return elapsedMs < holdMaxMs;
    }

    /**
     * 下一段续笔的时长（ms）：返回 0 表示该松手了（调用方发 1ms 的收尾笔抬起）；
     * 否则再按一段：没到最低时长 / 没响应 → 再按 LONG_PRESS_HOLD_SLICE_MS，最后一段按剩余到 holdMaxMs 截断。
     */
    public static long holdNextSliceMs(long elapsedMs, long minHoldMs, long holdMaxMs, boolean reacted) {
        if (!holdShouldContinue(elapsedMs, minHoldMs, holdMaxMs, reacted)) {
            return 0L;
        }
        if (elapsedMs < minHoldMs) {
            return LONG_PRESS_HOLD_SLICE_MS;
        }
        long remain = holdMaxMs - elapsedMs;
        return Math.max(1L, Math.min(remain, LONG_PRESS_HOLD_SLICE_MS));
    }

    /**
     * 复现时这一条手势实际按住多久（ms）。整条时间轴按倍率同比例缩放（1× 与录制 1:1；2× 一半；0.5× 两倍），
     * 唯一例外是<b>长按有物理安全下限</b>：按比例算出来的时长若低于 {@link #longPressSafeMin}（系统长按阈值 + 余量），
     * 就按安全下限注入 —— 低于它就触发不了长按，会被目标应用当点击。安全下限之上仍严格同比例。
     * 点击、滑动没有下限，始终严格同比例。
     */
    public static int replayDuration(int durationMs, boolean longPress, boolean singlePoint, int speedPercent) {
        return replayDuration(durationMs, longPress, singlePoint, speedPercent, LONG_PRESS_TIMEOUT_FALLBACK_MS);
    }

    /** 同上，但用设备真实的系统长按阈值（ViewConfiguration.getLongPressTimeout()）。 */
    public static int replayDuration(int durationMs, boolean longPress, boolean singlePoint, int speedPercent,
                                     int longPressThresholdMs) {
        int scaled = scaleDuration(durationMs, speedPercent);
        if (longPress) {
            return Math.max(scaled, longPressSafeMin(longPressThresholdMs));
        }
        return scaled;
    }

    /** 这一条长按在倍率 speedPercent 下是否被安全下限抬高了（即按比例算本来会低于安全下限）。 */
    public static boolean longPressFloored(int durationMs, int speedPercent, int longPressThresholdMs) {
        return scaleDuration(durationMs, speedPercent) < longPressSafeMin(longPressThresholdMs);
    }

    /**
     * 长按被安全下限抬高时给界面/日志的一句说明（没抬高返回空串）：
     * 阈值驱动时「长按按安全下限 0.6s（按比例 0.4s 低于系统长按阈值 0.5s + 余量，会变点击）」；
     * 固定保底驱动时「长按按安全下限 0.5s（按比例 0.4s 低于长按稳定触发的最低时长 0.5s，会变点击）」。
     */
    public static String longPressFloorNote(int durationMs, int speedPercent, int longPressThresholdMs) {
        int scaled = scaleDuration(durationMs, speedPercent);
        int floor = longPressSafeMin(longPressThresholdMs);
        if (scaled >= floor) {
            return "";
        }
        int th = longPressThresholdMs > 0 ? longPressThresholdMs : LONG_PRESS_TIMEOUT_FALLBACK_MS;
        if (th + LONG_PRESS_SAFE_MARGIN_MS >= LONG_PRESS_MIN_SAFE_MS) {
            return String.format(Locale.US,
                    "长按按安全下限 %.1fs（按比例 %.1fs 低于系统长按阈值 %.1fs + 余量，会变点击）",
                    floor / 1000.0, scaled / 1000.0, th / 1000.0);
        }
        return String.format(Locale.US,
                "长按按安全下限 %.1fs（按比例 %.1fs 低于长按稳定触发的最低时长 %.1fs，会变点击）",
                floor / 1000.0, scaled / 1000.0, LONG_PRESS_MIN_SAFE_MS / 1000.0);
    }

    /** 录制补发：刚录下的手势原样注入给下面应用时的按住/滑动时长（与手按住/划动的时长 1:1 原样，不缩放）。 */
    public static int passThroughDuration(int durationMs, boolean longPress, boolean singlePoint) {
        return Math.max(1, durationMs);
    }

    /** 复现步骤标签：「长按 1.2s」/「点击」/「滑动 0.6s」，时长按这一轮实际注入的按住时长算；长按被安全下限抬高时带「(下限)」。 */
    public static String replayStepLabel(int durationMs, boolean longPress, boolean singlePoint, int speedPercent) {
        return replayStepLabel(durationMs, longPress, singlePoint, speedPercent, LONG_PRESS_TIMEOUT_FALLBACK_MS);
    }

    /** 同上，用设备真实长按阈值算安全下限。 */
    public static String replayStepLabel(int durationMs, boolean longPress, boolean singlePoint, int speedPercent,
                                         int longPressThresholdMs) {
        int play = replayDuration(durationMs, longPress, singlePoint, speedPercent, longPressThresholdMs);
        String s = playKindLabel(play, longPress, singlePoint);
        if (longPress && longPressFloored(durationMs, speedPercent, longPressThresholdMs)) {
            s += "(下限)";
        }
        return s;
    }

    /** 按实际注入的按住时长给「长按 0.5s」/「点击」/「滑动 0.4s」（复现指示圆点旁的字、标签基础）。 */
    public static String playKindLabel(int playDurationMs, boolean longPress, boolean singlePoint) {
        if (longPress) {
            return String.format(Locale.US, "长按 %.1fs", playDurationMs / 1000.0);
        }
        if (singlePoint) {
            return "点击";
        }
        return String.format(Locale.US, "滑动 %.1fs", playDurationMs / 1000.0);
    }

    /**
     * 无障碍滚动事件 → 复现用的滑动折线 [x0, y0, x1, y1]（一条直线，两条端点）。
     * 落在滚动区域中心，手指方向与内容滚动方向相反（内容往下滚 = 手指往上划）；scrollDelta 全 0 时按「往下翻」处理。
     */
    public static int[] scrollSwipePath(int left, int top, int right, int bottom, int scrollDx, int scrollDy) {
        int w = Math.max(1, right - left);
        int h = Math.max(1, bottom - top);
        int cx = left + w / 2;
        int cy = top + h / 2;
        if (scrollDy == 0 && scrollDx == 0) {
            scrollDy = Math.max(1, h / 3);
        }
        if (Math.abs(scrollDy) >= Math.abs(scrollDx)) {
            int len = clampSpan(Math.abs(scrollDy), Math.max(80, h / 5), Math.max(120, (h * 3) / 5));
            int half = len / 2;
            if (scrollDy > 0) {
                // 内容往下滚（手指往上划）：起点在下方，终点在上方
                return new int[]{cx, cy + half, cx, cy - half};
            }
            return new int[]{cx, cy - half, cx, cy + half};
        }
        int len = clampSpan(Math.abs(scrollDx), Math.max(80, w / 5), Math.max(120, (w * 3) / 5));
        int half = len / 2;
        if (scrollDx > 0) {
            // 内容往右滚（手指往左划）
            return new int[]{cx + half, cy, cx - half, cy};
        }
        return new int[]{cx - half, cy, cx + half, cy};
    }

    /** 滚动合成一条滑动时用多长：至少 180 ms，最多 800 ms，中间原样。 */
    public static int scrollSwipeDuration(long spanMs) {
        if (spanMs < 180L) {
            return 180;
        }
        if (spanMs > 800L) {
            return 800;
        }
        return (int) spanMs;
    }

    private static int clampSpan(int v, int lo, int hi) {
        if (v < lo) {
            return lo;
        }
        return Math.min(v, hi);
    }

    /** 按倍率缩放两拍之间的间隔（ms）：可以为 0，不会为负。 */
    public static long scaleGap(long gapMs, int speedPercent) {
        if (gapMs <= 0L) {
            return 0L;
        }
        int sp = clampSpeed(speedPercent);
        return Math.max(0L, (gapMs * 100L + sp / 2L) / sp);
    }
}