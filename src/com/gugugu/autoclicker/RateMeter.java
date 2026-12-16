package com.gugugu.autoclicker;

/**
 * 实时频率计量：环形缓冲记录最近若干次点击的发出时刻，算出真实点击频率。
 * 纯逻辑，无 Android 依赖，可自测。
 */
public final class RateMeter {

    /** 环形容量。 */
    private static final int CAP = 16;
    /** 参与平均的采样点数（越大越平滑，越小越灵敏）。 */
    private static final int WINDOW = 9;

    private final long[] stamps = new long[CAP];
    private int next;
    private int count;

    public void push(long now) {
        stamps[next] = now;
        next = (next + 1) % CAP;
        if (count < CAP) {
            count++;
        }
    }

    public void reset() {
        next = 0;
        count = 0;
    }

    public int sampleCount() {
        return count;
    }

    /** 最近若干次点击的平均频率（次/秒）；样本不足 2 个返回 0。 */
    public double cps() {
        int n = Math.min(count, WINDOW);
        if (n < 2) {
            return 0;
        }
        long newest = at(0);
        long oldest = at(n - 1);
        long span = newest - oldest;
        if (span <= 0) {
            return 0;
        }
        return (n - 1) * 1000.0 / span;
    }

    /** 实测平均间隔（ms）；无有效数据返回 0。 */
    public long periodMs() {
        double c = cps();
        if (c <= 0) {
            return 0;
        }
        return Math.round(1000.0 / c);
    }

    /** back=0 取最近一次。 */
    private long at(int back) {
        int i = (next - 1 - back + CAP * 2) % CAP;
        return stamps[i];
    }
}