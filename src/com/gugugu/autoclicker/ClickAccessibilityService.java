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
        // 连点器不需要监听界面事件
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
}