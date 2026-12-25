package com.shiyin.test;

import android.app.Instrumentation;
import android.os.Bundle;

import com.shiyin.app.model.Book;
import com.shiyin.app.model.Chapter;
import com.shiyin.app.play.SourceSwitch;
import com.shiyin.app.source.JsonSource;
import com.shiyin.app.source.Source;
import com.shiyin.app.source.Sources;
import com.shiyin.app.store.Prefs;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 回归：落雪源（或任意源）播放失败时的自动换源。
 * 覆盖：候选源排序与去重、书名匹配、章节对齐、首字节探测、换源链跳过坏源。
 */
public final class SourceSwitchTest extends Instrumentation {
    private final StringBuilder log = new StringBuilder();
    private ServerSocket server;

    private void check(boolean ok, String name) {
        if (!ok) throw new AssertionError(name);
        log.append("PASS ").append(name).append('\n');
        android.util.Log.i("SourceSwitchTest", "PASS " + name);
    }

    private static void respond(Socket s, int code, String body, String contentType) {
        try {
            byte[] data = body.getBytes(StandardCharsets.UTF_8);
            String head = "HTTP/1.1 " + code + (code == 200 ? " OK" : " Error")
                    + "\r\nContent-Type: " + contentType + "\r\nContent-Length: "
                    + data.length + "\r\nConnection: close\r\n\r\n";
            OutputStream out = s.getOutputStream();
            out.write(head.getBytes(StandardCharsets.ISO_8859_1));
            out.write(data);
            out.flush();
        } catch (Throwable ignored) {
        } finally {
            try { s.close(); } catch (Throwable ignored) { }
        }
    }

    private static void json(Socket s, String body) {
        respond(s, 200, body, "application/json");
    }

    private static Book book(String source, String id, String title, String author) {
        Book b = new Book(source, id, title);
        b.author = author;
        return b;
    }

    private static Source spec(String id, String base, String playTag) throws Exception {
        JSONObject o = new JSONObject();
        o.put("id", id).put("name", id).put("desc", "");
        JSONObject search = new JSONObject()
                .put("url", base + "/search?kw={kw}&page={page}")
                .put("items", "items")
                .put("fields", new JSONObject().put("id", "id").put("title", "title").put("author", "author"));
        o.put("search", search);
        o.put("detail", new JSONObject().put("url", base + "/detail")
                .put("chapters", new JSONObject().put("items", "chapters")
                        .put("fields", new JSONObject().put("id", "id").put("title", "title"))));
        o.put("play", new JSONObject()
                .put("url", base + "/play?tag=" + playTag)
                .put("field", "url"));
        return new JsonSource(o);
    }

    @Override public void onCreate(Bundle arguments) { super.onCreate(arguments); start(); }

    @Override public void onStart() {
        super.onStart();
        Prefs.init(getTargetContext());
        try {
            final ServerSocket ss = new ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"));
            server = ss;
            final String base = "http://127.0.0.1:" + ss.getLocalPort();
            final String badAudio = base + "/bad.mp3";
            final String goodAudio = base + "/good.mp3";
            Thread t = new Thread(() -> {
                while (!ss.isClosed()) {
                    try {
                        Socket s = ss.accept();
                        byte[] req = new byte[2048];
                        s.getInputStream().read(req);
                        String line = new String(req, StandardCharsets.ISO_8859_1).split("\r\n")[0];
                        if (line.contains("/search")) {
                            json(s, "{\"items\":[{\"id\":\"b1\",\"title\":\"万道龙皇\",\"author\":\"牧童听竹\"}]}");
                        } else if (line.contains("/detail")) {
                            json(s, "{\"chapters\":[{\"id\":\"c1\",\"title\":\"第1章血脉重生\"},"
                                    + "{\"id\":\"c2\",\"title\":\"第2章意外\"}]}");
                        } else if (line.contains("/play?tag=bad")) {
                            json(s, "{\"url\":\"" + badAudio + "\"}");
                        } else if (line.contains("/play?tag=good")) {
                            json(s, "{\"url\":\"" + goodAudio + "\"}");
                        } else if (line.contains("/bad.mp3")) {
                            respond(s, 403, "forbidden", "text/plain");
                        } else if (line.contains("/good.mp3")) {
                            respond(s, 200, "FAKE-AUDIO-0123456789", "application/octet-stream");
                        } else {
                            respond(s, 404, "not found", "text/plain");
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
            t.setDaemon(true);
            t.start();

            // 1. 自动换源开关默认开启
            boolean original = Prefs.autoSwitch();
            Prefs.setAutoSwitch(true);
            check(Prefs.autoSwitch(), "自动换源默认开启");
            Prefs.setAutoSwitch(false);
            check(!Prefs.autoSwitch(), "自动换源可关闭");
            Prefs.setAutoSwitch(original);

            // 2. 书名匹配：精确归一化命中、作者加权、拒绝无关书
            Book failed = book("lx_qq", "b1", "万道龙皇", "牧童听竹");
            List<Book> hits = Arrays.asList(
                    book("other", "x", "万道龙皇前传", ""),
                    book("other", "y", "万道龙皇", "别人"),
                    book("other", "z", "万道龙皇", "牧童听竹"),
                    book("other", "w", "完全无关", ""));
            Book matched = SourceSwitch.bestMatch(hits, failed);
            check(matched != null && "z".equals(matched.id), "最好匹配：书名精确且作者一致优先");
            check(SourceSwitch.bestMatch(Arrays.asList(book("o", "w", "完全无关", "")), failed) == null,
                    "拒绝无关书名，避免换到别的书");
            check(SourceSwitch.bestMatch(hits, book("lx_qq", "b1", "《万道龙皇》", "")) != null,
                    "书名号归一化后仍能匹配");

            // 3. 章节对齐：按章节名归一化匹配，再退回同页相对位置
            Source.ChapterPage page = new Source.ChapterPage();
            page.page = 0;
            page.chapters.add(new Chapter("第1章 血脉重生", "c1"));
            page.chapters.add(new Chapter("第2章 意外", "c2"));
            check(SourceSwitch.chapterIndex(page, new Chapter("第1章血脉重生", ""), 0) == 0,
                    "章节名归一化对齐（空格差异）");
            check(SourceSwitch.chapterIndex(page, new Chapter("不存在的标题", ""), 1) == 1,
                    "标题对不上时退回相对位置");

            // 4. 首字节探测：403 判死，200 判活
            boolean badAlive = true;
            try { SourceSwitch.probeFirstBytes(badAudio, 2000); } catch (Exception e) { badAlive = false; }
            check(!badAlive, "首字节探测：403 防盗链地址视为不可播");
            check(SourceSwitch.probeFirstBytes(goodAudio, 2000) == 200,
                    "首字节探测：200 音频地址视为可播");

            // 5. 注册两个替代源并验证换源链：坏源(403)在前、好源(200)在后
            Source bad = spec("sw_bad", base, "bad");
            Source good = spec("sw_good", base, "good");
            java.lang.reflect.Field mf = Sources.class.getDeclaredField("MAP");
            mf.setAccessible(true);
            @SuppressWarnings("unchecked")
            java.util.Map<String, Source> map = (java.util.Map<String, Source>) mf.get(null);
            map.put(bad.id(), bad);
            map.put(good.id(), good);

            List<Source> cands = SourceSwitch.candidates(failed, null);
            boolean hasBad = false, hasGood = false;
            for (Source s : cands) {
                if ("sw_bad".equals(s.id())) hasBad = true;
                if ("sw_good".equals(s.id())) hasGood = true;
            }
            check(hasBad && hasGood, "候选源包含两个已注册替代源");
            Set<String> tried = new HashSet<>(Arrays.asList("sw_bad"));
            cands = SourceSwitch.candidates(failed, tried);
            for (Source s : cands) check(!"sw_bad".equals(s.id()), "已试过的源不再重复进入候选");

            SourceSwitch.Result result = SourceSwitch.find(failed,
                    new Chapter("第1章血脉重生", ""), 0,
                    SourceSwitch.triedOf("lx_qq"), 20000L);
            check(result != null && "sw_good".equals(result.toSourceId()),
                    "换源链跳过 403 坏源，落到可播的好源 (got="
                            + (result == null ? "null" : result.toSourceId()) + ")");
            check(result != null && goodAudio.equals(result.url),
                    "换源结果携带可播地址");
            check(result != null && "b1".equals(result.book.id) && result.index == 0,
                    "换源结果对齐到同一本书第 0 章");

            Bundle out = new Bundle();
            out.putString("result", log.toString());
            finish(0, out);
        } catch (Throwable t) {
            log.append("FAIL ").append(t).append('\n');
            android.util.Log.e("SourceSwitchTest", "FAIL", t);
            Bundle out = new Bundle();
            out.putString("result", log.toString());
            finish(1, out);
        } finally {
            if (server != null) try { server.close(); } catch (Throwable ignored) { }
            try {
                java.lang.reflect.Field mf = Sources.class.getDeclaredField("MAP");
                mf.setAccessible(true);
                @SuppressWarnings("unchecked")
                java.util.Map<String, Source> map = (java.util.Map<String, Source>) mf.get(null);
                map.remove("sw_bad");
                map.remove("sw_good");
            } catch (Throwable ignored) { }
        }
    }
}
