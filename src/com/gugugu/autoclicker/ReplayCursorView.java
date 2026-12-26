package com.gugugu.autoclicker;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.View;

/**
 * 复现时的屏幕指示层（全屏透明、不接收触摸）：在每一步真正落点的位置画一个圆点，旁边写这一步是什么。
 * <ul>
 *   <li>点击：青绿色圆点 + 向外扩散的涟漪；</li>
 *   <li>长按：琥珀色圆点 + 固定半径的环，环上的进度弧按「实际按住时长」走完一圈（走满 = 长按按满）；</li>
 *   <li>滑动：天蓝色轨迹 + 沿路径按进度移动的圆点（进度 = 这次滑动注入时长的比例）。</li>
 * </ul>
 * 手势结束后圆点再留 AFTERGLOW_MS 余辉，然后淡出。每帧按 SystemClock.uptimeMillis() 自己驱动重绘。
 */
public class ReplayCursorView extends View {

    public static final int KIND_NONE = 0;
    public static final int KIND_TAP = 1;
    public static final int KIND_LONG_PRESS = 2;
    public static final int KIND_SWIPE = 3;

    private static final int COL_TAP = 0xFF4CE0B3;
    private static final int COL_LONG = 0xFFF5B942;
    private static final int COL_SWIPE = 0xFF5CC8FF;

    /** 手势结束后圆点再留多久（ms），然后淡出。 */
    private static final long AFTERGLOW_MS = 180L;
    /** 淡出时长（ms）。 */
    private static final long FADE_MS = 220L;
    /** 点击涟漪的最短展开时长（ms）：点击本身只有几十毫秒，涟漪按这个时长走才看得见。 */
    private static final long TAP_RIPPLE_MS = 260L;
    /** 滑动圆点移动的最短时长（ms）：极快的滑动也让圆点至少滑这么久。 */
    private static final long SWIPE_MIN_MS = 160L;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path trail = new Path();
    private final RectF arcRect = new RectF();
    private final float[] cur = new float[2];

    private int kind = KIND_NONE;
    private String label = "";
    private float[] xs = new float[0];
    private float[] ys = new float[0];
    private float[] cum = new float[0];
    private long animMs = 1L;
    private long shownAt;
    private boolean active;

    public ReplayCursorView(Context c) {
        super(c);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        textPaint.setTextSize(dp(12f));
        textPaint.setTypeface(Typeface.DEFAULT_BOLD);
    }

    /**
     * 显示一步：kind 操作类型；label 旁边文字（「长按 0.5s」/「点击」/「滑动 0.4s」）；
     * xs/ys 屏幕坐标（点击/长按是单点，滑动是整条路径）；playDurationMs 这一步实际注入的按住/滑动时长。
     */
    public void showStep(int kind, String label, float[] xs, float[] ys, int playDurationMs) {
        if (kind == KIND_NONE || xs == null || ys == null || xs.length == 0 || xs.length != ys.length) {
            return;
        }
        this.kind = kind;
        this.label = label == null ? "" : label;
        this.xs = xs.clone();
        this.ys = ys.clone();
        this.cum = CursorPath.cumulative(this.xs, this.ys);
        this.animMs = Math.max(1L, playDurationMs);
        this.shownAt = SystemClock.uptimeMillis();
        this.active = true;
        invalidate();
    }

    /** 清掉当前指示（停止复现 / 摘除指示层时）。 */
    public void clear() {
        kind = KIND_NONE;
        active = false;
        invalidate();
    }

    @Override
    protected void onDetachedFromWindow() {
        active = false;
        super.onDetachedFromWindow();
    }

    private long bodyMs() {
        switch (kind) {
            case KIND_TAP:
                return Math.max(animMs, TAP_RIPPLE_MS);
            case KIND_SWIPE:
                return Math.max(animMs, SWIPE_MIN_MS);
            default:
                return Math.max(animMs, 1L);
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (kind == KIND_NONE || !active || xs.length == 0) {
            return;
        }
        long el = SystemClock.uptimeMillis() - shownAt;
        if (el < 0) {
            el = 0;
        }
        long body = bodyMs();
        long fadeStart = body + AFTERGLOW_MS;
        if (el >= fadeStart + FADE_MS) {
            active = false;
            kind = KIND_NONE;
            return;
        }
        float fade = el <= fadeStart ? 1f : 1f - (el - fadeStart) / (float) FADE_MS;
        float p = Math.min(1f, el / (float) body);
        if (kind == KIND_TAP) {
            drawTap(canvas, p, fade);
        } else if (kind == KIND_LONG_PRESS) {
            drawLongPress(canvas, p, fade);
        } else {
            drawSwipe(canvas, p, fade);
        }
        if (active) {
            postInvalidateOnAnimation();
        }
    }

    private void drawTap(Canvas canvas, float p, float fade) {
        float x = xs[0];
        float y = ys[0];
        float r0 = dp(9f);
        float r1 = dp(30f);
        float r = r0 + (r1 - r0) * p;
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(2.4f));
        paint.setColor(COL_TAP);
        paint.setAlpha(clampAlpha((1f - p * 0.85f) * fade));
        canvas.drawCircle(x, y, r, paint);

        paint.setStyle(Paint.Style.FILL);
        paint.setColor(COL_TAP);
        paint.setAlpha(clampAlpha(fade));
        canvas.drawCircle(x, y, dp(5f), paint);
        paint.setColor(Color.WHITE);
        paint.setAlpha(clampAlpha(0.9f * fade));
        canvas.drawCircle(x, y, dp(2f), paint);

        drawLabel(canvas, x, y, fade, r1);
    }

    private void drawLongPress(Canvas canvas, float p, float fade) {
        float x = xs[0];
        float y = ys[0];
        float r = dp(22f);
        // 底环
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(2.4f));
        paint.setColor(COL_LONG);
        paint.setAlpha(clampAlpha(0.30f * fade));
        canvas.drawCircle(x, y, r, paint);
        // 进度弧：按住多久走多少，0 → 整圈（走满 = 长按按满）
        arcRect.set(x - r, y - r, x + r, y + r);
        paint.setStrokeWidth(dp(3.2f));
        paint.setAlpha(clampAlpha(0.95f * fade));
        canvas.drawArc(arcRect, -90f, 360f * p, false, paint);
        // 圆心点
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(COL_LONG);
        paint.setAlpha(clampAlpha(fade));
        canvas.drawCircle(x, y, dp(6f) + dp(1.5f) * p, paint);
        paint.setColor(Color.WHITE);
        paint.setAlpha(clampAlpha(0.95f * fade));
        canvas.drawCircle(x, y, dp(2.4f), paint);

        drawLabel(canvas, x, y, fade, r + dp(8f));
    }

    private void drawSwipe(Canvas canvas, float p, float fade) {
        trail.reset();
        trail.moveTo(xs[0], ys[0]);
        for (int i = 1; i < xs.length; i++) {
            trail.lineTo(xs[i], ys[i]);
        }
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(2.2f));
        paint.setColor(COL_SWIPE);
        paint.setAlpha(clampAlpha(0.45f * fade));
        canvas.drawPath(trail, paint);

        // 起点 / 终点小点
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(COL_SWIPE);
        paint.setAlpha(clampAlpha(0.6f * fade));
        canvas.drawCircle(xs[0], ys[0], dp(3.5f), paint);
        int last = xs.length - 1;
        canvas.drawCircle(xs[last], ys[last], dp(3.5f), paint);

        // 沿路径按进度移动的圆点
        CursorPath.pointAt(xs, ys, cum, p, cur);
        float cx = cur[0];
        float cy = cur[1];
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(2f));
        paint.setColor(COL_SWIPE);
        paint.setAlpha(clampAlpha(0.9f * fade));
        canvas.drawCircle(cx, cy, dp(11f), paint);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(COL_SWIPE);
        paint.setAlpha(clampAlpha(fade));
        canvas.drawCircle(cx, cy, dp(6.5f), paint);
        paint.setColor(Color.WHITE);
        paint.setAlpha(clampAlpha(0.95f * fade));
        canvas.drawCircle(cx, cy, dp(2.4f), paint);

        drawLabel(canvas, cx, cy, fade, dp(14f));
    }

    private void drawLabel(Canvas canvas, float cx, float cy, float fade, float halfExtent) {
        if (label.isEmpty()) {
            return;
        }
        float tw = textPaint.measureText(label);
        float x = cx - tw / 2f;
        float maxX = getWidth() - dp(6f) - tw;
        if (x > maxX) {
            x = maxX;
        }
        if (x < dp(6f)) {
            x = dp(6f);
        }
        float base = cy - halfExtent - dp(8f);
        if (base < dp(26f)) {
            base = cy + halfExtent + dp(22f);
        }
        // 先描一圈深色描边再填白字：任何底色上都看得清（不用 shadow layer，省软件渲染开销）
        textPaint.setStyle(Paint.Style.STROKE);
        textPaint.setStrokeWidth(dp(3.2f));
        textPaint.setColor(0xCC000000);
        textPaint.setAlpha(clampAlpha(0.85f * fade));
        canvas.drawText(label, x, base, textPaint);
        textPaint.setStyle(Paint.Style.FILL);
        textPaint.setColor(Color.WHITE);
        textPaint.setAlpha(clampAlpha(fade));
        canvas.drawText(label, x, base, textPaint);
    }

    private static int clampAlpha(float f) {
        float v = Math.max(0f, Math.min(1f, f));
        return Math.round(v * 255f);
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }
}