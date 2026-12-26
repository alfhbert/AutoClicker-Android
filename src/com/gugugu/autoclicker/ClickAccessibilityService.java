package com.gugugu.autoclicker;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Intent;
import android.graphics.Path;
import android.view.accessibility.AccessibilityEvent;

/**
 * 真正执行点击的服务：通过无障碍手势注入模拟一次屏幕点击。
 * 不读取窗口内容，只做 gesture dispatch。
 */
public class ClickAccessibilityService extends AccessibilityService {

    /** 默认单次按下时长，太短部分应用会识别不到。 */
    public static final long DEFAULT_TAP_MS = 36;

    private static volatile ClickAccessibilityService instance;

    private final Path reusablePath = new Path();
    private GestureDescription currentGesture;
    private Runnable pendingDone;

    /** 复用同一个回调对象；过期手势的回调按 GestureDescription 身份丢弃，避免串扰。 */
    private final GestureResultCallback sharedCallback = new GestureResultCallback() {
        @Override
        public void onCompleted(GestureDescription gestureDescription) {
            finish(gestureDescription);
        }

        @Override
        public void onCancelled(GestureDescription gestureDescription) {
            finish(gestureDescription);
        }
    };

    private void finish(GestureDescription gesture) {
        if (gesture != currentGesture) {
            return;
        }
        currentGesture = null;
        Runnable done = pendingDone;
        pendingDone = null;
        if (done != null) {
            done.run();
        }
    }

    public static ClickAccessibilityService getInstance() {
        return instance;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // 只在录制时用：把用户真实操作留下的点击 / 长按 / 滚动事件交给悬浮窗服务记成步骤
        FloatingPanelService panel = FloatingPanelService.getInstance();
        if (panel != null) {
            panel.onAccessibilityEventForRecord(event);
        }
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public void onRebind(Intent intent) {
        super.onRebind(intent);
        instance = this;
    }

    @Override
    public boolean onUnbind(Intent intent) {
        instance = null;
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        instance = null;
        super.onDestroy();
    }

    public boolean clickAt(float x, float y) {
        return clickAt(x, y, DEFAULT_TAP_MS, null);
    }

    /**
     * 在屏幕坐标 (x, y) 注入一次点击。
     *
     * @param durationMs 按下时长，必须 >= 1 ms 且小于点击间隔
     * @param onDone     手势完成或取消后的回调（运行在主线程），可为 null
     * @return false 表示系统拒绝注入或参数非法，调用方应立即停止循环
     */
    public boolean clickAt(float x, float y, long durationMs, final Runnable onDone) {
        if (x < 0 || y < 0) {
            return false;
        }
        try {
            reusablePath.reset();
            reusablePath.moveTo(x, y);
            long duration = Math.max(1L, durationMs);
            GestureDescription.StrokeDescription stroke =
                    new GestureDescription.StrokeDescription(reusablePath, 0, duration);
            GestureDescription gesture = new GestureDescription.Builder()
                    .addStroke(stroke)
                    .build();

            currentGesture = gesture;
            pendingDone = onDone;
            boolean ok = dispatchGesture(gesture,
                    onDone == null ? null : sharedCallback, null);
            if (!ok) {
                currentGesture = null;
                pendingDone = null;
            }
            return ok;
        } catch (Throwable t) {
            currentGesture = null;
            pendingDone = null;
            return false;
        }
    }

    /**
     * 注入一条录制下来的手势路径：单点（moveTo）是点击/长按，多点（moveTo + lineTo…）是滑动。
     *
     * @param xs         路径点 x（屏幕坐标），至少 1 个
     * @param ys         路径点 y，与 xs 等长
     * @param durationMs 整条路径的时长（ms），至少 1
     * @param onDone     手势完成或取消后的回调（运行在主线程），可为 null
     * @return false 表示系统拒绝注入或参数非法
     */
    public boolean gesturePath(float[] xs, float[] ys, long durationMs, final Runnable onDone) {
        if (xs == null || ys == null || xs.length == 0 || xs.length != ys.length) {
            return false;
        }
        try {
            reusablePath.reset();
            reusablePath.moveTo(xs[0], ys[0]);
            for (int i = 1; i < xs.length; i++) {
                reusablePath.lineTo(xs[i], ys[i]);
            }
            return dispatchBuiltPath(durationMs, onDone);
        } catch (Throwable t) {
            currentGesture = null;
            pendingDone = null;
            return false;
        }
    }

    /** 同上，坐标不缩放的原样路径（按录制坐标原样回放用）。 */
    public boolean gesturePath(int[] xs, int[] ys, long durationMs, final Runnable onDone) {
        if (xs == null || ys == null || xs.length == 0 || xs.length != ys.length) {
            return false;
        }
        try {
            reusablePath.reset();
            reusablePath.moveTo(xs[0], ys[0]);
            for (int i = 1; i < xs.length; i++) {
                reusablePath.lineTo(xs[i], ys[i]);
            }
            return dispatchBuiltPath(durationMs, onDone);
        } catch (Throwable t) {
            currentGesture = null;
            pendingDone = null;
            return false;
        }
    }

    /** reusablePath 已经拼好，这里负责包成 GestureDescription 并派发。 */
    private boolean dispatchBuiltPath(long durationMs, final Runnable onDone) {
        long duration = Math.max(1L, durationMs);
        GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(reusablePath, 0, duration);
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(stroke)
                .build();

        currentGesture = gesture;
        pendingDone = onDone;
        boolean ok = dispatchGesture(gesture,
                onDone == null ? null : sharedCallback, null);
        if (!ok) {
            currentGesture = null;
            pendingDone = null;
        }
        return ok;
    }
}