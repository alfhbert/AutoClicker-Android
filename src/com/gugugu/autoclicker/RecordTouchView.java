package com.gugugu.autoclicker;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import java.util.List;

/**
 * 录制时铺满全屏的透明触摸板：接收触摸并上报，同时把已录下的步数画在屏幕上
 * （圆点 = 点击/长按，折线 = 滑动，旁边标步数序号），让用户看得见录到了什么。
 */
public class RecordTouchView extends View {

    public interface Listener {
        void onDown(float x, float y, long t);

        void onMove(float x, float y, long t);

        void onUp(float x, float y, long t);

        /** 多指/系统取消：本次手势作废。 */
        void onCancel();
    }

    private static final int COL_ACCENT = 0xFF35E0B0;
    private static final int COL_TRAIL = 0xCCF5A623;
    private static final int COL_DOT_FILL = 0x3335E0B0;

    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint num = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final float[] pts = new float[128 * 2];
    private int ptCount;
    private boolean multi;
    private long downT;
    private float downX;
    private float downY;
    private float lastX;
    private float lastY;
    private boolean movedBeyondSlop;

    private List<RecordedGesture> history;
    private Listener listener;

    public RecordTouchView(Context context) {
        super(context);
        float d = context.getResources().getDisplayMetrics().density;
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(2.5f * d);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeJoin(Paint.Join.ROUND);
        stroke.setColor(COL_TRAIL);

        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(2f * d);
        ring.setColor(COL_ACCENT);

        fill.setStyle(Paint.Style.FILL);
        fill.setColor(COL_DOT_FILL);

        num.setColor(COL_ACCENT);
        num.setTextSize(11f * d);
        num.setTextAlign(Paint.Align.CENTER);
        num.setFakeBoldText(true);

        setBackgroundColor(0x0A000000);
    }

    /** history 直接引用服务的已录列表（同一主线程读写）。 */
    public void setHistory(List<RecordedGesture> history) {
        this.history = history;
        invalidate();
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        int action = ev.getActionMasked();
        long t = ev.getEventTime();
        float x = ev.getX();
        float y = ev.getY();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                multi = false;
                ptCount = 0;
                downT = t;
                downX = x;
                downY = y;
                lastX = x;
                lastY = y;
                movedBeyondSlop = false;
                addTrailPt(x, y);
                if (listener != null) {
                    listener.onDown(x, y, t);
                }
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (multi) {
                    return true;
                }
                lastX = x;
                lastY = y;
                float mdx = x - downX;
                float mdy = y - downY;
                int slop = slopPx();
                if (mdx * mdx + mdy * mdy > (float) slop * slop) {
                    movedBeyondSlop = true;
                }
                addTrailPt(x, y);
                if (listener != null) {
                    listener.onMove(x, y, t);
                }
                invalidate();
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
                multi = true;
                ptCount = 0;
                if (listener != null) {
                    listener.onCancel();
                }
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
                if (multi) {
                    multi = false;
                    ptCount = 0;
                    if (listener != null) {
                        listener.onCancel();
                    }
                } else if (listener != null) {
                    listener.onUp(x, y, t);
                }
                ptCount = 0;
                invalidate();
                return true;
            case MotionEvent.ACTION_CANCEL:
                multi = false;
                ptCount = 0;
                if (listener != null) {
                    if (!movedBeyondSlop && (t - downT) >= longPressDetectMinMs()) {
                        // 系统在长按中途取消了触摸流（弹窗/手势接管等）：手指确实按住不动够久，仍记成一条长按，别丢步
                        listener.onUp(lastX, lastY, t);
                    } else {
                        listener.onCancel();
                    }
                }
                invalidate();
                return true;
            default:
                return true;
        }
    }

    private void addTrailPt(float x, float y) {
        if (ptCount * 2 + 2 <= pts.length) {
            pts[ptCount * 2] = x;
            pts[ptCount * 2 + 1] = y;
            ptCount++;
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float d = getResources().getDisplayMetrics().density;
        if (history != null) {
            int n = history.size();
            for (int i = 0; i < n; i++) {
                drawGesture(canvas, history.get(i), i + 1, d);
            }
        }
        if (ptCount >= 2) {
            path.reset();
            path.moveTo(pts[0], pts[1]);
            for (int i = 1; i < ptCount; i++) {
                path.lineTo(pts[i * 2], pts[i * 2 + 1]);
            }
            canvas.drawPath(path, stroke);
        }
    }

    private int slopPx() {
        return ViewConfiguration.get(getContext()).getScaledTouchSlop();
    }

    /** 本机长按边界（ms）：系统长按阈值与设置页「长按边界测算」的实测值取大者，再取录制判定边界。 */
    private int longPressDetectMinMs() {
        return ClickLogic.longPressDetectMin(ClickLogic.longPressThreshold(
                ViewConfiguration.getLongPressTimeout(),
                AppConfig.getLongPressMeasuredMs(getContext())));
    }

    private void drawGesture(Canvas canvas, RecordedGesture g, int index, float d) {
        int n = g.pointCount();
        int slop = slopPx();
        int detect = longPressDetectMinMs();
        if (g.isLongPress(slop, detect)) {
            // 长按：双圈 + 标注按住时长，一眼能和普通点击区分开
            float x = g.xs[0];
            float y = g.ys[0];
            canvas.drawCircle(x, y, 20f * d, fill);
            canvas.drawCircle(x, y, 20f * d, ring);
            canvas.drawCircle(x, y, 28f * d, ring);
            canvas.drawText(String.valueOf(index), x, y + 4f * d, num);
            canvas.drawText(g.kindLabel(slop, detect), x, y + 46f * d, num);
            return;
        }
        if (n == 1) {
            float x = g.xs[0];
            float y = g.ys[0];
            canvas.drawCircle(x, y, 16f * d, fill);
            canvas.drawCircle(x, y, 16f * d, ring);
            canvas.drawText(String.valueOf(index), x, y + 4f * d, num);
        } else {
            path.reset();
            path.moveTo(g.xs[0], g.ys[0]);
            for (int i = 1; i < n; i++) {
                path.lineTo(g.xs[i], g.ys[i]);
            }
            canvas.drawPath(path, stroke);
            canvas.drawCircle(g.xs[0], g.ys[0], 6f * d, fill);
            canvas.drawCircle(g.xs[0], g.ys[0], 6f * d, ring);
            canvas.drawText(String.valueOf(index), g.xs[0], g.ys[0] - 10f * d, num);
        }
    }
}