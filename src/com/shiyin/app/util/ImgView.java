package com.shiyin.app.util;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.text.TextPaint;
import android.util.LruCache;
import android.widget.ImageView;

import com.shiyin.app.model.Book;

import java.util.List;

/** 页面和通知共用封面缓存；同一 URL 的并发请求只下载一次。 */
public final class ImgView extends ImageView {
    private static final LruCache<String, Bitmap> PLACEHOLDERS =
            new LruCache<String, Bitmap>(2 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap bitmap) {
            return bitmap.getByteCount();
        }
    };
    private long currentUntil;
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
        if (url != null && url.equals(current) && currentTitle.equals(fallbackTitle) && getDrawable() != null
                && System.currentTimeMillis() < currentUntil) return;
        current = url;
        currentUntil = 0;
        currentTitle = fallbackTitle;
        setImageDrawable(null);
        if (url == null || url.isEmpty()) {
            setImageBitmap(placeholder(fallbackTitle));
            return;
        }
        loadBitmap(url, new Callback() {
            @Override public void loaded(Bitmap bitmap) {
                if (!url.equals(current) || !currentTitle.equals(fallbackTitle)) return;
                currentUntil = CoverLoader.expiresAt(url, bitmap);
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
        loadBitmap(url, null);
    }

    public static void prefetchBooks(List<Book> books) {
        if (books == null) return;
        for (Book book : books) {
            if (book != null) prefetch(book.cover);
        }
    }

    public static void loadBitmap(final String url, final Callback callback) {
        CoverLoader.load(url, callback);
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

}
