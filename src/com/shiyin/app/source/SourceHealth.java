package com.shiyin.app.source;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.SystemClock;

import com.shiyin.app.model.Book;
import com.shiyin.app.model.Cat;
import com.shiyin.app.model.Chapter;
import com.shiyin.app.net.Http;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * 播放源健康检测：定时测试每个源能不能真的播（搜索 → 目录 → 取播放地址 → 拉音频首字节）。
 *
 * <p><b>自动屏蔽只针对洛雪渠道</b>：订阅源（源1/源2/源3）是用户自己配置的规则，
 * 误屏蔽会让首页/搜索整体空掉且恢复路径长，因此订阅源只记录检测结果、绝不自动屏蔽，
 * 需要时由用户在内容源列表里手动屏蔽。洛雪渠道的质量参差不齐，测不通的自动屏蔽，
 * 恢复能播的自动放出来。
 */
public final class SourceHealth {

    private static final String PREFS = "shiyin_source_health";
    /** 默认定时周期：6 小时。 */
    public static final long DEFAULT_INTERVAL_MS = 6L * 3600 * 1000L;
    public static final long[] INTERVAL_CHOICES_MS = {
            1L * 3600 * 1000L, 6L * 3600 * 1000L, 24L * 3600 * 1000L
    };
    private static final String[] TEST_WORDS = {"三国", "故事", "小说"};
    private static final int PROBE_BYTES_TIMEOUT = 8000;

    public static final class Result {
        public final String sourceId;
        public final String sourceName;
        public boolean ok;
        public String message;
        public long costMs;

        Result(String id, String name) { this.sourceId = id; this.sourceName = name; }

        @Override public String toString() {
            return (ok ? "✓ " : "✗ ") + sourceName + " · " + message + "（" + (costMs / 1000.0)
                    + "s）";
        }
    }

    private static volatile SharedPreferences sp;

    private SourceHealth() {
    }

    public static synchronized void init(Context ctx) {
        if (ctx == null) return;
        sp = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static SharedPreferences sp() {
        SharedPreferences s = sp;
        if (s == null) throw new IllegalStateException("SourceHealth 未初始化");
        return s;
    }

    public static boolean isBlocked(String sourceId) {
        if (sourceId == null || sp == null) return false;
        return sp().getBoolean("blocked_" + sourceId, false);
    }

    public static String reason(String sourceId) {
        return sp() == null ? "" : sp().getString("reason_" + sourceId, "");
    }

    private static boolean isManual(String sourceId) {
        return sp().getBoolean("manual_" + sourceId, false);
    }

    public static void block(String sourceId, String why, boolean manual) {
        sp().edit().putBoolean("blocked_" + sourceId, true)
                .putString("reason_" + sourceId, why == null ? "" : why)
                .putLong("since_" + sourceId, System.currentTimeMillis())
                .putBoolean("manual_" + sourceId, manual).apply();
    }

    public static void restore(String sourceId) {
        sp().edit().putBoolean("blocked_" + sourceId, false)
                .putBoolean("manual_" + sourceId, false).apply();
    }

    /** 恢复所有被屏蔽的源（含自动与手动）。 */
    public static int restoreAll() {
        int n = 0;
        for (Source s : Sources.installed()) {
            if (isBlocked(s.id())) { restore(s.id()); n++; }
        }
        return n;
    }

    /**
     * 解除订阅源上遗留的「自动屏蔽」标记（升级到只对洛雪渠道自动屏蔽后执行一次）。
     * 用户手动屏蔽的订阅源保持屏蔽不动。
     */
    public static int releaseAutoBlockedSubscriptions() {
        int n = 0;
        for (Source s : Sources.installed()) {
            if (autoBlockable(s.id())) continue;
            if (!isBlocked(s.id())) continue;
            if (isManual(s.id())) continue;
            restore(s.id());
            n++;
        }
        return n;
    }

    public static int blockedCount() {
        int n = 0;
        for (Source s : Sources.installed()) if (isBlocked(s.id())) n++;
        return n;
    }

    public static long testAt(String sourceId) {
        return sp().getLong("testAt_" + sourceId, 0L);
    }

    public static boolean lastOk(String sourceId) {
        return sp().getBoolean("ok_" + sourceId, false);
    }

    public static long lastRunAt() {
        return sp().getLong("lastRun", 0L);
    }

    public static String lastSummary() {
        return sp().getString("lastSummary", "");
    }

    public static boolean autoEnabled() {
        return sp().getBoolean("auto", true);
    }

    public static void setAutoEnabled(boolean on) {
        sp().edit().putBoolean("auto", on).apply();
    }

    public static long intervalMs() {
        return sp().getLong("interval", DEFAULT_INTERVAL_MS);
    }

    public static void setIntervalMs(long ms) {
        sp().edit().putLong("interval", ms).apply();
    }

    public static String timeText(long at) {
        if (at <= 0) return "从未";
        long diff = System.currentTimeMillis() - at;
        if (diff < 0) diff = 0;
        if (diff < 60000) return "刚刚";
        if (diff < 3600000L) return (diff / 60000) + " 分钟前";
        if (diff < 86400000L) return (diff / 3600000L) + " 小时前";
        return new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(new Date(at));
    }

    public static String intervalLabel(long ms) {
        return (ms % (3600L * 1000L) == 0) ? (ms / 3600000L) + " 小时" : (ms / 60000L) + " 分钟";
    }

    /* ---------------- 定时调度 ---------------- */

    /** 开启定时检测（或用开机/启动恢复定时）。关闭则取消闹钟。 */
    public static void schedule(Context ctx) {
        if (ctx == null || sp == null) return;
        Context app = ctx.getApplicationContext();
        Intent i = new Intent(app, SourceHealthReceiver.class).setAction(SourceHealthReceiver.ACTION);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pi = PendingIntent.getBroadcast(app, 0x7A01, i, flags);
        AlarmManager am = (AlarmManager) app.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        if (!autoEnabled()) { am.cancel(pi); return; }
        long interval = intervalMs();
        long trigger = System.currentTimeMillis() + interval;
        long last = lastRunAt();
        if (last > 0 && last + interval < trigger - interval / 2) trigger = last + interval;
        am.setInexactRepeating(AlarmManager.RTC_WAKEUP, trigger, interval, pi);
    }

    /** 启动时检查是否已到下次检测时间（补闹钟没跑成的周期）。 */
    public static boolean isDue() {
        if (!autoEnabled()) return false;
        long last = lastRunAt();
        if (last <= 0) return true;
        return System.currentTimeMillis() - last >= intervalMs();
    }

    /** 定时测试入口（后台线程执行）：测试全部源并更新屏蔽状态。 */
    public static List<Result> runAuto() {
        List<Result> list = testAll();
        applyBatch(list);
        saveRunSummary(list);
        return list;
    }

    /** 手动立即检测全部源：同样会自动屏蔽坏的、恢复好的。 */
    public static List<Result> runManual() {
        return runAuto();
    }

    /**
     * 批量写状态：如果所有源都测失败，多半是本机断网/没网络，不能把渠道一锅端屏蔽。
     * 只统计「会被自动屏蔽的源」（洛雪渠道）；订阅源本来就不自动屏蔽，不参与这个判断。
     */
    public static void applyBatch(List<Result> list) {
        if (list.isEmpty()) return;
        int blockable = 0;
        boolean allBlockableFailed = true;
        for (Result r : list) {
            if (!autoBlockable(r.sourceId)) continue;
            blockable++;
            if (r.ok) { allBlockableFailed = false; break; }
        }
        if (blockable > 0 && allBlockableFailed) {
            for (Result r : list) {
                if (autoBlockable(r.sourceId)) {
                    r.message = "全部渠道都没测通（检查本机网络），本次不屏蔽 · " + r.message;
                }
            }
            // 结果照常记录（供 UI 显示最近检测状态），但这一轮不做任何屏蔽。
            for (Result r : list) {
                sp().edit().putLong("testAt_" + r.sourceId, System.currentTimeMillis())
                        .putBoolean("ok_" + r.sourceId, r.ok).apply();
            }
            return;
        }
        for (Result r : list) applyResult(r);
    }

    private static void saveRunSummary(List<Result> list) {
        int ok = 0, fail = 0;
        for (Result r : list) { if (r.ok) ok++; else fail++; }
        String summary = "上次 " + timeText(System.currentTimeMillis()) + " · " + ok + " 正常 · "
                + fail + " 未通过";
        sp().edit().putLong("lastRun", System.currentTimeMillis())
                .putString("lastSummary", summary).apply();
    }

    /**
     * 并发测试全部洛雪渠道（含已屏蔽的，测试通过会自动恢复）。
     * 定时检测与「立即检测」只测洛雪渠道：订阅源不会被自动屏蔽，没必要跟着一起跑，
     * 想单独看某个订阅源好不好用，可在内容源列表里点「立即测试这个源」。
     */
    public static List<Result> testAll() {
        List<Source> all = Sources.installed();
        final List<Source> sources = new ArrayList<>();
        for (Source s : all) if (autoBlockable(s.id())) sources.add(s);
        List<Result> results = new ArrayList<>();
        if (sources.isEmpty()) return results;
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(4, sources.size()));
        List<Future<Result>> futures = new ArrayList<>();
        try {
            for (final Source s : sources) {
                futures.add(pool.submit(() -> probe(s)));
            }
            for (int i = 0; i < sources.size(); i++) {
                Future<Result> f = futures.get(i);
                Result r;
                try {
                    r = f.get(40, TimeUnit.SECONDS);
                } catch (Exception e) {
                    Source s = sources.get(i);
                    r = new Result(s.id(), s.name());
                    r.ok = false;
                    r.message = "检测超时";
                    r.costMs = 40000;
                }
                results.add(r);
            }
        } finally {
            pool.shutdownNow();
        }
        return results;
    }

    /** 测试单个源并把结果写入状态（自动屏蔽/恢复）。 */
    public static Result testOne(Source s) {
        Result r = probe(s);
        applyResult(r);
        return r;
    }

    /**
     * 自动屏蔽只针对洛雪渠道（id 以 lx_ 开头）。
     * 订阅源由用户自己配置规则，测不通只提示不屏蔽，避免首页/搜索整体消失。
     */
    public static boolean autoBlockable(String sourceId) {
        return sourceId != null && sourceId.startsWith("lx_");
    }

    /** 手动把某个源标记为屏蔽（持久）。 */
    public static void blockManual(String sourceId) {
        block(sourceId, "手动屏蔽", true);
    }

    private static void applyResult(Result r) {
        sp().edit().putLong("testAt_" + r.sourceId, System.currentTimeMillis())
                .putBoolean("ok_" + r.sourceId, r.ok).apply();
        if (r.ok) {
            if (isBlocked(r.sourceId)) restore(r.sourceId);
        } else if (autoBlockable(r.sourceId)) {
            // 只有洛雪渠道会被自动屏蔽；订阅源只记结果，不动屏蔽状态。
            if (!isManual(r.sourceId)) block(r.sourceId, r.message, false);
        }
    }

    /**
     * 实测一个源：找一本书 → 取目录 → 取播放地址 → 拉音频首字节。
     * 任一环节不通都算失败，不做「接口 200 就算正常」的假象判断。
     */
    public static Result probe(Source s) {
        long start = SystemClock.elapsedRealtime();
        Result r = new Result(s.id(), s.name());
        try {
            List<Book> books = findBooks(s);
            if (books.isEmpty()) throw new IOException("搜不到可测试的书");
            String lastError = "目录为空";
            int limit = Math.min(3, books.size());
            for (int i = 0; i < limit; i++) {
                Book b = books.get(i);
                List<Chapter> chapters = new ArrayList<>();
                try {
                    Source.ChapterPage cp = s.chapterPage(b, 0);
                    if (cp != null && cp.chapters != null) chapters = cp.chapters;
                } catch (Exception e) {
                    lastError = "目录取不到：" + msg(e);
                    continue;
                }
                if (chapters.isEmpty()) { lastError = "目录为空"; continue; }
                int chLimit = Math.min(2, chapters.size());
                for (int j = 0; j < chLimit; j++) {
                    Chapter ch = chapters.get(j);
                    try {
                        String url = s.audio(ch);
                        if (url == null || !(url.startsWith("http://") || url.startsWith("https://"))) {
                            lastError = "没拿到播放地址";
                            continue;
                        }
                        probeBytes(url);
                        r.ok = true;
                        r.message = "可播放（" + shortName(i) + "）";
                        r.costMs = SystemClock.elapsedRealtime() - start;
                        return r;
                    } catch (Exception e) {
                        lastError = msg(e);
                    }
                }
            }
            throw new IOException(lastError);
        } catch (Exception e) {
            r.ok = false;
            r.message = msg(e);
            r.costMs = SystemClock.elapsedRealtime() - start;
            return r;
        }
    }

    private static String shortName(int i) {
        return i == 0 ? "首本" : "第" + (i + 1) + "本";
    }

    private static List<Book> findBooks(Source s) {
        List<Book> out = new ArrayList<>();
        if (s.searchable()) {
            for (String kw : TEST_WORDS) {
                try {
                    List<Book> r = s.search(kw, 1);
                    if (r != null && !r.isEmpty()) {
                        for (Book b : r) {
                            if (b != null && b.valid() && !out.contains(b)) out.add(b);
                        }
                        if (!out.isEmpty()) return out;
                    }
                } catch (Exception ignored) {
                    // 换下一个测试词
                }
            }
        }
        if (s instanceof JsonSource && ((JsonSource) s).hasHome()) {
            try {
                for (JsonSource.HomeSection sec : ((JsonSource) s).home()) {
                    out.addAll(sec.books);
                    if (!out.isEmpty()) return out;
                }
            } catch (Exception ignored) { }
        }
        if (s.hasCats()) {
            try {
                for (Cat c : s.cats()) {
                    Cat leaf = firstLeaf(c);
                    if (leaf == null) continue;
                    Source.Page page = s.page(leaf, 1);
                    if (page != null && page.books != null && !page.books.isEmpty()) {
                        out.addAll(page.books);
                        return out;
                    }
                }
            } catch (Exception ignored) { }
        }
        return out;
    }

    private static Cat firstLeaf(Cat c) {
        if (c == null) return null;
        if (c.children == null || c.children.isEmpty()) return c;
        for (Cat child : c.children) {
            Cat leaf = firstLeaf(child);
            if (leaf != null) return leaf;
        }
        return null;
    }

    private static void probeBytes(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(PROBE_BYTES_TIMEOUT);
            c.setReadTimeout(PROBE_BYTES_TIMEOUT);
            c.setRequestProperty("User-Agent", Http.UA);
            c.setRequestProperty("Range", "bytes=0-255");
            int code = c.getResponseCode();
            if (code != 200 && code != 206) throw new IOException("拉流 HTTP " + code);
            InputStream in = c.getInputStream();
            try {
                int count = in.read(new byte[256]);
                if (count <= 0) throw new IOException("音频返回空内容");
            } finally { try { in.close(); } catch (Throwable ignored) { } }
        } finally { c.disconnect(); }
    }

    private static String msg(Throwable e) {
        String m = e.getMessage();
        if (m == null || m.trim().length() == 0) return "请求失败";
        return m.length() > 60 ? m.substring(0, 60) : m;
    }
}
