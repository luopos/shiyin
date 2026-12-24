package com.shiyin.app.phone;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

import com.shiyin.app.compat.PendingIntents;
import com.shiyin.app.model.Book;
import com.shiyin.app.model.Chapter;
import com.shiyin.app.play.Player;
import com.shiyin.app.play.PlayerCardViews;
import com.shiyin.app.play.PlayerService;

/**
 * 手机桌面播放器小部件（AppWidget）。放在 phone 包下：TV 构建会排除 phone 包。
 *
 * <p>刷新方式：不用 updatePeriodMillis 定时唤醒（费电且有延迟），而是由 PlayerService
 * 在播放状态变化、切歌及播放进度推进时主动调用 {@link #refresh(Context)} 推送最新视图；
 * 用户把插件拖上桌面时的首次渲染由 onUpdate 完成。
 */
public class PlayerWidgetProvider extends AppWidgetProvider {

    private static long lastPushAt;

    @Override public void onUpdate(Context context, AppWidgetManager manager, int[] appWidgetIds) {
        if (appWidgetIds == null || appWidgetIds.length == 0) return;
        push(context, manager, appWidgetIds);
    }

    /** 供 PlayerService 通过反射调用（TV 包没有该类，PlayerService 已做异常兜底）。 */
    public static void refresh(Context context) {
        try {
            refreshInternal(context, false);
        } catch (Throwable ignored) {
        }
    }

    /** 立即强制刷新一次桌面小部件（不节流）。 */
    public static void refreshNow(Context context) {
        try {
            refreshInternal(context, true);
        } catch (Throwable ignored) {
        }
    }

    private static synchronized void refreshInternal(Context context, boolean force) {
        long now = android.os.SystemClock.elapsedRealtime();
        if (!force && now - lastPushAt < 3000) return;
        lastPushAt = now;
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        if (manager == null) return;
        int[] ids = manager.getAppWidgetIds(new ComponentName(context, PlayerWidgetProvider.class));
        if (ids == null || ids.length == 0) return;
        push(context, manager, ids);
    }

    private static void push(Context context, AppWidgetManager manager, int[] ids) {
        Player player = Player.get();
        Book book = player.book();
        Chapter chapter = player.chapter();
        String title = book == null ? "拾音 · 播放器" : book.title;
        String sub = chapter == null ? "选择有声书，或在播放后在此控制" : chapter.title;
        String status = PlayerCardViews.statusText(player.state(), player.message(),
                player.isPlaying(), player.position(), player.duration());

        RemoteViews views = PlayerCardViews.build(context, title, sub, status,
                player.playRequested(), currentCover(),
                openAppIntent(context),
                serviceAction(context, PlayerService.ACTION_PREV),
                serviceAction(context, PlayerService.ACTION_TOGGLE),
                serviceAction(context, PlayerService.ACTION_NEXT));
        if (views == null) return;
        try {
            manager.updateAppWidget(ids, views);
        } catch (Throwable ignored) {
            // 桌面启动器暂时不可达时忽略，下一次播放回调会再试。
        }
    }

    /** 桌面组件只拿已解码的封面：PlayerService 持有 artwork 但不对外暴露，这里直接由封面缓存路径取。 */
    private static android.graphics.Bitmap currentCover() {
        return cachedWidgetCover;
    }

    private static volatile android.graphics.Bitmap cachedWidgetCover;

    /** PlayerService 加载完封面后同步给桌面小部件。 */
    public static void setArtwork(String url, android.graphics.Bitmap bitmap) {
        cachedWidgetCover = bitmap;
    }

    private static PendingIntent openAppIntent(Context context) {
        Intent launch = null;
        try {
            Class<?> playerUi = Class.forName("com.shiyin.app.ui.PlayerActivity");
            if (Player.get().book() != null) {
                launch = new Intent().setClass(context, playerUi);
            }
        } catch (Throwable ignored) {
        }
        if (launch == null) launch = context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());
        if (launch == null) return null;
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(context, 0x77, launch, PendingIntents.updateCurrent());
    }

    private static PendingIntent serviceAction(Context context, String action) {
        Intent intent = new Intent(context, PlayerService.class).setAction(action);
        return PendingIntent.getService(context, action.hashCode(), intent, PendingIntents.updateCurrent());
    }
}
