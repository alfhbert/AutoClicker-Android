package com.gugugu.autoclicker;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 运行事件日志：环形缓冲，记录下限变化与关键状态，供主界面一键导出（纯内存，不落盘、不上传）。
 */
public final class EventLog {

    public static final int CAP = 200;
    private static final String[] LINES = new String[CAP];
    private static int next;
    private static int count;
    private static final SimpleDateFormat FMT = new SimpleDateFormat("HH:mm:ss", Locale.US);

    private EventLog() {
    }

    public static synchronized void add(String type, String detail) {
        long now = System.currentTimeMillis();
        String line = FMT.format(new Date(now)) + " [" + type + "] " + detail;
        LINES[next] = line;
        next = (next + 1) % CAP;
        if (count < CAP) {
            count++;
        }
    }

    public static synchronized void addFloor(String type, int before, int after,
                                             long rttMs, long tapMs) {
        long overhead = Math.max(0L, rttMs - Math.max(1L, tapMs));
        add(type, "下限 " + before + " → " + after + " ms（rtt " + rttMs
                + " ms · 按下 " + tapMs + " ms · 开销 " + overhead + " ms）");
    }

    public static synchronized int size() {
        return count;
    }

    /** 最近 limit 条（按时间从旧到新）。 */
    public static synchronized String exportText(int limit) {
        int n = Math.min(count, Math.max(1, limit));
        StringBuilder sb = new StringBuilder();
        int start = count < CAP ? count - n : (next - n + CAP) % CAP;
        for (int i = 0; i < n; i++) {
            int idx = (start + i) % CAP;
            if (LINES[idx] != null) {
                sb.append(LINES[idx]).append('\n');
            }
        }
        return sb.toString();
    }

    public static synchronized String exportText() {
        return exportText(CAP);
    }

    public static synchronized void clear() {
        next = 0;
        count = 0;
        for (int i = 0; i < CAP; i++) {
            LINES[i] = null;
        }
    }
}