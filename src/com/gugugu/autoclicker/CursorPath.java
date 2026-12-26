package com.gugugu.autoclicker;

/**
 * 复现指示圆点用的纯几何工具（不依赖 Android，能跑在自测里）：
 * 把一条手势路径（采样点序列）变成「按走了多少路程比例 t ∈ [0,1] 求当前位置」。
 */
public final class CursorPath {

    private CursorPath() {
    }

    /** 各采样点的累计路程：cum[0]=0，cum[i]=cum[i-1]+dist(i-1→i)。长度至少 1，与 xs 等长。 */
    public static float[] cumulative(float[] xs, float[] ys) {
        if (xs == null || ys == null || xs.length == 0 || xs.length != ys.length) {
            return new float[0];
        }
        float[] cum = new float[xs.length];
        for (int i = 1; i < xs.length; i++) {
            float dx = xs[i] - xs[i - 1];
            float dy = ys[i] - ys[i - 1];
            cum[i] = cum[i - 1] + (float) Math.hypot(dx, dy);
        }
        return cum;
    }

    /** 整条路径总长度（cum 最后一个值），空路径返回 0。 */
    public static float totalLength(float[] cum) {
        return cum == null || cum.length == 0 ? 0f : cum[cum.length - 1];
    }

    /**
     * 沿折线走 progress（0~1，超出会夹到 0/1）比例的路程后的位置，写进 out[0]、out[1]。
     * 总长为 0（原地点击）时就是第一个点。out 为 null 或长度不足 2 时什么也不做。
     */
    public static void pointAt(float[] xs, float[] ys, float[] cum, float progress, float[] out) {
        if (out == null || out.length < 2 || xs == null || ys == null || cum == null
                || xs.length == 0 || xs.length != ys.length || xs.length != cum.length) {
            return;
        }
        float p = Math.max(0f, Math.min(1f, progress));
        float total = cum[cum.length - 1];
        if (xs.length == 1 || total <= 0f) {
            out[0] = xs[0];
            out[1] = ys[0];
            return;
        }
        float target = total * p;
        int i = 1;
        while (i < cum.length - 1 && cum[i] < target) {
            i++;
        }
        float segStart = cum[i - 1];
        float segLen = cum[i] - segStart;
        float f = segLen > 0f ? (target - segStart) / segLen : 0f;
        f = Math.max(0f, Math.min(1f, f));
        out[0] = xs[i - 1] + (xs[i] - xs[i - 1]) * f;
        out[1] = ys[i - 1] + (ys[i] - ys[i - 1]) * f;
    }
}