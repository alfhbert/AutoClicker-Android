package com.gugugu.autoclicker;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;

/** 悬浮窗上的准星，中心点即点击位置。 */
public class CrosshairView extends View {

    private static final int COLOR_IDLE = 0xFF4CE0B3;
    private static final int COLOR_RUNNING = 0xFFFF6B6B;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private boolean running;

    public CrosshairView(Context c) {
        super(c);
        init();
    }

    public CrosshairView(Context c, AttributeSet attrs) {
        super(c, attrs);
        init();
    }

    private void init() {
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(1.6f));
        paint.setColor(COLOR_IDLE);
        paint.setShadowLayer(dp(2.5f), 0f, 0f, 0x99000000);
        // 阴影需要软件渲染
        setLayerType(LAYER_TYPE_SOFTWARE, null);
    }

    public void setRunning(boolean value) {
        if (running == value) {
            return;
        }
        running = value;
        paint.setColor(value ? COLOR_RUNNING : COLOR_IDLE);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        float cx = w / 2f;
        float cy = h / 2f;
        float r = Math.min(w, h) / 2f - dp(4f);
        if (r <= 0) {
            return;
        }
        float gap = dp(7f);

        canvas.drawCircle(cx, cy, r, paint);
        canvas.drawLine(cx, cy - r, cx, cy - gap, paint);
        canvas.drawLine(cx, cy + gap, cx, cy + r, paint);
        canvas.drawLine(cx - r, cy, cx - gap, cy, paint);
        canvas.drawLine(cx + gap, cy, cx + r, cy, paint);

        Paint.Style old = paint.getStyle();
        paint.setStyle(Paint.Style.FILL);
        canvas.drawCircle(cx, cy, dp(2f), paint);
        paint.setStyle(old);
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }
}
