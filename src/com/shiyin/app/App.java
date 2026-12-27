package com.shiyin.app;

import android.app.Application;

import com.shiyin.app.kid.KidMode;
import com.shiyin.app.source.Subscriptions;
import com.shiyin.app.store.Prefs;
import com.shiyin.app.util.Bg;
import com.shiyin.app.util.CoverLoader;

import java.net.CookieHandler;
import java.net.CookieManager;
import java.net.CookiePolicy;

/** 全局初始化。 */
public class App extends Application {

    @Override
    public void onCreate() {
        super.onCreate();
        CoverLoader.init(this);

        // 源站要会话（先访问列表页拿 cookie，再取详情），统一挂一个内存 cookie 罐
        CookieManager cm = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        CookieHandler.setDefault(cm);

        Prefs.init(this);
        Prefs.migrateSubscriptionSchema();
        // 青少年模式存储独立（shiyin_kid 文件），只管开关与密码，不影响书架进度。
        KidMode.init(this);
        // 源健康状态先加载，Sources 列表就会过滤掉已被屏蔽的源。
        com.shiyin.app.source.SourceHealth.init(this);
        // 订阅清单先用本地缓存注册：断网能用，启动也不用等网络。
        Subscriptions.reload();
        // 本地导入的洛雪音源单独注册，不写入在线订阅。
        com.shiyin.app.lx.LxPluginManager.init(this);
        // 自动屏蔽只针对洛雪渠道：把订阅源上遗留的自动屏蔽标记清掉（手动屏蔽保留）。
        try {
            com.shiyin.app.source.SourceHealth.releaseAutoBlockedSubscriptions();
        } catch (Throwable ignored) { }
        // 定时源检测：设闹钟；若距上次检测已超周期则启动后补一轮。
        com.shiyin.app.source.SourceHealth.schedule(this);
        // 缓存超过有效期的才在后台静默刷新一次，失败就算了，不打扰用户。
        Bg.fire(new Runnable() {
            @Override
            public void run() {
                try { Subscriptions.refreshStale(); } catch (Throwable ignored) { }
                if (com.shiyin.app.source.SourceHealth.isDue()) {
                    com.shiyin.app.source.SourceHealth.runAuto();
                }
            }
        });
    }
}
