package com.shiyin.tv;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.Build;
import com.shiyin.app.util.ImgView;
import com.shiyin.app.util.CoverLoader;
import android.widget.ImageView;

import com.shiyin.app.util.Ui;

/** 大屏封面视图，和播放器、通知共用磁盘与内存缓存。 */
public final class TvCover extends ImageView {
    private long currentUntil;
    private String current;
    private String currentTitle = "";
    private final float radiusDp = 8f;

    public TvCover(Context context) {
        super(context);
        setScaleType(ScaleType.CENTER_CROP);
        setBackgroundColor(Ui.BG3);
    }

    public static void prefetchBooks(java.util.List<com.shiyin.app.model.Book> books) {
        ImgView.prefetchBooks(books);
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
        if (url != null && url.equals(current) && currentTitle.equals(fallbackTitle) && getDrawable() != null
                && System.currentTimeMillis() < currentUntil) return;
        current = url;
        currentUntil = 0;
        currentTitle = fallbackTitle;
        setImageDrawable(null);
        if (url == null || url.length() == 0) {
            setImageBitmap(ImgView.placeholder(fallbackTitle));
            return;
        }
        ImgView.loadBitmap(url, bitmap -> {
            if (url.equals(current) && currentTitle.equals(fallbackTitle)) {
                currentUntil = CoverLoader.expiresAt(url, bitmap);
                setImageBitmap(bitmap != null ? bitmap : ImgView.placeholder(fallbackTitle));
            }
        });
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
