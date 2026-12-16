package com.gugugu.autoclicker;

/**
 * 实时点击间隔采样：环形缓冲记录每一拍的<b>实际点击间隔</b>
 * （本拍手势起点 − 上一拍手势起点，ms），同时保留该拍的系统开销（rtt − 按下时长）、
 * 按下时长与是否掉拍，供曲线与诊断日志使用。纯逻辑，无 Android 依赖，可自测。
 *
 * <p>v2.0-beta4 及以前曲线画的是"系统开销"（rtt − 按下），用户看不出点击到底是多少 ms 一次；
 * beta5 起主曲线改为实际点击间隔。
 */
public final class LatencyTrace {

    public static final int CAP = 120;

    private static final LatencyTrace SHARED = new LatencyTrace();

    /** 主界面与运行面板共用的实时曲线数据源。 */
    public static LatencyTrace shared() {
        return SHARED;
    }

    private final int[] period = new int[CAP];
    private final int[] overhead = new int[CAP];
    private final int[] taps = new int[CAP];
    private final boolean[] drops = new boolean[CAP];
    private int next;
    private int count;
    private int dropTotal;
    private long lastStartAt;

    public synchronized void reset() {
        next = 0;
        count = 0;
        dropTotal = 0;
        lastStartAt = 0L;
        for (int i = 0; i < CAP; i++) {
            period[i] = 0;
            overhead[i] = 0;
            taps[i] = 0;
            drops[i] = false;
        }
    }

    /**
     * @param overheadMs 系统开销（rtt − 按下时长）
     * @param tapMs      按下时长
     * @param dropped    本拍是否掉拍
     * @param startAtMs  本拍手势起点（uptimeMillis），用来与上一拍起点之差得到实际点击间隔；
     *                   &lt;=0 表示未知（该拍不计入间隔）
     */
    public synchronized void push(int overheadMs, int tapMs, boolean dropped, long startAtMs) {
        int p = 0;
        if (startAtMs > 0) {
            if (lastStartAt > 0 && startAtMs > lastStartAt) {
                long d = startAtMs - lastStartAt;
                p = (int) Math.min(Integer.MAX_VALUE, d);
            }
            lastStartAt = startAtMs;
        }
        period[next] = p;
        overhead[next] = Math.max(0, overheadMs);
        taps[next] = Math.max(1, tapMs);
        drops[next] = dropped;
        next = (next + 1) % CAP;
        if (count < CAP) {
            count++;
        }
        if (dropped) {
            dropTotal++;
        }
    }

    public synchronized int size() {
        return count;
    }

    /** back=0 为最新一拍，back=1 为上一拍。 */
    public synchronized int periodAt(int back) {
        if (back < 0 || back >= count) {
            return 0;
        }
        int idx = (next - 1 - back + CAP * 2) % CAP;
        return period[idx];
    }

    public synchronized int overheadAt(int back) {
        if (back < 0 || back >= count) {
            return 0;
        }
        int idx = (next - 1 - back + CAP * 2) % CAP;
        return overhead[idx];
    }

    public synchronized int tapAt(int back) {
        if (back < 0 || back >= count) {
            return 0;
        }
        int idx = (next - 1 - back + CAP * 2) % CAP;
        return taps[idx];
    }

    public synchronized boolean dropAt(int back) {
        if (back < 0 || back >= count) {
            return false;
        }
        int idx = (next - 1 - back + CAP * 2) % CAP;
        return drops[idx];
    }

    /** 缓冲区里最近一段的掉拍数。 */
    public synchronized int dropCount() {
        int n = 0;
        for (int i = 0; i < count; i++) {
            if (dropAt(i)) {
                n++;
            }
        }
        return n;
    }

    /** 本次连点（自 reset 以来）累计掉拍数。 */
    public synchronized int dropTotal() {
        return dropTotal;
    }

    /** 最新一拍的间隔（ms）；0 表示还没有两拍可对比。 */
    public synchronized int current() {
        return count <= 0 ? 0 : periodAt(0);
    }

    /** 非零间隔样本数。 */
    public synchronized int periodSamples() {
        int n = 0;
        for (int i = 0; i < count; i++) {
            if (periodAt(i) > 0) {
                n++;
            }
        }
        return n;
    }

    public synchronized int max() {
        int m = 0;
        for (int i = 0; i < count; i++) {
            int v = periodAt(i);
            if (v > m) {
                m = v;
            }
        }
        return m;
    }

    public synchronized int min() {
        int m = Integer.MAX_VALUE;
        for (int i = 0; i < count; i++) {
            int v = periodAt(i);
            if (v > 0 && v < m) {
                m = v;
            }
        }
        return m == Integer.MAX_VALUE ? 0 : m;
    }

    public synchronized int average() {
        long sum = 0;
        int n = 0;
        for (int i = 0; i < count; i++) {
            int v = periodAt(i);
            if (v > 0) {
                sum += v;
                n++;
            }
        }
        return n <= 0 ? 0 : (int) Math.round((double) sum / n);
    }

    /** 间隔样本的第 95 百分位（向上取位）。 */
    public synchronized int p95() {
        int[] tmp = new int[Math.max(1, count)];
        int n = 0;
        for (int i = 0; i < count; i++) {
            int v = periodAt(i);
            if (v > 0) {
                tmp[n++] = v;
            }
        }
        if (n <= 0) {
            return 0;
        }
        java.util.Arrays.sort(tmp, 0, n);
        int idx = (int) Math.ceil(0.95 * n) - 1;
        if (idx < 0) {
            idx = 0;
        }
        if (idx >= n) {
            idx = n - 1;
        }
        return tmp[idx];
    }

    /** 系统开销的 P95（诊断日志用）。 */
    public synchronized int overheadP95() {
        if (count <= 0) {
            return 0;
        }
        int[] tmp = new int[count];
        for (int i = 0; i < count; i++) {
            tmp[i] = overheadAt(i);
        }
        java.util.Arrays.sort(tmp);
        int idx = (int) Math.ceil(0.95 * count) - 1;
        if (idx < 0) {
            idx = 0;
        }
        if (idx >= count) {
            idx = count - 1;
        }
        return tmp[idx];
    }
}