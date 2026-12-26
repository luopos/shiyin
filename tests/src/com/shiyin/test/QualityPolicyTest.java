package com.shiyin.test;

import android.app.Instrumentation;
import android.os.Bundle;

import com.shiyin.app.lx.LxPluginManager;
import com.shiyin.app.store.Prefs;

import java.util.List;

/**
 * 音质策略：
 * 自动模式按音源声明顺序从最高档往下退；蜂窝偏好只影响蜂窝网络。
 * 仅装在测试设备。
 */
public final class QualityPolicyTest extends Instrumentation {
    private final StringBuilder results = new StringBuilder();

    private void check(boolean pass, String name) {
        if (!pass) throw new AssertionError(name);
        results.append("PASS ").append(name).append('\n');
        android.util.Log.i("QualityPolicyTest", "PASS " + name);
    }

    private static String script(String name, String qualitys) {
        return "// @name " + name + "\n// @version 1.0.0\n"
                + "lx.on('request', function(ev){ return ''; });\n"
                + "lx.send('inited', {sources:{kw:{name:'kw', qualitys:" + qualitys + "}}});\n";
    }

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        start();
    }

    @Override public void onStart() {
        super.onStart();
        Bundle out = new Bundle();
        String prevMode = null;
        String prevMobile = null;
        String prevDownload = null;
        LxPluginManager.Plugin plugin = null;
        try {
            Prefs.init(getTargetContext());
            LxPluginManager.init(getTargetContext());
            prevMode = Prefs.quality();
            prevMobile = Prefs.mobileQuality();
            prevDownload = Prefs.downloadQuality();

            // 1) 存储层：默认自动；非法值回落自动；蜂窝偏好只认 128/320。
            Prefs.setQuality("auto");
            check("auto".equals(Prefs.quality()), "默认音质策略是 auto");
            Prefs.setQuality("bogus");
            check("auto".equals(Prefs.quality()), "非法音质策略回落到 auto");
            Prefs.setQuality("320");
            check("320".equals(Prefs.quality()), "可固定 320 kbps");
            Prefs.setQuality("128");
            check("128".equals(Prefs.quality()), "可固定 128 kbps");

            Prefs.setMobileQuality("320");
            check("320".equals(Prefs.mobileQuality()), "蜂窝偏好可设为 320");
            Prefs.setMobileQuality("128");
            check("128".equals(Prefs.mobileQuality()), "蜂窝偏好可设为 128");
            Prefs.setMobileQuality("nonsense");
            check("128".equals(Prefs.mobileQuality()), "非法蜂窝偏好回落到 128");

            Prefs.setDownloadQuality("320");
            check("128".equals(Prefs.quality()) && "128".equals(Prefs.mobileQuality()), "离线设置不影响在线播放");
            check("320k".equals(LxPluginManager.qualityCandidates(null, Prefs.downloadQuality()).get(0)), "下载优先 320");
            Prefs.setQuality("auto");
            check("320".equals(Prefs.downloadQuality()), "在线设置不影响下载");
            Prefs.setDownloadQuality("auto");
            check("auto".equals(Prefs.downloadQuality()), "支持自动下载音质");
            Prefs.setDownloadQuality("invalid");
            check("128".equals(Prefs.downloadQuality()), "非法下载音质回落 128");

            // 2) 候选顺序：自动模式按音源声明顺序（最高档在前）往下退。
            Prefs.setQuality("auto");
            plugin = LxPluginManager.importScript(
                    script("QpAuto", "['flac','320k','128k']"));
            List<String> auto = LxPluginManager.qualityCandidates(
                    plugin.sources.optJSONObject("kw"));
            check(auto.get(0).equals("flac"), "自动模式先试音源声明的第一档（实际 " + auto.get(0) + "）");
            check(auto.contains("320k") && auto.contains("128k"),
                    "自动模式保留音源声明的其它档位 (actual=" + auto + ")");

            // 3) 固定 320：先试 320，再退 128，最后才是声明里的其它档。
            Prefs.setQuality("320");
            List<String> fixed = LxPluginManager.qualityCandidates(
                    plugin.sources.optJSONObject("kw"));
            check(fixed.get(0).equals("320k"), "固定 320 时先试 320k (actual=" + fixed.get(0) + ")");
            check(fixed.get(1).equals("128k"), "固定 320 时第二档是 128k (actual=" + fixed.get(1) + ")");
            check(fixed.indexOf("flac") > 1, "固定 320 时无损档排最后 (actual=" + fixed + ")");

            // 4) 固定 128：先试 128，再退 320。
            Prefs.setQuality("128");
            List<String> low = LxPluginManager.qualityCandidates(
                    plugin.sources.optJSONObject("kw"));
            check(low.get(0).equals("128k"), "固定 128 时先试 128k (actual=" + low.get(0) + ")");
            check(low.get(1).equals("320k"), "固定 128 时第二档是 320k (actual=" + low.get(1) + ")");

            // 5) 音源不声明音质时也要有候选可用。
            Prefs.setQuality("auto");
            plugin = LxPluginManager.importScript(script("QpNoQuality", "[]"));
            List<String> fallback = LxPluginManager.qualityCandidates(
                    plugin.sources.optJSONObject("kw"));
            check(!fallback.isEmpty(), "音源未声明音质时仍有候选 (" + fallback + ")");

            // 6) 蜂窝独立偏好必须覆盖 Wi-Fi 自动策略候选的起步顺序。
            Prefs.setQuality("auto");
            Prefs.setMobileQuality("128");
            List<String> mobileLow = LxPluginManager.qualityCandidates(
                    plugin.sources.optJSONObject("kw"));
            LxPluginManager.prioritizeForMobile(mobileLow, "128");
            check(mobileLow.get(0).equals("128k"),
                    "蜂窝 128 偏好优先 128k (actual=" + mobileLow + ")");
            Prefs.setMobileQuality("320");
            List<String> mobileHigh = LxPluginManager.qualityCandidates(
                    plugin.sources.optJSONObject("kw"));
            LxPluginManager.prioritizeForMobile(mobileHigh, "320");
            check(mobileHigh.get(0).equals("320k"),
                    "蜂窝 320 偏好优先 320k (actual=" + mobileHigh + ")");

            out.putString("result", results.toString());
            finish(0, out);
        } catch (Throwable t) {
            results.append("FAIL ").append(t).append('\n');
            android.util.Log.e("QualityPolicyTest", "FAIL", t);
            out.putString("result", results.toString());
            finish(1, out);
        } finally {
            if (plugin != null) {
                try { LxPluginManager.remove(plugin.id); } catch (Throwable ignored) { }
            }
            if (prevMode != null) {
                try { Prefs.setQuality(prevMode); } catch (Throwable ignored) { }
            }
            if (prevDownload != null) Prefs.setDownloadQuality(prevDownload);
            if (prevMobile != null) {
                try { Prefs.setMobileQuality(prevMobile); } catch (Throwable ignored) { }
            }
        }
    }
}
