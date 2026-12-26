package com.gugugu.autoclicker;

import java.util.ArrayDeque;

/**
 * 录制「补发」（透传）的排队状态机（纯逻辑，方便自测）。
 *
 * 录完一步后，把同一手势原样注入回下面应用，录制时就能看到应用的真实响应：
 * <ol>
 *   <li><b>锁定（OP_LOCK）</b>：先把全屏触摸板置为不可触摸，等窗口标志生效（{@code PASS_THROUGH_DELAY_MS}）再注入，
 *       否则注入的手势又会打回触摸板自己；</li>
 *   <li><b>注入（OP_INJECT）</b>：dispatchGesture 把按下交给系统；</li>
 *   <li><b>马上恢复（OP_UNLOCK）</b>：不等整条手势播完，按下发出后一小段（{@code PASS_THROUGH_RESTORE_MS}）就把触摸板
 *       恢复可触摸 —— 已经按下的手势，后续的移动/抬起仍发往按下那一刻命中的那个应用窗口（输入系统按 DOWN 绑定触摸目标），
 *       不会被恢复后的触摸板截走；触摸板一恢复，用户马上就能接着点下一步。
 *       （v3.0.4 是等整条手势播完才恢复：长按 0.8 秒期间点「删除」会直接打到应用、录不到。）</li>
 *   <li>系统同一时刻只允许一条注入手势：上一条没完成前的补发先排队，等完成回调后再注入；
 *       手指按在触摸板上（新的手势正在录）时也先不注入。</li>
 * </ol>
 */
public final class PassThroughEngine {

    /** 什么也不做。 */
    public static final int OP_NONE = 0;
    /** 把触摸板设为不可触摸（锁定），延时后调 {@link #onLockDelayElapsed()}。 */
    public static final int OP_LOCK = 1;
    /** 把触摸板恢复可触摸。 */
    public static final int OP_UNLOCK = 2;
    /** 立刻注入队首手势：取 {@link #takeForInject()} 去 dispatchGesture。 */
    public static final int OP_INJECT = 4;

    private final ArrayDeque<RecordedGesture> queue = new ArrayDeque<>();
    /** 触摸板已被我们设为不可触摸（等延时 / 正在注入 / 等恢复）。 */
    private boolean locked;
    /** 已注入手势，等系统的完成（或取消）回调。 */
    private boolean inFlight;
    /** 手指正按在触摸板上（新手势正在录）。 */
    private boolean fingerDown;

    public boolean isLocked() {
        return locked;
    }

    public boolean isInFlight() {
        return inFlight;
    }

    /** 还在排队等注入的补发条数。 */
    public int pendingCount() {
        return queue.size();
    }

    /** 还有没做完的补发（排队 / 正在注入 / 触摸板锁着）。 */
    public boolean isBusy() {
        return locked || inFlight || !queue.isEmpty();
    }

    /** 录完一步（手指抬起）：排队等补发。返回 OP_LOCK 或 OP_NONE。 */
    public int onGestureRecorded(RecordedGesture g) {
        if (g != null) {
            queue.addLast(g);
        }
        return kick();
    }

    /** 手指按在触摸板上。 */
    public int onFingerDown() {
        fingerDown = true;
        return OP_NONE;
    }

    /** 手指离开触摸板（抬起或手势取消）。 */
    public int onFingerUp() {
        fingerDown = false;
        return kick();
    }

    /** 锁定后的延时到了：可以注入队首了吗。返回 OP_INJECT / OP_UNLOCK / OP_NONE。 */
    public int onLockDelayElapsed() {
        if (!locked) {
            return OP_NONE;
        }
        if (inFlight || fingerDown || queue.isEmpty()) {
            locked = false;
            return OP_UNLOCK;
        }
        return OP_INJECT;
    }

    /** 取队首手势去注入（调用方：此刻调 dispatchGesture）。 */
    public RecordedGesture takeForInject() {
        RecordedGesture g = queue.pollFirst();
        inFlight = true;
        return g;
    }

    /** dispatchGesture 被系统拒绝（或没有可注入的手势）：丢掉排队的，恢复触摸板。 */
    public int onDispatchFailed() {
        inFlight = false;
        queue.clear();
        locked = false;
        return OP_UNLOCK;
    }

    /** 注入的这条手势播完了（完成或取消回调）。 */
    public int onInjectDone() {
        inFlight = false;
        return kick();
    }

    /** 注入后「可以恢复触摸板」的延时到了：恢复可触摸，并看看能不能接着注入下一条。 */
    public int onRestoreDelayElapsed() {
        int op = OP_NONE;
        if (locked) {
            locked = false;
            op |= OP_UNLOCK;
        }
        op |= kick();
        return op;
    }

    /** 结束录制 / 重来：清空一切。 */
    public void reset() {
        queue.clear();
        locked = false;
        inFlight = false;
        fingerDown = false;
    }

    /** 条件满足（没锁、没在注入、没手指按着、队列非空）就开始下一次补发：锁定触摸板。 */
    public int kick() {
        if (locked || inFlight || fingerDown || queue.isEmpty()) {
            return OP_NONE;
        }
        locked = true;
        return OP_LOCK;
    }
}