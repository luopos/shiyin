package com.shiyin.tv;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.Build;
import com.shiyin.app.util.ImgView;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;

import com.shiyin.app.net.Http;
import com.shiyin.app.util.Ui;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * TV 版封面控件。
 *
 * <p>不复用手机版 util.ImgView：那边 sizeOf 用了 API19 的 getAllocationByteCount()
 * 和 LruCache（API12 没问题，但 sizeOf 会在 API16 上直接崩），TV 端要 minSdk16 干净。
 * 这里的缓存按 rowBytes*height 计大小，全 API1 可用。
 */
public final class TvCover extends ImageView {

    private static final LruCache<String, Bitmap> CACHE =
            new LruCache<String, Bitmap>(6 * 1024 * 1024) {
                @Override
                protected int sizeOf(String key, Bitmap bitmap) {
                    return bitmap.getRowBytes() * bitmap.getHeight();
                }
            };
    // 搜索列表与书架可能同时展示多张封面；扩大并发下载数，避免队列排队导致封面迟迟不出现。
    private static final ExecutorService POOL = Executors.newFixedThreadPool(16);
    private interface Callback {
        void onLoaded(Bitmap bitmap);
    }

    private static final java.util.Map<String, java.util.List<Callback>> WAITERS =
            new java.util.HashMap<String, java.util.List<Callback>>();
    private static final Handler UI = new Handler(Looper.getMainLooper());

    private String current;
    private String currentTitle = "";
    private final float radiusDp = 8f;

    public TvCover(Context context) {
        super(context);
        setScaleType(ScaleType.CENTER_CROP);
        setBackgroundColor(Ui.BG3);
    }

    /** 结果到达时立即预热；load 同 URL 会订阅同一任务，不会重复下载。 */
    public static void prefetchBooks(java.util.List<com.shiyin.app.model.Book> books) {
        if (books == null) return;
        for (com.shiyin.app.model.Book book : books) {
            if (book == null) continue;
            loadBitmap(book.cover, null);
        }
    }

    private static void loadBitmap(final String url, final Callback callback) {
        if (url == null || url.length() == 0) return;
        final Bitmap cached;
        synchronized (WAITERS) {
            // 缓存检查和任务注册共用锁，避免下载完成时又启动重复任务。
            cached = CACHE.get(url);
            if (cached == null) {
                java.util.List<Callback> callbacks = WAITERS.get(url);
                if (callbacks != null) {
                    if (callback != null) callbacks.add(callback);
                    return;
                }
                callbacks = new java.util.ArrayList<Callback>();
                if (callback != null) callbacks.add(callback);
                WAITERS.put(url, callbacks);
            }
        }
        if (cached != null) {
            if (callback != null) {
                UI.post(new Runnable() {
                    @Override public void run() {
                        callback.onLoaded(cached);
                    }
                });
            }
            return;
        }
        POOL.execute(new Runnable() {
            @Override public void run() {
                // 先按原地址拉；失败（如设备不信任源站证书链）且是 https 时退回 http 再试一次。
                Bitmap bitmap = fetch(url);
                if (bitmap == null && url.startsWith("https://")) {
                    bitmap = fetch("http://" + url.substring("https://".length()));
                }
                final Bitmap result = bitmap;
                final java.util.List<Callback> callbacks;
                synchronized (WAITERS) {
                    if (result != null) CACHE.put(url, result);
                    callbacks = WAITERS.remove(url);
                }
                if (callbacks != null && !callbacks.isEmpty()) {
                    UI.post(new Runnable() {
                        @Override public void run() {
                            for (Callback waiter : callbacks) waiter.onLoaded(result);
                        }
                    });
                }
            }
        });
    }

    public void load(final String url) {
        load(url, "");
    }

    /** 有封面用封面，没有或拉取失败时用书名生成渐变占位封面。 */
    public void load(com.shiyin.app.model.Book book) {
        String url = book == null ? "" : book.cover;
        String title = book == null ? "" : book.title;
        load(url, title == null ? "" : title);
    }

    public void load(final String url, final String fallbackTitle) {
        if (url != null && url.equals(current) && currentTitle.equals(fallbackTitle) && getDrawable() != null) return;
        current = url;
        currentTitle = fallbackTitle;
        setImageDrawable(null);
        if (url == null || url.length() == 0) {
            setImageBitmap(ImgView.placeholder(fallbackTitle));
            return;
        }
        Bitmap cached = CACHE.get(url);
        if (cached != null) {
            setImageBitmap(cached);
            return;
        }
        loadBitmap(url, new Callback() {
            @Override
            public void onLoaded(Bitmap bitmap) {
                if (!url.equals(current) || !currentTitle.equals(fallbackTitle)) return;
                setImageBitmap(bitmap != null ? bitmap : ImgView.placeholder(fallbackTitle));
            }
        });
    }

    private static Bitmap fetch(String url) {
        Bitmap bitmap = null;
        try {
            // 封面失败不该重试 4 次，用 once。
            Http.Resp r = Http.once(url, null);
            byte[] data = r.bytes;
            if (r.ok() && data != null && data.length > 0) {
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
                int sample = 1;
                while (Math.max(bounds.outWidth, bounds.outHeight) / sample > 640) sample *= 2;
                BitmapFactory.Options options = new BitmapFactory.Options();
                options.inSampleSize = sample;
                bitmap = BitmapFactory.decodeByteArray(data, 0, data.length, options);
            }
        } catch (Throwable ignored) {
            // 断网、403、坏图都只是没封面，不影响列表。
        }
        return bitmap;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (getDrawable() == null || Build.VERSION.SDK_INT < 18) {
            super.onDraw(canvas);
            return;
        }
        int save = canvas.save();
        float r = Ui.dp(getContext(), radiusDp);
        Path path = new Path();
        path.addRoundRect(new RectF(0, 0, getWidth(), getHeight()), r, r, Path.Direction.CW);
        canvas.clipPath(path);
        super.onDraw(canvas);
        canvas.restoreToCount(save);
    }
}
