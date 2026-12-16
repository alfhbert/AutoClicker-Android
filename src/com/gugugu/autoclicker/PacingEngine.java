package com.gugugu.autoclicker;

/**
 * 自节拍引擎：不依赖 Android API，纯逻辑可测。
 *
 * <p>v2.0 升降策略：
 * <ul>
 *   <li>过载（定时器到点而上一拍手势还没回调）时以 {@code overhead = rtt - tapMs} 计算
 *       所需的最小周期（{@link #candidateFor(long)}），只有该值严格大于
 *       当前下限才上调；瞬时毛刺只记一次掉拍，不改数字；</li>
 *   <li>稳定模式下默认<b>绝对锁定</b>：探底关闭、过载也不改下限，只累计掉拍；
 *       只有用户显式打开 {@link #setAutoRaiseInStable(boolean)} 才允许按同一公式上调；</li>
 *   <li>自适应模式下探底节奏按周期抖动自适应，成功后等待逐次翻倍，失败按退避表重试。</li>
 * </ul>
 */
public final class PacingEngine {

    public static final int MIN_INTERVAL = 5;
    /** 下限上涨的硬上限，防止异常负载导致无限上调。 */
    public static final int MAX_FLOOR = 200;
    /** 抬升候选值的安全余量：按下时长 + 实测开销 + 余量 ≤ 周期。 */
    public static final int MARGIN_MS = 1;

    public static final long WINDOW_MIN_MS = 2_500L;
    public static final long WINDOW_MAX_MS = 12_000L;
    public static final long WINDOW_DEFAULT_MS = 8_000L;
    /** 自适应模式下探底等待翻倍后的封顶值。 */
    public static final long STABLE_MAX_WAIT_MS = 30_000L;

    private static final long[] BACKOFF_MS = {6_000L, 15_000L, 40_000L, 90_000L, 120_000L};
    private static final int SAMPLE_CAP = 8;
    private static final int DROP_RING = 8;

    /** 过载确认窗口：这段时间内累计这么多次过载，才认为"真的撑不住"。 */
    public static final long OVERLOAD_WINDOW_MS = 1_500L;
    public static final int OVERLOAD_CONFIRM = 3;
    /** 长期兜底：5 秒内掉拍这么多次，即使不连续也认为撑不住。 */
    public static final long LONG_DROP_WINDOW_MS = 5_000L;
    public static final int LONG_DROP_LIMIT = 5;
    /** 回调迟一次最多允许把下限抬高 25%，避免单拍毛刺把下限顶飞。 */
    private static final int MAX_GROW_DIV = 4;
    private static final int OVERLOAD_CAP = 8;

    private int target;
    private int floor;
    private long gestureStartAt;
    private boolean overrun;
    private long lastRtt = -1;
    private long lastOverhead = -1;
    private int lastTapMs = 1;
    /** 本次发拍比计划晚了多少（主线程忙/发拍迟）。 */
    private long lastFireLag;

    // 近期过载样本：用于"是否真的撑不住"的多数判定，单拍毛刺不参与
    private final long[] overloadOverhead = new long[OVERLOAD_CAP];
    private final long[] overloadAt = new long[OVERLOAD_CAP];
    private int overloadNext;
    private int overloadFilled;

    // 实际周期采样（用于算抖动）
    private final long[] samples = new long[SAMPLE_CAP];
    private int sampleNext;
    private int sampleCount;
    private long lastEndAt = -1;

    // 掉拍记录（运行期间）
    private int dropCount;
    private final long[] dropStamps = new long[DROP_RING];
    private int dropNext;
    private int dropFilled;

    // 探底状态
    private boolean clockReady;
    private boolean restartStable;
    private long stableSince;
    private boolean probing;
    private int floorBeforeProbe;
    private int probeFailures;
    private int probeStreak;

    // 稳定运行模式
    private boolean stableMode;
    private boolean autoRaiseInStable;
    private int stableGrowth;

    // 测试专用节奏（只压缩"等多久再试"和加大探底步长，判定规则不变）
    private int probeFastStep;
    private long probeFastWindow;

    public PacingEngine(int targetInterval, int savedFloor) {
        this.target = clampInterval(targetInterval);
        this.floor = clampFloor(savedFloor);
    }

    public int target() {
        return target;
    }

    public void setTarget(int targetInterval) {
        int v = clampInterval(targetInterval);
        if (v != target) {
            target = v;
            if (probing) {
                // 目标变了，未确认的探底作废，回到探测前下限
                floor = clampFloor(floorBeforeProbe);
                probing = false;
            }
            restartStable = true;
        }
    }

    public int floor() {
        return floor;
    }

    public int effectiveInterval() {
        return Math.max(target, floor);
    }

    public boolean isClamped() {
        return effectiveInterval() > target;
    }

    public boolean isProbing() {
        return probing;
    }

    public boolean isStableMode() {
        return stableMode;
    }

    /**
     * 测试专用节奏：把探底的「等多久再试 / 确认多久」固定下来，并允许更大的探底步长。
     *
     * <p>判定规则一点没变（过载要 1.5 秒内累计 3 次才确认、取中位数、单次涨幅封顶 25%、
     * 探底撑不住就整段回滚），只是不再用运行时那套为了省电设计的指数退避
     * （2.5→5→10→20 秒、失败 6/15/40/90 秒），否则 30 秒内根本走不出几次探底，
     * 下限会一直停在刚开始被抬高后的偏大值上。
     *
     * @param stepMs   探底一次降多少毫秒，&lt;=0 表示恢复正常步长
     * @param windowMs 等多久再试 / 确认多久（毫秒），&lt;=0 表示恢复正常节奏
     */
    public void setProbeFast(int stepMs, long windowMs) {
        probeFastStep = Math.max(0, stepMs);
        probeFastWindow = Math.max(0L, windowMs);
    }

    /**
     * 切换稳定运行模式。开启时如果正处在探底途中，先回滚到探测前的下限再锁定，
     * 避免把没有通过确认窗口的偏低值锁死。
     */
    public void setStableMode(boolean on) {
        if (on != stableMode) {
            if (on && probing) {
                floor = clampFloor(floorBeforeProbe);
            }
            stableMode = on;
            probing = false;
            restartStable = true;
        }
    }

    /** 稳定模式下是否允许过载自动上调（默认关）。 */
    public void setAutoRaiseInStable(boolean on) {
        autoRaiseInStable = on;
    }

    public boolean isAutoRaiseInStable() {
        return autoRaiseInStable;
    }

    public int stableGrowth() {
        return stableGrowth;
    }

    public int dropCount() {
        return dropCount;
    }

    /** 最近 windowMs 内的掉拍次数（含 now 时刻）。 */
    public int recentDrops(long now, long windowMs) {
        int n = Math.min(dropFilled, DROP_RING);
        int c = 0;
        for (int i = 0; i < n; i++) {
            long st = dropStamps[i];
            if (st >= 0 && st <= now && now - st <= windowMs) {
                c++;
            }
        }
        return c;
    }

    /** 本次手势应使用的按下时长，用于把按下耗时从 rtt 里扣掉。 */
    public void setLastTapMs(int tapMs) {
        lastTapMs = Math.max(1, tapMs);
    }

    /** 本次发拍的实际滞后（毫秒）：发拍时刻 − 计划时刻。 */
    public void noteFireLag(long lagMs) {
        lastFireLag = Math.max(0L, lagMs);
    }

    public long lastFireLag() {
        return lastFireLag;
    }

    /** 发拍本身就不准（主线程卡），这类过载不必等确认，直接抬。 */
    public boolean isFiringLate() {
        return lastFireLag > Math.max(2L, effectiveInterval() / 2L);
    }

    private void pushOverload(long now, long overhead) {
        overloadOverhead[overloadNext] = overhead;
        overloadAt[overloadNext] = now;
        overloadNext = (overloadNext + 1) % OVERLOAD_CAP;
        if (overloadFilled < OVERLOAD_CAP) {
            overloadFilled++;
        }
    }

    private void clearOverloads() {
        overloadFilled = 0;
        overloadNext = 0;
    }

    /** 最近 windowMs 内的过载次数。 */
    public int overloadCount(long now, long windowMs) {
        int c = 0;
        for (int i = 0; i < overloadFilled; i++) {
            long st = overloadAt[i];
            if (st >= 0 && st <= now && now - st <= windowMs) {
                c++;
            }
        }
        return c;
    }

    /** 最近 windowMs 内过载样本的 overhead 中位数（升序取中间）。 */
    public long medianOverhead(long now, long windowMs) {
        long[] buf = new long[OVERLOAD_CAP];
        int n = 0;
        for (int i = 0; i < overloadFilled; i++) {
            long st = overloadAt[i];
            if (st >= 0 && st <= now && now - st <= windowMs) {
                buf[n++] = overloadOverhead[i];
            }
        }
        if (n == 0) {
            return 0L;
        }
        for (int i = 1; i < n; i++) {
            long v = buf[i];
            int j = i - 1;
            while (j >= 0 && buf[j] > v) {
                buf[j + 1] = buf[j];
                j--;
            }
            buf[j + 1] = v;
        }
        return buf[n / 2];
    }

    public long nextProbeWaitMs() {
        return probeWaitMs();
    }

    public long probeWindowMs() {
        double cv = variability();
        if (cv < 0) {
            return WINDOW_DEFAULT_MS;
        }
        if (cv <= 0.03) {
            return WINDOW_MIN_MS;
        }
        if (cv <= 0.08) {
            return 4_000L;
        }
        if (cv <= 0.15) {
            return 8_000L;
        }
        if (cv <= 0.30) {
            return 15_000L;
        }
        return WINDOW_MAX_MS;
    }

    public int probeStepMs() {
        if (probeFastStep > 0) {
            return probeFastStep;
        }
        double cv = variability();
        if (cv < 0 || cv > 0.12) {
            return 1;
        }
        if (cv <= 0.03) {
            return 2 + Math.min(probeStreak, 1);
        }
        return 1;
    }

    public double variability() {
        int n = Math.min(sampleCount, SAMPLE_CAP);
        if (n < 3) {
            return -1;
        }
        double sum = 0;
        for (int i = 0; i < n; i++) {
            sum += sampleAt(i);
        }
        double mean = sum / n;
        if (mean <= 0) {
            return -1;
        }
        double var = 0;
        for (int i = 0; i < n; i++) {
            double d = sampleAt(i) - mean;
            var += d * d;
        }
        return Math.sqrt(var / n) / mean;
    }

    public long lastRtt() {
        return lastRtt;
    }

    /** 最近一次手势的系统开销（rtt − 按下时长）。 */
    public long lastOverhead() {
        return lastOverhead;
    }

    /** 每次开始连点时调用，重置探底计时、失败退避与掉拍统计。 */
    public void startRun(long now) {
        clockReady = true;
        restartStable = false;
        stableSince = now;
        probing = false;
        probeFailures = 0;
        probeStreak = 0;
        stableGrowth = 0;
        sampleNext = 0;
        sampleCount = 0;
        lastEndAt = -1;
        dropCount = 0;
        dropNext = 0;
        dropFilled = 0;
        clearOverloads();
        lastFireLag = 0;
        for (int i = 0; i < DROP_RING; i++) {
            dropStamps[i] = -1;
        }
    }

    /** 记录一次手势开始，返回本次应使用的间隔。 */
    public int beginGesture(long now) {
        gestureStartAt = now;
        overrun = false;
        return effectiveInterval();
    }

    /** 定时器到点但手势尚未回调：标记过载。 */
    public void markOverrun() {
        overrun = true;
    }

    /** 本拍是否被标记为过载（下一次 beginGesture 前有效）。 */
    public boolean isOverrun() {
        return overrun;
    }

    /**
     * 手势结束（正常回调或兜底释放）。
     *
     * @return 下限是否发生变化（调用方据此持久化并刷新界面）
     */
    public boolean endGesture(long now) {
        long rtt = Math.max(0, now - gestureStartAt);
        lastRtt = rtt;
        long overhead = Math.max(0L, rtt - lastTapMs);
        lastOverhead = overhead;
        if (lastEndAt >= 0) {
            long d = now - lastEndAt;
            if (d > 0) {
                pushSample(d);
            }
        }
        lastEndAt = now;
        if (!overrun) {
            return false;
        }
        dropCount++;
        dropStamps[dropNext] = now;
        dropNext = (dropNext + 1) % DROP_RING;
        if (dropFilled < DROP_RING) {
            dropFilled++;
        }
        int before = floor;
        if (probing) {
            // 探底失败一律回到探测前下限，不在"边界-1"上停留：那个值可能本身撑不住，
            // 会立刻再触发一次过载、被按 overhead 抬过头（如 12 反而被推到 13）
            probing = false;
            probeStreak = 0;
            floor = clampFloor(floorBeforeProbe);
            if (probeFailures < BACKOFF_MS.length) {
                probeFailures++;
            }
        } else if (stableMode && !autoRaiseInStable) {
            // 稳定运行锁定：过载只记掉拍，不改下限
            probeStreak = 0;
        } else {
            // 只有"真的撑不住"才抬：发拍迟（主线程卡）一次即可，
            // 回调迟则要 1.5 秒内累计 3 次过载，避免单拍毛刺把下限顶飞。
            boolean late = isFiringLate();
            pushOverload(now, overhead);
            boolean confirmed = late
                    || overloadCount(now, OVERLOAD_WINDOW_MS) >= OVERLOAD_CONFIRM
                    || recentDrops(now, LONG_DROP_WINDOW_MS) >= LONG_DROP_LIMIT;
            if (confirmed) {
                long basis = late ? Math.max(overhead, lastFireLag) : medianOverhead(now, OVERLOAD_WINDOW_MS);
                int cand = candidateFor(basis);
                if (cand > floor) {
                    int cap = late ? cand : floor + Math.max(1, floor / MAX_GROW_DIV);
                    floor = clampFloor(Math.min(cand, cap));
                }
                clearOverloads();
            }
            probeStreak = 0;
        }
        stableSince = now;
        clockReady = true;
        restartStable = false;
        return floor != before;
    }

    /**
     * 每次出拍/回调时调用，驱动探底。
     *
     * @return 下限是否被下调（开始了新的探底）
     */
    public boolean maybeProbe(long now) {
        if (stableMode) {
            return false;
        }
        if (!clockReady || restartStable) {
            clockReady = true;
            restartStable = false;
            stableSince = now;
            return false;
        }
        long elapsed = now - stableSince;
        if (probing) {
            if (elapsed < confirmWindowMs()) {
                return false;
            }
            probing = false;
            probeFailures = 0;
            probeStreak = Math.min(probeStreak + 1, 6);
            stableGrowth = Math.min(stableGrowth + 1, 12);
            stableSince = now;
            return false;
        } else if (elapsed < probeWaitMs()) {
            return false;
        }
        if (!isClamped() || floor <= MIN_INTERVAL) {
            return false;
        }
        floorBeforeProbe = floor;
        floor = Math.max(MIN_INTERVAL, floor - probeStepMs());
        probing = true;
        stableSince = now;
        return true;
    }

    public long confirmWindowMs() {
        if (probeFastWindow > 0) {
            return probeFastWindow;
        }
        long w = probeWindowMs() / 2;
        if (w < 1_200L) {
            return 1_200L;
        }
        if (w > 6_000L) {
            return 6_000L;
        }
        return w;
    }

    private long probeWaitMs() {
        if (probeFastWindow > 0) {
            return probeFastWindow;
        }
        long window = probeWindowMs();
        if (stableMode) {
            return window;
        }
        if (stableGrowth > 0) {
            long grown = window << Math.min(stableGrowth, 10);
            if (grown <= 0 || grown > STABLE_MAX_WAIT_MS) {
                grown = STABLE_MAX_WAIT_MS;
            }
            window = grown;
        }
        if (probeFailures == 0) {
            return window;
        }
        int i = Math.min(probeFailures - 1, BACKOFF_MS.length - 1);
        return Math.max(window, BACKOFF_MS[i]);
    }

    /** 已确认的下限：若正处在探底确认窗口内（尚未跑满确认时间），返回探测前的值。 */
    public int confirmedFloor() {
        return probing ? floorBeforeProbe : floor;
    }

    /** 应用内测出下限后直接覆盖写入。 */
    public void setFloor(int v) {
        floor = clampFloor(v);
        probing = false;
        probeStreak = 0;
        stableGrowth = 0;
        restartStable = true;
    }

    /** 用户手动重置本机校准。 */
    public void resetFloor() {
        floor = MIN_INTERVAL;
        probing = false;
        probeFailures = 0;
        probeStreak = 0;
        stableGrowth = 0;
        sampleNext = 0;
        sampleCount = 0;
        lastEndAt = -1;
        restartStable = true;
    }

    private void pushSample(long d) {
        samples[sampleNext] = d;
        sampleNext = (sampleNext + 1) % SAMPLE_CAP;
        if (sampleCount < SAMPLE_CAP) {
            sampleCount++;
        }
    }

    private long sampleAt(int i) {
        int idx = (sampleNext - 1 - i + SAMPLE_CAP * 2) % SAMPLE_CAP;
        return samples[idx];
    }

    private static int clampInterval(int v) {
        if (v < MIN_INTERVAL) {
            return MIN_INTERVAL;
        }
        if (v > 10000) {
            return 10000;
        }
        return v;
    }

    /**
     * 给定一次手势的实测开销，从 5 ms 起找第一个「按下时长 + 开销 + 余量 ≤ 周期」的周期。
     *
     * <p>运行时抬升（{@code endGesture}）与手动校准共用这一个函数，保证"抬到哪"只有一个答案。
     */
    public static int candidateFor(long overhead) {
        return candidateFor(overhead, MARGIN_MS);
    }

    public static int candidateFor(long overhead, int margin) {
        long budget = Math.max(0L, overhead) + Math.max(0, margin);
        for (int i = MIN_INTERVAL; i <= MAX_FLOOR; i++) {
            if (tapFor(i) + budget <= i) {
                return i;
            }
        }
        return MAX_FLOOR;
    }

    /** 按下时长：与 {@link ClickLogic#tapDurationMs(int)} 同一套规则，并保证不超过周期。 */
    public static int tapFor(int interval) {
        long tap = ClickLogic.tapDurationMs(interval);
        if (tap > interval - 1) {
            tap = Math.max(1, interval - 1);
        }
        return (int) tap;
    }

    private static int clampFloor(int v) {
        if (v < MIN_INTERVAL) {
            return MIN_INTERVAL;
        }
        if (v > MAX_FLOOR) {
            return MAX_FLOOR;
        }
        return v;
    }
}