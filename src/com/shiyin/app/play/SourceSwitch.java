package com.shiyin.app.play;

import com.shiyin.app.model.Book;
import com.shiyin.app.model.Chapter;
import com.shiyin.app.net.Http;
import com.shiyin.app.source.ChapterRepository;
import com.shiyin.app.source.SearchMatch;
import com.shiyin.app.source.Source;
import com.shiyin.app.source.Sources;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 播放失败时的自动换源：在当前书没有可播地址 / 播放器解码失败后，
 * 到其它可用源里找同一本书、对齐章节，并验证换源后的音频能真正拉到首字节。
 *
 * <p>候选源来自 {@link Sources#searchable()}，已试过的源不会重复尝试；
 * 各候选并发尝试，任一源失败都单独兜住，不影响其它源，谁先给出可播地址就用谁。
 */
public final class SourceSwitch {

    public static final class Result {
        public Book book;
        public Source source;
        public Source.ChapterPage page;
        public int index;
        public Chapter chapter;
        public String url;

        public String toSourceId() {
            return source == null ? (book == null ? "" : book.source) : source.id();
        }

        public String toSourceName() {
            return source == null ? "" : source.name();
        }
    }

    private SourceSwitch() {
    }

    /** 其它可用且可搜索的源，按源优先级排序，排除失败源与已试过的源。 */
    public static List<Source> candidates(Book failed, Set<String> tried) {
        List<Source> out = new ArrayList<>();
        if (failed == null) return out;
        for (Source s : Sources.searchable()) {
            if (s == null) continue;
            if (failed.source != null && failed.source.equals(s.id())) continue;
            if (tried != null && tried.contains(s.id())) continue;
            out.add(s);
        }
        return out;
    }

    /** 在搜索结果里挑与失败书最匹配的一本；要求书名归一化后互相包含，避免换到别的书。 */
    public static Book bestMatch(List<Book> results, Book failed) {
        if (results == null || failed == null || failed.title == null) return null;
        String want = SearchMatch.norm(failed.title);
        if (want.length() == 0) return null;
        String wantAuthor = SearchMatch.norm(failed.author);
        Book best = null;
        int bestScore = -1;
        for (Book b : results) {
            if (b == null || b.title == null) continue;
            String got = SearchMatch.norm(b.title);
            if (got.length() == 0) continue;
            boolean exact = got.equals(want);
            boolean contains = got.contains(want) || want.contains(got);
            if (!exact && !contains) continue;
            // 包含关系只用于识别「XX季｜书名」等平台标题包装；绝不允许换到明显更短的近似标题。
            // 例如原书「小猪佩奇故事全集」不能因为「小猪佩奇」包含它的一部分就换成短版剪辑。
            if (!exact && got.length() < want.length()) continue;
            int score = exact ? 1000 : 0;
            score += Math.min(got.length(), want.length());
            if (wantAuthor.length() > 0 && b.author != null
                    && SearchMatch.norm(b.author).equals(wantAuthor)) {
                score += 200;
            }
            if (score > bestScore) {
                bestScore = score;
                best = b;
            }
        }
        return best;
    }

    /** 在目录页里对齐章节：先按章节名归一化匹配，再退回同页相对位置。 */
    public static int chapterIndex(Source.ChapterPage page, Chapter current, int globalIndex) {
        int size = page == null || page.chapters == null ? 0 : page.chapters.size();
        if (size == 0) return -1;
        String want = current == null || current.title == null
                ? "" : SearchMatch.norm(current.title);
        if (want.length() > 0) {
            for (int i = 0; i < size; i++) {
                Chapter c = page.chapters.get(i);
                if (c != null && c.title != null && want.equals(SearchMatch.norm(c.title))) {
                    return i;
                }
            }
            // 名称相似但不完全相等时，只接受当前章节包含于候选章节（常见「第X集」前缀）；
            // 反方向会把更长的原章对到较短片段，宁可拒绝换源，不要换错内容。
            int best = -1;
            int bestLength = Integer.MAX_VALUE;
            for (int i = 0; i < size; i++) {
                Chapter c = page.chapters.get(i);
                String got = c == null || c.title == null ? "" : SearchMatch.norm(c.title);
                if (got.length() >= want.length() && got.contains(want) && got.length() < bestLength) {
                    best = i;
                    bestLength = got.length();
                }
            }
            if (best >= 0) return best;
        }
        // 名称无任何匹配时退回页内相对位置，属于高风险歧义，交给调用方限制/拒绝。
        int base = page.page * Source.CHAPTER_PAGE_SIZE;
        int local = globalIndex - base;
        if (local < 0) local = 0;
        if (local >= size) local = size - 1;
        return local;
    }

    /**
     * 后台执行：并发尝试所有候选源，返回最先拿到的可播放换源结果；全部失败返回 null。
     * 每档地址拉取首字节验证，避免换到另一个同样防盗链 / 拉不动的源。
     *
     * <p>并发而不是串行：源1 这类已经挂掉的源会卡在连接超时上，串行时后面的好源
     * 要等它超时才能开始，换源就慢得离谱。现在所有候选同时起跑，谁先成功用谁；
     * 总耗时以 {@code deadlineMs} 封顶，单个源失败不影响其它源。
     */
    public static Result find(Book failed, Chapter current, int globalIndex,
                              Set<String> tried, long deadlineMs) {
        if (failed == null) return null;
        final long deadline = System.currentTimeMillis() + Math.max(1000L, deadlineMs);
        final List<Source> candidates = candidates(failed, tried);
        if (candidates.isEmpty()) return null;

        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(
                Math.min(candidates.size(), 4), new java.util.concurrent.ThreadFactory() {
                    @Override public Thread newThread(Runnable r) {
                        Thread t = new Thread(r, "shiyin-switch");
                        t.setDaemon(true);
                        return t;
                    }
                });
        java.util.concurrent.CompletionService<Result> done =
                new java.util.concurrent.ExecutorCompletionService<>(pool);
        for (final Source s : candidates) {
            done.submit(new java.util.concurrent.Callable<Result>() {
                @Override public Result call() {
                    try {
                        return trySource(s, failed, current, globalIndex, deadline);
                    } catch (Exception ignored) {
                        return null; // 单个源失败不影响换源链继续
                    }
                }
            });
        }
        try {
            for (int i = 0; i < candidates.size(); i++) {
                long remain = deadline - System.currentTimeMillis();
                if (remain <= 0) break;
                java.util.concurrent.Future<Result> f =
                        done.poll(remain, java.util.concurrent.TimeUnit.MILLISECONDS);
                if (f == null) break;
                Result r = f.get();
                if (r != null) return r;
            }
        } catch (Exception ignored) {
            // 超时 / 中断都按「没换到」处理，由调用方回落到原始错误
        } finally {
            pool.shutdownNow();
        }
        return null;
    }

    private static Result trySource(Source s, Book failed, Chapter current,
                                    int globalIndex, long deadline) throws Exception {
        List<Book> hits = s.search(failed.title, 1);
        Book matched = bestMatch(hits, failed);
        if (matched == null) return null;
        // 换源到洛雪候选后保留稳定书架身份，以便回到源1对应条目也能识别为同一本书
        matched.shelfKey = failed.shelfKey;
        matched.source = s.id();

        int targetPage = Math.max(0, globalIndex / Source.CHAPTER_PAGE_SIZE);
        Source.ChapterPage page = null;
        try {
            page = ChapterRepository.load(matched, targetPage);
        } catch (Exception ignored) {
            // 换个页数可能更短，退化到第 0 页再试一次
        }
        if (page == null || page.chapters == null || page.chapters.isEmpty()) {
            page = ChapterRepository.load(matched, 0);
        }
        if (page == null || page.chapters == null || page.chapters.isEmpty()) return null;

        int local = chapterIndex(page, current, globalIndex);
        if (local < 0) return null;
        Chapter chapter = page.chapters.get(local);
        String url = s.audio(chapter);
        if (url == null || !(url.startsWith("http://") || url.startsWith("https://"))) {
            return null;
        }
        int timeout = (int) Math.min(3000L, Math.max(1500L, deadline - System.currentTimeMillis()));
        probeFirstBytes(url, timeout);

        Result r = new Result();
        r.book = matched;
        r.source = s;
        r.page = page;
        r.index = page.page * Source.CHAPTER_PAGE_SIZE + local;
        r.chapter = chapter;
        r.url = url;
        return r;
    }

    /** 拉音频首字节验证可用性；非 200/206 或空内容视为不可播。 */
    public static int probeFirstBytes(String url, int timeoutMs) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(timeoutMs);
            c.setReadTimeout(timeoutMs);
            c.setRequestProperty("User-Agent", Http.UA);
            c.setRequestProperty("Range", "bytes=0-63");
            int code = c.getResponseCode();
            if (code != 200 && code != 206) throw new IOException("换源地址 HTTP " + code);
            java.io.InputStream in = c.getInputStream();
            try {
                if (in.read(new byte[64]) <= 0) throw new IOException("换源地址返回空内容");
            } finally {
                try { in.close(); } catch (Throwable ignored) { }
            }
            return code;
        } finally {
            c.disconnect();
        }
    }

    /** 供 Player 判断当前源是否需要纳入已试集合（避免重复）。 */
    public static Set<String> triedOf(String sourceId) {
        Set<String> set = new HashSet<>();
        if (sourceId != null && sourceId.length() > 0) set.add(sourceId);
        return set;
    }
}
