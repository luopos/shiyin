package com.shiyin.app.util;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;

/** 当前网络类型；Android 4.x 到新版本统一走兼容的 NetworkInfo API。 */
public final class NetworkType {

    private NetworkType() {
    }

    /** true 表示 Wi-Fi；无法判断网络类型时返回 false，按蜂窝偏好节省流量。 */
    public static boolean isWifi(Context context) {
        if (context == null) return false;
        try {
            ConnectivityManager manager = (ConnectivityManager)
                    context.getApplicationContext().getSystemService(Context.CONNECTIVITY_SERVICE);
            if (manager == null) return false;
            NetworkInfo info = manager.getActiveNetworkInfo();
            return info != null && info.isConnected()
                    && info.getType() == ConnectivityManager.TYPE_WIFI;
        } catch (SecurityException denied) {
            return false;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }
}
