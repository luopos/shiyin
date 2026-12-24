package com.shiyin.app.play;

import android.app.PendingIntent;
import android.content.Context;
import android.graphics.Bitmap;
import android.widget.RemoteViews;

import com.shiyin.app.util.Ui;

/**
 * 自定义播放器卡片（RemoteViews）：通知栏与桌面小部件共用同一套外观。
 *
 * <p>为什么自己做卡片：部分 ROM（如 MIUI）会把系统 MediaStyle 媒体通知强行渲染成
 * 透明背景模板，标题和进度透出壁纸、按钮也看不清。自定义 RemoteViews 自带
 * 不透明深色圆角背景（#FF171B22）与固定白字/橙色状态/实心按钮，不依赖系统配色。
 *
 * <p>兼容性：PlayerService 在手机包（com.shiyin.app.R）和 TV 包（com.shiyin.tv.R）
 * 共享，因此布局与 id 全部按 context.getPackageName() 反射解析；解析不到时返回 null，
 * 由调用方回退到系统标准 MediaStyle 通知，保证极端环境下通知仍然可用。
 */
public final class PlayerCardViews {

    private PlayerCardViews() {
    }

    /**
     * 构建卡片 RemoteViews。pauseAction 表示当前按钮应显示「暂停」还是「播放」。
     * open 为空时卡片本身不设点击事件；按钮 PendingIntent 可安全传 null（跳过绑定）。
     */
    public static RemoteViews build(Context context, String title, String sub, String status,
                                    boolean pauseAction, Bitmap artwork, PendingIntent open,
                                    PendingIntent prev, PendingIntent toggle, PendingIntent next) {
        int layoutId = resId(context, "layout", "player_card");
        if (layoutId == 0) return null;
        try {
            RemoteViews views = new RemoteViews(context.getPackageName(), layoutId);
            String[] names = {"pc_title", "pc_sub", "pc_status", "pc_cover",
                    "pc_play", "pc_prev", "pc_next", "pc_root"};
            int[] ids = new int[names.length];
            for (int i = 0; i < names.length; i++) {
                ids[i] = resId(context, "id", names[i]);
            }
            for (int id : ids) if (id == 0) return null;

            views.setTextViewText(ids[0], title == null || title.length() == 0 ? "拾音" : title);
            views.setTextViewText(ids[1], sub == null || sub.length() == 0 ? " " : sub);
            views.setTextViewText(ids[2], status == null || status.length() == 0 ? " " : status);

            int playIcon = resId(context, "drawable", pauseAction ? "np_pause_dark" : "np_play_dark");
            if (playIcon != 0) views.setImageViewResource(ids[4], playIcon);

            int coverId = resId(context, "drawable", "np_cover_default");
            if (artwork != null) {
                Bitmap scaled = scaleDown(artwork, 240);
                if (scaled != null) views.setImageViewBitmap(ids[3], scaled);
                else if (coverId != 0) views.setImageViewResource(ids[3], coverId);
            } else if (coverId != 0) {
                views.setImageViewResource(ids[3], coverId);
            }

            if (open != null) {
                views.setOnClickPendingIntent(ids[7], open);
                views.setOnClickPendingIntent(ids[3], open);
            }
            if (prev != null) views.setOnClickPendingIntent(ids[5], prev);
            if (toggle != null) views.setOnClickPendingIntent(ids[4], toggle);
            if (next != null) views.setOnClickPendingIntent(ids[6], next);
            return views;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 从 Player 当前状态拼一行状态/进度文案（与通知原有口径一致）。 */
    public static String statusText(int state, String message, boolean playing,
                                    int position, int duration) {
        String text;
        switch (state) {
            case Player.LOADING: text = message == null || message.length() == 0 ? "缓冲中" : message; break;
            case Player.ERROR: text = "播放失败，点卡片重试"; break;
            default: text = playing ? "正在播放" : "已暂停"; break;
        }
        if (duration > 0) text += " · " + Ui.timeMs(position) + " / " + Ui.timeMs(duration);
        return text;
    }

    /** 限制封面的像素尺寸，防止 RemoteViews 跨进程 Binder 超过 1MB 上限。 */
    private static Bitmap scaleDown(Bitmap src, int maxPx) {
        try {
            int w = src.getWidth(), h = src.getHeight();
            if (w <= 0 || h <= 0) return null;
            if (w <= maxPx && h <= maxPx) return src;
            float scale = maxPx / (float) Math.max(w, h);
            int nw = Math.max(1, Math.round(w * scale));
            int nh = Math.max(1, Math.round(h * scale));
            return Bitmap.createScaledBitmap(src, nw, nh, true);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 按包名反射读取 R 字段（自动适配手机 com.shiyin.app.R 与 TV com.shiyin.tv.R）。 */
    private static int resId(Context context, String type, String name) {
        try {
            Class<?> rClass = Class.forName(context.getPackageName() + ".R$" + type);
            return rClass.getField(name).getInt(null);
        } catch (Throwable ignored) {
            return 0;
        }
    }
}
