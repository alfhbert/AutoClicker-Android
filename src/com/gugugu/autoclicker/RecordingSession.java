package com.gugugu.autoclicker;

/**
 * 录制中的单次手势累积器（纯逻辑）：把触摸采样点精简成一条可回放的手势。
 * 时间基准由调用方传入（MotionEvent.getEventTime()，与 SystemClock.uptimeMillis 同源）。
 */
public final class RecordingSession {

    /** 相邻采样点的最小位移（像素）：小于它不记，避免把手指抖动记成上千个点。 */
    public static final int MIN_STEP_PX = 2;
    private static final int MIN_STEP_SQ = MIN_STEP_PX * MIN_STEP_PX;
    /** 单条手势最多记这么多采样点（也限制 IPC 路径大小）。 */
    public static final int MAX_POINTS = 2000;

    private boolean active;
    private long recordStartAt = -1L;
    private long downAt;
    private int[] xs = new int[64];
    private int[] ys = new int[64];
    private int n;

    /** 按下开始新手势；返回 false 表示上一次手势还没有正常结束。 */
    public boolean down(float x, float y, long t) {
        if (active) {
            return false;
        }
        active = true;
        downAt = t;
        n = 0;
        append(Math.round(x), Math.round(y));
        return true;
    }

    public void move(float x, float y, long t) {
        if (!active || n >= MAX_POINTS) {
            return;
        }
        int ix = Math.round(x);
        int iy = Math.round(y);
        int dx = ix - xs[n - 1];
        int dy = iy - ys[n - 1];
        if (dx * dx + dy * dy < MIN_STEP_SQ) {
            return;
        }
        append(ix, iy);
    }

    /** 抬手结束本次手势；没有有效手势（未按下/已被取消）返回 null。 */
    public RecordedGesture up(float x, float y, long t) {
        if (!active) {
            return null;
        }
        active = false;
        int ix = Math.round(x);
        int iy = Math.round(y);
        int dx = ix - xs[n - 1];
        int dy = iy - ys[n - 1];
        if (dx != 0 || dy != 0) {
            if (n < MAX_POINTS) {
                append(ix, iy);
            } else {
                xs[n - 1] = ix;
                ys[n - 1] = iy;
            }
        }
        if (recordStartAt < 0) {
            recordStartAt = downAt;
        }
        long startMs = Math.max(0L, downAt - recordStartAt);
        int dur = (int) Math.min(Integer.MAX_VALUE, Math.max(1L, t - downAt));
        int[] cx = new int[n];
        int[] cy = new int[n];
        System.arraycopy(xs, 0, cx, 0, n);
        System.arraycopy(ys, 0, cy, 0, n);
        n = 0;
        return new RecordedGesture(startMs, dur, cx, cy);
    }

    /** 多指、系统取消、屏幕旋转等情况：丢弃当前这条手势。 */
    public void cancel() {
        active = false;
        n = 0;
    }

    public boolean isActive() {
        return active;
    }

    /** 录制起点（第一条手势的 DOWN 时刻）；还没有完成过手势时返回 -1。 */
    public long recordStartAt() {
        return recordStartAt;
    }

    /** 重新开始一段录制：清空起点与当前手势。 */
    public void reset() {
        active = false;
        n = 0;
        recordStartAt = -1L;
        downAt = 0L;
    }

    private void append(int x, int y) {
        if (n >= xs.length) {
            int cap = Math.min(MAX_POINTS, xs.length * 2);
            int[] nx = new int[cap];
            int[] ny = new int[cap];
            System.arraycopy(xs, 0, nx, 0, n);
            System.arraycopy(ys, 0, ny, 0, n);
            xs = nx;
            ys = ny;
        }
        xs[n] = x;
        ys[n] = y;
        n++;
    }
}