package com.shiyin.app.util;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Handler;
import android.os.Looper;
import android.text.TextPaint;
import android.util.LruCache;
import android.widget.ImageView;

import com.shiyin.app.net.Http;
import com.shiyin.app.model.Book;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 页面和通知共用封面缓存；同一 URL 的并发请求只下载一次。 */
public final class ImgView extends ImageView {
    private static final LruCache<String, Bitmap> CACHE = new LruCache<String, Bitmap>(8 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap bitmap) {
            // getAllocationByteCount 是 API19，Android 4.1 只有 getByteCount（API12）。
            return bitmap.getByteCount();
        }
    };
    private static final LruCache<String, Bitmap> PLACEHOLDERS =
            new LruCache<String, Bitmap>(2 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap bitmap) {
            return bitmap.getByteCount();
        }
    };
    private static final ExecutorService POOL = Executors.newFixedThreadPool(16);
    private static final Map<String, List<Callback>> WAITERS = new HashMap<>();
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private String current;
    private String currentTitle = "";
    private float radiusDp = 8f;

    public interface Callback { void loaded(Bitmap bitmap); }

    public ImgView(Context context) {
        super(context);
        setScaleType(ScaleType.CENTER_CROP);
        setBackgroundColor(Ui.BG3);
    }

    public ImgView radius(float dp) {
        radiusDp = dp;
        return this;
    }

    public void load(final String url) {
        load(url, "");
    }

    /** 有封面用封面，没有或拉取失败时用书名生成一张渐变占位封面，避免整屏灰块。 */
    public void load(Book book) {
        String url = book == null ? "" : book.cover;
        String title = book == null ? "" : book.title;
        load(url, title == null ? "" : title);
    }

    public void load(final String url, final String fallbackTitle) {
        if (url != null && url.equals(current) && currentTitle.equals(fallbackTitle) && getDrawable() != null) return;
        current = url;
        currentTitle = fallbackTitle;
        setImageDrawable(null);
        if (url == null || url.isEmpty()) {
            setImageBitmap(placeholder(fallbackTitle));
            return;
        }
        loadBitmap(url, new Callback() {
            @Override public void loaded(Bitmap bitmap) {
                if (!url.equals(current) || !currentTitle.equals(fallbackTitle)) return;
                setImageBitmap(bitmap != null ? bitmap : placeholder(fallbackTitle));
            }
        });
    }

    /** 按书名稳定生成渐变+标题占位封面，纯本地，不依赖网络。 */
    public static Bitmap placeholder(String title) {
        String name = title == null ? "" : title.trim();
        synchronized (PLACEHOLDERS) {
            Bitmap cached = PLACEHOLDERS.get(name);
            if (cached != null) return cached;
        }
        int w = 180, h = 240;
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565);
        Canvas canvas = new Canvas(bmp);
        int hash = name.hashCode();
        int hue = (hash & Integer.MAX_VALUE) % 6;
        int[][] pairs = {
                {0xFF2B4C7E, 0xFF4FD1C5}, {0xFF6B3FA0, 0xFFF5A524},
                {0xFF1F6E5C, 0xFF7FD8A4}, {0xFF9B3B4B, 0xFFF0A868},
                {0xFF2C5D8F, 0xFF8FB8DE}, {0xFF4A4A7A, 0xFFC28FD8}
        };
        int[] pair = pairs[hue];
        Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        bg.setShader(new LinearGradient(0, 0, w, h, pair[0], pair[1], Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, w, h, bg);

        String label = name.length() > 4 ? name.substring(0, 4) : name;
        if (label.length() == 0) label = "拾音";
        TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        text.setColor(0xFFFFFFFF);
        text.setFakeBoldText(true);
        float size = label.length() <= 2 ? 44f : 30f;
        text.setTextSize(size);
        float tw = text.measureText(label);
        float baseline = h / 2f + size / 3f;
        canvas.drawText(label, (w - tw) / 2f, baseline, text);
        synchronized (PLACEHOLDERS) { PLACEHOLDERS.put(name, bmp); }
        return bmp;
    }

    /**
     * 结果到达时即可调用；不等列表创建/刷新完成，后台预热缓存。
     * 与稍后 ImgView.load(url) 共用 WAITERS，同 URL 不会重复下载。
     */
    public static void prefetch(final String url) {
        if (url == null || url.length() == 0 || CACHE.get(url) != null) return;
        loadBitmap(url, new Callback() {
            @Override public void loaded(Bitmap bitmap) {
                // 只预热缓存；列表行创建后会从 CACHE 立即取图。
            }
        });
    }

    public static void prefetchBooks(List<Book> books) {
        if (books == null) return;
        for (Book book : books) {
            if (book != null) prefetch(book.cover);
        }
    }

    public static void loadBitmap(final String url, final Callback callback) {
        synchronized (WAITERS) {
            Bitmap cached = CACHE.get(url);
            if (cached != null) {
                final Bitmap result = cached;
                UI.post(new Runnable() {
                    @Override public void run() { callback.loaded(result); }
                });
                return;
            }
            List<Callback> pending = WAITERS.get(url);
            if (pending != null) {
                pending.add(callback);
                return;
            }
            pending = new ArrayList<>();
            pending.add(callback);
            WAITERS.put(url, pending);
        }
        POOL.execute(new Runnable() {
            @Override public void run() {
                // 先按原地址拉；若失败（常见于部分设备不信任源站证书链）且是 https，
                // 再退回 http 试一次（源站 80 端口通常直接提供图片且不强制跳转）。
                Bitmap bitmap = fetchBitmap(url);
                if (bitmap == null && url.startsWith("https://")) {
                    bitmap = fetchBitmap("http://" + url.substring("https://".length()));
                }
                final Bitmap result = bitmap;
                if (result != null) CACHE.put(url, result);
                final List<Callback> callbacks;
                synchronized (WAITERS) { callbacks = WAITERS.remove(url); }
                UI.post(new Runnable() {
                    @Override public void run() {
                        if (callbacks == null) return;
                        for (Callback waiter : callbacks) waiter.loaded(result);
                    }
                });
            }
        });
    }

    private static Bitmap fetchBitmap(String url) {
        Bitmap bitmap = null;
        try {
            // 用 once 而非带 4 次重试的 get：封面不值得重试，失败要快速落到 http 兜底
            Http.Resp response = Http.once(url, null);
            if (response.ok() && response.bytes != null && response.bytes.length > 0) {
                byte[] bytes = response.bytes;
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
                int sample = 1;
                while (Math.max(bounds.outWidth, bounds.outHeight) / sample > 512) sample *= 2;
                BitmapFactory.Options options = new BitmapFactory.Options();
                options.inSampleSize = sample;
                bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
            }
        } catch (Exception ignored) {
            // 封面失败不阻塞列表或播放。
        }
        return bitmap;
    }

    @Override protected void onDraw(Canvas canvas) {
        if (getDrawable() == null) {
            super.onDraw(canvas);
            return;
        }
        int save = canvas.save();
        float radius = Ui.dp(getContext(), radiusDp);
        android.graphics.Path path = new android.graphics.Path();
        path.addRoundRect(new RectF(0, 0, getWidth(), getHeight()), radius, radius,
                android.graphics.Path.Direction.CW);
        canvas.clipPath(path);
        super.onDraw(canvas);
        canvas.restoreToCount(save);
    }

    public static void clearCache() { CACHE.evictAll(); }
}
