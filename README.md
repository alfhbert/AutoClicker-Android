# 连点器 Android（AutoClicker）

免 Root 的安卓屏幕定点连点器。基于无障碍服务 `dispatchGesture` 注入点击，不读屏幕内容、不联网、不收集任何数据。

- 应用内版本：**2.1.3**（versionCode 23）
- 仓库版本：**v1.0**（首个发布版本）
- 包名：`com.gugugu.autoclicker`
- 最低支持：Android 7.0（API 24），targetSdk 33

## 它解决什么

市面上的连点器大多只给一个「间隔」滑块，实际点起来和设定值差一大截，界面上的数字也不可信。这个项目目标只有一个：**界面上显示的每个数，都要和真实发出的点击一致**。

做法是让引擎按绝对时间表排程（`PacingEngine`），每一拍都拿实际的 `onGestureFinished` 时间回算真实周期，把系统开销显式测量出来，而不是假装它不存在。

## 主要功能

| 能力 | 说明 |
| --- | --- |
| 悬浮球 / 准星 | 拖动定位点击位置，准星不拦截触摸 |
| 悬浮面板 | 实时速率、实际间隔曲线、掉拍计数、间隔与上限调节 |
| 自适应模式 | 自动探底到本机当前场景能稳定的最小间隔 |
| 稳定模式 | 固定间隔运行，过载可自动上调（单次限幅 25%，需连续确认） |
| 校准 15 秒 | 与连点**同一套代码同一条链路**，目标强制 5 ms，跑 15 秒自动收尾 |
| 后台常驻 | 前台服务 + 通知，切应用不中断 |

## 安装

1. 把 `AutoClicker-2.1.3.apk` 传到手机；
2. 点击安装，若提示「禁止安装未知来源应用」，在弹窗里允许当前文件管理器/浏览器安装；
3. 安装包是自签名（debug 证书），不是应用商店版本，属正常现象；
4. 首次启动按设置页的引导开启无障碍服务、悬浮窗权限、电池白名单。

## 构建

不使用 Gradle，`build.sh` 直接用 build-tools 走完整链路：`aapt2 compile → aapt2 link → javac → d8 → 注入 dex → zipalign → apksigner`。

```bash
# 需要：JDK 11、Android build-tools（aapt2/d8/apksigner/zipalign）、android.jar（platform 34）
export BT=/path/to/build-tools
export ANDROID_JAR=/path/to/platforms/android-34/android.jar
export JDK_BIN=/path/to/jdk/bin

./build.sh          # 产出 AutoClicker-2.1.3.apk
```

首次构建自动生成 debug keystore（`build/debug.keystore`，口令 `autoclicker`），产物用 v2+v3 方案签名。

## 逻辑自测

不需要设备，纯 JVM 跑：

```bash
$JDK_BIN/javac -encoding UTF-8 -cp build/classes -d build/test tools/SelfTest.java
$JDK_BIN/java -cp build/classes:build/test com.gugugu.autoclicker.SelfTest
```

281 项断言，覆盖排程器、探底/退避、速率统计、配置边界，以及一个模拟设备时序的 `simulate()`。

## 代码结构

```
src/com/gugugu/autoclicker/
├── MainActivity.java              首页：下限展示、曲线、校准入口、启动悬浮窗
├── SettingsActivity.java          设置：无障碍/悬浮窗/电池白名单、诊断、导出日志
├── FloatingPanelService.java      前台服务：悬浮球、准星、面板、连点与校准会话
├── ClickAccessibilityService.java 无障碍服务：dispatchGesture 注入
├── PacingEngine.java              排程核心：绝对时间表、探底、退避、过载抬升
├── ClickLogic.java                间隔加减与边界
├── RateMeter.java                 实时速率统计（滑动窗口）
├── LatencyTrace.java              实际间隔环形缓冲（120 点）
├── LatencyChartView.java          间隔曲线绘制
├── CrosshairView.java             准星绘制
├── EventLog.java                  事件日志（200 条环形）
└── AppConfig.java                 配置持久化
tools/SelfTest.java                281 项逻辑自测
```

## 已知限制

- **未做真机点击验证**：验证只到编译、签名、清单、dex、布局 id、纯逻辑自测这几层，没有在真实安卓设备上跑过长时间连点。数值一致性靠自测仿真保证，不等于真机实测。
- 免 Root 依赖无障碍 `dispatchGesture`，不同 ROM 对注入频率的容忍度差异很大，同一台机器在不同应用里能稳定的下限也不同。
- 系统对高频注入有节流，低于某个间隔后实际点到率会掉，面板上的「掉拍」就是用来暴露这件事的。

## 更新记录（近几版）

- **2.1.3** 修校准卡在「剩 0 秒」：收尾改为三重（刷新循环、每拍、定时任务），任意一条活着都能收尾；面板收起也能走完倒计时；从连点中发起校准，测完继续连点。
- **2.1.2** 修启动后按钮仍显示「启动悬浮面板」：改为按预期状态轮询 + 300 ms 兜底刷新。
- **2.1.1** 校准复用连点全链路（同一套 `dispatchOne → clickAt → onGestureFinished → PacingEngine`），不再另写一套测试逻辑。
- **2.1.0** 曾把测试功能整体删除，方向被否掉，2.1.1 已纠正。
- **2.0.3** 首页只当功能页，前提条件/使用步骤/诊断收进设置页。
- **2.0.2** 修复启动悬浮窗时把 App 顶到桌面。
- **2.0.1** 校准改回双向（抬 + 探），修「只升不降导致偏高」。

## 许可

MIT
