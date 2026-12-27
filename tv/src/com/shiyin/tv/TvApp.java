package com.shiyin.tv;

import android.app.Application;

import com.shiyin.app.kid.KidMode;
import com.shiyin.app.source.Subscriptions;
import com.shiyin.app.store.Prefs;
import com.shiyin.app.util.Bg;
import com.shiyin.app.util.CoverLoader;

import java.net.CookieHandler;
import java.net.CookieManager;
import java.net.CookiePolicy;

/**
 * TV 版全局初始化：和手机版走同一套共享层，只是没有内置源。
 *
 * <p>顺序必须是 Prefs.init → 迁移 → reload → 后台刷新，别把网络放到启动前。
 */
public class TvApp extends Application {

    @Override
    public void onCreate() {
        super.onCreate();
        CoverLoader.init(this);

        // 源站有会话依赖（先列表页拿 cookie 再取详情），与手机版保持一致。
        CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        CookieHandler.setDefault(cookies);

        Prefs.init(this);
        // 青少年模式内核与手机版同一份实现，密码存独立的 shiyin_kid 文件。
        KidMode.init(this);
        try {
            Prefs.migrateSubscriptionSchema();
        } catch (Throwable ignored) {
            // 迁移失败不该拦住启动。
        }
        com.shiyin.app.source.SourceHealth.init(this);
        // 断网也能用：先把磁盘里的订阅注册成源，再在后台按周期静默刷新。
        Subscriptions.reload();
        if (android.os.Build.VERSION.SDK_INT >= 24) {
            initLxCompat(this);
        }
        // 自动屏蔽只针对洛雪渠道：清掉订阅源上遗留的自动屏蔽标记（手动屏蔽保留）。
        try {
            com.shiyin.app.source.SourceHealth.releaseAutoBlockedSubscriptions();
        } catch (Throwable ignored) {
            // 迁移失败不该拦住启动。
        }
        com.shiyin.app.source.SourceHealth.schedule(this);
        Bg.fire(new Runnable() {
            @Override
            public void run() {
                try {
                    Subscriptions.refreshStale();
                } catch (Throwable ignored) {
                    // 后台刷新失败保留旧缓存。
                }
                try {
                    if (com.shiyin.app.source.SourceHealth.isDue()) {
                        com.shiyin.app.source.SourceHealth.runAuto();
                    }
                } catch (Throwable ignored) {
                    // 源检测失败不影响启动
                }
            }
        });
    }

    @android.annotation.TargetApi(24)
    private static void initLxCompat(android.app.Application app) {
        com.shiyin.app.lx.LxPluginManager.init(app);
    }
}
