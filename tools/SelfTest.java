package com.gugugu.autoclicker;

/** 纯逻辑自测，编译机上直接跑：java -cp build/classes:build/test com.gugugu.autoclicker.SelfTest */
public class SelfTest {

    private static int passed;
    private static int failed;

    private static final class SimResult {
        int tailPeriod;
        int tailPeriodKinds;
        int floor;
        int maxFloorSeen;
        long firstProbeAt = -1;
    }

    /**
     * 简化事件仿真：模拟节拍引擎 + 固定/抖动回调耗时下的点击节拍与探底过程。
     * rttBase 为最小往返耗时，rttJitter 为循环抖动幅度（0 表示固定）。
     */
    private static SimResult simulate(int target, int floor0, int rttBase, int rttJitter, int clicks) {
        PacingEngine e = new PacingEngine(target, floor0);
        e.startRun(0);
        long t = 0;
        boolean inFlight = false;
        long start = 0;
        long deadline = 0;
        int done = 0;
        int idx = 0;
        int maxFloorSeen = e.floor();
        SimResult r = new SimResult();
        long[] starts = new long[clicks];
        java.util.List<Long> periods = new java.util.ArrayList<>();
        while (done < clicks) {
            if (!inFlight) {
                if (done == 0) {
                    t += e.effectiveInterval();
                }
                if (e.maybeProbe(t) && r.firstProbeAt < 0) {
                    r.firstProbeAt = t;
                }
                if (e.floor() > maxFloorSeen) {
                    maxFloorSeen = e.floor();
                }
                start = t;
                int eff = e.beginGesture(t);
                e.setLastTapMs((int) Math.min(ClickLogic.tapDurationMs(eff), Math.max(1, eff - 1)));
                deadline = t + eff;
                starts[idx++] = t;
                if (done > 0) {
                    periods.add(t - starts[idx - 2]);
                }
                done++;
                inFlight = true;
            } else {
                long rtt = rttBase + (rttJitter > 0 ? (done % rttJitter) : 0);
                long cb = start + rtt;
                if (cb <= deadline) {
                    e.endGesture(cb);
                    if (e.maybeProbe(cb) && r.firstProbeAt < 0) {
                        r.firstProbeAt = cb;
                    }
                    if (e.floor() > maxFloorSeen) {
                        maxFloorSeen = e.floor();
                    }
                    inFlight = false;
                    t = deadline;
                } else {
                    t = deadline;
                    e.markOverrun();
                    e.endGesture(cb);
                    if (e.maybeProbe(cb) && r.firstProbeAt < 0) {
                        r.firstProbeAt = cb;
                    }
                    if (e.floor() > maxFloorSeen) {
                        maxFloorSeen = e.floor();
                    }
                    inFlight = false;
                    t = cb;
                }
            }
        }
        r.floor = e.floor();
        r.maxFloorSeen = maxFloorSeen;
        int n = periods.size();
        java.util.HashSet<Long> kinds = new java.util.HashSet<>();
        for (int i = Math.max(0, n - 50); i < n; i++) {
            kinds.add(periods.get(i));
        }
        r.tailPeriodKinds = kinds.size();
        r.tailPeriod = n > 0 ? periods.get(n - 1).intValue() : -1;
        return r;
    }

    private static void eq(String name, Object expected, Object actual) {
        boolean ok = expected == null ? actual == null : expected.equals(actual);
        if (ok) {
            passed++;
        } else {
            failed++;
            System.out.println("FAIL " + name + " 期望=" + expected + " 实际=" + actual);
        }
    }

    public static void main(String[] args) {
        // 间隔上下限：最小 5 ms
        eq("下限常量", 5, ClickLogic.INTERVAL_MIN);
        eq("clamp低", 5, ClickLogic.clampInterval(0));
        eq("clamp低-1", 5, ClickLogic.clampInterval(-100));
        eq("clamp高", 10000, ClickLogic.clampInterval(99999));
        eq("clamp内", 300, ClickLogic.clampInterval(300));

        // 步进：5 ms 起步
        eq("步进5→10", 10, ClickLogic.stepInterval(5, 1));
        eq("步进10→5", 5, ClickLogic.stepInterval(10, -1));
        eq("步进小值", 60, ClickLogic.stepInterval(50, 1));
        eq("步进50→40", 40, ClickLogic.stepInterval(50, -1));
        eq("步进中值", 250, ClickLogic.stepInterval(200, 1));
        eq("步进大值", 2500, ClickLogic.stepInterval(3000, -1));
        eq("下限不再降", 5, ClickLogic.stepInterval(5, -1));
        eq("上限不再升", 10000, ClickLogic.stepInterval(10000, 1));

        // 按下时长必须小于间隔
        eq("时长5ms", 1L, ClickLogic.tapDurationMs(5));
        eq("时长10ms", 1L, ClickLogic.tapDurationMs(10));
        eq("时长20ms", 4L, ClickLogic.tapDurationMs(20));
        eq("时长50ms", 12L, ClickLogic.tapDurationMs(50));
        eq("时长200ms", 20L, ClickLogic.tapDurationMs(200));
        for (int iv = 5; iv <= 10000; iv = (iv < 60 ? iv + 1 : iv * 2)) {
            long tap = ClickLogic.tapDurationMs(iv);
            if (tap < 1 || tap >= iv) {
                failed++;
                System.out.println("FAIL 时长越界 interval=" + iv + " tap=" + tap);
            } else {
                passed++;
            }
        }

        // 格式化
        eq("格式5ms", "5 ms", ClickLogic.formatInterval(5));
        eq("格式ms", "200 ms", ClickLogic.formatInterval(200));
        eq("格式整秒", "1 s", ClickLogic.formatInterval(1000));
        eq("格式半秒", "1.5 s", ClickLogic.formatInterval(1500));

        // 次数上限刻度
        eq("上限起步", 10, ClickLogic.nextLimit(0, 1));
        eq("上限保持0", 0, ClickLogic.nextLimit(0, -1));
        eq("上限递增", 300, ClickLogic.nextLimit(100, 1));
        eq("上限封顶", 30000, ClickLogic.nextLimit(30000, 1));
        eq("上限非法值", 300, ClickLogic.nextLimit(150, 1));

        // 停止判定
        eq("到点停", true, ClickLogic.shouldStop(10, 10));
        eq("未到不停", false, ClickLogic.shouldStop(9, 10));
        eq("不限不停", false, ClickLogic.shouldStop(999999, 0));
        eq("超点也停", true, ClickLogic.shouldStop(11, 10));

        // ---- 自节拍引擎：升降边界 ----
        eq("引擎初始下限", 5, new PacingEngine(5, 5).floor());
        eq("下限封顶200", 200, new PacingEngine(5, 9999).floor());
        eq("下限不低于5", 5, new PacingEngine(5, -3).floor());
        eq("硬上限常量", 200, PacingEngine.MAX_FLOOR);

        PacingEngine pe = new PacingEngine(5, 5);
        eq("未过载不改下限", false, pe.endGesture(0));
        // 单拍过载不再直接抬：1.5 秒内累计 3 次才算"真的撑不住"
        pe.beginGesture(100);
        pe.setLastTapMs(1);
        pe.markOverrun();
        eq("单拍过载不抬下限", false, pe.endGesture(112));
        eq("单拍过载下限不变", 5, pe.floor());
        eq("单拍过载算掉拍", 1, pe.dropCount());
        eq("过载样本已记录", 1, pe.overloadCount(112, PacingEngine.OVERLOAD_WINDOW_MS));
        eq("往返记录", 12L, pe.lastRtt());
        eq("开销记录", 11L, pe.lastOverhead());

        // 连续 3 拍确认后抬升，且抬幅受限（回调迟一次最多 +25%）
        pe.beginGesture(200);
        pe.setLastTapMs(1);
        pe.markOverrun();
        eq("第二次过载仍不抬", false, pe.endGesture(213));
        pe.beginGesture(300);
        pe.setLastTapMs(1);
        pe.markOverrun();
        eq("第三次过载确认抬升", true, pe.endGesture(311));
        eq("抬到中位数候选并受25%限制", 6, pe.floor());
        eq("确认后清空过载样本", 0, pe.overloadCount(311, PacingEngine.OVERLOAD_WINDOW_MS));

        // 被标过载但开销并未超限：只计掉拍，不改下限
        PacingEngine tiny = new PacingEngine(5, 14);
        tiny.startRun(0);
        tiny.beginGesture(0);
        tiny.setLastTapMs(1);
        tiny.markOverrun();
        eq("开销未超时过载不改下限", false, tiny.endGesture(10));
        eq("下限保持14", 14, tiny.floor());
        eq("过载仍计掉拍", 1, tiny.dropCount());

        // 抬升量 = tap + overhead + 余量，而不是整个 rtt（连续确认后）
        PacingEngine calc = new PacingEngine(5, 14);
        calc.startRun(0);
        for (int i = 0; i < 3; i++) {
            calc.beginGesture(200 + i * 30L);
            calc.setLastTapMs(4);
            calc.markOverrun();
            calc.endGesture(220 + i * 30L);
        }
        eq("连续过载后受限抬到17", 17, calc.floor());
        eq("candidateFor(16)=21", 21, PacingEngine.candidateFor(16));
        eq("实际间隔取大", 17, calc.effectiveInterval());
        calc.setTarget(200);
        eq("目标高于下限不钳制", false, calc.isClamped());
        eq("目标高于下限用目标", 200, calc.effectiveInterval());

        // 发拍迟（主线程卡）与回调迟要区别对待：发拍迟一次就抬，且不设 25% 限幅
        PacingEngine lateEng = new PacingEngine(5, 10);
        lateEng.startRun(0);
        lateEng.beginGesture(0);
        lateEng.setLastTapMs(1);
        lateEng.markOverrun();
        lateEng.endGesture(14);
        eq("回调迟无确认不抬", 10, lateEng.floor());
        lateEng.noteFireLag(40);
        eq("发拍迟判定", true, lateEng.isFiringLate());
        lateEng.beginGesture(100);
        lateEng.setLastTapMs(1);
        lateEng.markOverrun();
        eq("发拍迟单次即抬", true, lateEng.endGesture(113));
        eq("发拍迟按最大开销抬", PacingEngine.candidateFor(40), lateEng.floor());
        lateEng.noteFireLag(0);

        // 掉拍窗口统计
        PacingEngine dw = new PacingEngine(5, 20);
        dw.startRun(0);
        for (int i = 0; i < 3; i++) {
            dw.beginGesture(i * 1000L);
            dw.setLastTapMs(1);
            dw.markOverrun();
            dw.endGesture(i * 1000L + 5);
        }
        eq("窗口内3次掉拍", 3, dw.recentDrops(2005, 5_000));
        eq("窗口外不计", 0, dw.recentDrops(20_000, 5_000));
        eq("掉拍总数", 3, dw.dropCount());

        // ---- 自节拍引擎：自适应探底窗口 ----
        PacingEngine probe = new PacingEngine(5, 13);
        probe.startRun(0);
        eq("样本不足取默认窗口", 8_000L, probe.probeWindowMs());
        eq("启动瞬间不探底", false, probe.maybeProbe(100));
        eq("未到窗口不探底", false, probe.maybeProbe(7_999));
        eq("窗口到点立即探底", true, probe.maybeProbe(8_000));
        eq("下探1ms", 12, probe.floor());
        eq("标记探底中", true, probe.isProbing());
        eq("确认窗口为半窗", 4_000L, probe.confirmWindowMs());
        eq("确认期内不动作", false, probe.maybeProbe(11_000));
        eq("确认成功先休息不发新探", false, probe.maybeProbe(12_000));
        eq("确认成功后下限保持12", 12, probe.floor());
        eq("确认后增长1", 1, probe.stableGrowth());
        eq("确认后等待翻倍到16秒", 16_000L, probe.nextProbeWaitMs());
        eq("翻倍期内不探底", false, probe.maybeProbe(27_999));
        eq("翻倍期满继续下探", true, probe.maybeProbe(28_000));
        eq("再降到11", 11, probe.floor());
        probe.beginGesture(28_000);
        probe.markOverrun();
        eq("探底失败回滚", true, probe.endGesture(28_013));
        eq("小步失败回到原值", 12, probe.floor());
        eq("退出探底", false, probe.isProbing());
        eq("失败后有退避", true, probe.nextProbeWaitMs() >= 6_000L);
        eq("退避期内不探底", false, probe.maybeProbe(28_013 + 7_999));

        // 稳定设备：周期几乎不动 → 窗口 2.5s、步长 2
        PacingEngine stable = new PacingEngine(5, 20);
        stable.startRun(0);
        for (int i = 1; i <= 6; i++) {
            stable.beginGesture(i * 20L - 20);
            stable.endGesture(i * 20L);
        }
        eq("稳定设备变异系数为0", 0.0, stable.variability());
        eq("稳定设备窗口最短", PacingEngine.WINDOW_MIN_MS, stable.probeWindowMs());
        eq("稳定设备一次降2ms", 2, stable.probeStepMs());
        eq("稳定设备确认窗1.25s", 1_250L, stable.confirmWindowMs());
        // 4 拍固定 16/18 交替 → 中等抖动，窗口拉长、步长回到 1
        PacingEngine shaky = new PacingEngine(5, 20);
        shaky.startRun(0);
        long t2 = 0;
        for (int i = 0; i < 6; i++) {
            long step = (i % 2 == 0) ? 16 : 18;
            shaky.beginGesture(t2);
            t2 += step;
            shaky.endGesture(t2);
        }
        eq("抖动设备窗口4秒", 4_000L, shaky.probeWindowMs());
        eq("抖动设备步长1", 1, shaky.probeStepMs());
        double scv = shaky.variability();
        eq("抖动设备变异系数约5.7%", true, scv > 0.05 && scv < 0.06);
        // 自适应节奏：很稳的设备几秒就开始探底，抖动的设备不会急着试
        SimResult calm = simulate(5, 5, 8, 0, 2000);
        eq("稳定设备3秒内开始探底", true, calm.firstProbeAt > 0 && calm.firstProbeAt <= 2_600);
        SimResult shakySim = simulate(5, 5, 16, 3, 2000);
        eq("抖动设备先观察再探底", true, shakySim.firstProbeAt >= 4_000);

        // ---- 稳定运行模式：锁定下限，完全不探底 ----
        PacingEngine sm = new PacingEngine(5, 16);
        sm.startRun(0);
        long t3 = 0;
        for (int i = 0; i < 5; i++) {
            sm.beginGesture(t3);
            t3 += 16;
            sm.endGesture(t3);
        }
        sm.setStableMode(true);
        eq("稳定模式标记", true, sm.isStableMode());
        eq("稳定模式锁定间隔", 16, sm.effectiveInterval());
        eq("稳定模式不探底", false, sm.maybeProbe(t3 + 2_500));
        eq("稳定模式很久也不探底", false, sm.maybeProbe(t3 + 10_000_000));
        eq("稳定模式下限不变", 16, sm.floor());
        eq("稳定模式不进探底态", false, sm.isProbing());
        sm.beginGesture(t3 + 20_000);
        sm.setLastTapMs(2);
        sm.markOverrun();
        sm.endGesture(t3 + 20_040);
        eq("稳定模式过载不改下限", 16, sm.floor());
        eq("稳定模式过载计掉拍", 1, sm.dropCount());
        eq("稳定模式过载后仍锁定16", 16, sm.effectiveInterval());
        eq("稳定模式过载后不探底", false, sm.maybeProbe(t3 + 20_050));

        sm.setAutoRaiseInStable(true);
        eq("自动上调开关打开", true, sm.isAutoRaiseInStable());
        boolean raised = false;
        for (int i = 0; i < 3; i++) {
            sm.beginGesture(t3 + 30_000 + i * 40L);
            sm.setLastTapMs(2);
            sm.markOverrun();
            raised |= sm.endGesture(t3 + 30_040 + i * 40L);
        }
        eq("开自动上调后连续过载上调", true, raised);
        eq("上调同样受25%限幅", 20, sm.floor());
        sm.setAutoRaiseInStable(false);
        sm.setStableMode(false);
        eq("关闭稳定模式", false, sm.isStableMode());

        // 探底途中切稳定：先回滚未确认的探底值
        PacingEngine rb = new PacingEngine(5, 20);
        rb.startRun(0);
        eq("回滚测试：进入探底", true, rb.maybeProbe(8_000));
        eq("回滚测试：探底中下移到19", 19, rb.floor());
        eq("回滚测试：处于探底态", true, rb.isProbing());
        rb.setStableMode(true);
        eq("探底途中切稳定回滚到20", 20, rb.floor());
        eq("回滚后不再探底", false, rb.isProbing());
        eq("回滚后锁定20", 20, rb.effectiveInterval());

        // ---- 自适应模式：探底间隔随成功次数逐次翻倍 ----
        PacingEngine g = new PacingEngine(5, 16);
        g.startRun(0);
        long tg = 0;
        for (int i = 0; i < 5; i++) {
            g.beginGesture(tg);
            tg += 16;
            g.endGesture(tg);
        }
        eq("稳定设备窗口2.5s", 2_500L, g.probeWindowMs());
        eq("初始等待2.5s", 2_500L, g.nextProbeWaitMs());
        eq("未到窗口不探底", false, g.maybeProbe(2_499));
        eq("窗口到点首次探底", true, g.maybeProbe(2_500));
        eq("稳定设备首次探底降2", 14, g.floor());
        eq("进入探底态", true, g.isProbing());
        eq("确认窗口内不动作", false, g.maybeProbe(3_749));
        eq("确认成功返回不探", false, g.maybeProbe(3_750));
        eq("确认后增长1", 1, g.stableGrowth());
        eq("确认后等待翻倍5s", 5_000L, g.nextProbeWaitMs());
        eq("翻倍期内不探底", false, g.maybeProbe(8_749));
        eq("翻倍期满再探底", true, g.maybeProbe(8_750));
        eq("第二次探底继续下探", 11, g.floor());
        eq("第二次确认成功", false, g.maybeProbe(10_000));
        eq("增长计数2", 2, g.stableGrowth());
        eq("等待翻倍到10s", 10_000L, g.nextProbeWaitMs());

        // 封顶：连续成功多次后等待不超过 STABLE_MAX_WAIT_MS
        PacingEngine cap = new PacingEngine(5, 60);
        cap.startRun(0);
        long tc = 0;
        for (int i = 0; i < 5; i++) {
            cap.beginGesture(tc);
            tc += 60;
            cap.endGesture(tc);
        }
        long nowC = tc;
        for (int i = 0; i < 40; i++) {
            cap.maybeProbe(nowC + 600_000);
            nowC += 600_000;
            cap.maybeProbe(nowC + 60_000);
            nowC += 60_000;
        }
        eq("增长计数封顶12", 12, cap.stableGrowth());
        eq("等待到达封顶10分钟", PacingEngine.STABLE_MAX_WAIT_MS, cap.nextProbeWaitMs());
        eq("持续成功会一直往下探", true, cap.floor() < 60 && cap.floor() >= 5);

        // ---- 抬升候选值（运行时唯一口径） ----
        eq("candidateFor(8)=10", 10, PacingEngine.candidateFor(8));

        // 测试结束报告的是"已确认下限"：正处在探底确认窗口内时回退到探测前的值
        PacingEngine cf = new PacingEngine(5, 20);
        cf.startRun(0);
        for (int i = 1; i <= 6; i++) {
            cf.beginGesture(i * 20L - 20);
            cf.endGesture(i * 20L);
        }
        eq("稳定设备开始探底", true, cf.maybeProbe(3_000));
        eq("探底中当前下限已降", true, cf.floor() < 20);
        eq("探底确认中报告探测前的值", 20, cf.confirmedFloor());
        cf.maybeProbe(3_000 + cf.confirmWindowMs());
        eq("确认后报告新下限", cf.floor(), cf.confirmedFloor());

        // 候选周期自洽
        eq("overhead0取5", 5, PacingEngine.candidateFor(0));
        eq("overhead5取7", 7, PacingEngine.candidateFor(5));
        eq("overhead12取16", 16, PacingEngine.candidateFor(12));
        eq("overhead20取26", 26, PacingEngine.candidateFor(20));
        eq("overhead40取54", 54, PacingEngine.candidateFor(40));
        for (long oh = 0; oh <= 60; oh += 3) {
            int c = PacingEngine.candidateFor(oh);
            eq("候选自洽 oh=" + oh, true,
                    PacingEngine.tapFor(c) + oh + PacingEngine.MARGIN_MS <= c);
        }

        // ---- 仿真：慢设备（往返 12ms）目标 5ms ----
        // 自动收敛到 12ms 并保持，30 秒后向下探底会碰到 11ms 失败并恢复 12ms，下限不越界
        SimResult slow = simulate(5, 5, 12, 0, 8000);
        eq("慢设备探底收敛下限", 12, slow.floor);
        eq("慢设备周期恒定", 1, slow.tailPeriodKinds);
        eq("慢设备尾部周期", 12, slow.tailPeriod);
        eq("慢设备上限未越界", true, slow.maxFloorSeen <= PacingEngine.MAX_FLOOR);

        // ---- 仿真：快设备（往返 3ms）目标 5ms ----
        SimResult fast = simulate(5, 5, 3, 0, 300);
        eq("快设备保持5ms", 5, fast.tailPeriod);
        eq("快设备不钳制", 5, fast.floor);
        eq("快设备周期恒定", 1, fast.tailPeriodKinds);

        // ---- 仿真：抖动设备（往返 16~18ms）目标 5ms，长时间跑 ----
        SimResult jitter = simulate(5, 5, 16, 3, 4000);
        eq("抖动设备探底收敛", 18, jitter.floor);
        eq("抖动设备周期恒定", 1, jitter.tailPeriodKinds);
        eq("抖动设备尾部周期", 18, jitter.tailPeriod);

        // ---- 仿真：极端慢设备（往返 500ms）下限封顶 200ms，不无止境上涨 ----
        SimResult extreme = simulate(5, 5, 500, 0, 60);
        eq("极端设备下限封顶", 200, extreme.floor);
        eq("极端设备从未超过上限", 200, extreme.maxFloorSeen);
        eq("极端设备实际周期受往返限制", 500, extreme.tailPeriod);

        // ---- 仿真：已校准 13ms 下限的设备 ----
        SimResult warm = simulate(5, 13, 12, 0, 100);
        eq("预热下限不暴涨", 13, warm.floor);
        eq("预热周期恒定", 1, warm.tailPeriodKinds);

        // ---- 实时点击间隔曲线数据 LatencyTrace ----
        LatencyTrace lt = new LatencyTrace();
        eq("曲线空", 0, lt.size());
        lt.push(5, 1, false, 1000);
        eq("曲线1个点", 1, lt.size());
        eq("第一拍没有间隔", 0, lt.current());
        eq("第一拍开销仍记录", 5, lt.overheadAt(0));
        lt.push(9, 2, true, 1010);
        lt.push(3, 1, false, 1013);
        eq("曲线3个点", 3, lt.size());
        eq("最新间隔3", 3, lt.current());
        eq("最大间隔10", 10, lt.max());
        eq("最小间隔3", 3, lt.min());
        eq("平均间隔取整7", 7, lt.average());
        eq("间隔P95=10", 10, lt.p95());
        eq("间隔样本2个", 2, lt.periodSamples());
        eq("掉拍数1", 1, lt.dropCount());
        eq("掉拍标记", true, lt.dropAt(1));
        eq("非掉拍标记", false, lt.dropAt(0));
        eq("按下时长记录", 2, lt.tapAt(1));
        eq("开销记录", 9, lt.overheadAt(1));
        lt.reset();
        eq("重置后为空", 0, lt.size());
        eq("重置后掉拍归零", 0, lt.dropTotal());
        LatencyTrace ring = new LatencyTrace();
        for (int i = 0; i < 200; i++) {
            ring.push(i, 1, false, 1000 + i * 10L);
        }
        eq("环形容量120", LatencyTrace.CAP, ring.size());
        eq("环形保留最新间隔10", 10, ring.current());
        eq("环形保留最新开销199", 199, ring.overheadAt(0));
        eq("环形间隔峰值10", 10, ring.max());

        // ---- 事件日志 EventLog ----
        EventLog.clear();
        EventLog.addFloor("过载上调", 14, 21, 20, 4);
        eq("日志1条", 1, EventLog.size());
        String logText = EventLog.exportText();
        eq("日志含类型", true, logText.contains("[过载上调]"));
        eq("日志含前后值", true, logText.contains("14 → 21"));
        eq("日志含开销", true, logText.contains("开销 16 ms"));
        EventLog.add("测试完成", "10 ms");
        eq("日志2条", 2, EventLog.size());
        eq("日志按时间顺序", true, EventLog.exportText().indexOf("过载上调") < EventLog.exportText().indexOf("测试完成"));
        EventLog.clear();
        eq("日志清空", 0, EventLog.size());

        // ---- 实时频率计量 ----
        RateMeter rm = new RateMeter();
        eq("空表无频率", 0.0, rm.cps());
        eq("空表无间隔", 0L, rm.periodMs());
        rm.push(1000);
        eq("单点无频率", 0.0, rm.cps());
        rm.push(1010);
        rm.push(1020);
        rm.push(1030);
        eq("四点为100次/秒", 100.0, rm.cps());
        eq("实测间隔10ms", 10L, rm.periodMs());
        eq("采样计数", 4, rm.sampleCount());
        rm.reset();
        eq("重置后无频率", 0.0, rm.cps());
        eq("重置后计数归零", 0, rm.sampleCount());

        RateMeter rj = new RateMeter();
        rj.push(0);
        rj.push(10);
        rj.push(25);
        rj.push(35);
        eq("抖动采样频率", 85.71428571428571, rj.cps());
        eq("抖动间隔取整", 12L, rj.periodMs());

        RateMeter overflow = new RateMeter();
        for (int i = 0; i < 40; i++) {
            overflow.push(i * 10L);
        }
        eq("环形溢出后频率仍准", 100.0, overflow.cps());
        eq("环形溢出后间隔", 10L, overflow.periodMs());

        // 文案
        eq("不限文案", "不限", ClickLogic.formatLimit(0));
        eq("数字文案", "500", ClickLogic.formatLimit(500));

        // ---- 录制的手势样本（无障碍事件录制产出的就是这种 RecordedGesture） ----
        RecordedGesture rg1 = new RecordedGesture(0L, 100, new int[]{100, 103}, new int[]{200, 204});
        RecordedGesture rg2 = new RecordedGesture(1000L, 60, new int[]{500}, new int[]{600});
        RecordedGesture rg4 = new RecordedGesture(4000L, 1, new int[]{10}, new int[]{10});

        // ---- RecordedScript：摘要 / 间隔 / 序列化 / 坐标映射 ----
        RecordedScript sc = new RecordedScript(1080, 2400, java.util.Arrays.asList(rg1, rg2, rg4));
        eq("脚本 步数3", 3, sc.count());
        eq("脚本 总时长", 4001L, sc.totalMs());
        eq("脚本 间隔1", 900L, sc.gapAfter(0));   // rg2.start 1000 - rg1.end 100
        eq("脚本 间隔2", 2940L, sc.gapAfter(1));  // rg4.start 4000 - rg2.end 1060
        eq("脚本 末条后间隔0", 0L, sc.gapAfter(2));
        eq("脚本 摘要", "3 步 · 4.0 秒", sc.summary());
        eq("脚本 映射X不缩放", 540f, sc.mapX(540, 1080));
        eq("脚本 映射X缩放到2160", 1080f, sc.mapX(540, 2160));
        eq("脚本 映射Y缩放到1200", 102f, sc.mapY(204, 1200));

        RecordedScript back = RecordedScript.parse(sc.toText());
        eq("脚本 往返非空", true, back != null);
        eq("脚本 往返步数", 3, back.count());
        eq("脚本 往返尺寸W", 1080, back.screenW());
        eq("脚本 往返尺寸H", 2400, back.screenH());
        eq("脚本 往返坐标", 204, back.gestureAt(0).ys[1]);
        eq("脚本 往返起点", 4000L, back.gestureAt(2).startMs);
        eq("脚本 往返末条时长", 1, back.gestureAt(2).durationMs);
        eq("脚本 往返末条点数", 1, back.gestureAt(2).pointCount());
        eq("脚本 往返路径点数", 2, back.gestureAt(0).pointCount());
        eq("脚本 往返路径x", 103, back.gestureAt(0).xs[1]);
        eq("脚本 往返文本一致", sc.toText(), back.toText());

        // 非法输入一律返回 null，不抛异常
        eq("脚本 解析null", null, RecordedScript.parse(null));
        eq("脚本 解析空串", null, RecordedScript.parse(""));
        eq("脚本 解析乱码", null, RecordedScript.parse("hello"));
        eq("脚本 解析缺尺寸", null, RecordedScript.parse("ACREC1\nG 0 10 1 1 2\n"));
        eq("脚本 解析点数不匹配", null, RecordedScript.parse("ACREC1\nS 1080 2400\nG 0 10 3 1 2 3 4\n"));
        eq("脚本 解析负坐标", null, RecordedScript.parse("ACREC1\nS 1080 2400\nG 0 10 1 -5 3\n"));
        eq("脚本 解析负起点", null, RecordedScript.parse("ACREC1\nS 1080 2400\nG -1 10 1 5 3\n"));
        eq("脚本 解析零尺寸", null, RecordedScript.parse("ACREC1\nS 0 2400\nG 0 10 1 5 3\n"));
        eq("脚本 解析无手势", null, RecordedScript.parse("ACREC1\nS 1080 2400\n"));
        eq("脚本 解析缺字段", null, RecordedScript.parse("ACREC1\nS 1080 2400\nG 0 10\n"));

        // ---- 复现重复次数档位 ----
        eq("重复 1→2", 2, ClickLogic.stepRepeat(1, 1));
        eq("重复 50→∞", 0, ClickLogic.stepRepeat(50, 1));
        eq("重复 ∞→1", 1, ClickLogic.stepRepeat(0, 1));
        eq("重复 1→反方向∞", 0, ClickLogic.stepRepeat(1, -1));
        eq("重复 ∞→反方向50", 50, ClickLogic.stepRepeat(0, -1));
        eq("重复 非法值归1", 1, ClickLogic.clampRepeat(7));
        eq("重复 0保留∞", 0, ClickLogic.clampRepeat(0));
        eq("重复 文案×5", "×5", ClickLogic.formatRepeat(5));
        eq("重复 文案∞", "∞", ClickLogic.formatRepeat(0));

        // ---- 复现倍率：0.50×～5.00× 任意 0.01× 细调 / 文案 / 时长与间隔缩放 ----
        eq("倍率 0.5×文案", "0.5×", ClickLogic.formatSpeed(50));
        eq("倍率 1×文案", "1×", ClickLogic.formatSpeed(100));
        eq("倍率 1.5×文案", "1.5×", ClickLogic.formatSpeed(150));
        eq("倍率 2×文案", "2×", ClickLogic.formatSpeed(200));
        eq("倍率 5×文案", "5×", ClickLogic.formatSpeed(500));
        eq("倍率 1.12×文案", "1.12×", ClickLogic.formatSpeed(112));
        eq("倍率 1.05×文案", "1.05×", ClickLogic.formatSpeed(105));
        eq("倍率 细调值123合法保留", 123, ClickLogic.clampSpeed(123));
        eq("倍率 0 非法默认1×", 100, ClickLogic.clampSpeed(0));
        eq("倍率 低于0.5×钳到0.5×", 50, ClickLogic.clampSpeed(20));
        eq("倍率 高于5×钳到5×", 500, ClickLogic.clampSpeed(999));
        eq("倍率 1×＋一步→1.05×", 105, ClickLogic.stepSpeed(100, 1));
        eq("倍率 1×－一步→0.95×", 95, ClickLogic.stepSpeed(100, -1));
        eq("倍率 5×＋到顶停住", 500, ClickLogic.stepSpeed(500, 1));
        eq("倍率 0.5×－到底停住", 50, ClickLogic.stepSpeed(50, -1));
        eq("倍率 4.98×＋一步到顶5×", 500, ClickLogic.stepSpeed(498, 1));
        eq("解析倍率 1.12→112", 112, ClickLogic.parseSpeed("1.12"));
        eq("解析倍率 1.12×→112", 112, ClickLogic.parseSpeed("1.12×"));
        eq("解析倍率 1.12x→112", 112, ClickLogic.parseSpeed("1.12x"));
        eq("解析倍率 前后空格→112", 112, ClickLogic.parseSpeed(" 1.12 "));
        eq("解析倍率 0.5→50", 50, ClickLogic.parseSpeed("0.5"));
        eq("解析倍率 5→500", 500, ClickLogic.parseSpeed("5"));
        eq("解析倍率 0.49超范围→-1", -1, ClickLogic.parseSpeed("0.49"));
        eq("解析倍率 5.01超范围→-1", -1, ClickLogic.parseSpeed("5.01"));
        eq("解析倍率 非数字→-1", -1, ClickLogic.parseSpeed("abc"));
        eq("解析倍率 空串→-1", -1, ClickLogic.parseSpeed(""));
        eq("解析倍率 null→-1", -1, ClickLogic.parseSpeed(null));
        eq("解析倍率 负值→-1", -1, ClickLogic.parseSpeed("-1.2"));
        eq("倍率 2×时60ms→30ms", 30, ClickLogic.scaleDuration(60, 200));
        eq("倍率 0.5×时60ms→120ms", 120, ClickLogic.scaleDuration(60, 50));
        eq("倍率 1.5×时60ms→40ms", 40, ClickLogic.scaleDuration(60, 150));
        eq("倍率 1.12×时60ms→54ms", 54, ClickLogic.scaleDuration(60, 112));
        eq("倍率 5×时1ms最少1ms", 1, ClickLogic.scaleDuration(1, 500));
        eq("倍率 2×间隔900→450", 450L, ClickLogic.scaleGap(900, 200));
        eq("倍率 0.5×间隔900→1800", 1800L, ClickLogic.scaleGap(900, 50));
        eq("倍率 1.12×间隔1000→893", 893L, ClickLogic.scaleGap(1000, 112));
        eq("倍率 5×间隔1→0", 0L, ClickLogic.scaleGap(1, 500));
        eq("倍率 间隔0仍为0", 0L, ClickLogic.scaleGap(0, 200));
        eq("倍率 过小入参按0.5×", 120, ClickLogic.scaleDuration(60, 7));
        eq("倍率 慢放不缩到0", 1, ClickLogic.scaleDuration(1, 100));

        // ---- 长按判定 + 复现时长：长按不能被倍率压短 ----
        eq("长按 单点800ms是长按", true, ClickLogic.isLongPress(800, new int[]{100}, new int[]{200}));
        eq("长按 边界499ms不算", false, ClickLogic.isLongPress(499, new int[]{100}, new int[]{200}));
        eq("长按 边界500ms算", true, ClickLogic.isLongPress(500, new int[]{100}, new int[]{200}));
        eq("长按 抖动≤16px仍算长按", true, ClickLogic.isLongPress(900, new int[]{100, 110, 90}, new int[]{200, 210, 195}));
        eq("长按 移动17px不算长按", false, ClickLogic.isLongPress(900, new int[]{100, 117}, new int[]{200, 200}));
        eq("长按 滑动不算长按", false, ClickLogic.isLongPress(900, new int[]{100, 400}, new int[]{200, 200}));
        eq("长按 空路径不算", false, ClickLogic.isLongPress(900, new int[0], new int[0]));
        eq("长按 手势对象800ms", true, new RecordedGesture(0L, 800, new int[]{50}, new int[]{60}).isLongPress());
        eq("长按 手势对象短按不是", false, new RecordedGesture(0L, 120, new int[]{50}, new int[]{60}).isLongPress());

        // ---- 长按边界：系统阈值与实测取大者；录制判定边界；复现绝对不低于下限 ----
        eq("长按边界 系统400实测0→400", 400, ClickLogic.longPressThreshold(400, 0));
        eq("长按边界 系统400实测430→430", 430, ClickLogic.longPressThreshold(400, 430));
        eq("长按边界 系统400实测380→400", 400, ClickLogic.longPressThreshold(400, 380));
        eq("长按边界 系统0实测0→400兜底", 400, ClickLogic.longPressThreshold(0, 0));
        eq("长按边界 系统500实测0→500", 500, ClickLogic.longPressThreshold(500, 0));
        eq("录制判定边界 400→400", 400, ClickLogic.longPressDetectMin(400));
        eq("录制判定边界 500→500", 500, ClickLogic.longPressDetectMin(500));
        eq("录制判定边界 600封顶500", 500, ClickLogic.longPressDetectMin(600));
        eq("录制判定边界 0→400兜底", 400, ClickLogic.longPressDetectMin(0));
        eq("长按边界判定 阈值400按430ms算长按", true, ClickLogic.isLongPress(430, new int[]{100}, new int[]{200}, 16, 400));
        eq("长按边界判定 旧固定500下430ms不算", false, ClickLogic.isLongPress(430, new int[]{100}, new int[]{200}, 16, 500));
        eq("长按边界判定 阈值400按399ms不算", false, ClickLogic.isLongPress(399, new int[]{100}, new int[]{200}, 16, 400));
        eq("长按边界判定 阈值400按430ms带抖动算长按", true, ClickLogic.isLongPress(430, new int[]{100, 108}, new int[]{200, 205}, 16, 400));
        eq("长按边界 430ms长按@2×不低于下限500", 500, ClickLogic.replayDuration(430, true, true, 200, 400));
        eq("长按边界 实测430→下限530", 530, ClickLogic.longPressSafeMin(430));
        eq("长按边界 实测430下580ms@1.12×按比例518→下限530", 530, ClickLogic.replayDuration(580, true, true, 112, 430));
        eq("长按边界 实测430下1200ms@1.12×按比例1071>530仍同比例", 1071, ClickLogic.replayDuration(1200, true, true, 112, 430));
        eq("长按边界 手势对象按边界判定430ms算长按", true, new RecordedGesture(0L, 430, new int[]{50}, new int[]{60}).isLongPress(16, 400));
        eq("长按边界 手势对象按边界判定430ms标签为长按", "长按 0.4s", new RecordedGesture(0L, 430, new int[]{50}, new int[]{60}).kindLabel(16, 400));

        // ---- 长按抗抖动：实测取最慢 + 抖动余量进下限；按住直到界面响应才松手 ----
        eq("抖动 400~430→30", 30, ClickLogic.longPressJitter(400, 430));
        eq("抖动 430~430→0", 0, ClickLogic.longPressJitter(430, 430));
        eq("抖动 未测0~0→0", 0, ClickLogic.longPressJitter(0, 0));
        eq("抖动 只有最慢值无最快→0", 0, ClickLogic.longPressJitter(0, 430));
        eq("抖动 400~560→160", 160, ClickLogic.longPressJitter(400, 560));
        eq("抖动 封顶300", 300, ClickLogic.longPressJitter(300, 700));
        eq("有效边界 400+30→430", 430, ClickLogic.longPressFloorBase(400, 30));
        eq("有效边界 0+30→430兜底", 430, ClickLogic.longPressFloorBase(0, 30));
        eq("有效边界 负抖动忽略→400", 400, ClickLogic.longPressFloorBase(400, -20));
        eq("抖动进下限 边界430抖动30→560", 560, ClickLogic.longPressSafeMin(ClickLogic.longPressFloorBase(430, 30)));
        eq("抖动进下限 边界300抖动100→保底500", 500, ClickLogic.longPressSafeMin(ClickLogic.longPressFloorBase(300, 100)));
        eq("抖动进复现 800ms长按@2× 边界400抖动60→560", 560, ClickLogic.replayDuration(800, true, true, 200, ClickLogic.longPressFloorBase(400, 60)));
        eq("抖动进复现 1200ms长按@1.12× 边界400抖动60→1071仍同比例", 1071, ClickLogic.replayDuration(1200, true, true, 112, ClickLogic.longPressFloorBase(400, 60)));
        eq("抖动进复现 单击60ms@2×仍严格30(抖不动点击)", 30, ClickLogic.replayDuration(60, false, true, 200, ClickLogic.longPressFloorBase(400, 60)));
        eq("等响应 上限=最短+800", 1300L, ClickLogic.longPressHoldMax(500));
        eq("等响应 400→1200", 1200L, ClickLogic.longPressHoldMax(400));
        eq("等响应 没到最低时长→继续按(哪怕已响应)", true, ClickLogic.holdShouldContinue(499, 500, 1300, true));
        eq("等响应 到最低时长已响应→松手", false, ClickLogic.holdShouldContinue(500, 500, 1300, true));
        eq("等响应 到最低时长没响应→继续按", true, ClickLogic.holdShouldContinue(500, 500, 1300, false));
        eq("等响应 中途600没响应→继续按", true, ClickLogic.holdShouldContinue(600, 500, 1300, false));
        eq("等响应 中途600已响应→松手", false, ClickLogic.holdShouldContinue(600, 500, 1300, true));
        eq("等响应 到上限没响应→松手", false, ClickLogic.holdShouldContinue(1300, 500, 1300, false));
        eq("等响应 超过上限→松手", false, ClickLogic.holdShouldContinue(1350, 500, 1300, false));
        eq("等响应 切片 低于最低→80", 80L, ClickLogic.holdNextSliceMs(480, 500, 1300, false));
        eq("等响应 切片 最低后没响应→80", 80L, ClickLogic.holdNextSliceMs(520, 500, 1300, false));
        eq("等响应 切片 已响应→0(发收尾笔)", 0L, ClickLogic.holdNextSliceMs(520, 500, 1300, true));
        eq("等响应 切片 最后一片按剩余截断→60", 60L, ClickLogic.holdNextSliceMs(1240, 500, 1300, false));
        eq("等响应 切片 到上限→0", 0L, ClickLogic.holdNextSliceMs(1300, 500, 1300, false));

        // 长按：按倍率同比例缩放，但有「安全下限」= 系统长按阈值 + 100 ms 余量。
        // 800 ms 的长按在 2× 下按比例正好 400 ms = 系统阈值：临界抖动 → 第一轮碰巧成、下一轮直接变点击开图。
        eq("复现时长 长按800ms@1× 1:1", 800, ClickLogic.replayDuration(800, true, true, 100, 400));
        eq("复现时长 长按1200ms@1.5×同比例800", 800, ClickLogic.replayDuration(1200, true, true, 150, 400));
        eq("复现时长 长按1200ms@2×同比例600(高于下限仍按比例)", 600, ClickLogic.replayDuration(1200, true, true, 200, 400));
        eq("复现时长 长按1200ms@3×按比例400→安全下限500", 500, ClickLogic.replayDuration(1200, true, true, 300, 400));
        eq("复现时长 长按800ms@2×按比例400→安全下限500", 500, ClickLogic.replayDuration(800, true, true, 200, 400));
        eq("复现时长 长按800ms@5×按比例160→安全下限500", 500, ClickLogic.replayDuration(800, true, true, 500, 400));
        eq("复现时长 长按2000ms@5×按比例400→安全下限500", 500, ClickLogic.replayDuration(2000, true, true, 500, 400));
        eq("复现时长 长按800ms@0.5×变1600", 1600, ClickLogic.replayDuration(800, true, true, 50, 400));
        eq("复现时长 抖动长按1000ms@3×按比例333→安全下限500", 500, ClickLogic.replayDuration(1000, true, false, 300, 400));
        eq("复现时长 长按阈值500设备 1200ms@2×同比例600", 600, ClickLogic.replayDuration(1200, true, true, 200, 500));
        eq("复现时长 长按阈值500设备 800ms@2×→安全下限600", 600, ClickLogic.replayDuration(800, true, true, 200, 500));
        eq("复现时长 长按阈值未知(4参按400估) 800@2×→500", 500, ClickLogic.replayDuration(800, true, true, 200));
        // 点击 / 滑动没有下限，始终严格同比例
        eq("复现时长 单击60ms@5×严格到12(不保底)", 12, ClickLogic.replayDuration(60, false, true, 500));
        eq("复现时长 单击60ms@2×到30", 30, ClickLogic.replayDuration(60, false, true, 200));
        eq("复现时长 单击20ms@1× 1:1", 20, ClickLogic.replayDuration(20, false, true, 100));
        eq("复现时长 单击100ms@2×变50", 50, ClickLogic.replayDuration(100, false, true, 200));
        eq("复现时长 滑动1000ms@2×变500", 500, ClickLogic.replayDuration(1000, false, false, 200));
        eq("复现时长 滑动100ms@5×变20", 20, ClickLogic.replayDuration(100, false, false, 500));
        // 整条时间轴同比例（长按没撞安全下限时）：2× 下的时长 + 间隔 = 录制时的一半
        long recCycle = 1600 + 250 + 120;           // 长按 1600 + 空档 250 + 点击 120
        long playCycle = ClickLogic.replayDuration(1600, true, true, 200, 400)
                + ClickLogic.scaleGap(250, 200)
                + ClickLogic.replayDuration(120, false, true, 200, 400);
        eq("复现时长 200% 整条时间轴严格减半", recCycle / 2, playCycle);
        long slowCycle = ClickLogic.replayDuration(1600, true, true, 50, 400)
                + ClickLogic.scaleGap(250, 50)
                + ClickLogic.replayDuration(120, false, true, 50, 400);
        eq("复现时长 50% 整条时间轴严格翻倍", recCycle * 2, slowCycle);

        // ---- 长按：touchSlop 容差 + 录制状态条/触摸板标签 ----
        eq("长按 touchSlop24下17px仍算长按", true, ClickLogic.isLongPress(900, new int[]{100, 117}, new int[]{200, 200}, 24));
        eq("长按 touchSlop24下25px不算", false, ClickLogic.isLongPress(900, new int[]{100, 125}, new int[]{200, 200}, 24));
        eq("标签 长按0.8s", "长按 0.8s", new RecordedGesture(0L, 800, new int[]{50}, new int[]{60}).kindLabel(24));
        eq("标签 点击", "点击", new RecordedGesture(0L, 100, new int[]{50}, new int[]{60}).kindLabel(24));
        eq("标签 滑动", "滑动", new RecordedGesture(0L, 400, new int[]{50, 90}, new int[]{60, 60}).kindLabel(24));
        eq("标签 抖动长按", "长按 1.2s", new RecordedGesture(0L, 1200, new int[]{50, 58}, new int[]{60, 62}).kindLabel(24));

        // ---- 复现步骤标签（状态行 / 日志用）----
        eq("复现标签 长按0.8s@1×", "长按 0.8s", ClickLogic.replayStepLabel(800, true, true, 100, 400));
        eq("复现标签 长按1.2s@2×同比例→0.6s", "长按 0.6s", ClickLogic.replayStepLabel(1200, true, true, 200, 400));
        eq("复现标签 长按0.8s@2×撞下限→0.5s带下限", "长按 0.5s(下限)", ClickLogic.replayStepLabel(800, true, true, 200, 400));
        eq("复现标签 抖动长按1.2s@5×→下限0.5s", "长按 0.5s(下限)", ClickLogic.replayStepLabel(1200, true, false, 500, 400));
        eq("复现标签 长按阈值500设备 0.8s@2×→下限0.6s", "长按 0.6s(下限)", ClickLogic.replayStepLabel(800, true, true, 200, 500));
        eq("复现标签 长按0.8s@0.5×拉长", "长按 1.6s", ClickLogic.replayStepLabel(800, true, true, 50, 400));
        eq("复现标签 点击", "点击", ClickLogic.replayStepLabel(60, false, true, 100));
        eq("复现标签 滑动1000ms@2×", "滑动 0.5s", ClickLogic.replayStepLabel(1000, false, false, 200));
        eq("复现标签 4参默认阈值400 长按800@2×", "长按 0.5s(下限)", ClickLogic.replayStepLabel(800, true, true, 200));

        // ---- 长按安全下限 / 撞下限说明 ----
        eq("长按下限 阈值400→500", 500, ClickLogic.longPressSafeMin(400));
        eq("长按下限 阈值500→600", 600, ClickLogic.longPressSafeMin(500));
        eq("长按下限 阈值未知按400估→500", 500, ClickLogic.longPressSafeMin(0));
        eq("长按下限 阈值负数按400估→500", 500, ClickLogic.longPressSafeMin(-1));
        // v4.0.3：系统把长按阈值报成 300ms 的机型，下限不再被拉到 400ms（那正是目标应用判定边缘，一轮成一轮败），
        // 固定按 500ms 保底；阈值+余量高于 500 时仍取阈值+余量。
        eq("长按下限 阈值300仍保底500", 500, ClickLogic.longPressSafeMin(300));
        eq("长按下限 阈值350仍保底500", 500, ClickLogic.longPressSafeMin(350));
        eq("长按下限 阈值450→550(阈值余量高于保底)", 550, ClickLogic.longPressSafeMin(450));
        eq("复现时长 阈值300设备 长按800ms@2×→保底500", 500, ClickLogic.replayDuration(800, true, true, 200, 300));
        eq("复现标签 阈值300设备 长按800ms@2×→0.5s(下限)", "长按 0.5s(下限)", ClickLogic.replayStepLabel(800, true, true, 200, 300));
        eq("长按撞下限 阈值300 800@2×→是", true, ClickLogic.longPressFloored(800, 200, 300));
        eq("长按保底说明 阈值300被保底抬高→含最低时长0.5s", true, ClickLogic.longPressFloorNote(800, 200, 300).contains("最低时长 0.5s"));
        eq("长按保底说明 阈值300文案仍含会变点击", true, ClickLogic.longPressFloorNote(800, 200, 300).contains("会变点击"));
        eq("长按撞下限 800@2×阈值400→是", true, ClickLogic.longPressFloored(800, 200, 400));
        eq("长按撞下限 1200@2×阈值400→否(600≥500)", false, ClickLogic.longPressFloored(1200, 200, 400));
        eq("长按撞下限 正好等于下限不算撞 1000@2×=500", false, ClickLogic.longPressFloored(1000, 200, 400));
        eq("长按撞下限 1×永远不撞", false, ClickLogic.longPressFloored(600, 100, 400));
        eq("长按保底说明 未撞→空", "", ClickLogic.longPressFloorNote(1200, 200, 400));
        eq("长按保底说明 撞了→有说明", true, ClickLogic.longPressFloorNote(800, 200, 400).startsWith("长按按安全下限 0.5s"));
        eq("长按保底说明 含按比例原值0.4s", true, ClickLogic.longPressFloorNote(800, 200, 400).contains("按比例 0.4s"));
        eq("长按保底说明 含系统阈值", true, ClickLogic.longPressFloorNote(800, 200, 400).contains("系统长按阈值 0.4s"));
        eq("长按保底说明 文案提到会变点击", true, ClickLogic.longPressFloorNote(800, 200, 400).contains("会变点击"));

        // ---- 复现指示圆点的文字 / 路径几何 ----
        eq("圆点字 长按500", "长按 0.5s", ClickLogic.playKindLabel(500, true, true));
        eq("圆点字 长按800", "长按 0.8s", ClickLogic.playKindLabel(800, true, false));
        eq("圆点字 点击", "点击", ClickLogic.playKindLabel(12, false, true));
        eq("圆点字 滑动", "滑动 0.4s", ClickLogic.playKindLabel(400, false, false));
        float[] cpX = {0f, 30f, 30f};
        float[] cpY = {0f, 40f, 140f};
        float[] cpC = CursorPath.cumulative(cpX, cpY);
        eq("指示路径 累计长3点", 3, cpC.length);
        eq("指示路径 累计0", 0f, cpC[0]);
        eq("指示路径 累计1", 50f, cpC[1]);
        eq("指示路径 累计2", 150f, cpC[2]);
        eq("指示路径 总长", 150f, CursorPath.totalLength(cpC));
        float[] cpO = new float[2];
        CursorPath.pointAt(cpX, cpY, cpC, 0f, cpO);
        eq("指示路径 t0 x", 0f, cpO[0]);
        eq("指示路径 t0 y", 0f, cpO[1]);
        CursorPath.pointAt(cpX, cpY, cpC, 0.5f, cpO);
        eq("指示路径 t0.5 x", 30f, cpO[0]);
        eq("指示路径 t0.5 y", 65f, cpO[1]);
        CursorPath.pointAt(cpX, cpY, cpC, 1f, cpO);
        eq("指示路径 t1 x", 30f, cpO[0]);
        eq("指示路径 t1 y", 140f, cpO[1]);
        CursorPath.pointAt(cpX, cpY, cpC, 2f, cpO);
        eq("指示路径 超界夹到终点", 140f, cpO[1]);
        float[] cpZero = CursorPath.cumulative(new float[]{50f}, new float[]{60f});
        eq("指示路径 单点总长0", 0f, CursorPath.totalLength(cpZero));
        CursorPath.pointAt(new float[]{50f}, new float[]{60f}, cpZero, 0.7f, cpO);
        eq("指示路径 单点就是自身x", 50f, cpO[0]);
        eq("指示路径 单点就是自身y", 60f, cpO[1]);
        eq("指示路径 空输入→空", 0, CursorPath.cumulative(null, null).length);

        // ---- 无障碍滚动事件 → 复现滑动折线 ----
        int[] sw = ClickLogic.scrollSwipePath(0, 0, 400, 800, 0, 300);
        eq("滚动 折线4个数", 4, sw.length);
        eq("滚动 中心x", 200, sw[0]);
        eq("滚动 内容下滚→手指上划(y0>y1)", true, sw[1] > sw[3]);
        eq("滚动 长度按delta", 300, sw[1] - sw[3]);
        int[] sw2 = ClickLogic.scrollSwipePath(0, 0, 400, 800, 0, -300);
        eq("滚动 内容上滚→手指下划", true, sw2[3] > sw2[1]);
        int[] sw3 = ClickLogic.scrollSwipePath(0, 0, 400, 800, 300, 0);
        eq("滚动 水平同y", true, sw3[1] == sw3[3]);
        eq("滚动 内容右滚→手指左划", true, sw3[0] > sw3[2]);
        int[] sw4 = ClickLogic.scrollSwipePath(0, 0, 400, 800, 0, 0);
        eq("滚动 无delta默认往下翻", true, sw4[1] > sw4[3]);
        eq("滚动 时长下限180", 180, ClickLogic.scrollSwipeDuration(0));
        eq("滚动 时长原样", 320, ClickLogic.scrollSwipeDuration(320));
        eq("滚动 时长上限800", 800, ClickLogic.scrollSwipeDuration(5000));

        // ---- 录制补发（透传）排队状态机 ----
        PassThroughEngine pte = new PassThroughEngine();
        RecordedGesture ptg1 = new RecordedGesture(0L, 800, new int[]{100}, new int[]{200});
        RecordedGesture ptg2 = new RecordedGesture(1000L, 60, new int[]{300}, new int[]{400});
        eq("补发 初始空闲", false, pte.isBusy());
        eq("补发 空队列kick", PassThroughEngine.OP_NONE, pte.kick());
        eq("补发 录一步→锁触摸板", PassThroughEngine.OP_LOCK, pte.onGestureRecorded(ptg1));
        eq("补发 锁着", true, pte.isLocked());
        eq("补发 锁着不重复锁", PassThroughEngine.OP_NONE, pte.kick());
        eq("补发 延时到→注入", PassThroughEngine.OP_INJECT, pte.onLockDelayElapsed());
        eq("补发 取队首", true, pte.takeForInject() == ptg1);
        eq("补发 在飞", true, pte.isInFlight());
        eq("补发 队空", 0, pte.pendingCount());
        // 关键：按下已经交给系统 → 马上恢复触摸板（不等整条手势播完）；此时手势还在飞，不会马上再锁
        eq("补发 按下发出即恢复", PassThroughEngine.OP_UNLOCK, pte.onRestoreDelayElapsed());
        eq("补发 恢复后可触摸", false, pte.isLocked());
        eq("补发 手势仍在飞", true, pte.isInFlight());
        // 长按注入还在播（在飞），用户马上又录了一步（点删除）：排队，不打断，也不把触摸板锁住
        eq("补发 手指按下", PassThroughEngine.OP_NONE, pte.onFingerDown());
        eq("补发 在飞时录新一步→排队不锁", PassThroughEngine.OP_NONE, pte.onGestureRecorded(ptg2));
        eq("补发 排队1条", 1, pte.pendingCount());
        eq("补发 手指抬起(在飞仍排队)", PassThroughEngine.OP_NONE, pte.onFingerUp());
        eq("补发 上条完成→开始补下一条(锁)", PassThroughEngine.OP_LOCK, pte.onInjectDone());
        eq("补发 第二条 延时到→注入", PassThroughEngine.OP_INJECT, pte.onLockDelayElapsed());
        eq("补发 取第二条", true, pte.takeForInject() == ptg2);
        // 极短的点击：完成回调先于恢复延时到 → 仍锁着不再重复锁；恢复延时到只解锁不再排新
        eq("补发 短点击先回调→仍锁着不再锁", PassThroughEngine.OP_NONE, pte.onInjectDone());
        eq("补发 恢复延时到→解锁", PassThroughEngine.OP_UNLOCK, pte.onRestoreDelayElapsed());
        eq("补发 全部完成", false, pte.isBusy());

        // 手指按在触摸板上时：排了队也先不锁、不注入，手指抬起才开始
        PassThroughEngine pte2 = new PassThroughEngine();
        pte2.onFingerDown();
        eq("补发2 手指按着不锁", PassThroughEngine.OP_NONE, pte2.onGestureRecorded(ptg1));
        eq("补发2 手指抬起才开始锁", PassThroughEngine.OP_LOCK, pte2.onFingerUp());
        eq("补发2 延时到→注入", PassThroughEngine.OP_INJECT, pte2.onLockDelayElapsed());
        eq("补发2 取到队首", true, pte2.takeForInject() == ptg1);

        // 锁定后意外检测到手指按着：延时到也不注入，直接解锁
        PassThroughEngine pte3 = new PassThroughEngine();
        pte3.onGestureRecorded(ptg1);
        pte3.onFingerDown();
        eq("补发3 锁着延时到但手指按着→解锁", PassThroughEngine.OP_UNLOCK, pte3.onLockDelayElapsed());
        eq("补发3 解锁后不锁", false, pte3.isLocked());

        // 系统拒绝注入：丢掉排队的并解锁，不反复重试
        PassThroughEngine pte4 = new PassThroughEngine();
        pte4.onGestureRecorded(ptg1);
        pte4.onGestureRecorded(ptg2);
        pte4.onLockDelayElapsed();
        pte4.takeForInject();
        eq("补发4 注入被拒→解锁", PassThroughEngine.OP_UNLOCK, pte4.onDispatchFailed());
        eq("补发4 队列清空", 0, pte4.pendingCount());
        eq("补发4 空闲", false, pte4.isBusy());

        // reset：结束录制时清空一切
        PassThroughEngine pte5 = new PassThroughEngine();
        pte5.onGestureRecorded(ptg1);
        pte5.reset();
        eq("补发5 reset后空闲", false, pte5.isBusy());
        eq("补发5 reset后不锁", false, pte5.isLocked());

        // 录制补发时长：与手按住/划动的时长 1:1 原样（没有任何保底/放大）
        eq("补发时长 点击60", 60, ClickLogic.passThroughDuration(60, false, true));
        eq("补发时长 极短点击12原样", 12, ClickLogic.passThroughDuration(12, false, true));
        eq("补发时长 长按800原样", 800, ClickLogic.passThroughDuration(800, true, true));
        eq("补发时长 长按420原样", 420, ClickLogic.passThroughDuration(420, true, true));
        eq("补发时长 滑动350原样", 350, ClickLogic.passThroughDuration(350, false, false));

        // ---- 录制会话（触摸板采样 → 手势）----
        RecordingSession rses = new RecordingSession();
        eq("会话 按下", true, rses.down(100f, 200f, 1000L));
        eq("会话 重复按下失败", false, rses.down(100f, 200f, 1001L));
        rses.move(101f, 200f, 1010L); // 位移 1px < 2px：不记
        rses.move(150f, 220f, 1020L);
        RecordedGesture rsg = rses.up(160f, 230f, 1100L);
        eq("会话 抬手出手势", true, rsg != null);
        eq("会话 起点0", 0L, rsg.startMs);
        eq("会话 时长100", 100, rsg.durationMs);
        eq("会话 抖动点被滤掉", 3, rsg.pointCount());
        eq("会话 首点x", 100, rsg.xs[0]);
        eq("会话 末点x", 160, rsg.xs[2]);
        eq("会话 末点y", 230, rsg.ys[2]);
        eq("会话 抬手后无活动", false, rses.isActive());
        eq("会话 没按下抬手返回null", true, rses.up(1f, 1f, 1200L) == null);
        eq("会话 第一条起点已定", 1000L, rses.recordStartAt());
        rses.down(10f, 20f, 3000L);
        rses.move(14f, 24f, 3100L);
        RecordedGesture rsg2 = rses.up(14f, 24f, 3500L);
        eq("会话 第二条起点相对第一条", 2000L, rsg2.startMs);
        eq("会话 第二条时长500", 500, rsg2.durationMs);
        rses.reset();
        eq("会话 reset后起点-1", -1L, rses.recordStartAt());

        System.out.println();
        System.out.println("通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }
}