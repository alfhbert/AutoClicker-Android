package com.gugugu.autoclicker;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.AttributeSet;
import android.view.View;

/**
 * 实时点击间隔示波器：滚动波形（每一拍的实际点击间隔 ms）+ 当前生效间隔虚线
 * + 明显超出红点 + 掉拍红条。
 * 自绘、onDraw 复用全部对象，不做分配。
 */
public class LatencyChartView extends View {

    private static final int COL_GRID = 0xFF1D2831;
    private static final int COL_ACCENT = 0xFF35E0B0;
    private static final int COL_DIM = 0xFF2F7F6C;
    private static final int COL_AMBER = 0xFFF5A623;
    private static final int COL_RED = 0xFFFF5C5C;
    private static final int COL_TEXT = 0xFF6B7A88;
    private static final int COL_FILL = 0x2635E0B0;
    private static final int COL_FILL_DIM = 0x142F7F6C;

    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint axisPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thresholdPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private Path linePath = new Path();
    private Path fillPath = new Path();

    private LatencyTrace trace;
    private float thresholdMs = -1f;
    private boolean compact;
    private boolean active;

    public LatencyChartView(Context context) {
        super(context);
        init();
    }

    public LatencyChartView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    private void init() {
        gridPaint.setStyle(Paint.Style.STROKE);
        gridPaint.setColor(COL_GRID);
        gridPaint.setStrokeWidth(dp(1f));

        axisPaint.setColor(COL_TEXT);
        axisPaint.setTextSize(9f * getResources().getDisplayMetrics().scaledDensity);

        thresholdPaint.setStyle(Paint.Style.STROKE);
        thresholdPaint.setColor(COL_AMBER);
        thresholdPaint.setStrokeWidth(dp(1f));
        thresholdPaint.setPathEffect(new DashPathEffect(new float[]{6f * d(), 4f * d()}, 0));

        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeWidth(dp(1.8f));
        linePaint.setStrokeJoin(Paint.Join.ROUND);
        linePaint.setStrokeCap(Paint.Cap.ROUND);
        linePaint.setColor(COL_ACCENT);

        fillPaint.setStyle(Paint.Style.FILL);
        fillPaint.setColor(COL_FILL);

        dotPaint.setStyle(Paint.Style.FILL);
        dotPaint.setColor(COL_RED);

        barPaint.setStyle(Paint.Style.FILL);
        barPaint.setColor(0x55FF5C5C);
    }

    public void setTrace(LatencyTrace t) {
        trace = t;
        invalidate();
    }

    /** 参考虚线：当前生效的点击间隔（ms），&lt;=0 不画。 */
    public void setThresholdMs(float ms) {
        thresholdMs = ms;
        invalidate();
    }

    public void setCompact(boolean c) {
        compact = c;
    }

    /** true=正在运行/测试（高亮），false=已停止（变灰）。 */
    public void setActive(boolean a) {
        if (active != a) {
            active = a;
            invalidate();
        }
    }

    private float d() {
        return getResources().getDisplayMetrics().density;
    }

    private float dp(float v) {
        return v * d();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        float left = compact ? dp(4f) : dp(30f);
        float right = compact ? dp(4f) : dp(10f);
        float top = compact ? dp(6f) : dp(12f);
        float bottom = compact ? dp(4f) : dp(20f);
        float plotW = w - left - right;
        float plotH = h - top - bottom;
        if (plotW <= 0 || plotH <= 0) {
            return;
        }

        LatencyTrace t = trace;
        int total = t == null ? 0 : t.size();
        if (total < 2) {
            axisPaint.setTextAlign(Paint.Align.CENTER);
            canvas.drawText(compact ? "等待数据" : "运行或测试后显示实时点击间隔曲线",
                    w / 2f, h / 2f + axisPaint.getTextSize() / 3f, axisPaint);
            axisPaint.setTextAlign(Paint.Align.LEFT);
            return;
        }

        int n = Math.min(total, compact ? 60 : LatencyTrace.CAP);
        int maxV = 0;
        for (int k = 0; k < n; k++) {
            int v = t.periodAt(n - 1 - k);
            if (v > maxV) {
                maxV = v;
            }
        }
        float yTop = Math.max(8f, Math.max(maxV * 1.3f, thresholdMs > 0 ? thresholdMs * 1.6f : 0f));
        yTop = (float) Math.ceil(yTop);

        // 背景网格：0 / 50% / 100%
        for (int i = 0; i <= 2; i++) {
            float y = top + plotH * i / 2f;
            canvas.drawLine(left, y, left + plotW, y, gridPaint);
        }
        if (!compact) {
            canvas.drawText("0", dp(6f), top + plotH + axisPaint.getTextSize() * 0.35f, axisPaint);
            canvas.drawText(String.valueOf((int) (yTop / 2f)), dp(6f), top + plotH / 2f + axisPaint.getTextSize() * 0.35f, axisPaint);
            canvas.drawText((int) yTop + " ms", dp(6f), top + axisPaint.getTextSize() * 0.8f, axisPaint);
        }

        // 阈值虚线
        if (thresholdMs > 0f && thresholdMs <= yTop) {
            float yT = top + plotH * (1f - thresholdMs / yTop);
            canvas.drawLine(left, yT, left + plotW, yT, thresholdPaint);
        }

        linePaint.setColor(active ? COL_ACCENT : COL_DIM);
        fillPaint.setColor(active ? COL_FILL : COL_FILL_DIM);

        linePath.reset();
        float lastX = left;
        float lastY = top + plotH;
        boolean started = false;
        for (int k = 0; k < n; k++) {
            int v = t.periodAt(n - 1 - k);
            if (v <= 0) {
                continue;
            }
            float x = left + plotW * k / (n - 1);
            float y = top + plotH * (1f - Math.min(v, yTop) / yTop);
            if (!started) {
                linePath.moveTo(x, y);
                started = true;
            } else {
                linePath.lineTo(x, y);
            }
            lastX = x;
            lastY = y;
        }
        if (!started) {
            return;
        }
        fillPath.set(linePath);
        fillPath.lineTo(left + plotW, top + plotH);
        fillPath.lineTo(left, top + plotH);
        fillPath.close();
        canvas.drawPath(fillPath, fillPaint);
        canvas.drawPath(linePath, linePaint);

        // 掉拍竖条 + 明显超出当前间隔的红点
        float over = thresholdMs > 0f ? thresholdMs + Math.max(2f, thresholdMs * 0.5f) : -1f;
        for (int k = 0; k < n; k++) {
            int back = n - 1 - k;
            int v = t.periodAt(back);
            float x = left + plotW * k / (n - 1);
            float y = top + plotH * (1f - Math.min(v, yTop) / yTop);
            if (t.dropAt(back)) {
                float half = dp(1.6f);
                canvas.drawRect(x - half, top, x + half, top + plotH, barPaint);
            } else if (over > 0f && v > over) {
                canvas.drawCircle(x, y, dp(2.6f), dotPaint);
            }
        }
        canvas.drawCircle(lastX, lastY, dp(2.8f), linePaint);
    }
}