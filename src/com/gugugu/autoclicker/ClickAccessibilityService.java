package com.gugugu.autoclicker;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Intent;
import android.graphics.Path;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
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

    // ---------------------------------------------------------------- 复现「长按按住直到界面响应」

    /** 续笔切片里留的提前量（ms）：比当前这一笔到点早这么多就续下一笔，别等它断了才续。 */
    private static final long HOLD_LEAD_MS = 30L;
    /** 续笔定时器最短间隔（ms）。 */
    private static final long HOLD_MIN_TICK_MS = 10L;
    /** 收尾笔时长（ms）：1ms = 抬起手指。 */
    private static final long HOLD_TAIL_MS = 1L;

    /**
     * 别的应用（不是连点器自己）的无障碍事件计数：窗口状态变化 / 窗口内容变化 / 窗口列表变化。
     * 复现长按时拿它当「目标应用已经响应了」的信号：按着的时候只要它变了，就说明这轮长按已经被认出来了。
     */
    private static volatile long uiEventSeq;
    private static volatile String uiEventPkg;

    public static long uiEventSeq() {
        return uiEventSeq;
    }

    /** 最近一次触发计数的包名（排查用）。 */
    public static String uiEventPkg() {
        return uiEventPkg;
    }

    /** 是否支持「按住直到响应」：续笔 continueStroke 要 Android 8.0（API 26）以上。 */
    public static boolean supportsAdaptiveHold() {
        return Build.VERSION.SDK_INT >= 26;
    }

    private final Handler holdHandler = new Handler(Looper.getMainLooper());
    private boolean holdActive;
    private float holdX;
    private float holdY;
    private long holdStartAt;
    private long holdMinMs;
    private long holdMaxMs;
    private long holdSeqBefore;
    private GestureDescription.StrokeDescription holdStroke;
    private boolean holdFinalDispatched;
    private boolean holdReacted;
    private Runnable holdDone;

    /** 最近一次自适应长按的结果（给复现调度写日志）。 */
    private boolean lastHoldAdaptive;
    private long lastHoldElapsedMs;
    private boolean lastHoldReacted;

    public boolean lastHoldAdaptive() {
        return lastHoldAdaptive;
    }

    /** 最近一次自适应长按实际按住多久（ms）。 */
    public long lastHoldElapsedMs() {
        return lastHoldElapsedMs;
    }

    /** 最近一次自适应长按在松手前是否已经看到目标应用的界面响应。 */
    public boolean lastHoldReacted() {
        return lastHoldReacted;
    }

    /** 每一段续笔到点前跑：看一眼有没有响应，决定继续按、还是发收尾笔松手。 */
    private final Runnable holdTick = new Runnable() {
        @Override
        public void run() {
            if (!holdActive || holdFinalDispatched) {
                return;
            }
            long elapsed = SystemClock.uptimeMillis() - holdStartAt;
            boolean reacted = clickedUiEvent();
            if (reacted) {
                holdReacted = true;
            }
            long slice = ClickLogic.holdNextSliceMs(elapsed, holdMinMs, holdMaxMs, reacted);
            boolean last = slice <= 0L;
            if (last) {
                holdFinalDispatched = true;
                slice = HOLD_TAIL_MS;
            }
            if (!dispatchHoldStroke(slice, !last, last)) {
                finishAdaptiveHold();
            }
        }
    };

    private final Runnable holdFinishRunnable = new Runnable() {
        @Override
        public void run() {
            finishAdaptiveHold();
        }
    };

    private boolean clickedUiEvent() {
        return uiEventSeq != holdSeqBefore;
    }

    /** 发一段按住笔（第一段新建，后面都是 continueStroke 续笔）；最后一笔 willContinue=false 抬起手指。 */
    private boolean dispatchHoldStroke(long durationMs, boolean willContinue, boolean isLast) {
        try {
            reusablePath.reset();
            reusablePath.moveTo(holdX, holdY);
            GestureDescription.StrokeDescription stroke;
            if (holdStroke == null) {
                stroke = new GestureDescription.StrokeDescription(reusablePath, 0, durationMs, willContinue);
            } else {
                stroke = holdStroke.continueStroke(reusablePath, 0, durationMs, willContinue);
            }
            holdStroke = willContinue ? stroke : null;
            GestureDescription gesture = new GestureDescription.Builder().addStroke(stroke).build();
            currentGesture = gesture;
            pendingDone = isLast ? holdFinishRunnable : null;
            boolean ok = dispatchGesture(gesture, sharedCallback, null);
            if (!ok) {
                currentGesture = null;
                pendingDone = null;
                return false;
            }
            holdHandler.removeCallbacks(holdTick);
            if (willContinue) {
                holdHandler.postDelayed(holdTick, Math.max(HOLD_MIN_TICK_MS, durationMs - HOLD_LEAD_MS));
            }
            return true;
        } catch (Throwable t) {
            currentGesture = null;
            pendingDone = null;
            return false;
        }
    }

    /**
     * 长按自适应注入（API 26+）：按住直到目标应用界面响应才松手。
     * 先按 minHoldMs；到点还没看到目标应用任何界面事件，就每 80ms 续一笔继续按着，
     * 一看到响应立刻松手，最多按到 holdMaxMs 为止。任何时候都不会比普通单笔（minHoldMs）松得早；
     * 不支持续笔的机型自动退回普通 gesturePath。
     *
     * @param uiSeqBefore 按下前读到的 {@link #uiEventSeq()}（在调用这里之前取）
     * @return false 表示第一笔就被系统拒绝（调用方按原逻辑重试）
     */
    public boolean holdAt(float x, float y, long minHoldMs, long holdMaxMs, long uiSeqBefore,
                          final Runnable onDone) {
        if (!supportsAdaptiveHold() || holdMaxMs <= minHoldMs) {
            lastHoldAdaptive = false;
            return gesturePath(new float[]{x}, new float[]{y}, minHoldMs, onDone);
        }
        holdActive = true;
        holdX = x;
        holdY = y;
        holdMinMs = Math.max(1L, minHoldMs);
        holdMaxMs = Math.max(holdMinMs, holdMaxMs);
        holdSeqBefore = uiSeqBefore;
        holdDone = onDone;
        holdStroke = null;
        holdReacted = false;
        holdFinalDispatched = false;
        lastHoldAdaptive = true;
        lastHoldElapsedMs = 0L;
        lastHoldReacted = false;
        holdStartAt = SystemClock.uptimeMillis();
        if (!dispatchHoldStroke(holdMinMs, true, false)) {
            holdActive = false;
            holdDone = null;
            holdHandler.removeCallbacks(holdTick);
            return false;
        }
        return true;
    }

    /** 自适应长按收尾：清状态、通知调用方这一步结束了。 */
    private void finishAdaptiveHold() {
        if (!holdActive) {
            return;
        }
        holdActive = false;
        holdHandler.removeCallbacks(holdTick);
        lastHoldElapsedMs = Math.max(0L, SystemClock.uptimeMillis() - holdStartAt);
        lastHoldReacted = holdReacted || (uiEventSeq != holdSeqBefore);
        if (!holdFinalDispatched && holdStroke != null) {
            // 上一笔是 willContinue=true 且续笔没发出去：补一笔 1ms 收尾笔，别让手指悬在屏幕上
            holdFinalDispatched = true;
            dispatchHoldStroke(HOLD_TAIL_MS, false, false);
        }
        holdStroke = null;
        Runnable done = holdDone;
        holdDone = null;
        if (done != null) {
            done.run();
        }
    }

    /** 停止复现时调用：正在等响应的长按立刻发一笔 1ms 收尾笔抬起手指，不再续笔。 */
    public void cancelAdaptiveHold() {
        if (!holdActive) {
            return;
        }
        holdActive = false;
        holdDone = null;
        holdHandler.removeCallbacks(holdTick);
        if (!holdFinalDispatched) {
            holdFinalDispatched = true;
            dispatchHoldStroke(HOLD_TAIL_MS, false, false);
        }
        holdStroke = null;
    }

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
        // 录制走全屏触摸板 + 立即补发（不依赖无障碍事件）；这里只给复现的「按住直到响应」计数：
        // 不是连点器自己（别的应用）的窗口状态变化 / 内容变化 / 窗口列表变化 = 目标应用已经响应。
        if (event == null) {
            return;
        }
        CharSequence pkg = event.getPackageName();
        if (pkg == null || pkg.length() == 0 || getPackageName().contentEquals(pkg)) {
            return;
        }
        int type = event.getEventType();
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                || type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
                || type == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            uiEventPkg = pkg.toString();
            uiEventSeq++;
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
        abortAdaptiveHold();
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
        abortAdaptiveHold();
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
        abortAdaptiveHold();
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

    /** 别的手势要发了：进行中的自适应长按直接作废（不再续笔、不再回调）。 */
    private void abortAdaptiveHold() {
        if (!holdActive) {
            return;
        }
        holdActive = false;
        holdDone = null;
        holdHandler.removeCallbacks(holdTick);
        holdStroke = null;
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