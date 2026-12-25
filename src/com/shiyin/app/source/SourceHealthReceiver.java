package com.shiyin.app.source;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import com.shiyin.app.store.Prefs;
import com.shiyin.app.util.Bg;

/**
 * 定时源检测闹钟接收器：到期后在后台跑一轮真实播放测试。
 * 使用 goAsync 让系统保留进程，跑完再调用 finish。
 */
public final class SourceHealthReceiver extends BroadcastReceiver {

    public static final String ACTION = "com.shiyin.app.action.SOURCE_HEALTH_CHECK";
    private static final String TAG = "SourceHealth";

    @Override public void onReceive(Context context, Intent intent) {
        final Context app = context.getApplicationContext();
        final PendingResult pending = goAsync();
        Bg.fire(() -> {
            try {
                Prefs.init(app);
                SourceHealth.init(app);
                if (intent == null || !Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
                    if (SourceHealth.autoEnabled()) {
                        SourceHealth.runAuto();
                        Log.i(TAG, "定时检测完成: " + SourceHealth.lastSummary());
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "定时检测失败", t);
            } finally {
                pending.finish();
                SourceHealth.schedule(app);
            }
        });
    }
}
