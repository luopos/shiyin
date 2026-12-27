package com.shiyin.app.util;

import android.content.Context;
import android.graphics.Bitmap;
import android.util.LruCache;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Shared by mobile and TV views, prefetch, and playback notifications. */
public final class CoverLoader {
    private static volatile CoverLoader instance;
    private final CoverDisk disk;
    private final ExecutorService pool = Executors.newFixedThreadPool(16);
    private final Map<String, List<ImgView.Callback>> pending = new HashMap<>();
    private final LruCache<String, CoverDisk.Entry> memory =
            new LruCache<String, CoverDisk.Entry>(8 * 1024 * 1024) {
                @Override protected int sizeOf(String key, CoverDisk.Entry entry) {
                    return entry.bitmap.getByteCount();
                }
            };

    private CoverLoader(Context context) {
        disk = new CoverDisk(context.getCacheDir());
        pool.execute(disk::cleanOnStart);
    }

    public static void init(Context context) { instance = new CoverLoader(context); }

    public static void load(String url, ImgView.Callback callback) {
        CoverLoader loader = instance;
        if (loader == null || url == null || url.isEmpty()) {
            if (callback != null) Bg.ui(() -> callback.loaded(null));
            return;
        }
        loader.request(url, callback);
    }

    /** Lets a view keep its current drawable until the original download expires. */
    public static long expiresAt(String url, Bitmap bitmap) {
        CoverLoader loader = instance;
        if (loader == null || bitmap == null || url == null || url.isEmpty()) return 0;
        CoverDisk.Entry entry = loader.memory.get(url);
        return entry != null && entry.bitmap == bitmap && entry.fresh() ? entry.expiresAt() : 0;
    }

    private synchronized void request(String url, ImgView.Callback callback) {
        CoverDisk.Entry entry = memory.get(url);
        if (entry != null) {
            if (entry.fresh()) {
                if (callback != null) Bg.ui(() -> callback.loaded(entry.bitmap));
                return;
            }
            memory.remove(url);
        }
        List<ImgView.Callback> existing = pending.get(url);
        if (existing != null) {
            if (callback != null) existing.add(callback);
            return;
        }
        List<ImgView.Callback> waiters = new ArrayList<>();
        if (callback != null) waiters.add(callback);
        pending.put(url, waiters);
        int generation = disk.generation();
        pool.execute(() -> {
            CoverDisk.Entry result = null;
            try {
                result = disk.load(url, generation);
            } finally {
                complete(url, waiters, result, generation);
            }
        });
    }

    private synchronized void complete(String url, List<ImgView.Callback> waiters,
                                       CoverDisk.Entry entry, int generation) {
        if (pending.get(url) == waiters) pending.remove(url);
        if (generation != disk.generation()) entry = null;
        if (entry != null) memory.put(url, entry);
        Bitmap bitmap = entry == null ? null : entry.bitmap;
        if (!waiters.isEmpty()) Bg.ui(() -> {
            for (ImgView.Callback callback : waiters) callback.loaded(bitmap);
        });
    }

    public static void clear(Runnable done) {
        CoverLoader loader = instance;
        if (loader == null) {
            if (done != null) done.run();
            return;
        }
        Bg.fire(() -> {
            synchronized (loader) {
                loader.disk.clear();
                loader.memory.evictAll();
                loader.pending.clear();
            }
            if (done != null) Bg.ui(done);
        });
    }
}
