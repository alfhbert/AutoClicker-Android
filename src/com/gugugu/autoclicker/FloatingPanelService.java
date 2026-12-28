package com.gugugu.autoclicker;

import android.app.AlertDialog;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.text.TextUtils;
import android.provider.Settings;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Locale;

/**
 * 悬浮控制面板：悬浮球 + 准星 + 设置面板，并驱动点击循环。
 */
public class FloatingPanelService extends Service {

    private static final String CHANNEL_ID = "ac_running";
    private static final int NOTIFICATION_ID = 0xA1;
    private static final String ACTION_STOP = "com.gugugu.autoclicker.ACTION_STOP";
    private static final String ACTION_SHUTDOWN = "com.gugugu.autoclicker.ACTION_SHUTDOWN";
    private static final String ACTION_CALIBRATE = "com.gugugu.autoclicker.ACTION_CALIBRATE";
    private static final String ACTION_RECORD_START = "com.gugugu.autoclicker.ACTION_RECORD_START";
    private static final String ACTION_RECORD_STOP = "com.gugugu.autoclicker.ACTION_RECORD_STOP";
    private static final String ACTION_REPLAY_START = "com.gugugu.autoclicker.ACTION_REPLAY_START";
    private static final String ACTION_REPLAY_STOP = "com.gugugu.autoclicker.ACTION_REPLAY_STOP";
    private static final String ACTION_CLICK_START = "com.gugugu.autoclicker.ACTION_CLICK_START";
    private static final String ACTION_CLICK_STOP = "com.gugugu.autoclicker.ACTION_CLICK_STOP";
    /** 录制模式的「开启」：有脚本就复现，没有就录一段。 */
    private static final String ACTION_RECORD_MODE_START = "com.gugugu.autoclicker.ACTION_RECORD_MODE_START";
    /** 「重新录制」：无论有没有旧脚本都开始录新的一段。 */
    private static final String ACTION_RECORD_NEW = "com.gugugu.autoclicker.ACTION_RECORD_NEW";
    /** 校准时长：与连点走同一条发拍链路，只是固定跑这么久。 */
    public static final long CALIBRATE_MS = 15_000L;

    /** 一轮复现结束到下一轮开始之间的间隔。 */
    private static final long REPLAY_LOOP_GAP_MS = 300L;
    /** 轮间间隔的下限（不随倍率再压）：给目标应用一点时间收起菜单 / 完成删除动画，别让下一轮第一步压在转场上。 */
    private static final long REPLAY_LOOP_MIN_GAP_MS = 300L;
    /** 复现第一步前的缓冲：等录制浮层彻底退场、输入焦点落回目标应用再注入。 */
    private static final long REPLAY_FIRST_DELAY_MS = 180L;
    /** 手势回调兜底超时余量：超过 duration + 这个值还没回调就当作完成，避免调度卡死。 */
    private static final long GESTURE_TIMEOUT_EXTRA_MS = 800L;
    /** 录制补发：先把触摸板设成 FLAG_NOT_TOUCHABLE，等窗口标志生效（约 5 帧）再注入，注入的手势才不会打回触摸板自己。 */
    private static final long PASS_THROUGH_DELAY_MS = 80L;
    /**
     * 录制补发：按下交给系统后等这么久就把触摸板恢复可触摸（不再等整条手势播完）。
     * 已注入手势的后续移动/抬起仍归按下那一刻命中的应用窗口；留 3~4 帧是让按下确实落到应用窗口上。
     */
    private static final long PASS_THROUGH_RESTORE_MS = 60L;

    private static final int BALL_DP = 52;
    private static final int CROSS_DP = 56;
    private static final int PANEL_W_DP = 250;
    private static final int PANEL_H_DP = 340;

    /** 掉拍自动停止的判定：5 秒内掉拍达到这个次数。 */
    private static final long DROP_WINDOW_MS = 5_000L;
    private static final int DROP_LIMIT = 3;

    private static final long CALLBACK_TIMEOUT_MS = 500;
    private static final long UI_THROTTLE_MS = 80;
    private static final long RATE_REFRESH_MS = 400;

    private static final int COL_OK = 0xFF35E0B0;
    private static final int COL_TEXT = 0xFFF2F6F8;
    private static final int COL_DIM = 0xFF93A1AE;
    private static final int COL_FAINT = 0xFF5E6B78;
    private static final int COL_WARN = 0xFFF5A623;

    private static volatile FloatingPanelService instance;

    public static FloatingPanelService getInstance() {
        return instance;
    }

    /** 悬浮窗服务是否在运行（主界面据此切换「启动/关闭」按钮）。 */
    public static boolean isAlive() {
        return instance != null;
    }

    /** 当前是否正在连点（主界面读取用）。 */
    public boolean isRunningForUi() {
        return running;
    }

    /** 当前生效的点击间隔 = max(目标, 下限)，主界面曲线参考线用。 */
    public int effectiveIntervalForUi() {
        return pacing == null ? 0 : pacing.effectiveInterval();
    }

    // ---- 录制 / 复现：给主界面读的状态

    public boolean isRecordingForUi() {
        return recording;
    }

    /** 录制中已录的步数。 */
    public int recordedStepsForUi() {
        return recorded.size();
    }

    public boolean isReplayingForUi() {
        return replaying;
    }

    /** 已完成（或正在跑）的轮数，0 起。 */
    public int replayLoopForUi() {
        return replayLoop;
    }

    /** 当前轮已经发到第几步（0 起）。 */
    public int replayIndexForUi() {
        return replayIndex;
    }

    public int replayTotalForUi() {
        return replayScript == null ? 0 : replayScript.count();
    }

    /** 当前这一步在复现里按什么形式注入：「长按 1.2s」/「点击」/「滑动 0.6s」。 */
    public String replayStepLabelForUi() {
        if (replayScript == null || replayScript.count() == 0) {
            return "";
        }
        int idx = Math.max(0, Math.min(replayIndex, replayScript.count() - 1));
        RecordedGesture g = replayScript.gestureAt(idx);
        boolean longPress = g.isLongPress(touchSlop, lpDetectMinMs());
        return ClickLogic.replayStepLabel(g.durationMs, longPress, g.isTap(), replaySpeed,
                lpFloorBaseMs());
    }

    /** 由主界面或通知栏触发：关闭整个悬浮窗服务（球、准星、面板一起消失）。 */
    /**
     * 就地校准：让<b>正在用的这套引擎</b>以 5 ms 目标跑 15 秒，把收敛出来的下限写回。
     *
     * <p>没有独立的测试器——发拍、回调、抬升、探底全部复用运行时那条路径，
     * 唯一区别是目标间隔强制成 5 ms、跑满 15 秒自动停。所以在哪个应用上跑，
     * 测的就是那个应用里的真实负载。
     */
    public static void calibrate(Context context) {
        try {
            Intent it = new Intent(context, FloatingPanelService.class);
            it.setAction(ACTION_CALIBRATE);
            context.startService(it);
        } catch (Throwable ignored) {
        }
    }

    public static void shutdown(Context context) {
        try {
            Intent it = new Intent(context, FloatingPanelService.class);
            it.setAction(ACTION_SHUTDOWN);
            context.startService(it);
        } catch (Throwable ignored) {
        }
    }

    /** 开始录制（全屏触摸板）。 */
    public static void startRecording(Context context) {
        sendAction(context, ACTION_RECORD_START);
    }

    public static void stopRecording(Context context) {
        sendAction(context, ACTION_RECORD_STOP);
    }

    /** 开始复现录好的操作（可重复多轮）。 */
    public static void startReplay(Context context) {
        sendAction(context, ACTION_REPLAY_START);
    }

    public static void stopReplay(Context context) {
        sendAction(context, ACTION_REPLAY_STOP);
    }

    /** 主界面/面板主开关（连点模式）：开启连点。 */
    public static void startClickingAction(Context context) {
        sendAction(context, ACTION_CLICK_START);
    }

    /** 主界面/面板主开关（连点模式）：停止连点。 */
    public static void stopClickingAction(Context context) {
        sendAction(context, ACTION_CLICK_STOP);
    }

    /** 录制模式的「开启」：有已录脚本就复现，没有就录一段。 */
    public static void startRecordMode(Context context) {
        sendAction(context, ACTION_RECORD_MODE_START);
    }

    /** 「重新录制」：强制录新的一段（取消则保留旧脚本）。 */
    public static void startNewRecording(Context context) {
        sendAction(context, ACTION_RECORD_NEW);
    }

    private static void sendAction(Context context, String action) {
        try {
            Intent it = new Intent(context, FloatingPanelService.class);
            it.setAction(action);
            context.startService(it);
        } catch (Throwable ignored) {
        }
    }

    private WindowManager wm;
    private final Handler handler = createAsyncHandler();
    private final Runnable calibrateTask = new Runnable() {
        @Override
        public void run() {
            finishCalibration();
        }
    };
    private boolean calibrating;
    private long calibrateEndAt;
    /** 校准是从"正在连点"里发起的：测完继续连点，而不是把它停掉。 */
    private boolean calibrateResumeRun;

    // ---- 录制 / 复现
    private boolean recording;
    /** 录制浮层根视图（全屏透明触摸板 + 顶部状态条），以及状态条上的文字。 */
    private View recordView;
    private RecordTouchView recordSurface;
    private TextView recordBarText;
    private WindowManager.LayoutParams recordLp;
    private final ArrayList<RecordedGesture> recorded = new ArrayList<>();
    /** 录制中的当前手势累积器：触摸板收到的按下 / 移动 / 抬起采样点 → 一条可回放的 RecordedGesture。 */
    private final RecordingSession recordSession = new RecordingSession();
    /** 补发（透传）排队状态机：录一步就排一条原样补发给下面应用。 */
    private final PassThroughEngine passEngine = new PassThroughEngine();
    /** 补发流程代号：结束录制 / 重新录制时 +1，让还在路上的旧回调全部作废。 */
    private int passToken;
    /** 触摸板锁定（NOT_TOUCHABLE）后等窗口标志生效，再去注入队首手势。 */
    private final Runnable passLockTask = new Runnable() {
        @Override
        public void run() {
            if (recording) {
                applyPassOp(passEngine.onLockDelayElapsed());
            }
        }
    };
    /** 注入的按下已交给系统：把触摸板恢复可触摸（不等整条手势播完）。 */
    private final Runnable passRestoreTask = new Runnable() {
        @Override
        public void run() {
            if (recording) {
                applyPassOp(passEngine.onRestoreDelayElapsed());
            }
        }
    };
    private RecordedScript script;
    private int repeat = 1;
    /** 复现倍率（百分比，100 = 1×）。 */
    private int speed = ClickLogic.SPEED_DEFAULT;
    /** 当前模式：AppConfig.MODE_CLICK / AppConfig.MODE_RECORD。 */
    private int mode = AppConfig.MODE_CLICK;
    /** 复现注入连续被系统拒绝时的重试计数。 */
    private int replayDispatchRetries;
    private boolean reopenPanelAfterRecord;

    private boolean replaying;
    private boolean awaitingReplay;
    private int replayWaitToken = -1;
    private int replaySeq;
    private int replayIndex;
    private int replayLoop;
    /** 本轮复现正在用的倍率：每轮开始时重读配置（复现中改倍率下一轮生效）。 */
    private int replaySpeed = ClickLogic.SPEED_DEFAULT;
    /** 当前注入的这一步是不是长按（用于完成后写「长按响应」日志）。 */
    private boolean replayStepWasLongPress;
    /** 当前长按步骤计划按住多久（ms，未含等响应的延长）。 */
    private int replayStepPlannedMs;
    private RecordedScript replayScript;
    private TextView btnRateToggle;
    private View rateBox;
    private TextView btnModeClick;
    private TextView btnModeRecord;
    private View clickArea;
    private View recordArea;
    private TextView tvRecordInfo;
    private TextView btnRepeatMinus;
    private TextView btnRepeatPlus;
    private TextView tvRepeat;
    private TextView btnSpeedMinus;
    private TextView btnSpeedPlus;
    private TextView tvSpeed;
    /** 倍率 −/＋ 按住连发：长按 420 ms 后每 70 ms 走一步 0.05×；短按仍由 OnClickListener 走一步。 */
    private static final long SPEED_REPEAT_DELAY_MS = 420L;
    private static final long SPEED_REPEAT_INTERVAL_MS = 70L;
    private int speedRepeatDir;
    private boolean speedRepeatFired;
    private TextView btnRerecord;

    private View ballView;
    private View crossView;
    private View panelView;
    private CrosshairView crosshair;
    private TextView tvCount;
    private TextView tvInterval;
    private TextView tvLimit;
    private TextView tvPace;
    private TextView tvLive;
    private TextView tvMeasure;
    private TextView tvDrop;
    private TextView btnToggle;
    private TextView btnCalibrate;
    private TextView btnModeAdaptive;
    private TextView btnModeStable;
    private TextView btnAutoUp;
    private LatencyChartView chartMini;
    private TextView ballLabel;

    private WindowManager.LayoutParams ballLp;
    private WindowManager.LayoutParams crossLp;
    private WindowManager.LayoutParams panelLp;
    /** 复现指示层：全屏不可触摸，在每一步落点画圆点（点击涟漪 / 长按进度环 / 滑动轨迹 + 点）。 */
    private ReplayCursorView replayCursor;
    private WindowManager.LayoutParams cursorLp;

    private boolean running;
    private boolean panelAdded;
    private boolean awaitingGesture;
    private boolean pendingFire;
    /** 下一拍的计划时刻（uptime），用于识别"发拍迟"而不是"回调迟"。 */
    private long fireDeadline;
    private int gestureSeq;
    private int count;
    private int interval;
    private int limit;
    private long gestureStartAt;
    private long lastUiUpdate;
    /** 掉拍日志节流：1 秒内最多一条，避免刷屏。 */
    private long lastDropLogAt;
    private int lastTapMs = 1;
    private int pendingFloor = -1;
    private boolean dropAutoStop;
    private PacingEngine pacing;
    private final RateMeter rateMeter = new RateMeter();
    private final LatencyTrace trace = LatencyTrace.shared();
    private double lastCps;
    private int gestureToken;
    private int watchdogToken;

    private final Runnable gestureDone = new Runnable() {
        @Override
        public void run() {
            onGestureFinished(gestureToken);
        }
    };

    private final Runnable rateTask = new Runnable() {
        @Override
        public void run() {
            // 校准到点必须收尾：这里兜一层，别让界面上的倒计时停在 0 秒
            if (calibrating && SystemClock.uptimeMillis() >= calibrateEndAt) {
                finishCalibration();
                return;
            }
            updateLiveLabel();
            updatePaceLabel();
            if (calibrating) {
                updateCalibrateLabel();
            }
            if (running && panelAdded && chartMini != null) {
                chartMini.invalidate();
            }
            if (running || calibrating) {
                handler.postDelayed(this, RATE_REFRESH_MS);
            }
        }
    };

    private final Runnable watchdogTask = new Runnable() {
        @Override
        public void run() {
            if (running && awaitingGesture && watchdogToken == gestureSeq) {
                onGestureFinished(gestureSeq);
            }
        }
    };

    private final Runnable replayTask = new Runnable() {
        @Override
        public void run() {
            dispatchReplayStep();
        }
    };

    private final Runnable replayWatchdogTask = new Runnable() {
        @Override
        public void run() {
            onReplayGestureDone(replayWaitToken);
        }
    };

    private int screenW;
    private int screenH;
    private int touchSlop;
    private boolean screenReceiverRegistered;

    private final BroadcastReceiver screenOffReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent != null && Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
                if (running) {
                    stopClicking();
                }
                if (replaying) {
                    finishReplay("屏幕关闭，已停止复现", false);
                }
                if (recording) {
                    finishRecording(true);
                }
            }
        }
    };

    /** 到点发一次点击；若上一拍还没回调，标记过载，由回调完成时按新节拍顺延。 */
    private final Runnable fireTask = new Runnable() {
        @Override
        public void run() {
            if (!running) {
                return;
            }
            if (awaitingGesture) {
                pendingFire = true;
                pacing.markOverrun();
                return;
            }
            dispatchOne();
        }
    };

    private static Handler createAsyncHandler() {
        if (Build.VERSION.SDK_INT >= 28) {
            return Handler.createAsync(Looper.getMainLooper());
        }
        return new Handler(Looper.getMainLooper());
    }

    @Override
    public void onCreate() {
        super.onCreate();
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        instance = this;
        interval = AppConfig.getInterval(this);
        limit = AppConfig.getLimit(this);
        pacing = new PacingEngine(interval, AppConfig.getDeviceFloor(this));
        pacing.setStableMode(AppConfig.getStableMode(this));
        pacing.setAutoRaiseInStable(AppConfig.getAutoRaiseInStable(this));
        dropAutoStop = AppConfig.getDropAutoStop(this);
        touchSlop = ViewConfiguration.get(this).getScaledTouchSlop();
        script = AppConfig.getRecordScript(this);
        repeat = AppConfig.getRecordRepeat(this);
        speed = AppConfig.getRecordSpeed(this);
        mode = AppConfig.getRunMode(this);
        measureScreen();

        if (!Settings.canDrawOverlays(this)) {
            toast("缺少悬浮窗权限，无法显示控制面板");
            stopSelf();
            return;
        }

        registerScreenReceiver();
        startForegroundSafe();
        addBall();
        addCrosshair();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null) {
            String action = intent.getAction();
            if (ACTION_STOP.equals(action)) {
                if (running) {
                    stopClicking();
                }
                if (replaying) {
                    finishReplay("已从通知栏停止复现", false);
                }
                if (recording) {
                    finishRecording(true);
                }
                EventLog.add("通知栏", "点击了停止");
            } else if (ACTION_CALIBRATE.equals(action)) {
                startCalibration();
            } else if (ACTION_SHUTDOWN.equals(action)) {
                EventLog.add("主界面", "关闭悬浮窗服务");
                shutdownSelf();
            } else if (ACTION_RECORD_START.equals(action)) {
                startRecording();
            } else if (ACTION_RECORD_STOP.equals(action)) {
                finishRecording(true);
            } else if (ACTION_REPLAY_START.equals(action)) {
                startReplay();
            } else if (ACTION_REPLAY_STOP.equals(action)) {
                if (replaying) {
                    finishReplay("已停止复现", false);
                }
            } else if (ACTION_CLICK_START.equals(action)) {
                startClicking();
            } else if (ACTION_CLICK_STOP.equals(action)) {
                if (running) {
                    stopClicking();
                }
            } else if (ACTION_RECORD_MODE_START.equals(action)) {
                startRecordModeAction();
            } else if (ACTION_RECORD_NEW.equals(action)) {
                startNewRecordAction();
            }
        }
        return START_NOT_STICKY;
    }

    /** 停止连点 → 撤掉所有悬浮窗 → 结束前台服务。 */
    private void shutdownSelf() {
        if (recording) {
            finishRecording(false);
        }
        if (replaying) {
            finishReplay(null, false);
        }
        if (running) {
            stopClicking();
        }
        try {
            stopForeground(true);
        } catch (Throwable ignored) {
        }
        stopSelf();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    /** 准星中心是否被面板盖住：连点时点击会打在面板按钮上，需要先收起。 */
    private boolean crossUnderPanel() {
        if (!panelAdded || panelView == null || panelLp == null) {
            return false;
        }
        int size = dp(CROSS_DP);
        int cx = crossLp.x + size / 2;
        int cy = crossLp.y + size / 2;
        int right = panelLp.x + panelView.getWidth();
        int bottom = panelLp.y + panelView.getHeight();
        return cx >= panelLp.x && cx <= right && cy >= panelLp.y && cy <= bottom;
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        boolean wasRunning = running;
        if (recording) {
            // 旋转会改坐标基准：按旧方向的屏幕尺寸把已录部分收尾落盘
            finishRecording(true);
        }
        if (replaying) {
            finishReplay("屏幕方向变化，已停止复现", false);
        }
        if (wasRunning) {
            stopClicking();
        }
        measureScreen();
        clampOverlays();
        if (wasRunning) {
            toast("屏幕方向变化，已停止连点，请确认准星位置");
        }
    }

    @Override
    public void onDestroy() {
        if (instance == this) {
            instance = null;
        }
        running = false;
        awaitingGesture = false;
        gestureSeq++;
        recording = false;
        replaying = false;
        awaitingReplay = false;
        replaySeq++;
        replayWaitToken = -1;
        handler.removeCallbacksAndMessages(null);
        unregisterScreenReceiver();
        removeSafely(recordView);
        removeSafely(panelView);
        removeSafely(crossView);
        removeSafely(ballView);
        removeSafely(replayCursor);
        recordView = null;
        recordBarText = null;
        recordLp = null;
        panelView = null;
        crossView = null;
        ballView = null;
        replayCursor = null;
        cursorLp = null;
        panelAdded = false;
        super.onDestroy();
    }

    private void registerScreenReceiver() {
        try {
            IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(screenOffReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(screenOffReceiver, filter);
            }
            screenReceiverRegistered = true;
        } catch (Throwable ignored) {
        }
    }

    private void unregisterScreenReceiver() {
        if (!screenReceiverRegistered) {
            return;
        }
        try {
            unregisterReceiver(screenOffReceiver);
        } catch (Throwable ignored) {
        }
        screenReceiverRegistered = false;
    }

    // ---------------------------------------------------------------- 悬浮窗

    private void measureScreen() {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                Rect bounds = wm.getCurrentWindowMetrics().getBounds();
                screenW = bounds.width();
                screenH = bounds.height();
                return;
            } catch (Throwable ignored) {
            }
        }
        screenW = getResources().getDisplayMetrics().widthPixels;
        screenH = getResources().getDisplayMetrics().heightPixels;
    }

    private WindowManager.LayoutParams baseParams(int width, int height) {
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams();
        lp.type = Build.VERSION.SDK_INT >= 26
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
        lp.format = PixelFormat.TRANSLUCENT;
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.width = width;
        lp.height = height;
        lp.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
        return lp;
    }

    private void addBall() {
        TextView ball = new TextView(this);
        ball.setText("连");
        ball.setTextSize(16);
        ball.setTypeface(Typeface.DEFAULT_BOLD);
        ball.setTextColor(0xFF35E0B0);
        ball.setGravity(Gravity.CENTER);
        ball.setBackgroundResource(R.drawable.bg_ball);
        ballLabel = ball;
        ballView = ball;

        ballLp = baseParams(dp(BALL_DP), dp(BALL_DP));
        ballLp.x = clampX(screenW - dp(BALL_DP) - dp(10), dp(BALL_DP));
        ballLp.y = clampY((int) (screenH * 0.55f), dp(BALL_DP));
        ballView.setOnTouchListener(new DragListener(ballView, ballLp, true));
        addSafely(ballView, ballLp);
    }

    private void addCrosshair() {
        crosshair = new CrosshairView(this);
        crossView = crosshair;
        int size = dp(CROSS_DP);
        crossLp = baseParams(size, size);

        float savedX = AppConfig.getCrossX(this);
        float savedY = AppConfig.getCrossY(this);
        float cx = savedX > 0 ? savedX : screenW / 2f;
        float cy = savedY > 0 ? savedY : screenH / 2f;
        crossLp.x = clampX((int) (cx - size / 2f), size);
        crossLp.y = clampY((int) (cy - size / 2f), size);

        crossView.setOnTouchListener(new DragListener(crossView, crossLp, false));
        addSafely(crossView, crossLp);
        updateCrossFlags();
        applyCrosshairVisibility();
    }

    /**
     * 连点模式的点击靶子（准星）只在连点模式显示：录制模式下（含录制中）整屏是录制触摸板，
     * 不显示连点用的靶子，避免和录制画面混在一起。
     */
    private void applyCrosshairVisibility() {
        if (crossView == null) {
            return;
        }
        // 读本机配置而不是内存里的 mode：首页切模式只写配置，不重建面板时内存里的 mode 会滞后
        boolean hide = AppConfig.getRunMode(this) == AppConfig.MODE_RECORD || recording;
        crossView.setVisibility(hide ? View.GONE : View.VISIBLE);
    }

    private void updateCrossFlags() {
        if (crossLp == null) {
            return;
        }
        int flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
        if (running || replaying || recording) {
            flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        }
        crossLp.flags = flags;
        if (crossView != null) {
            try {
                wm.updateViewLayout(crossView, crossLp);
            } catch (Throwable ignored) {
            }
        }
    }

    private void addSafely(View view, WindowManager.LayoutParams lp) {
        try {
            wm.addView(view, lp);
        } catch (Throwable t) {
            toast("悬浮窗添加失败，请检查悬浮窗权限");
        }
    }

    private void removeSafely(View view) {
        if (view == null) {
            return;
        }
        try {
            wm.removeView(view);
        } catch (Throwable ignored) {
        }
    }

    /** 同步立即摘除浮层：removeView 是异步的，紧接着要注入手势时可能被还没退场的旧浮层吃掉。 */
    private void removeImmediately(View view) {
        if (view == null) {
            return;
        }
        try {
            wm.removeViewImmediate(view);
        } catch (Throwable t) {
            try {
                wm.removeView(view);
            } catch (Throwable ignored) {
            }
        }
    }

    private void clampOverlays() {
        if (crossLp != null && crossView != null) {
            int size = dp(CROSS_DP);
            crossLp.x = clampX(crossLp.x, size);
            crossLp.y = clampY(crossLp.y, size);
            try {
                wm.updateViewLayout(crossView, crossLp);
            } catch (Throwable ignored) {
            }
            saveCrossCenter();
        }
        if (ballLp != null && ballView != null) {
            int size = dp(BALL_DP);
            ballLp.x = clampX(ballLp.x, size);
            ballLp.y = clampY(ballLp.y, size);
            try {
                wm.updateViewLayout(ballView, ballLp);
            } catch (Throwable ignored) {
            }
        }
        if (panelAdded && panelView != null && panelLp != null
                && panelView.getWidth() > 0 && panelView.getHeight() > 0) {
            panelLp.x = clampX(panelLp.x, panelView.getWidth());
            panelLp.y = clampY(panelLp.y, panelView.getHeight());
            try {
                wm.updateViewLayout(panelView, panelLp);
            } catch (Throwable ignored) {
            }
        }
    }

    // ---------------------------------------------------------------- 面板

    private void togglePanel() {
        if (panelAdded) {
            hidePanel();
        } else {
            showPanel();
        }
    }

    private void showPanel() {
        if (panelAdded) {
            return;
        }
        panelView = LayoutInflater.from(this).inflate(R.layout.panel, null);
        // 宽度必须给定值：用 WRAP_CONTENT 时窗口测量拿不到父容器约束，
        // 会被内容挤成一条窄缝，面板文字全部换行堆叠（v2.0-beta 的问题）。
        int panelW = Math.min(dp(PANEL_W_DP), (int) (screenW * 0.72f));
        panelLp = baseParams(panelW, WindowManager.LayoutParams.WRAP_CONTENT);
        panelLp.x = clampX(ballLp.x - panelW / 2, panelW);
        panelLp.y = clampY(ballLp.y - dp(PANEL_H_DP), dp(PANEL_H_DP));
        bindPanel();
        View dragArea = panelView.findViewById(R.id.panel_drag);
        if (dragArea != null) {
            dragArea.setOnTouchListener(new DragListener(panelView, panelLp, false));
        }
        addSafely(panelView, panelLp);
        panelAdded = true;
        if (running) {
            handler.removeCallbacks(rateTask);
            handler.postDelayed(rateTask, RATE_REFRESH_MS);
        }

        panelView.post(new Runnable() {
            @Override
            public void run() {
                fitAndPlacePanel(0);
            }
        });
    }

    /**
     * 面板落到屏幕内的唯一入口：先按屏幕可用高度收缩滚动区，再用实测宽高定位。
     * attempt 用于测量/收缩后重新排布，最多 3 轮，避免死循环。
     */
    private void fitAndPlacePanel(final int attempt) {
        if (!panelAdded || panelView == null || panelLp == null) {
            return;
        }
        final int pw = panelView.getWidth();
        int ph = panelView.getHeight();
        if (pw <= 0 || ph <= 0) {
            if (attempt < 3) {
                panelView.post(new Runnable() {
                    @Override
                    public void run() {
                        fitAndPlacePanel(attempt + 1);
                    }
                });
            }
            return;
        }
        int maxH = Math.max(dp(220), (int) (screenH * 0.68f));
        if (ph > maxH && attempt < 3) {
            View sv = panelView.findViewById(R.id.panel_scroll);
            if (sv != null) {
                int svH = sv.getHeight();
                if (svH > dp(90)) {
                    int newH = Math.max(dp(110), svH - (ph - maxH));
                    if (newH < svH) {
                        ViewGroup.LayoutParams slp = sv.getLayoutParams();
                        slp.height = newH;
                        sv.setLayoutParams(slp);
                        panelView.post(new Runnable() {
                            @Override
                            public void run() {
                                fitAndPlacePanel(attempt + 1);
                            }
                        });
                        return;
                    }
                }
            }
        }
        int x = ballLp.x + dp(BALL_DP) / 2 - pw / 2;
        int y = ballLp.y - ph - dp(10);
        if (y < dp(6)) {
            y = ballLp.y + dp(BALL_DP) + dp(10);
        }
        panelLp.x = clampX(x, pw);
        panelLp.y = clampY(y, ph);
        try {
            wm.updateViewLayout(panelView, panelLp);
        } catch (Throwable ignored) {
        }
    }

    private void hidePanel() {
        if (!panelAdded) {
            return;
        }
        removeSafely(panelView);
        panelView = null;
        panelAdded = false;
        tvCount = null;
        tvInterval = null;
        tvLimit = null;
        tvPace = null;
        tvLive = null;
        tvMeasure = null;
        tvDrop = null;
        btnToggle = null;
        btnCalibrate = null;
        btnModeAdaptive = null;
        btnModeStable = null;
        btnAutoUp = null;
        chartMini = null;
        btnRateToggle = null;
        rateBox = null;
        btnModeClick = null;
        btnModeRecord = null;
        clickArea = null;
        recordArea = null;
        tvRecordInfo = null;
        btnRepeatMinus = null;
        btnRepeatPlus = null;
        tvRepeat = null;
        btnSpeedMinus = null;
        btnSpeedPlus = null;
        tvSpeed = null;
        btnRerecord = null;
        handler.removeCallbacks(rateTask);
    }

    private void bindPanel() {
        tvCount = panelView.findViewById(R.id.tv_count);
        tvInterval = panelView.findViewById(R.id.tv_interval);
        tvLimit = panelView.findViewById(R.id.tv_limit);
        tvPace = panelView.findViewById(R.id.tv_pace);
        tvLive = panelView.findViewById(R.id.tv_live);
        tvMeasure = panelView.findViewById(R.id.tv_measure);
        tvDrop = panelView.findViewById(R.id.tv_drop);
        btnToggle = panelView.findViewById(R.id.btn_toggle);
        btnCalibrate = panelView.findViewById(R.id.btn_calibrate);
        btnCalibrate.setOnClickListener(v -> {
            if (calibrating) {
                finishCalibration();
            } else {
                startCalibration();
            }
        });
        updateCalibrateLabel();
        btnModeAdaptive = panelView.findViewById(R.id.btn_mode_adaptive);
        btnModeStable = panelView.findViewById(R.id.btn_mode_stable);
        btnAutoUp = panelView.findViewById(R.id.btn_auto_up);
        chartMini = panelView.findViewById(R.id.chart_mini);
        TextView btnCollapse = panelView.findViewById(R.id.btn_collapse);
        TextView btnClose = panelView.findViewById(R.id.btn_close);

        btnRateToggle = panelView.findViewById(R.id.btn_rate_toggle);
        rateBox = panelView.findViewById(R.id.rate_box);
        btnRateToggle.setOnClickListener(v -> toggleRateBox());
        applyRateBoxUi();

        btnModeClick = panelView.findViewById(R.id.btn_mode_click);
        btnModeRecord = panelView.findViewById(R.id.btn_mode_record);
        clickArea = panelView.findViewById(R.id.click_area);
        recordArea = panelView.findViewById(R.id.record_area);
        btnModeClick.setOnClickListener(v -> setMode(AppConfig.MODE_CLICK));
        btnModeRecord.setOnClickListener(v -> setMode(AppConfig.MODE_RECORD));
        tvRecordInfo = panelView.findViewById(R.id.tv_record_info);
        btnRepeatMinus = panelView.findViewById(R.id.btn_repeat_minus);
        btnRepeatPlus = panelView.findViewById(R.id.btn_repeat_plus);
        tvRepeat = panelView.findViewById(R.id.tv_repeat);
        btnSpeedMinus = panelView.findViewById(R.id.btn_speed_minus);
        btnSpeedPlus = panelView.findViewById(R.id.btn_speed_plus);
        tvSpeed = panelView.findViewById(R.id.tv_speed);
        btnRerecord = panelView.findViewById(R.id.btn_rerecord);
        btnRepeatMinus.setOnClickListener(v -> changeRepeat(-1));
        btnRepeatPlus.setOnClickListener(v -> changeRepeat(1));
        btnSpeedMinus.setOnClickListener(v -> {
            if (!speedRepeatFired) {
                changeSpeed(-1);
            }
        });
        btnSpeedPlus.setOnClickListener(v -> {
            if (!speedRepeatFired) {
                changeSpeed(1);
            }
        });
        btnSpeedMinus.setOnTouchListener(speedHoldTouch(-1));
        btnSpeedPlus.setOnTouchListener(speedHoldTouch(1));
        tvSpeed.setOnClickListener(v -> showSpeedDialog());
        btnRerecord.setOnClickListener(v -> onRerecordPressed());
        script = AppConfig.getRecordScript(this);
        repeat = AppConfig.getRecordRepeat(this);
        speed = AppConfig.getRecordSpeed(this);
        mode = AppConfig.getRunMode(this);
        applyRunModeUi();

        chartMini.setTrace(trace);
        chartMini.setCompact(true);
        chartMini.setActive(running);

        tvInterval.setText(ClickLogic.formatInterval(interval));
        tvLimit.setText(ClickLogic.formatLimit(limit));
        applyModeStyle();
        updatePaceLabel();
        updateLiveLabel();
        updateCountLabel();
        applyToggleStyle();
        updateDropLabel();

        btnModeAdaptive.setOnClickListener(v -> setStableMode(false));
        btnModeStable.setOnClickListener(v -> setStableMode(true));
        btnAutoUp.setOnClickListener(v -> toggleAutoRaise());
        panelView.findViewById(R.id.btn_interval_minus)
                .setOnClickListener(v -> changeInterval(-1));
        panelView.findViewById(R.id.btn_interval_plus)
                .setOnClickListener(v -> changeInterval(1));
        panelView.findViewById(R.id.btn_limit_minus)
                .setOnClickListener(v -> changeLimit(-1));
        panelView.findViewById(R.id.btn_limit_plus)
                .setOnClickListener(v -> changeLimit(1));
        btnToggle.setOnClickListener(v -> onTogglePressed());
        btnCollapse.setOnClickListener(v -> hidePanel());
        btnClose.setOnClickListener(v -> {
            EventLog.add("面板", "关闭悬浮窗服务");
            shutdownSelf();
        });
    }

    /** 主界面测出下限后回写：运行中先暂存，停止后自动应用，不再静默丢弃。 */
    public void onFloorMeasured(int floor) {
        if (pacing == null) {
            return;
        }
        if (running) {
            pendingFloor = floor;
            toast("测试结果 " + floor + " ms 已保存，停止连点后生效");
            EventLog.add("测试回写", "运行中，暂存 " + floor + " ms，停止后生效");
            return;
        }
        applyFloorNow(floor);
    }

    private void applyFloorNow(int floor) {
        int before = pacing.floor();
        pacing.setFloor(floor);
        if (before != floor) {
            EventLog.addFloor("应用测试值", before, floor, 0, 0);
        }
        applyModeStyle();
        updatePaceLabel();
        updateLiveLabel();
        updateDropLabel();
        toast("已应用测试下限 " + floor + " ms");
    }

    private void setStableMode(boolean on) {
        if (pacing == null || pacing.isStableMode() == on) {
            return;
        }
        int before = pacing.floor();
        boolean wasProbing = pacing.isProbing();
        pacing.setStableMode(on);
        AppConfig.setStableMode(this, on);
        if (pacing.floor() != before) {
            AppConfig.setDeviceFloor(this, pacing.floor());
            EventLog.addFloor("探底回滚", before, pacing.floor(), pacing.lastRtt(), 0);
        }
        EventLog.add("模式切换", on ? "稳定运行（锁定 " + pacing.effectiveInterval() + " ms）" : "自适应探底");
        applyModeStyle();
        updatePaceLabel();
        if (running) {
            // 立即按新模式的节拍重排下一拍
            handler.removeCallbacks(fireTask);
            handler.postDelayed(fireTask, pacing.effectiveInterval());
        }
        if (on) {
            toast(wasProbing ? "稳定运行：探底已回滚并锁定 " + pacing.effectiveInterval() + " ms"
                    : "稳定运行：锁定 " + pacing.effectiveInterval() + " ms，不再探底");
        } else {
            toast("已切回自适应，恢复探底");
        }
    }

    private void toggleAutoRaise() {
        boolean on = !pacing.isAutoRaiseInStable();
        pacing.setAutoRaiseInStable(on);
        AppConfig.setAutoRaiseInStable(this, on);
        EventLog.add("模式切换", "稳定模式过载自动上调：" + (on ? "开" : "关"));
        applyModeStyle();
        toast(on ? "稳定模式下过载会按开销上调下限" : "稳定模式下过载只记掉拍，不改下限");
    }

    private void applyModeStyle() {
        if (btnModeAdaptive == null || btnModeStable == null || pacing == null) {
            return;
        }
        boolean stable = pacing.isStableMode();
        if (stable) {
            btnModeStable.setText("稳定 · 锁 " + pacing.effectiveInterval() + "ms");
            btnModeStable.setBackgroundResource(R.drawable.bg_seg_on);
            btnModeStable.setTextColor(COL_OK);
            btnModeAdaptive.setBackgroundResource(R.drawable.bg_seg_off);
            btnModeAdaptive.setTextColor(COL_DIM);
        } else {
            btnModeAdaptive.setText("自适应");
            btnModeAdaptive.setBackgroundResource(R.drawable.bg_seg_on);
            btnModeAdaptive.setTextColor(COL_OK);
            btnModeStable.setText("稳定");
            btnModeStable.setBackgroundResource(R.drawable.bg_seg_off);
            btnModeStable.setTextColor(COL_DIM);
        }
        if (btnAutoUp != null) {
            boolean ar = pacing.isAutoRaiseInStable();
            btnAutoUp.setText(ar ? "稳定过载自动上调：开" : "稳定过载自动上调：关（掉拍不改间隔）");
            btnAutoUp.setTextColor(ar ? COL_WARN : COL_FAINT);
        }
    }

    /** 唯一主开关的样式：按当前模式 + 运行状态显示「开启」或「停止」。 */
    private void applyToggleStyle() {
        if (btnToggle == null) {
            return;
        }
        boolean active;
        String text;
        if (mode == AppConfig.MODE_RECORD) {
            active = recording || replaying;
            text = recording ? "停止录制" : (replaying ? "停止复现" : "开启");
        } else {
            active = running;
            text = running ? "停止" : "开启";
        }
        btnToggle.setText(text);
        btnToggle.setBackgroundResource(
                active ? R.drawable.bg_btn_danger : R.drawable.bg_btn_primary);
        btnToggle.setTextColor(active ? 0xFFFFD9D9 : 0xFF062018);
    }

    // ---------------------------------------------------------------- 点击循环

    /** 就地校准：与连点同一条链路，固定 5 ms 目标跑 CALIBRATE_MS。 */
    private void startCalibration() {
        if (ClickAccessibilityService.getInstance() == null) {
            toast("请先在系统设置里开启「连点器」无障碍服务");
            return;
        }
        if (calibrating) {
            return;
        }
        if (recording || replaying) {
            toast("正在录制/复现，先停下来再校准");
            return;
        }
        calibrateResumeRun = running;
        calibrating = true;
        calibrateEndAt = SystemClock.uptimeMillis() + CALIBRATE_MS;
        if (!running) {
            startClicking();
        } else {
            // 已经在跑：直接切到 5 ms 目标，从当前下限继续收敛，不重开链路
            pacing.setTarget(ClickLogic.INTERVAL_MIN);
        }
        handler.removeCallbacks(calibrateTask);
        handler.postDelayed(calibrateTask, CALIBRATE_MS + 200L);
        handler.removeCallbacks(rateTask);
        handler.postDelayed(rateTask, RATE_REFRESH_MS);
        updatePaceLabel();
        updateCalibrateLabel();
        EventLog.add("校准开始", "目标 5 ms · 时长 " + (CALIBRATE_MS / 1000) + " 秒 · 起始下限 "
                + pacing.floor() + " ms");
        toast("开始校准：就地连点 " + (CALIBRATE_MS / 1000) + " 秒");
    }

    private void finishCalibration() {
        if (!calibrating) {
            return;
        }
        calibrating = false;
        handler.removeCallbacks(calibrateTask);
        int floor = pacing.floor();
        boolean resume = calibrateResumeRun;
        calibrateResumeRun = false;
        if (!resume && running) {
            stopClicking();
        }
        pacing.setTarget(interval);
        AppConfig.setDeviceFloor(this, floor);
        updatePaceLabel();
        updateCalibrateLabel();
        EventLog.add("校准完成", "下限 " + floor + " ms · 点击 " + count + " 次 · 掉拍 "
                + pacing.dropCount());
        if (running) {
            // 继续连点时把界面刷新循环接上（刚才那一拍是它自己调进来的）
            handler.removeCallbacks(rateTask);
            handler.postDelayed(rateTask, RATE_REFRESH_MS);
        }
        toast("校准完成：当前场景 " + floor + " ms（≈ "
                + Math.round(1000f / Math.max(1, floor)) + " 次/秒）"
                + (resume ? "，继续连点" : "，已写回运行下限"));
        // 主界面靠 SharedPreferences 监听自动刷新，这里不用再广播
    }

    /** 校准时把「测 15 秒」按钮变成倒计时，避免误触。 */
    private void updateCalibrateLabel() {
        if (btnCalibrate == null) {
            return;
        }
        if (calibrating) {
            long left = Math.max(0L, calibrateEndAt - SystemClock.uptimeMillis()) / 1000L;
            btnCalibrate.setText("校准中 · 剩 " + left + " 秒");
            btnCalibrate.setTextColor(COL_WARN);
        } else {
            btnCalibrate.setText("测 15 秒（就地校准）");
            btnCalibrate.setTextColor(COL_OK);
        }
    }

    public boolean isCalibratingForUi() {
        return calibrating;
    }

    public long calibrateLeftMsForUi() {
        return calibrating ? Math.max(0L, calibrateEndAt - SystemClock.uptimeMillis()) : 0L;
    }

    private void startClicking() {
        if (running) {
            return;
        }
        if (replaying) {
            toast("正在复现，先停止复现再连点");
            return;
        }
        if (recording) {
            toast("正在录制，先完成录制");
            return;
        }
        if (ClickAccessibilityService.getInstance() == null) {
            toast("请先在系统设置里开启「连点器」无障碍服务");
            return;
        }
        if (pendingFloor > 0) {
            int f = pendingFloor;
            pendingFloor = -1;
            applyFloorNow(f);
        }
        running = true;
        awaitingGesture = false;
        pendingFire = false;
        fireDeadline = 0L;
        gestureSeq++;
        count = 0;
        lastUiUpdate = 0;
        applyCrosshairVisibility();
        // 校准用最小目标间隔：跑同一套引擎，只是把"目标"设成能榨出的最快节奏
        pacing.setTarget(calibrating ? ClickLogic.INTERVAL_MIN : interval);
        pacing.setStableMode(AppConfig.getStableMode(this));
        pacing.setAutoRaiseInStable(AppConfig.getAutoRaiseInStable(this));
        pacing.startRun(SystemClock.uptimeMillis());
        // 一开始就把当前下限落盘：首页显示的就是引擎此刻真正在用的值，不存在第二个"测试值"
        AppConfig.setDeviceFloor(this, pacing.floor());
        rateMeter.reset();
        trace.reset();
        lastCps = 0;
        EventLog.add("开始连点", "间隔 " + pacing.effectiveInterval() + " ms · 下限 " + pacing.floor()
                + " ms · 模式 " + (pacing.isStableMode() ? "稳定" : "自适应"));
        handler.removeCallbacks(rateTask);
        handler.postDelayed(rateTask, RATE_REFRESH_MS);
        if (crossUnderPanel()) {
            hidePanel();
            toast("已收起面板，避免遮挡准星");
        }
        updateCountLabel();
        applyToggleStyle();
        applyModeStyle();
        updatePaceLabel();
        updateLiveLabel();
        updateDropLabel();
        if (crosshair != null) {
            crosshair.setRunning(true);
        }
        updateCrossFlags();
        if (pacing.isStableMode()) {
            toast("稳定运行中：按 " + pacing.effectiveInterval() + " ms 恒定点击");
        } else if (pacing.isClamped()) {
            toast("本机稳定下限 " + pacing.floor() + " ms，已按该间隔稳定运行");
        }

        handler.removeCallbacks(fireTask);
        handler.postDelayed(fireTask, pacing.effectiveInterval());
    }

    private void stopClicking() {
        if (!running) {
            return;
        }
        running = false;
        awaitingGesture = false;
        pendingFire = false;
        fireDeadline = 0L;
        gestureSeq++;
        if (calibrating) {
            calibrating = false;
            handler.removeCallbacks(calibrateTask);
            updateCalibrateLabel();
        }
        handler.removeCallbacks(fireTask);
        handler.removeCallbacks(watchdogTask);
        handler.removeCallbacks(rateTask);
        applyToggleStyle();
        updateLiveLabel();
        updateCountLabel();
        updatePaceLabel();
        updateDropLabel();
        if (chartMini != null) {
            chartMini.setActive(false);
            chartMini.invalidate();
        }
        EventLog.add("停止连点", "本次点击 " + count + " 次 · 掉拍 " + pacing.dropCount());
        if (crosshair != null) {
            crosshair.setRunning(false);
        }
        updateCrossFlags();
        if (pendingFloor > 0) {
            int f = pendingFloor;
            pendingFloor = -1;
            applyFloorNow(f);
        }
    }

    private void dispatchOne() {
        ClickAccessibilityService service = ClickAccessibilityService.getInstance();
        if (service == null) {
            stopClicking();
            toast("无障碍服务已断开，请重新开启");
            return;
        }
        int size = dp(CROSS_DP);
        long now = SystemClock.uptimeMillis();
        if (calibrating && now >= calibrateEndAt) {
            finishCalibration();
            return;
        }
        tickProbe(now);
        // 先按计划时刻算发拍滞后，再清掉计划时刻
        long fireLag = fireDeadline > 0 ? Math.max(0L, now - fireDeadline) : 0L;
        pacing.noteFireLag(fireLag);
        fireDeadline = 0L;
        final int token = ++gestureSeq;
        gestureToken = token;
        pendingFire = false;
        awaitingGesture = true;
        gestureStartAt = SystemClock.uptimeMillis();
        int effective = pacing.beginGesture(gestureStartAt);
        // 按下时长按实际生效的周期算（不是用户目标值），并告知引擎以便扣掉按下耗时
        int tapMs = (int) Math.min(ClickLogic.tapDurationMs(effective), Math.max(1L, effective - 1L));
        lastTapMs = tapMs;
        pacing.setLastTapMs(tapMs);
        rateMeter.push(gestureStartAt);
        if (panelAdded && chartMini != null) {
            // 参考线 = 当前生效的点击间隔（曲线画的是实际点击间隔）
            chartMini.setThresholdMs(effective);
        }

        boolean accepted = service.clickAt(
                crossLp.x + size / 2f,
                crossLp.y + size / 2f,
                tapMs,
                gestureDone);
        if (!accepted) {
            awaitingGesture = false;
            stopClicking();
            toast("系统拒绝了点击注入，已停止");
            return;
        }

        handler.removeCallbacks(fireTask);
        long after = SystemClock.uptimeMillis();
        fireDeadline = gestureStartAt + effective;
        long delay = Math.max(0L, fireDeadline - after);
        handler.postDelayed(fireTask, delay);

        handler.removeCallbacks(watchdogTask);
        watchdogToken = token;
        handler.postDelayed(watchdogTask, tapMs + effective + CALLBACK_TIMEOUT_MS);
    }

    private void tickProbe(long now) {
        int before = pacing.floor();
        if (pacing.maybeProbe(now)) {
            AppConfig.setDeviceFloor(this, pacing.floor());
            EventLog.add("探底下调", "下限 " + before + " → " + pacing.floor()
                    + " ms（确认窗口 " + pacing.confirmWindowMs() + " ms）");
            updatePaceLabel();
            applyModeStyle();
        }
    }

    private void onGestureFinished(int token) {
        if (!running || token != gestureSeq || !awaitingGesture) {
            return;
        }
        awaitingGesture = false;
        long now = SystemClock.uptimeMillis();
        int floorBefore = pacing.floor();
        boolean wasProbing = pacing.isProbing();
        boolean overrun = pacing.isOverrun();
        int tap = lastTapMs;
        boolean floorChanged = pacing.endGesture(now);
        long rtt = pacing.lastRtt();
        trace.push((int) Math.max(0L, rtt - tap), tap, overrun, gestureStartAt);
        if (floorChanged) {
            int after = pacing.floor();
            AppConfig.setDeviceFloor(this, after);
            String type = wasProbing ? "探底失败" : (pacing.isStableMode() ? "过载上调(稳定)" : "过载上调");
            EventLog.addFloor(type, floorBefore, after, rtt, tap);
            updatePaceLabel();
            applyModeStyle();
        } else if (overrun) {
            if (now - lastDropLogAt >= 1_000L) {
                lastDropLogAt = now;
                long lag = pacing.lastFireLag();
                String kind = pacing.isFiringLate() ? "发拍迟 " + lag + " ms" : "回调迟";
                EventLog.add("掉拍", kind + " · rtt " + rtt + " ms · 按下 " + tap
                        + " ms · 开销 " + Math.max(0L, rtt - tap) + " ms · 下限保持 "
                        + pacing.floor() + " ms");
            }
            if (pacing.isStableMode() && dropAutoStop
                    && pacing.recentDrops(now, DROP_WINDOW_MS) >= DROP_LIMIT) {
                EventLog.add("自动停止", "5 秒内掉拍 " + pacing.recentDrops(now, DROP_WINDOW_MS)
                        + " 次，当前间隔撑不住");
                stopClicking();
                toast("频繁掉拍：当前间隔撑不住，已自动停止");
                return;
            }
        }
        tickProbe(now);
        count++;
        if (now - lastUiUpdate >= UI_THROTTLE_MS) {
            lastUiUpdate = now;
            updateCountLabel();
            updateLiveLabel();
            updateDropLabel();
        }

        if (ClickLogic.shouldStop(count, limit)) {
            stopClicking();
            toast("已完成 " + count + " 次点击");
            return;
        }
        if (pendingFire) {
            pendingFire = false;
            // 不再背靠背立即补发：顺延到下一个整拍时间点
            int eff = pacing.effectiveInterval();
            long phase = (now - gestureStartAt) % eff;
            long delay = eff - phase;
            if (delay <= 0) {
                delay = eff;
            }
            handler.removeCallbacks(fireTask);
            fireDeadline = now + delay;
            handler.postDelayed(fireTask, delay);
        }
    }

    private void updateDropLabel() {
        if (tvDrop == null || pacing == null) {
            return;
        }
        int d = pacing.dropCount();
        tvDrop.setText("掉拍 " + d);
        tvDrop.setTextColor(d > 0 ? COL_WARN : COL_FAINT);
    }

    /** 面板实时读数：大字频率 + 实测周期。 */
    private void updateLiveLabel() {
        if (tvLive == null || pacing == null) {
            return;
        }
        double cps = rateMeter.cps();
        if (cps > 0) {
            lastCps = cps;
        }
        if (running) {
            if (cps > 0) {
                tvLive.setText(oneDecimal(cps));
                tvLive.setTextColor(COL_OK);
                if (tvMeasure != null) {
                    tvMeasure.setText("实测 " + rateMeter.periodMs() + " ms");
                    tvMeasure.setTextColor(COL_DIM);
                }
            } else {
                tvLive.setText("…");
                tvLive.setTextColor(COL_DIM);
                if (tvMeasure != null) {
                    tvMeasure.setText("采样中");
                }
            }
        } else if (lastCps > 0) {
            tvLive.setText(oneDecimal(lastCps));
            tvLive.setTextColor(COL_DIM);
            if (tvMeasure != null) {
                tvMeasure.setText("上次 · 约 " + Math.round(1000.0 / lastCps) + " ms");
                tvMeasure.setTextColor(COL_FAINT);
            }
        } else {
            tvLive.setText("—");
            tvLive.setTextColor(COL_FAINT);
            if (tvMeasure != null) {
                tvMeasure.setText("实测 — ms");
            }
        }
    }

    private static String oneDecimal(double v) {
        long scaled = Math.round(v * 10);
        return (scaled / 10) + "." + Math.abs(scaled % 10);
    }

    private void updatePaceLabel() {
        if (tvPace == null || pacing == null) {
            return;
        }
        int eff = pacing.effectiveInterval();
        int floor = pacing.floor();
        String mode;
        if (pacing.isStableMode()) {
            mode = "稳定 · 锁 " + eff + " ms 不探底";
        } else if (pacing.isProbing()) {
            mode = "探底中";
        } else {
            mode = waitText(pacing.nextProbeWaitMs()) + "后探底";
        }
        if (pacing.isClamped()) {
            tvPace.setText("下限 " + floor + " ms · 已按 " + eff + " ms 运行 · " + mode);
            tvPace.setTextColor(COL_OK);
        } else {
            tvPace.setText("下限 " + floor + " ms · 目标 " + interval + " ms · " + mode);
            tvPace.setTextColor(COL_DIM);
        }
        if (chartMini != null) {
            chartMini.setThresholdMs(eff);
        }
    }

    private static String waitText(long wait) {
        if (wait % 1000 == 0) {
            return (wait / 1000) + "s";
        }
        return oneDecimal(wait / 1000.0) + "s";
    }

    private void changeInterval(int dir) {
        if (pacing == null) {
            return;
        }
        interval = ClickLogic.stepInterval(interval, dir);
        AppConfig.setInterval(this, interval);
        pacing.setTarget(interval);
        if (tvInterval != null) {
            tvInterval.setText(ClickLogic.formatInterval(interval));
        }
        applyModeStyle();
        updatePaceLabel();
        if (running) {
            handler.removeCallbacks(fireTask);
            handler.postDelayed(fireTask, pacing.effectiveInterval());
        }
    }

    private void changeLimit(int dir) {
        limit = ClickLogic.nextLimit(limit, dir);
        AppConfig.setLimit(this, limit);
        if (tvLimit != null) {
            tvLimit.setText(ClickLogic.formatLimit(limit));
        }
        if (running && ClickLogic.shouldStop(count, limit)) {
            stopClicking();
        }
    }

    private void updateCountLabel() {
        if (tvCount != null) {
            tvCount.setText("已点击 " + count + " 次");
        }
    }

    // ---------------------------------------------------------------- 录制 / 复现

    /** 面板的复现次数：−/＋ 切档（×1 → ×2 → … → ∞）。 */
    private void changeRepeat(int dir) {
        repeat = ClickLogic.stepRepeat(AppConfig.getRecordRepeat(this), dir);
        AppConfig.setRecordRepeat(this, repeat);
        updateRecordLabels();
        toast("复现次数：" + ClickLogic.formatRepeat(repeat));
    }

    /** 面板的复现倍率：−/＋ 每次 0.05×（0.50×～5.00×）；要 1.12× 这种细调点倍率数值直接输。 */
    private void changeSpeed(int dir) {
        applySpeed(ClickLogic.stepSpeed(AppConfig.getRecordSpeed(this), dir), true);
    }

    /** 写入倍率：钳到 0.50×～5.00×，存配置并刷新标签。 */
    private void applySpeed(int sp, boolean showToast) {
        speed = ClickLogic.clampSpeed(sp);
        AppConfig.setRecordSpeed(this, speed);
        updateRecordLabels();
        if (showToast) {
            toast("复现倍率：" + ClickLogic.formatSpeed(speed));
        }
    }

    private final Runnable speedRepeatTask = new Runnable() {
        @Override
        public void run() {
            speedRepeatFired = true;
            applySpeed(AppConfig.getRecordSpeed(FloatingPanelService.this)
                    + speedRepeatDir * ClickLogic.SPEED_STEP, false);
            handler.postDelayed(this, SPEED_REPEAT_INTERVAL_MS);
        }
    };

    /** −/＋ 按住连发（返回 false 让按钮自己继续派发点击：短按 = 普通点击走一步）。 */
    private View.OnTouchListener speedHoldTouch(int dir) {
        return (v, e) -> {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                speedRepeatFired = false;
                speedRepeatDir = dir;
                handler.removeCallbacks(speedRepeatTask);
                handler.postDelayed(speedRepeatTask, SPEED_REPEAT_DELAY_MS);
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                handler.removeCallbacks(speedRepeatTask);
            }
            return false;
        };
    }

    /** 点倍率数值：弹窗精确输入（如 1.12），范围 0.50×～5.00×。 */
    private void showSpeedDialog() {
        final EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        et.setHint("0.50 ~ 5.00，如 1.12");
        et.setText(String.format(Locale.US, "%.2f", AppConfig.getRecordSpeed(this) / 100.0));
        et.setSelectAllOnFocus(true);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        FrameLayout box = new FrameLayout(this);
        box.setPadding(pad, pad / 2, pad, 0);
        box.addView(et);
        try {
            AlertDialog dlg = new AlertDialog.Builder(this)
                    .setTitle("复现倍率（0.50×～5.00×）")
                    .setView(box)
                    .setPositiveButton("确定", (d, w) -> {
                        int sp = ClickLogic.parseSpeed(et.getText().toString());
                        if (sp <= 0) {
                            toast("倍率填 0.50～5.00 之间的数，如 1.12");
                            return;
                        }
                        applySpeed(sp, true);
                    })
                    .setNegativeButton("取消", null)
                    .create();
            if (dlg.getWindow() != null) {
                dlg.getWindow().setType(Build.VERSION.SDK_INT >= 26
                        ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                        : WindowManager.LayoutParams.TYPE_PHONE);
            }
            dlg.show();
        } catch (Throwable t) {
            toast("打不开倍率输入框");
        }
    }

    // ---- 模式 / 主开关 / 频率折叠

    private void setMode(int newMode) {
        if (newMode == mode) {
            return;
        }
        if (recording || replaying) {
            toast("正在录制/复现，先停止再切换模式");
            return;
        }
        if (running) {
            toast("正在连点，先停止再切换模式");
            return;
        }
        mode = newMode == AppConfig.MODE_RECORD ? AppConfig.MODE_RECORD : AppConfig.MODE_CLICK;
        AppConfig.setRunMode(this, mode);
        applyRunModeUi();
        toast(mode == AppConfig.MODE_RECORD ? "已切到录制模式" : "已切到连点模式");
    }

    /** 按模式显示/隐藏各自的控件，并刷新主开关与录制信息。 */
    private void applyRunModeUi() {
        boolean rec = mode == AppConfig.MODE_RECORD;
        if (btnModeClick != null && btnModeRecord != null) {
            btnModeClick.setBackgroundResource(rec ? R.drawable.bg_seg_off : R.drawable.bg_seg_on);
            btnModeClick.setTextColor(rec ? COL_DIM : COL_OK);
            btnModeRecord.setBackgroundResource(rec ? R.drawable.bg_seg_on : R.drawable.bg_seg_off);
            btnModeRecord.setTextColor(rec ? COL_OK : COL_DIM);
        }
        if (clickArea != null) {
            clickArea.setVisibility(rec ? View.GONE : View.VISIBLE);
        }
        if (recordArea != null) {
            recordArea.setVisibility(rec ? View.VISIBLE : View.GONE);
        }
        applyCrosshairVisibility();
        updateRecordLabels();
        applyToggleStyle();
    }

    /** 展开/收起「频率」大块（大数字 + 实测 + 下限/掉拍 + 曲线）。状态存本机，默认收起。 */
    private void toggleRateBox() {
        AppConfig.setRateCollapsed(this, !AppConfig.isRateCollapsed(this));
        applyRateBoxUi();
        if (panelAdded && panelView != null) {
            panelView.post(new Runnable() {
                @Override
                public void run() {
                    fitAndPlacePanel(1);
                }
            });
        }
    }

    private void applyRateBoxUi() {
        boolean collapsed = AppConfig.isRateCollapsed(this);
        if (rateBox != null) {
            rateBox.setVisibility(collapsed ? View.GONE : View.VISIBLE);
        }
        if (btnRateToggle != null) {
            btnRateToggle.setText(collapsed ? "频率 ▸" : "频率 ▾");
        }
    }

    /** 唯一主开关：连点模式下开/停连点；录制模式下无脚本开录、有脚本开复现，运行中为停止。 */
    private void onTogglePressed() {
        if (mode == AppConfig.MODE_CLICK) {
            if (running) {
                stopClicking();
            } else {
                startClicking();
            }
            return;
        }
        if (recording) {
            // 与顶部「完成并复现」保持一致：录到了就保存并立刻开始复现
            if (finishRecording(true)) {
                startReplay();
            }
        } else if (replaying) {
            finishReplay("已停止复现", false);
        } else {
            startRecordModeAction();
        }
    }

    /** 录制模式「开启」：有已录脚本就复现，没有就录一段。 */
    private void startRecordModeAction() {
        script = AppConfig.getRecordScript(this);
        if (script != null && script.count() > 0) {
            startReplay();
        } else {
            startRecording();
        }
    }

    /** 「重新录制」：停止进行中的复现，开始录新的一段（取消则保留旧脚本）。 */
    private void startNewRecordAction() {
        if (recording) {
            return;
        }
        if (replaying) {
            finishReplay("已停止复现", false);
        }
        startRecording();
    }

    private void onRerecordPressed() {
        startNewRecordAction();
    }

    private void updateRecordLabels() {
        int cfgRepeat = AppConfig.getRecordRepeat(this);
        int cfgSpeed = AppConfig.getRecordSpeed(this);
        if (tvRepeat != null) {
            tvRepeat.setText(ClickLogic.formatRepeat(cfgRepeat));
        }
        if (tvSpeed != null) {
            tvSpeed.setText(ClickLogic.formatSpeed(cfgSpeed));
        }
        boolean has = script != null && script.count() > 0;
        if (tvRecordInfo != null) {
            String info;
            if (recording) {
                info = "录制中 · 已录 " + recorded.size() + " 步";
            } else if (replaying && replayScript != null) {
                int total = replayScript.count();
                info = "复现中 " + (replayLoop + 1)
                        + (cfgRepeat > 0 ? "/" + cfgRepeat : "/∞")
                        + " 轮 · 第 " + Math.min(replayIndex + 1, total) + "/" + total + " 步 · "
                        + replayStepLabelForUi() + " · " + ClickLogic.formatSpeed(replaySpeed);
            } else if (has) {
                info = "已录 " + script.summary() + " · "
                        + ClickLogic.formatRepeat(cfgRepeat) + " · "
                        + ClickLogic.formatSpeed(cfgSpeed)
                        + "\n开启 = 按此复现；要重录点「● 重新录制」";
            } else {
                info = "还没有录制\n点下方「开启」录一段（单指点击 / 长按 / 滑动）";
            }
            tvRecordInfo.setText(info);
        }
        if (btnRerecord != null) {
            btnRerecord.setVisibility(has && !recording && !replaying ? View.VISIBLE : View.GONE);
        }
    }

    private void updateBallForState() {
        if (ballLabel == null) {
            return;
        }
        if (replaying) {
            ballLabel.setText("停");
            ballLabel.setTextColor(0xFFFF5C5C);
        } else if (recording) {
            ballLabel.setText("录");
            ballLabel.setTextColor(COL_WARN);
        } else {
            ballLabel.setText("连");
            ballLabel.setTextColor(COL_OK);
        }
    }

    // ---- 录制：全屏透明触摸板接住单指手势 → 抬手立刻录一步 → 立即把同一手势原样补发给下面应用
    //      （按下交给系统后马上恢复触摸板，不等整条手势播完），录制时就能看到应用的真实响应。

    private void startRecording() {
        if (recording) {
            return;
        }
        if (ClickAccessibilityService.getInstance() == null) {
            toast("请先在系统设置里开启「连点器」无障碍服务");
            return;
        }
        if (replaying) {
            toast("正在复现，先停止复现再录制");
            return;
        }
        if (running) {
            stopClicking();
        }
        reopenPanelAfterRecord = panelAdded;
        if (panelAdded) {
            hidePanel();
        }
        recorded.clear();
        recordSession.reset();
        passEngine.reset();
        passToken++;
        recording = true;
        script = AppConfig.getRecordScript(this);
        repeat = AppConfig.getRecordRepeat(this);
        speed = AppConfig.getRecordSpeed(this);
        if (!addRecordOverlay()) {
            recording = false;
            passEngine.reset();
            boolean reopen = reopenPanelAfterRecord;
            reopenPanelAfterRecord = false;
            if (reopen) {
                showPanel();
            }
            return;
        }
        if (ballView != null) {
            // 录制时整屏是触摸板，球压在板下面也点不到：先收起，结束录制再放回来
            ballView.setVisibility(View.GONE);
        }
        applyCrosshairVisibility();
        updateCrossFlags();
        updateBallForState();
        updateRecordLabels();
        applyToggleStyle();
        EventLog.add("录制开始", "全屏触摸板 · 单击/长按/滑动，抬手立即原样补发；看应用响应接着操作下一步");
        toast("开始录制：正常操作屏幕（抬手后约 0.1 秒原样补发给你正在用的应用）；点顶部「完成并复现」结束");
    }

    /** 铺全屏录制触摸板 + 顶部状态条（状态条自己吃掉触摸，不会录进去）。 */
    private boolean addRecordOverlay() {
        final FrameLayout root = new FrameLayout(this);

        recordSurface = new RecordTouchView(this);
        recordSurface.setHistory(recorded);
        recordSurface.setListener(new RecordTouchView.Listener() {
            @Override
            public void onDown(float x, float y, long t) {
                if (!recording || passEngine.isLocked()) {
                    // 补发窗口里触摸板已设成不可触摸；万一回灌进来直接丢弃，绝不录成新步骤
                    return;
                }
                if (!recordSession.down(x, y, t)) {
                    // 上一条手势没收到 UP（极少见）：丢掉它重新开始，避免录制卡死
                    recordSession.cancel();
                    recordSession.down(x, y, t);
                }
                applyPassOp(passEngine.onFingerDown());
            }

            @Override
            public void onMove(float x, float y, long t) {
                if (!recording || passEngine.isLocked()) {
                    return;
                }
                recordSession.move(x, y, t);
            }

            @Override
            public void onUp(float x, float y, long t) {
                if (!recording || passEngine.isLocked()) {
                    return;
                }
                RecordedGesture g = recordSession.up(x, y, t);
                applyPassOp(passEngine.onFingerUp());
                onRecordedGesture(g);
            }

            @Override
            public void onCancel() {
                recordSession.cancel();
                if (recordSurface != null) {
                    recordSurface.invalidate();
                }
                if (recording) {
                    applyPassOp(passEngine.onFingerUp());
                }
            }
        });
        root.addView(recordSurface, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundResource(R.drawable.bg_panel);
        bar.setPadding(dp(14), dp(8), dp(8), dp(8));
        bar.setClickable(true);

        recordBarText = new TextView(this);
        recordBarText.setTextColor(COL_OK);
        recordBarText.setTextSize(12);
        recordBarText.setTypeface(Typeface.DEFAULT_BOLD);
        recordBarText.setSingleLine(true);
        recordBarText.setEllipsize(TextUtils.TruncateAt.END);
        recordBarText.setText("● 录制中 · 0 步");
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.rightMargin = dp(10);
        bar.addView(recordBarText, tlp);

        TextView btnCancel = new TextView(this);
        btnCancel.setText("取消");
        btnCancel.setTextSize(12);
        btnCancel.setTextColor(COL_DIM);
        btnCancel.setGravity(Gravity.CENTER);
        btnCancel.setBackgroundResource(R.drawable.bg_step);
        btnCancel.setPadding(dp(12), dp(7), dp(12), dp(7));
        btnCancel.setOnClickListener(v -> finishRecording(false));
        bar.addView(btnCancel);

        TextView btnDone = new TextView(this);
        btnDone.setText("完成并复现");
        btnDone.setTextSize(12);
        btnDone.setTextColor(0xFF062018);
        btnDone.setTypeface(Typeface.DEFAULT_BOLD);
        btnDone.setGravity(Gravity.CENTER);
        btnDone.setBackgroundResource(R.drawable.bg_btn_primary);
        btnDone.setPadding(dp(14), dp(7), dp(14), dp(7));
        btnDone.setOnClickListener(v -> {
            if (finishRecording(true)) {
                startReplay();
            }
        });
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.leftMargin = dp(6);
        bar.addView(btnDone, dlp);

        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.gravity = Gravity.TOP;
        blp.leftMargin = dp(10);
        blp.rightMargin = dp(10);
        blp.topMargin = statusBarHeight() + dp(8);
        root.addView(bar, blp);

        recordView = root;
        recordLp = baseParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT);
        // 触摸板必须真的从屏幕 (0,0) 铺到整屏：录下的 getX()/getY() 才能直接当屏幕坐标回放。
        if (Build.VERSION.SDK_INT >= 28) {
            recordLp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        if (Build.VERSION.SDK_INT >= 30) {
            recordLp.setFitInsetsTypes(0);
        }
        try {
            wm.addView(root, recordLp);
            return true;
        } catch (Throwable t) {
            recordView = null;
            recordLp = null;
            recordSurface = null;
            recordBarText = null;
            toast("录制触摸板添加失败，请检查悬浮窗权限");
            return false;
        }
    }

    /** 手指抬起：记下一步，并把同一手势原样补发给下面应用（录什么就替你真的操作什么，录制时就能看到交互结果）。 */
    private void onRecordedGesture(RecordedGesture g) {
        if (recordSurface != null) {
            recordSurface.invalidate();
        }
        if (!recording || g == null) {
            return;
        }
        recorded.add(g);
        updateRecordLabels();
        if (ClickAccessibilityService.getInstance() != null) {
            applyPassOp(passEngine.onGestureRecorded(g));
        }
        updateRecordBar();
    }

    /** 状态条：已录步数 + 刚录下的这一步是什么（点击 / 滑动 / 长按 0.8s）；补发窗口里显示「补发中…」。 */
    private void updateRecordBar() {
        if (recordBarText == null) {
            return;
        }
        String msg = "● 录制中 · " + recorded.size() + " 步";
        if (passEngine.isLocked()) {
            msg += " · 补发中…";
        } else if (!recorded.isEmpty()) {
            msg += " · " + recorded.get(recorded.size() - 1).kindLabel(touchSlop, lpDetectMinMs());
        }
        recordBarText.setText(msg);
    }

    /** 执行补发状态机给出的动作：锁 / 解锁触摸板、立刻注入队首手势。 */
    private void applyPassOp(int op) {
        if (op == PassThroughEngine.OP_NONE) {
            return;
        }
        if ((op & PassThroughEngine.OP_UNLOCK) != 0) {
            setRecordOverlayTouchable(true);
        }
        if ((op & PassThroughEngine.OP_LOCK) != 0) {
            setRecordOverlayTouchable(false);
            handler.removeCallbacks(passLockTask);
            handler.postDelayed(passLockTask, PASS_THROUGH_DELAY_MS);
        }
        if ((op & PassThroughEngine.OP_INJECT) != 0) {
            injectPassThrough();
        }
        updateRecordBar();
    }

    /** 触摸板设为可触摸 / 不可触摸：补发前要先不可触摸，注入的手势才不会又打回触摸板自己。 */
    private void setRecordOverlayTouchable(boolean touchable) {
        if (recordLp == null || recordView == null) {
            return;
        }
        if (touchable) {
            recordLp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        } else {
            recordLp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        }
        try {
            wm.updateViewLayout(recordView, recordLp);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 注入队首手势：长按 = 单点按住原时长（丢掉录制时的抖动），点击 / 滑动 = 原路径原时长（不缩放）。
     * dispatchGesture 一返回（按下已经交给系统）就起一个 PASS_THROUGH_RESTORE_MS 的短延时把触摸板恢复可触摸，
     * 不等整条手势播完 —— 已注入手势的后续移动/抬起仍归按下那一刻命中的应用窗口，用户也能马上接着点下一步。
     */
    private void injectPassThrough() {
        ClickAccessibilityService svc = ClickAccessibilityService.getInstance();
        if (svc == null) {
            applyPassOp(passEngine.onDispatchFailed());
            return;
        }
        final RecordedGesture g = passEngine.takeForInject();
        if (g == null) {
            applyPassOp(passEngine.onDispatchFailed());
            return;
        }
        boolean longPress = g.isLongPress(touchSlop, lpDetectMinMs());
        float[] xs;
        float[] ys;
        if (longPress) {
            // 与复现一致：长按只保留按下位置与按住时长，丢掉录制时手指的轻微抖动
            xs = new float[]{g.xs[0]};
            ys = new float[]{g.ys[0]};
        } else {
            xs = new float[g.xs.length];
            ys = new float[g.ys.length];
            for (int i = 0; i < g.xs.length; i++) {
                xs[i] = g.xs[i];
                ys[i] = g.ys[i];
            }
        }
        final int dur = ClickLogic.passThroughDuration(g.durationMs, longPress, g.isTap());
        final int token = passToken;
        boolean ok = svc.gesturePath(xs, ys, dur, new Runnable() {
            @Override
            public void run() {
                if (!recording || token != passToken) {
                    return;
                }
                applyPassOp(passEngine.onInjectDone());
            }
        });
        if (!ok) {
            applyPassOp(passEngine.onDispatchFailed());
            return;
        }
        handler.removeCallbacks(passRestoreTask);
        handler.postDelayed(passRestoreTask, PASS_THROUGH_RESTORE_MS);
    }

    /**
     * 结束录制：save=true 保存已录部分（为空则保留旧脚本），false 丢弃。
     *
     * @return 是否保存了新脚本（用于「完成并复现」：只有真的录到了东西才自动开始复现）
     */
    private boolean finishRecording(boolean save) {
        if (!recording) {
            return false;
        }
        recording = false;
        passToken++;
        passEngine.reset();
        handler.removeCallbacks(passLockTask);
        handler.removeCallbacks(passRestoreTask);
        if (recordView != null && recordLp != null) {
            // 先让触摸板不拦触摸再摘除：即使输入系统晚一拍才确认窗口消失，注入的手势也会穿透到下面应用
            try {
                recordLp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
                wm.updateViewLayout(recordView, recordLp);
            } catch (Throwable ignored) {
            }
        }
        removeImmediately(recordView);
        recordView = null;
        recordSurface = null;
        recordBarText = null;
        recordLp = null;
        recordSession.reset();
        if (ballView != null) {
            ballView.setVisibility(View.VISIBLE);
        }
        boolean savedNew = false;
        if (save) {
            if (recorded.isEmpty()) {
                toast("没有录到任何操作，保留原有录制");
            } else {
                script = new RecordedScript(screenW, screenH, new ArrayList<>(recorded));
                repeat = AppConfig.getRecordRepeat(this);
                speed = AppConfig.getRecordSpeed(this);
                AppConfig.setRecordScript(this, script);
                savedNew = true;
                EventLog.add("录制完成", script.summary());
                toast("已录制 " + script.summary());
            }
        } else {
            EventLog.add("录制取消", "丢弃 " + recorded.size() + " 步");
            toast("已取消录制");
        }
        recorded.clear();
        updateCrossFlags();
        applyCrosshairVisibility();
        updateBallForState();
        updateRecordLabels();
        applyToggleStyle();
        boolean reopen = reopenPanelAfterRecord;
        reopenPanelAfterRecord = false;
        if (reopen && !replaying && !savedNew && !panelAdded) {
            showPanel();
        }
        return savedNew;
    }

    // ---- 复现

    private void startReplay() {
        if (replaying) {
            return;
        }
        if (recording) {
            toast("正在录制，先完成录制");
            return;
        }
        if (ClickAccessibilityService.getInstance() == null) {
            toast("请先在系统设置里开启「连点器」无障碍服务");
            return;
        }
        if (script == null || script.count() == 0) {
            toast("还没有录制操作：切到录制模式点「开启」录一段");
            return;
        }
        if (running) {
            stopClicking();
        }
        repeat = AppConfig.getRecordRepeat(this);
        speed = AppConfig.getRecordSpeed(this);
        replaying = true;
        awaitingReplay = false;
        replaySeq++;
        replayIndex = 0;
        replayLoop = 0;
        replayDispatchRetries = 0;
        replaySpeed = speed;
        replayScript = script;
        if (panelAdded) {
            hidePanel();
        }
        addReplayCursor();
        if (crosshair != null) {
            crosshair.setRunning(true);
        }
        updateCrossFlags();
        updateBallForState();
        updateRecordLabels();
        applyToggleStyle();
        int lpTh = lpThresholdMs();
        int lpJitter = lpJitterMs();
        int lpMeasured = AppConfig.getLongPressMeasuredMs(this);
        int lpMeasuredMin = AppConfig.getLongPressMeasuredMinMs(this);
        String lpWarn = longPressFlooredAt(replaySpeed)
                ? " · 长按按安全下限 " + ClickLogic.longPressSafeMin(lpFloorBaseMs())
                + " ms（长按边界 " + lpTh + " ms，最低保底 "
                + ClickLogic.LONG_PRESS_MIN_SAFE_MS + " ms）" : "";
        String measuredText = lpMeasured <= 0 ? ""
                : (lpMeasuredMin == lpMeasured ? " / 实测 " + lpMeasured
                : " / 实测 " + lpMeasuredMin + "~" + lpMeasured + "（抖动 " + lpJitter + "）");
        EventLog.add("复现开始", replayScript.summary() + " · 重复 " + ClickLogic.formatRepeat(repeat)
                + " · 倍率 " + ClickLogic.formatSpeed(replaySpeed)
                + " · 长按边界 " + lpTh + " ms（系统 " + ViewConfiguration.getLongPressTimeout()
                + measuredText + "）· 长按下限 "
                + ClickLogic.longPressSafeMin(lpFloorBaseMs()) + " ms · 等响应 " + ClickLogic.LONG_PRESS_REACT_WAIT_MS
                + " ms" + lpWarn);
        toast("开始复现：" + replayScript.summary() + " · " + ClickLogic.formatRepeat(repeat)
                + " · " + ClickLogic.formatSpeed(replaySpeed) + lpWarn);
        // 不立刻注射第一步：等浮层退场、焦点回落，否则第一步（尤其只录了一步长按时）会被自己刚摘掉的触摸板吞掉
        scheduleReplayStep(REPLAY_FIRST_DELAY_MS);
    }

    private void scheduleReplayStep(long delay) {
        handler.removeCallbacks(replayTask);
        if (delay <= 0L) {
            handler.post(replayTask);
        } else {
            handler.postDelayed(replayTask, delay);
        }
    }

    /** 发一条录制手势；完成后由 onReplayGestureDone 接着排下一条。 */
    private void dispatchReplayStep() {
        if (!replaying || replayScript == null) {
            return;
        }
        ClickAccessibilityService svc = ClickAccessibilityService.getInstance();
        if (svc == null) {
            finishReplay("无障碍服务已断开，已停止复现", false);
            return;
        }
        int n = replayScript.count();
        if (replayIndex < 0 || replayIndex >= n) {
            replayIndex = 0;
        }
        RecordedGesture g = replayScript.gestureAt(replayIndex);
        final int token = ++replaySeq;
        replayWaitToken = token;
        awaitingReplay = true;
        // 长按按设备 touch slop 判定（按住时手指的轻微抖动不算移动）
        boolean longPress = g.isLongPress(touchSlop, lpDetectMinMs());
        float[] xs;
        float[] ys;
        if (longPress) {
            // 长按按「按住不动」回放：只保留按下位置与按住时长，丢掉录制时手指的轻微抖动，避免目标应用把抖动当成滑动而取消长按
            xs = new float[]{replayScript.mapX(g.xs[0], screenW)};
            ys = new float[]{replayScript.mapY(g.ys[0], screenH)};
        } else {
            xs = replayScript.mappedXs(g, screenW);
            ys = replayScript.mappedYs(g, screenH);
        }
        // 整条时间轴按倍率同比例缩放；唯一例外是长按有「安全下限」= 长按边界 + 100 ms 余量 + 抖动幅度
        // （按比例缩到阈值附近/以下时，目标应用会把长按当点击：图片被点开、二级菜单不出来）
        final int lpTh = lpFloorBaseMs();
        final int playDurationMs = ClickLogic.replayDuration(
                g.durationMs, longPress, g.isTap(), replaySpeed, lpTh);
        replayStepWasLongPress = longPress;
        replayStepPlannedMs = playDurationMs;
        final Runnable stepDone = new Runnable() {
            @Override
            public void run() {
                onReplayGestureDone(token);
            }
        };
        boolean ok;
        if (longPress && ClickAccessibilityService.supportsAdaptiveHold()) {
            // 长按自适应：按满 playDurationMs 后，目标应用界面还没任何反应（长按没被认出来）就继续按着等，
            // 一有窗口/内容变化立刻松手，最多多等 LONG_PRESS_REACT_WAIT_MS —— 吃掉第三方应用每次的判定偏差
            ok = svc.holdAt(xs[0], ys[0], playDurationMs,
                    ClickLogic.longPressHoldMax(playDurationMs),
                    ClickAccessibilityService.uiEventSeq(), stepDone);
        } else {
            ok = svc.gesturePath(xs, ys, playDurationMs, stepDone);
        }
        if (!ok) {
            awaitingReplay = false;
            if (replayDispatchRetries < 3) {
                // 系统偶尔会瞬态拒绝（上一个手势刚结束/窗口正在切换）：稍等重试同一步，不直接终止整段复现
                replayDispatchRetries++;
                EventLog.add("复现重试", "第 " + (replayIndex + 1) + " 步被系统拒绝，重试 "
                        + replayDispatchRetries + "/3");
                scheduleReplayStep(120L);
                return;
            }
            replayDispatchRetries = 0;
            finishReplay("系统连续拒绝了手势注入，已停止复现", false);
            return;
        }
        replayDispatchRetries = 0;
        handler.removeCallbacks(replayWatchdogTask);
        handler.postDelayed(replayWatchdogTask, playDurationMs
                + (longPress ? ClickLogic.LONG_PRESS_REACT_WAIT_MS : 0L) + GESTURE_TIMEOUT_EXTRA_MS);
        if (replayCursor != null) {
            // 屏幕指示：这一步落在哪、是什么操作（点击涟漪 / 长按进度环 / 滑动轨迹），按住时长按实际注入的算
            int kind = longPress ? ReplayCursorView.KIND_LONG_PRESS
                    : (g.isTap() ? ReplayCursorView.KIND_TAP : ReplayCursorView.KIND_SWIPE);
            replayCursor.showStep(kind, ClickLogic.playKindLabel(playDurationMs, longPress, g.isTap()),
                    xs, ys, playDurationMs);
        }
        // 逐步落日志：每一轮每一步实际注入的是什么形式、按住多久、落在哪，导出日志可查
        String stepNote = longPress
                ? ClickLogic.longPressFloorNote(g.durationMs, replaySpeed, lpTh) : "";
        EventLog.add("复现步骤", "第 " + (replayLoop + 1) + (repeat > 0 ? "/" + repeat : "/∞") + " 轮"
                + " · 第 " + (replayIndex + 1) + "/" + n + " 步 · "
                + ClickLogic.replayStepLabel(g.durationMs, longPress, g.isTap(), replaySpeed, lpTh)
                + " · 按住 " + playDurationMs + " ms · (" + Math.round(xs[0]) + "," + Math.round(ys[0]) + ")"
                + (stepNote.isEmpty() ? "" : " · " + stepNote));
        updateRecordLabels();
    }

    private void onReplayGestureDone(int token) {
        if (!replaying || !awaitingReplay || token != replayWaitToken) {
            return;
        }
        awaitingReplay = false;
        handler.removeCallbacks(replayWatchdogTask);
        if (replayStepWasLongPress) {
            ClickAccessibilityService acc = ClickAccessibilityService.getInstance();
            if (acc != null && acc.lastHoldAdaptive()) {
                int stepNo = replayIndex + 1;
                EventLog.add("长按响应", "第 " + (replayLoop + 1) + " 轮 · 第 " + stepNo + " 步 · 计划按 "
                        + replayStepPlannedMs + " ms · 实际按 " + acc.lastHoldElapsedMs() + " ms · "
                        + (acc.lastHoldReacted() ? "已等到界面响应才松手" : "按到上限仍未等到界面响应（可能没生效）"));
            }
        }
        int n = replayScript.count();
        replayIndex++;
        if (replayIndex < n) {
            // 下一条按录下来的间隔排：按下时刻差 - 当前条时长；再按倍率缩放
            scheduleReplayStep(ClickLogic.scaleGap(replayScript.gapAfter(replayIndex - 1), replaySpeed));
            updateRecordLabels();
            return;
        }
        // 一轮走完：重读次数与倍率（复现中改档，下一轮生效）
        replayLoop++;
        repeat = AppConfig.getRecordRepeat(this);
        replaySpeed = AppConfig.getRecordSpeed(this);
        if (repeat > 0 && replayLoop >= repeat) {
            finishReplay("复现完成：" + repeat + " 轮 · " + n + " 步", true);
            return;
        }
        replayIndex = 0;
        scheduleReplayStep(Math.max(ClickLogic.scaleGap(REPLAY_LOOP_GAP_MS, replaySpeed),
                REPLAY_LOOP_MIN_GAP_MS));
        updateRecordLabels();
    }

    /**
     * 本机「长按边界」有效阈值（ms）：系统阈值 ViewConfiguration.getLongPressTimeout()
     * 与设置页「长按边界测算」的实测值（AppConfig.getLongPressMeasuredMs）取大者。
     */
    private int lpThresholdMs() {
        return ClickLogic.longPressThreshold(ViewConfiguration.getLongPressTimeout(),
                AppConfig.getLongPressMeasuredMs(this));
    }

    /** 实测长按反应的抖动幅度（ms）= 最慢一次 - 最快一次，截到上限。 */
    private int lpJitterMs() {
        return ClickLogic.longPressJitter(AppConfig.getLongPressMeasuredMinMs(this),
                AppConfig.getLongPressMeasuredMs(this));
    }

    /** 算安全下限用的「有效边界」= 长按边界 + 抖动余量（见 ClickLogic.longPressFloorBase）。 */
    private int lpFloorBaseMs() {
        return ClickLogic.longPressFloorBase(lpThresholdMs(), lpJitterMs());
    }

    /** 录制/判定「按住多久算长按」的边界（ms），与 lpThresholdMs 配套。 */
    private int lpDetectMinMs() {
        return ClickLogic.longPressDetectMin(lpThresholdMs());
    }

    /** 按这个倍率播，脚本里的长按有没有哪一步会撞到安全下限（按比例算低于 系统阈值 + 余量，会被抬到安全下限）。 */
    private boolean longPressFlooredAt(int speedPercent) {
        if (replayScript == null) {
            return false;
        }
        int th = lpFloorBaseMs();
        int detect = lpDetectMinMs();
        for (int i = 0; i < replayScript.count(); i++) {
            RecordedGesture g = replayScript.gestureAt(i);
            if (!g.isLongPress(touchSlop, detect)) {
                continue;
            }
            if (ClickLogic.longPressFloored(g.durationMs, speedPercent, th)) {
                return true;
            }
        }
        return false;
    }

    /** 复现指示层：全屏、不接收触摸，只在每一步落点画圆点 + 这一步是什么。 */
    private void addReplayCursor() {
        if (replayCursor != null) {
            return;
        }
        ReplayCursorView v = new ReplayCursorView(this);
        WindowManager.LayoutParams lp = baseParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        lp.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
        if (Build.VERSION.SDK_INT >= 28) {
            lp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        if (Build.VERSION.SDK_INT >= 30) {
            lp.setFitInsetsTypes(0);
        }
        lp.x = 0;
        lp.y = 0;
        try {
            wm.addView(v, lp);
            replayCursor = v;
            cursorLp = lp;
        } catch (Throwable t) {
            replayCursor = null;
            cursorLp = null;
        }
    }

    private void removeReplayCursor() {
        if (replayCursor == null) {
            return;
        }
        replayCursor.clear();
        removeSafely(replayCursor);
        replayCursor = null;
        cursorLp = null;
    }

    private void finishReplay(String message, boolean completed) {
        if (!replaying) {
            return;
        }
        replaying = false;
        awaitingReplay = false;
        replayWaitToken = -1;
        handler.removeCallbacks(replayTask);
        handler.removeCallbacks(replayWatchdogTask);
        ClickAccessibilityService acc = ClickAccessibilityService.getInstance();
        if (acc != null) {
            acc.cancelAdaptiveHold();
        }
        removeReplayCursor();
        if (crosshair != null) {
            crosshair.setRunning(false);
        }
        updateCrossFlags();
        updateBallForState();
        updateRecordLabels();
        applyToggleStyle();
        if (message != null) {
            EventLog.add(completed ? "复现完成" : "停止复现", message);
            toast(message);
        }
    }

    // ---------------------------------------------------------------- 拖动

    private final class DragListener implements View.OnTouchListener {

        private final View target;
        private final WindowManager.LayoutParams lp;
        private final boolean tapTogglesPanel;
        private float downRawX;
        private float downRawY;
        private int startX;
        private int startY;
        private boolean moved;

        DragListener(View target, WindowManager.LayoutParams lp, boolean tapTogglesPanel) {
            this.target = target;
            this.lp = lp;
            this.tapTogglesPanel = tapTogglesPanel;
        }

        @Override
        public boolean onTouch(View view, MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downRawX = event.getRawX();
                    downRawY = event.getRawY();
                    startX = lp.x;
                    startY = lp.y;
                    moved = false;
                    return true;

                case MotionEvent.ACTION_MOVE: {
                    float dx = event.getRawX() - downRawX;
                    float dy = event.getRawY() - downRawY;
                    if (!moved && (Math.abs(dx) > touchSlop || Math.abs(dy) > touchSlop)) {
                        moved = true;
                    }
                    if (moved) {
                        int w = target.getWidth() > 0 ? target.getWidth() : dp(48);
                        int h = target.getHeight() > 0 ? target.getHeight() : dp(48);
                        lp.x = clampX(startX + (int) dx, w);
                        lp.y = clampY(startY + (int) dy, h);
                        try {
                            wm.updateViewLayout(target, lp);
                        } catch (Throwable ignored) {
                        }
                        if (target == crossView) {
                            saveCrossCenter();
                        }
                    }
                    return true;
                }

                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (!moved && tapTogglesPanel && target == ballView) {
                        if (replaying) {
                            // 复现中球变成「停」：点一下停止复现
                            finishReplay("已停止复现", false);
                        } else {
                            togglePanel();
                        }
                    }
                    if (target == crossView) {
                        saveCrossCenter();
                    }
                    return true;

                default:
                    return false;
            }
        }
    }

    private void saveCrossCenter() {
        if (crossLp == null) {
            return;
        }
        int size = dp(CROSS_DP);
        AppConfig.setCross(this, crossLp.x + size / 2f, crossLp.y + size / 2f);
    }

    // ---------------------------------------------------------------- 工具

    private int clampX(int x, int width) {
        int max = Math.max(0, screenW - width);
        if (x < 0) {
            return 0;
        }
        return Math.min(x, max);
    }

    private int clampY(int y, int height) {
        int max = Math.max(0, screenH - height);
        if (y < 0) {
            return 0;
        }
        return Math.min(y, max);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    /** 状态栏高度（录制顶部条要避开它，否则「完成/取消」会被状态栏挡住）。 */
    private int statusBarHeight() {
        try {
            int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
            if (id > 0) {
                return getResources().getDimensionPixelSize(id);
            }
        } catch (Throwable ignored) {
        }
        return dp(24);
    }

    private void toast(String text) {
        try {
            Toast.makeText(getApplicationContext(), text, Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
        }
    }

    // ---------------------------------------------------------------- 前台通知

    private void startForegroundSafe() {
        try {
            NotificationManager nm =
                    (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (Build.VERSION.SDK_INT >= 26 && nm != null) {
                NotificationChannel channel = new NotificationChannel(CHANNEL_ID,
                        "连点器运行状态", NotificationManager.IMPORTANCE_LOW);
                channel.setShowBadge(false);
                channel.setDescription("常驻通知，用于保持连点悬浮窗运行");
                nm.createNotificationChannel(channel);
            }
            startForeground(NOTIFICATION_ID, buildNotification());
        } catch (Throwable ignored) {
        }
    }

    private Notification buildNotification() {
        PendingIntent contentIntent = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stopIntent = PendingIntent.getService(this, 1,
                new Intent(this, FloatingPanelService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= 26) {
            builder = new Notification.Builder(this, CHANNEL_ID);
        } else {
            builder = new Notification.Builder(this);
            builder.setPriority(Notification.PRIORITY_LOW);
        }
        return builder
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("连点器运行中")
                .setContentText("点悬浮球打开控制面板 · 间隔 " + interval + " ms")
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(contentIntent)
                .addAction(R.drawable.ic_stat, "停止连点", stopIntent)
                .build();
    }
}