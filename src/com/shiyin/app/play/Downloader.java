package com.shiyin.app.play;

import android.content.Context;

import com.shiyin.app.model.Book;
import com.shiyin.app.model.Chapter;
import com.shiyin.app.net.Http;
import com.shiyin.app.source.ChapterRepository;
import com.shiyin.app.source.Source;
import com.shiyin.app.source.Sources;
import com.shiyin.app.store.Prefs;
import com.shiyin.app.util.Bg;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * 离线下载与播放自动缓存。
 *
 * <p>两条互不阻塞的队列：
 * <ul>
 *   <li>整本下载（串行）：详情页点「下载离线」后，逐页拉目录、逐集取地址并落盘；</li>
 *   <li>播放自动缓存：在线播放某一集时顺手存一份到本地，下次断源也能听。</li>
 * </ul>
 * 下载好的音频在 {@link AudioStore} 里，播放器加载时本地优先，完全不依赖在线源。
 */
public final class Downloader {

    public interface Listener {
        /** 下载进度变化（主线程回调）。 */
        void onDownload(Book book, int done, int total, boolean running, String message);
    }

    /** 一本书当前的下载状态（运行中任务或离线记录快照）。 */
    public static final class Task {
        public Book book;
        public int done;
        public int total;
        public int failed;
        public long bytes;
        public boolean running;
        volatile boolean cancelled;
        public String message = "";
    }

    private static final Downloader I = new Downloader();

    public static Downloader get() {
        return I;
    }

    private final Map<String, Task> tasks = new ConcurrentHashMap<>();
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final Set<String> caching = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    private final ExecutorService bookPool = Executors.newSingleThreadExecutor(daemon("shiyin-download"));
    private final ExecutorService cachePool = Executors.newSingleThreadExecutor(daemon("shiyin-autocache"));

    private Downloader() {
    }

    private static ThreadFactory daemon(final String name) {
        return new ThreadFactory() {
            @Override public Thread newThread(Runnable r) {
                Thread t = new Thread(r, name);
                t.setDaemon(true);
                return t;
            }
        };
    }

    private static String key(String source, String bookId) {
        return (source == null ? "" : source) + "|" + (bookId == null ? "" : bookId);
    }

    private static Book copyMeta(Book b) {
        Book c = new Book(b.source, b.id, b.title);
        c.author = b.author;
        c.narrator = b.narrator;
        c.cover = b.cover;
        c.status = b.status;
        c.songNum = b.songNum;
        c.bookUrl = b.bookUrl;
        c.shelfKey = b.shelfKey;
        c.kidSafe = b.kidSafe;
        return c;
    }

    public void addListener(Listener l) {
        if (l != null && !listeners.contains(l)) listeners.add(l);
    }

    public void removeListener(Listener l) {
        listeners.remove(l);
    }

    /** 当前任务或离线快照；从没下载过返回 done=0 的空快照。 */
    public Task task(Book book) {
        Task snap = new Task();
        if (book == null) return snap;
        Task t = tasks.get(key(book.source, book.id));
        if (t != null) return t;
        snap.book = book;
        Prefs.OfflineBook ob = Prefs.offlineBook(book.source, book.id);
        if (ob != null) {
            snap.done = ob.done();
            snap.total = ob.total;
            snap.bytes = ob.bytes();
        }
        return snap;
    }

    public boolean isRunning(Book book) {
        if (book == null) return false;
        Task t = tasks.get(key(book.source, book.id));
        return t != null && t.running;
    }

    /* ---------------- 整本下载 ---------------- */

    /** 下载整本书（已缓存的集自动跳过）。重复调用无副作用。 */
    public void downloadBook(Context ctx, final Book book) {
        if (ctx == null || book == null || book.id == null || book.id.length() == 0) return;
        final Context app = ctx.getApplicationContext();
        final String k = key(book.source, book.id);
        Task existing = tasks.get(k);
        if (existing != null && existing.running) return;

        final String quality = Prefs.downloadQuality();
        final Task t = new Task();
        t.book = copyMeta(book);
        t.running = true;
        t.message = "准备下载…";
        Prefs.OfflineBook ob = Prefs.offlineBook(book.source, book.id);
        if (ob != null) {
            t.done = ob.done();
            t.total = ob.total;
            t.bytes = ob.bytes();
        }
        tasks.put(k, t);
        notifyChanged(t);
        bookPool.execute(new Runnable() {
            @Override public void run() {
                runBook(app, t, quality);
            }
        });
    }

    /** 取消整本下载：当前集下完后停下，已下载的集保留。 */
    public void cancel(Book book) {
        if (book == null) return;
        Task t = tasks.get(key(book.source, book.id));
        if (t != null && t.running) t.cancelled = true;
    }

    /** 删除某本书的全部离线缓存（音频文件 + 记录）。 */
    public void deleteBook(Context ctx, Book book) {
        if (ctx == null || book == null) return;
        Context app = ctx.getApplicationContext();
        Task t = tasks.get(key(book.source, book.id));
        if (t != null && t.running) t.cancelled = true;
        Prefs.OfflineBook ob = Prefs.removeOffline(book.source, book.id);
        if (ob != null) {
            for (String cid : new ArrayList<>(ob.chapters.keySet())) {
                Chapter c = new Chapter("", cid);
                c.id = cid;
                AudioStore.delete(app, book.source, book.id, c);
            }
        }
        tasks.remove(key(book.source, book.id));
        notifyChanged(book, 0, 0, false, "已删除离线缓存");
    }

    /** 清空全部离线缓存。 */
    public void clearAll(Context ctx) {
        if (ctx == null) return;
        for (Task t : tasks.values()) t.cancelled = true;
        tasks.clear();
        AudioStore.clear(ctx);
        Prefs.clearOffline();
        notifyChanged(null, 0, 0, false, "已清空离线缓存");
    }

    private void runBook(Context ctx, Task t, String quality) {
        final Book book = t.book;
        try {
            checkSpace(ctx, AudioStore.totalBytes(ctx), 1024);
            // 1) 逐页拉目录，直到没有更多
            List<Chapter> all = new ArrayList<>();
            int total = t.total;
            for (int page = 0; page < 400; page++) {
                if (t.cancelled) break;
                Source.ChapterPage p = ChapterRepository.load(book, page);
                if (p == null || p.chapters == null || p.chapters.isEmpty()) break;
                all.addAll(p.chapters);
                if (p.total > 0) total = p.total;
                if (!p.hasMore) break;
            }
            if (all.isEmpty()) {
                t.running = false;
                t.message = t.cancelled ? "已取消" : "目录为空，无法下载";
                notifyChanged(t);
                return;
            }
            t.total = total > 0 ? total : all.size();
            t.message = "正在下载…";
            syncCounts(t);
            notifyChanged(t);

            Source s = Sources.forBook(book);
            if (s == null) {
                t.running = false;
                t.message = "内容源未安装，无法下载";
                notifyChanged(t);
                return;
            }

            Prefs.saveOfflineCatalog(book, t.total, all);
            int consecutiveFail = 0;
            for (int i = 0; i < all.size(); i++) {
                if (t.cancelled) break;
                Chapter c = all.get(i);
                if (AudioStore.has(ctx, book.source, book.id, c)) {
                    // 之前已缓存（自动缓存或上次下载）：补记元数据后跳过
                    Prefs.markOffline(book, t.total, c, AudioStore.size(ctx, book.source, book.id, c));
                    syncCounts(t);
                    notifyChanged(t);
                    continue;
                }
                try {
                    String url = s.downloadAudio(c, quality);
                    if (url == null || url.length() == 0) throw new IOException("拿不到播放地址");
                    long size = fetch(ctx, url, AudioStore.file(ctx, book.source, book.id, c), t);
                    Prefs.markOffline(book, t.total, c, size);
                    syncCounts(t);
                    notifyChanged(t);
                    consecutiveFail = 0;
                } catch (SpaceError full) {
                    throw full;
                } catch (Exception e) {
                    if (t.cancelled) break;
                    t.failed++;
                    consecutiveFail++;
                    if (consecutiveFail >= 5) {
                        t.message = "连续 " + consecutiveFail + " 集下载失败，已停止";
                        break;
                    }
                }
            }
            t.running = false;
            if (t.cancelled) {
                t.message = "已取消 · 已缓存 " + t.done + " 集";
            } else if (t.total > 0 && t.done >= t.total) {
                t.message = "已下载全部 " + t.total + " 集";
            } else if (t.failed > 0) {
                t.message = "已下载 " + t.done + "/" + t.total + " 集，" + t.failed + " 集失败";
            } else {
                t.message = "已下载 " + t.done + "/" + t.total + " 集";
            }
            notifyChanged(t);
        } catch (Exception e) {
            t.running = false;
            t.message = t.cancelled ? "已取消" : ("下载失败：" + (e.getMessage() == null ? "网络异常" : e.getMessage()));
            notifyChanged(t);
        }
    }

    /* ---------------- 播放时自动缓存 ---------------- */

    /**
     * 在线播放某一集时顺手缓存一份；已有缓存 / 正在缓存则直接跳过。
     * 失败静默忽略，不影响播放。
     */
    public void cacheChapter(Context ctx, Book book, Chapter chapter) {
        if (ctx == null || book == null || chapter == null) return;
        final Context app = ctx.getApplicationContext();
        if (AudioStore.has(app, book.source, book.id, chapter)) return;
        final String ck = AudioStore.key(book.source, book.id, chapter);
        if (!caching.add(ck)) return;
        final Book meta = copyMeta(book);
        final Chapter ch = chapter;
        cachePool.execute(new Runnable() {
            @Override public void run() {
                try {
                    if (AudioStore.has(app, meta.source, meta.id, ch)) return;
                    Source s = Sources.forBook(meta);
                    if (s == null) return;
                    String url = s.audio(ch);
                    if (url == null || url.length() == 0) return;
                    long size = fetch(app, url, AudioStore.file(app, meta.source, meta.id, ch), null);
                    Prefs.markOffline(meta, 0, ch, size);
                } catch (Exception ignored) {
                    // 自动缓存失败不影响播放
                } finally {
                    caching.remove(ck);
                }
            }
        });
    }

    /* ---------------- 内部 ---------------- */

    private void syncCounts(Task t) {
        if (t == null || t.book == null) return;
        Prefs.OfflineBook ob = Prefs.offlineBook(t.book.source, t.book.id);
        if (ob != null) {
            t.done = ob.done();
            t.bytes = ob.bytes();
            if (ob.total > 0 && t.total <= 0) t.total = ob.total;
        }
    }

    /** 把 URL 下载到 target（先写 .part 再改名）；失败/取消不留半成品。 */
    private static final class SpaceError extends IOException {
        SpaceError(String msg) { super(msg); }
    }

    private static void checkSpace(Context ctx, long used, long needed) throws SpaceError {
        checkQuota(used, needed);
        for (File root : AudioStore.roots(ctx)) {
            if (root.canWrite() && root.getUsableSpace() >= needed) return;
        }
        throw new SpaceError("设备空间不足，请清理存储空间");
    }

    private static void checkQuota(long used, long needed) throws SpaceError {
        if (needed > Prefs.offlineLimitMb() * 1024L * 1024L - used)
            throw new SpaceError("离线空间不足，请在「我的」清理缓存或提高容量上限");
    }

    // 两条队列共享写入锁，防止同一份剩余额度被同时占用。
    private static synchronized long fetch(Context ctx, String url, File target, Task task) throws IOException {
        for (File root : AudioStore.roots(ctx)) {
            File existing = new File(root, target.getName());
            if (existing.isFile() && existing.canRead() && AudioStore.isUsable(existing.length())) return existing.length();
        }
        long used = AudioStore.totalBytes(ctx);
        checkSpace(ctx, used, 1024);
        File destination = null;
        File part = null;
        HttpURLConnection c = null;
        InputStream in = null;
        FileOutputStream out = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(20000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", Http.UA);
            int code = c.getResponseCode();
            if (code != 200) throw new IOException("HTTP " + code);
            final long limit = 30L * 1024 * 1024;
            long expected = c.getContentLength();
            if (expected > limit) throw new IOException("单集超过 30 MB");
            String type = c.getContentType();
            if (type != null && (type.startsWith("text/") || type.contains("json")))
                throw new IOException("返回内容不是音频");
            checkQuota(used, Math.max(1024L, expected));
            for (File root : AudioStore.roots(ctx)) {
                // 未声明长度时为可移除卡预留一整集空间，避免中途写满。
                long needed = expected > 0 ? expected : (root.equals(AudioStore.dir(ctx)) ? 1024 : limit);
                if (!root.canWrite() || root.getUsableSpace() < needed) continue;
                destination = new File(root, target.getName());
                part = AudioStore.partFile(destination);
                try {
                    out = new FileOutputStream(part);
                    break;
                } catch (IOException | SecurityException unavailable) {
                    part = null;
                }
            }
            if (out == null) throw new SpaceError("设备空间不足或存储不可写，请检查存储卡及手机空间");
            in = c.getInputStream();
            byte[] buf = new byte[16384];
            long written = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                if (written + n > limit) throw new IOException("单集超过 30 MB");
                checkQuota(used + written, n);
                if (part.getUsableSpace() < n) throw new SpaceError("设备空间不足，请清理存储空间");
                out.write(buf, 0, n);
                written += n;
                if (task != null && task.cancelled) throw new IOException("已取消");
            }
            out.flush();
            out.close();
            out = null;
            in.close();
            in = null;
            if (!AudioStore.isUsable(written)) throw new IOException("内容过小");
            if (expected >= 0 && written != expected) throw new IOException("下载不完整");
            if (task != null && task.cancelled) throw new IOException("已取消");
            if (!part.renameTo(destination)) throw new IOException("写入缓存失败");
            return written;
        } catch (IOException e) {
            try { if (out != null) out.close(); } catch (Exception ignored) { }
            try { if (in != null) in.close(); } catch (Exception ignored) { }
            try { if (part.exists()) part.delete(); } catch (Exception ignored) { }
            throw e;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private void notifyChanged(final Task t) {
        notifyChanged(t.book, t.done, t.total, t.running, t.message);
    }

    private void notifyChanged(final Book book, final int done, final int total,
                               final boolean running, final String message) {
        Bg.ui(new Runnable() {
            @Override public void run() {
                for (Listener l : new ArrayList<>(listeners)) {
                    l.onDownload(book, done, total, running, message);
                }
            }
        });
    }
}
