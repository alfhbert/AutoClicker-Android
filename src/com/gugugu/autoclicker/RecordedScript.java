package com.gugugu.autoclicker;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 一段录制脚本：若干手势 + 录制时的屏幕尺寸。
 * 纯 Java，不依赖 android.*；文本格式（{@link #MAGIC}）用于持久化，可直接自测。
 */
public final class RecordedScript {

    public static final String MAGIC = "ACREC1";
    public static final int MAX_GESTURES = 2000;
    public static final int MAX_POINTS = 4000;

    private final int screenW;
    private final int screenH;
    private final List<RecordedGesture> gestures;

    public RecordedScript(int screenW, int screenH, List<RecordedGesture> gestures) {
        this.screenW = Math.max(1, screenW);
        this.screenH = Math.max(1, screenH);
        if (gestures == null) {
            throw new IllegalArgumentException("手势列表为空");
        }
        if (gestures.size() > MAX_GESTURES) {
            throw new IllegalArgumentException("手势数量超限");
        }
        this.gestures = Collections.unmodifiableList(new ArrayList<>(gestures));
    }

    public int screenW() {
        return screenW;
    }

    public int screenH() {
        return screenH;
    }

    public List<RecordedGesture> gestures() {
        return gestures;
    }

    public int count() {
        return gestures.size();
    }

    public RecordedGesture gestureAt(int index) {
        return gestures.get(index);
    }

    /** 从第一下按下到最后一抬手的时长（ms）。 */
    public long totalMs() {
        long end = 0L;
        for (RecordedGesture g : gestures) {
            long e = g.endMs();
            if (e > end) {
                end = e;
            }
        }
        return end;
    }

    /** 第 index 条手势结束后，到第 index+1 条手势按下之间的间隔（ms）；最后一条返回 0。 */
    public long gapAfter(int index) {
        if (index < 0 || index >= gestures.size() - 1) {
            return 0L;
        }
        return Math.max(0L, gestures.get(index + 1).startMs - gestures.get(index).endMs());
    }

    /** 例如 "12 步 · 6.4 秒"。 */
    public String summary() {
        return gestures.size() + " 步 · "
                + String.format(Locale.US, "%.1f", totalMs() / 1000.0) + " 秒";
    }

    /** 把录制时的横坐标映射到当前屏幕宽度。 */
    public float mapX(int x, int curW) {
        if (curW <= 0 || curW == screenW) {
            return x;
        }
        return x * (float) curW / screenW;
    }

    /** 把录制时的纵坐标映射到当前屏幕高度。 */
    public float mapY(int y, int curH) {
        if (curH <= 0 || curH == screenH) {
            return y;
        }
        return y * (float) curH / screenH;
    }

    public float[] mappedXs(RecordedGesture g, int curW) {
        float[] out = new float[g.xs.length];
        for (int i = 0; i < out.length; i++) {
            out[i] = mapX(g.xs[i], curW);
        }
        return out;
    }

    public float[] mappedYs(RecordedGesture g, int curH) {
        float[] out = new float[g.ys.length];
        for (int i = 0; i < out.length; i++) {
            out[i] = mapY(g.ys[i], curH);
        }
        return out;
    }

    // ---------------------------------------------------------------- 序列化

    public String toText() {
        StringBuilder sb = new StringBuilder(64 + gestures.size() * 48);
        sb.append(MAGIC).append('\n');
        sb.append("S ").append(screenW).append(' ').append(screenH).append('\n');
        for (RecordedGesture g : gestures) {
            sb.append("G ").append(g.startMs).append(' ').append(g.durationMs)
                    .append(' ').append(g.xs.length);
            for (int i = 0; i < g.xs.length; i++) {
                sb.append(' ').append(g.xs[i]).append(' ').append(g.ys[i]);
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    /** 解析失败（格式非法/被截断）一律返回 null，不抛异常。 */
    public static RecordedScript parse(String text) {
        if (text == null || text.isEmpty()) {
            return null;
        }
        try {
            String[] lines = text.split("\n");
            int li = 0;
            while (li < lines.length && lines[li].trim().isEmpty()) {
                li++;
            }
            if (li >= lines.length || !MAGIC.equals(lines[li].trim())) {
                return null;
            }
            li++;
            while (li < lines.length && lines[li].trim().isEmpty()) {
                li++;
            }
            if (li >= lines.length) {
                return null;
            }
            String[] s = lines[li].trim().split("\\s+");
            if (s.length != 3 || !"S".equals(s[0])) {
                return null;
            }
            int w = Integer.parseInt(s[1]);
            int h = Integer.parseInt(s[2]);
            if (w <= 0 || h <= 0) {
                return null;
            }
            li++;
            List<RecordedGesture> list = new ArrayList<>();
            for (; li < lines.length; li++) {
                String line = lines[li].trim();
                if (line.isEmpty()) {
                    continue;
                }
                String[] p = line.split("\\s+");
                if (p.length < 5 || !"G".equals(p[0])) {
                    return null;
                }
                long start = Long.parseLong(p[1]);
                int dur = Integer.parseInt(p[2]);
                int n = Integer.parseInt(p[3]);
                if (start < 0 || dur < 0 || n <= 0 || n > MAX_POINTS) {
                    return null;
                }
                if (p.length != 4 + 2 * n) {
                    return null;
                }
                int[] xs = new int[n];
                int[] ys = new int[n];
                for (int i = 0; i < n; i++) {
                    xs[i] = Integer.parseInt(p[4 + 2 * i]);
                    ys[i] = Integer.parseInt(p[5 + 2 * i]);
                    if (xs[i] < 0 || ys[i] < 0) {
                        return null;
                    }
                }
                list.add(new RecordedGesture(start, dur, xs, ys));
                if (list.size() > MAX_GESTURES) {
                    return null;
                }
            }
            if (list.isEmpty()) {
                return null;
            }
            return new RecordedScript(w, h, list);
        } catch (Throwable t) {
            return null;
        }
    }
}