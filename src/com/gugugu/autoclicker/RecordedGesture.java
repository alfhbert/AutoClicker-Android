package com.gugugu.autoclicker;

import java.util.Locale;

/**
 * 一条录制下来的单指手势：按下时刻、持续时长与路径采样点（屏幕像素）。
 * 纯逻辑类，不依赖 Android API，便于编译机上直接自测。
 */
public final class RecordedGesture {

    /** 相对录制起点的 DOWN 时刻（ms）。 */
    public final long startMs;
    /** DOWN → UP 的时长（ms），至少 1。 */
    public final int durationMs;
    /** 路径采样点；只有 1 个点时是点击/长按，多个点是滑动。 */
    public final int[] xs;
    public final int[] ys;

    public RecordedGesture(long startMs, int durationMs, int[] xs, int[] ys) {
        if (xs == null || ys == null || xs.length == 0 || xs.length != ys.length) {
            throw new IllegalArgumentException("手势采样点非法");
        }
        this.startMs = Math.max(0L, startMs);
        this.durationMs = Math.max(1, durationMs);
        this.xs = xs.clone();
        this.ys = ys.clone();
    }

    public int pointCount() {
        return xs.length;
    }

    /** 单点 = 点击或长按。 */
    public boolean isTap() {
        return xs.length == 1;
    }

    /** 长按（按住不动 ≥ 500 ms）：复现时必须保持按住时长，不随倍率缩短。 */
    public boolean isLongPress() {
        return ClickLogic.isLongPress(durationMs, xs, ys);
    }

    /** 长按判定（按设备 touch slop 容差：按住时手指的轻微抖动不算移动）。 */
    public boolean isLongPress(int slopPx) {
        return ClickLogic.isLongPress(durationMs, xs, ys, slopPx);
    }

    /** 长按判定（带本机「长按边界」minDurationMs：按住时长 ≥ 它才算长按，见 ClickLogic.longPressDetectMin）。 */
    public boolean isLongPress(int slopPx, int minDurationMs) {
        return ClickLogic.isLongPress(durationMs, xs, ys, slopPx, minDurationMs);
    }

    /** 给录制状态条 / 触摸板看的简短标签：「长按 0.8s」/「点击」/「滑动」。 */
    public String kindLabel(int slopPx) {
        return kindLabel(slopPx, ClickLogic.LONG_PRESS_MIN_MS);
    }

    /** 同上，带本机长按边界 minDurationMs。 */
    public String kindLabel(int slopPx, int minDurationMs) {
        if (isLongPress(slopPx, minDurationMs)) {
            return String.format(Locale.US, "长按 %.1fs", durationMs / 1000.0);
        }
        return isTap() ? "点击" : "滑动";
    }

    /** 相对录制起点的结束时刻（ms）。 */
    public long endMs() {
        return startMs + durationMs;
    }
}