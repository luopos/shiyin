package com.shiyin.test;

import android.app.Instrumentation;
import android.content.Intent;
import android.os.Bundle;

import com.shiyin.app.model.Book;
import com.shiyin.app.model.Chapter;
import com.shiyin.app.source.Source;
import com.shiyin.app.source.SourceHealth;
import com.shiyin.app.source.SourceHealthReceiver;
import com.shiyin.app.source.SearchMatch;
import com.shiyin.app.source.Sources;
import com.shiyin.app.source.Subscriptions;
import com.shiyin.app.store.Prefs;

import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** 覆盖：添加订阅兼容落雪 JS、统一内容源列表、只按书名匹配+源优先级、源定时检测屏蔽/恢复。 */
public final class HealthSubTest extends Instrumentation {
    private final StringBuilder log = new StringBuilder();
    private ServerSocket server;
    private volatile boolean running;

    private void check(boolean ok, String name) {
        if (!ok) throw new AssertionError(name);
        log.append("PASS ").append(name).append('\n');
        android.util.Log.i("HealthSubTest", "PASS " + name);
    }

    private static String lxScript() {
        return "// @name JsSubSource\n"
                + "// @version 1.2.3\n"
                + "lx.on('request', function(ev){ return {url:'https://example.test/a.m4a'}; });\n"
                + "lx.send('inited', {sources:{kw:{name:'kw', qualitys:['128k']}}});\n";
    }

    private void startServer() throws Exception {
        server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        running = true;
        Thread t = new Thread(() -> {
            while (running) {
                try {
                    Socket s = server.accept();
                    try {
                        byte[] req = new byte[2048];
                        s.getInputStream().read(req);
                        String line = new String(req, StandardCharsets.ISO_8859_1).split("\r\n")[0];
                        boolean audio = line.contains("/audio.mp3");
                        byte[] body = audio ? "FAKE-AUDIO-CONTENT-0123456789".getBytes(StandardCharsets.UTF_8)
                                : lxScript().getBytes(StandardCharsets.UTF_8);
                        OutputStream out = s.getOutputStream();
                        out.write(("HTTP/1.1 200 OK\r\nContent-Length: " + body.length
                                + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
                        out.write(body);
                        out.flush();
                    } catch (Throwable ignored) {
                    } finally {
                        try { s.close(); } catch (Throwable ignored) { }
                    }
                } catch (Throwable e) {
                    if (!running) return;
                }
            }
        });
        t.setDaemon(true);
        t.start();
    }

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        start();
    }

    @Override public void onStart() {
        super.onStart();
        Prefs.init(getTargetContext());
        SourceHealth.init(getTargetContext());
        com.shiyin.app.lx.LxPluginManager.init(getTargetContext());
        try {
            SourceHealth.restoreAll();
            startServer();
            String base = "http://127.0.0.1:" + server.getLocalPort();
            String jsUrl = base + "/source.js";

            // 1. 只匹配书名 + 源优先级排序
            List<Book> raw = new ArrayList<>();
            raw.add(book("lx_kw", "无关书名", "关键词在作者"));
            raw.get(0).author = "三国";
            raw.add(book("lx_kw", "三国演义·第1集", ""));
            raw.add(book("源A", "三国之天下", ""));
            List<Book> onlyTitle = SearchMatch.filterTitle("三国", raw);
            check(onlyTitle.size() == 2, "只按书名匹配：作者含关键词的条目被过滤");
            List<String> order = new ArrayList<>();
            order.add("源A");
            order.add("lx_kw");
            List<Book> sorted = SearchMatch.sortBySourceOrder(onlyTitle, order);
            check("源A".equals(sorted.get(0).source) && "lx_kw".equals(sorted.get(1).source),
                    "源优先级：订阅源 源1 排在洛雪渠道之前");

            // 2. 添加订阅兼容落雪 JS 自动识别
            check(Subscriptions.looksLikeLxScript(lxScript(), jsUrl), "识别 .js 落雪脚本内容");
            check(!Subscriptions.looksLikeLxScript("{\"format\":\"shiyin-sources\",\"sources\":[]}", "x.json"),
                    "不把 JSON 订阅当脚本");
            String msg = Subscriptions.installAuto(jsUrl);
            check(msg.contains("JsSubSource"), "installAuto 识别并导入 JS: " + msg);
            check(Sources.byId("lx_kw") != null, "JS 订阅注册出洛雪渠道源");
            Source kwSource = Sources.byId("lx_kw");

            // 统一列表包含订阅和渠道；屏蔽后在 Sources.all() 中消失、恢复后回来
            boolean inInstalled = false;
            for (Source s : Sources.installed()) if (s.id().equals("lx_kw")) inInstalled = true;
            check(inInstalled, "统一内容源列表包含洛雪渠道");
            List<Subscriptions.ManageEntry> entries = Subscriptions.manageEntries();
            Subscriptions.ManageEntry lxEntry = null;
            for (Subscriptions.ManageEntry e : entries) {
                if ("lx".equals(e.kind)) lxEntry = e;
            }
            check(lxEntry != null, "管理订阅列表含洛雪脚本条目");
            // 刷新（本机 HTTP 脚本来源地址）
            Subscriptions.refreshEntry(lxEntry);
            check(Sources.byId("lx_kw") != null, "洛雪脚本条目可刷新");

            // 3. 源健康测试：能播的通过、不能播的自动屏蔽、恢复后再放出来
            Source okSource = fakeSource("test_ok_src", "正常源", base + "/audio.mp3", true);
            Source badSource = fakeSource("test_bad_src", "坏源", base + "/audio.mp3", false);
            Sources.setLocalSources(java.util.Arrays.asList(okSource, badSource));
            // 清掉上一轮测试可能留下的屏蔽标记，避免历史状态干扰断言。
            SourceHealth.restore(okSource.id());
            SourceHealth.restore(badSource.id());
            SourceHealth.restore("lx_bad");
            SourceHealth.restore("lx_recover");
            SourceHealth.restore("legacy_sub");

            SourceHealth.Result okRes = SourceHealth.testOne(okSource);
            check(okRes.ok, "健康检测：好源实测通过（含拉流首字节）");
            check(!SourceHealth.isBlocked(okSource.id()), "好源不被屏蔽");

            SourceHealth.Result badRes = SourceHealth.testOne(badSource);
            check(!badRes.ok, "健康检测：坏源实测失败（" + badRes.message + "）");
            // 自动屏蔽只针对洛雪渠道：这里的假源 id 不是 lx_ 前缀，不该被自动屏蔽
            check(!SourceHealth.isBlocked(badSource.id()),
                    "订阅源测不通也不自动屏蔽（只对洛雪渠道自动屏蔽）");
            check(SourceHealth.lastOk(badSource.id()) == false && SourceHealth.testAt(badSource.id()) > 0,
                    "订阅源仍记录检测结果供界面显示");
            boolean inAll = false;
            for (Source s : Sources.all()) if (s.id().equals(badSource.id())) inAll = true;
            check(inAll, "订阅源未测通仍留在 Sources.all()（首页/分类/搜索照常用）");

            // 洛雪渠道（lx_ 前缀）测不通仍要自动屏蔽
            Source badLx = fakeSource("lx_bad", "坏渠道", base + "/audio.mp3", false);
            Sources.setLocalSources(java.util.Arrays.asList(okSource, badLx));
            SourceHealth.Result badLxRes = SourceHealth.testOne(badLx);
            check(!badLxRes.ok, "健康检测：坏渠道实测失败（" + badLxRes.message + "）");
            check(SourceHealth.isBlocked(badLx.id()), "洛雪渠道测不通会被自动屏蔽");
            boolean inAllLx = false;
            for (Source s : Sources.all()) if (s.id().equals(badLx.id())) inAllLx = true;
            check(!inAllLx, "被屏蔽的洛雪渠道不再进入 Sources.all()（首页/分类/搜索）");
            boolean inInstalledLx = false;
            for (Source s : Sources.installed()) if (s.id().equals(badLx.id())) inInstalledLx = true;
            check(inInstalledLx, "被屏蔽渠道仍留在设置页内容源列表便于恢复");

            // 手动屏蔽 + 恢复（订阅源也允许手动屏蔽）
            SourceHealth.blockManual(okSource.id());
            check(SourceHealth.isBlocked(okSource.id()), "手动屏蔽生效");
            SourceHealth.restore(okSource.id());
            check(!SourceHealth.isBlocked(okSource.id()), "手动恢复生效");

            // 自动恢复：坏源改成可播后再测一次自动解除屏蔽
            final boolean[] allowBad = {false};
            Source recoverSource = new Source() {
                @Override public String id() { return "lx_recover"; }
                @Override public String name() { return "恢复渠道"; }
                @Override public boolean searchable() { return true; }
                @Override public List<Book> search(String kw, int page) {
                    List<Book> l = new ArrayList<>();
                    if (allowBad[0]) l.add(book(id(), "三国好", ""));
                    return l;
                }
                @Override public ChapterPage chapterPage(Book b, int page) {
                    ChapterPage cp = new ChapterPage();
                    Chapter c = new Chapter("第1集", base + "/audio.mp3");
                    c.id = "1";
                    cp.chapters.add(c);
                    cp.total = 1;
                    cp.meta = b;
                    return cp;
                }
                @Override public String audio(Chapter c) { return allowBad[0] ? c.url : ""; }
            };
            SourceHealth.testOne(recoverSource);
            check(SourceHealth.isBlocked(recoverSource.id()), "坏掉期间被自动屏蔽");
            allowBad[0] = true;
            SourceHealth.testOne(recoverSource);
            check(!SourceHealth.isBlocked(recoverSource.id()), "恢复能播后自动解除屏蔽");

            // 定时开关与周期设置、闹钟注册不抛异常
            SourceHealth.setAutoEnabled(true);
            SourceHealth.setIntervalMs(SourceHealth.INTERVAL_CHOICES_MS[0]);
            SourceHealth.schedule(getTargetContext());
            getTargetContext().sendBroadcast(new Intent(SourceHealthReceiver.ACTION)
                    .setPackage(getTargetContext().getPackageName()));
            SourceHealth.setAutoEnabled(false);
            SourceHealth.schedule(getTargetContext());
            check(!SourceHealth.autoEnabled(), "定时测试开关与调度可切换");

            // 定时检测只测洛雪渠道：testAll 返回的结果里不能出现订阅源
            List<Source> beforeTestAll = new ArrayList<>(Sources.installed());
            Sources.setLocalSources(java.util.Arrays.asList(
                    fakeSource("sub_only_src", "只测渠道用的订阅源", base + "/audio.mp3", true),
                    fakeSource("lx_only", "只测渠道", base + "/audio.mp3", true)));
            List<SourceHealth.Result> allResults = SourceHealth.testAll();
            boolean hasSub = false, hasLx = false;
            for (SourceHealth.Result r : allResults) {
                if ("sub_only_src".equals(r.sourceId)) hasSub = true;
                if ("lx_only".equals(r.sourceId)) hasLx = true;
            }
            check(hasLx && !hasSub, "testAll 只测洛雪渠道，不含订阅源");
            Sources.setLocalSources(beforeTestAll);

            // 升级迁移：订阅源上遗留的「自动屏蔽」标记要清掉，手动屏蔽保留
            Source legacy = fakeSource("legacy_sub", "遗留订阅源", base + "/audio.mp3", false);
            Sources.setLocalSources(java.util.Arrays.asList(legacy));
            SourceHealth.block(legacy.id(), "历史自动屏蔽", false);
            check(SourceHealth.isBlocked(legacy.id()), "构造出遗留的自动屏蔽状态");
            int released = SourceHealth.releaseAutoBlockedSubscriptions();
            check(released >= 1 && !SourceHealth.isBlocked(legacy.id()),
                    "升级后自动解除订阅源上遗留的自动屏蔽");
            SourceHealth.blockManual(legacy.id());
            SourceHealth.releaseAutoBlockedSubscriptions();
            check(SourceHealth.isBlocked(legacy.id()), "手动屏蔽的订阅源不被迁移解除");
            SourceHealth.restore(legacy.id());

            // 移除 JS 订阅条目
            Subscriptions.removeEntry(lxEntry);
            check(LxPluginManagerCount() == 0 || findJsGone(), "删除洛雪订阅条目后脚本被移除");
            log.append("TOTAL PASS\n");
            finish(0, bundle(log.toString()));
        } catch (Throwable t) {
            log.append("FAIL ").append(t).append('\n');
            android.util.Log.e("HealthSubTest", "FAIL", t);
            finish(1, bundle(log.toString()));
        } finally {
            running = false;
            if (server != null) try { server.close(); } catch (Throwable ignored) { }
            // 恢复测试前环境：恢复所有屏蔽、还原定时设置，再重新加载插件仓库与订阅
            SourceHealth.restoreAll();
            SourceHealth.setAutoEnabled(true);
            SourceHealth.setIntervalMs(SourceHealth.DEFAULT_INTERVAL_MS);
            try { com.shiyin.app.lx.LxPluginManager.init(getTargetContext()); } catch (Throwable ignored) { }
            try { Subscriptions.reload(); } catch (Throwable ignored) { }
        }
    }

    private boolean findJsGone() {
        for (Subscriptions.ManageEntry e : Subscriptions.manageEntries()) {
            if ("lx".equals(e.kind) && e.label.contains("JsSubSource")) return false;
        }
        return true;
    }

    private int LxPluginManagerCount() {
        return com.shiyin.app.lx.LxPluginManager.list().size();
    }

    private static Bundle bundle(String s) {
        Bundle b = new Bundle();
        b.putString("result", s);
        return b;
    }

    private static Book book(String src, String title, String author) {
        Book b = new Book(src, title, title);
        b.title = title;
        b.author = author;
        return b;
    }

    private static Source fakeSource(String id, String name, final String audioUrl, final boolean good) {
        return new Source() {
            @Override public String id() { return id; }
            @Override public String name() { return name; }
            @Override public boolean searchable() { return true; }
            @Override public List<Book> search(String kw, int page) {
                List<Book> l = new ArrayList<>();
                l.add(book(id, "三国测试", ""));
                return l;
            }
            @Override public ChapterPage chapterPage(Book b, int page) {
                ChapterPage cp = new ChapterPage();
                Chapter c = new Chapter("第1集", audioUrl);
                c.id = "1";
                cp.chapters.add(c);
                cp.total = 1;
                cp.meta = b;
                return cp;
            }
            @Override public String audio(Chapter c) {
                return good ? audioUrl : "";
            }
        };
    }
}
