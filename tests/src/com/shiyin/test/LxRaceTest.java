package com.shiyin.test;

import android.app.Instrumentation;
import android.os.Bundle;

import com.shiyin.app.lx.LxPlatformSearch;
import com.shiyin.app.lx.LxPluginManager;
import com.shiyin.app.source.Source;
import com.shiyin.app.source.Sources;

import java.util.ArrayList;
import java.util.List;

/** 验证洛雪渠道短名、按平台去重、以及多源竞速谁先返回有效地址就用谁。仅装在测试设备。 */
public final class LxRaceTest extends Instrumentation {
    private final StringBuilder results = new StringBuilder();

    private void check(boolean pass, String name) {
        if (!pass) throw new AssertionError(name);
        results.append("PASS ").append(name).append('\n');
        android.util.Log.i("LxRaceTest", "PASS " + name);
    }

    private static String script(String tag, String url, long delayMs) {
        return "// @name " + tag + "\n"
                + "// @version 1.0.0\n"
                + "lx.on('request', function(ev){\n"
                + "  if (ev && ev.action === 'musicUrl') {\n"
                + "    return new Promise(function(resolve){\n"
                + "      setTimeout(function(){ resolve('" + url + "'); }, " + delayMs + ");\n"
                + "    });\n"
                + "  }\n"
                + "  return {status:200, body:'{}'};\n"
                + "});\n"
                + "lx.send('inited', {sources:{kw:{name:'kw', qualitys:['128k','320k']}}});\n";
    }

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        start();
    }

    @Override public void onStart() {
        super.onStart();
        try {
            LxPluginManager.init(getTargetContext());
            // 1. 短渠道名
            check("酷我".equals(LxPlatformSearch.shortLabel("kw")), "shortLabel kw=酷我");
            check("QQ音乐".equals(LxPlatformSearch.shortLabel("tx")), "shortLabel tx=QQ音乐");
            check("网易云".equals(LxPlatformSearch.shortLabel("wy")), "shortLabel wy=网易云");
            check("喜马拉雅".equals(LxPlatformSearch.shortLabel("xm")), "shortLabel xm=喜马拉雅");
            check("未知平台".equals(LxPlatformSearch.shortLabel("未知平台")), "shortLabel fallback");

            // 隔离设备上已有的脚本，避免干扰竞速结果
            List<LxPluginManager.Plugin> preExisting = LxPluginManager.list();
            // 注意：setEnabled 会就地改写 Plugin.enabled，必须先记下原始开关状态，
            // 否则收尾时按 p.enabled 判断会以为「原本就是关的」，把用户脚本永久停用。
            java.util.List<String> wasEnabledIds = new ArrayList<>();
            for (LxPluginManager.Plugin p : preExisting) {
                if (p.enabled) {
                    wasEnabledIds.add(p.id);
                    LxPluginManager.setEnabled(p.id, false);
                }
            }
            LxPluginManager.Plugin slow = null;
            LxPluginManager.Plugin fast = null;
            try {
                slow = LxPluginManager.importScript(script("SlowSrc", "https://slow.test/b.m4a", 1500));
                fast = LxPluginManager.importScript(script("FastSrc", "https://fast.test/a.m4a", 0));

                // 2. 按平台去重：同一 kw 渠道只注册一个 Source，短名，且注明 2 个脚本竞速
                List<Source> kwSources = new ArrayList<>();
                for (Source s : Sources.all()) {
                    if ("lx_kw".equals(s.id())) kwSources.add(s);
                }
                check(kwSources.size() == 1, "dedup by platform: exactly one lx_kw");
                check("酷我".equals(kwSources.get(0).name()), "channel name is short: 酷我");
                check(kwSources.get(0).desc().contains("2 个脚本竞速"),
                        "desc shows 2 scripts racing (actual=" + kwSources.get(0).desc() + ")");

                // 3. 多源竞速：快的先返回有效地址就赢，不等慢的
                long t0 = System.currentTimeMillis();
                String url = LxPluginManager.playRace("kw", "{}");
                long cost = System.currentTimeMillis() - t0;
                check("https://fast.test/a.m4a".equals(url), "race picks fast valid url: " + url);
                check(cost < 1400, "race did not wait for slow script (cost=" + cost + "ms)");
            } finally {
                if (slow != null) LxPluginManager.remove(slow.id);
                if (fast != null) LxPluginManager.remove(fast.id);
                for (String id : wasEnabledIds) LxPluginManager.setEnabled(id, true);
            }
            Bundle out = new Bundle();
            out.putString("result", results.toString());
            finish(0, out);
        } catch (Throwable t) {
            results.append("FAIL ").append(t.toString()).append('\n');
            android.util.Log.e("LxRaceTest", "FAIL", t);
            Bundle out = new Bundle();
            out.putString("result", results.toString());
            finish(1, out);
        }
    }
}
