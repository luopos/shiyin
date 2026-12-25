package com.shiyin.test;

import android.app.Instrumentation;
import android.os.Bundle;

import com.shiyin.app.model.Book;
import com.shiyin.app.source.ChapterRepository;
import com.shiyin.app.source.JsonSource;
import com.shiyin.app.source.Source;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/** 回归：本地目录规则接口一次返回整本（大于 50 条）时，App 自动按页本地切片且跨页不重复。 */
public final class ChapterSlicingTest extends Instrumentation {
    private final StringBuilder results = new StringBuilder();

    private void check(boolean pass, String name) {
        if (!pass) throw new AssertionError(name);
        results.append("PASS ").append(name).append('\n');
    }

    private static void respondJson(Socket s, String json) {
        try {
            byte[] data = json.getBytes(StandardCharsets.UTF_8);
            String head = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: "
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

    @Override public void onCreate(Bundle arguments) { super.onCreate(arguments); start(); }

    @Override public void onStart() {
        super.onStart();
        ServerSocket server = null;
        try {
            final ServerSocket ss = new ServerSocket(0, 8, java.net.InetAddress.getByName("127.0.0.1"));
            server = ss;
            final StringBuilder body = new StringBuilder("{\"chapters\":[");
            for (int i = 1; i <= 120; i++) {
                if (i > 1) body.append(',');
                body.append("{\"id\":\"c").append(i).append("\",\"title\":\"第")
                        .append(i).append("集\",\"duration\":180}");
            }
            body.append("]}");
            final String json = body.toString();
            Thread serverThread = new Thread(new Runnable() {
                @Override public void run() {
                    while (!ss.isClosed()) {
                        try {
                            Socket s = ss.accept();
                            try { s.getInputStream().read(new byte[512]); } catch (Throwable ignored) { }
                            respondJson(s, json);
                        } catch (Throwable e) {
                            return;
                        }
                    }
                }
            });
            serverThread.setDaemon(true);
            serverThread.start();

            JSONObject spec = new JSONObject();
            spec.put("id", "slice_test").put("name", "整本目录测试").put("desc", "");
            JSONObject paged = new JSONObject()
                    .put("url", "http://127.0.0.1:" + ss.getLocalPort() + "/unused")
                    .put("items", "chapters")
                    .put("rules", new JSONArray().put(new JSONObject()
                            .put("type", "json")
                            .put("url", "http://127.0.0.1:" + ss.getLocalPort() + "/chapters/{id}?page={page}")
                            .put("items", "chapters")
                            .put("fields", new JSONObject().put("id", "id").put("title", "title").put("duration", "duration"))));
            spec.put("detail", new JSONObject().put("url", "http://127.0.0.1:" + ss.getLocalPort() + "/detail")
                    .put("chapters", new JSONObject().put("paged", paged)));
            Source src = new JsonSource(spec);
            java.lang.reflect.Field mf = com.shiyin.app.source.Sources.class.getDeclaredField("MAP");
            mf.setAccessible(true);
            @SuppressWarnings("unchecked")
            java.util.Map<String, Source> map = (java.util.Map<String, Source>) mf.get(null);
            map.put(src.id(), src);
            Book book = new Book(src.id(), "book1", "测试书");

            Source.ChapterPage p0 = src.chapterPage(book, 0);
            check(p0.chapters.size() == 50 && p0.total == 120 && p0.hasMore,
                    "整本目录第 0 页切出 50 条、total=120、hasMore=true");
            Source.ChapterPage p1 = src.chapterPage(book, 1);
            check(p1.chapters.size() == 50 && "c51".equals(p1.chapters.get(0).id) && p1.total == 120,
                    "整本目录第 1 页从 c51 开始、与第 0 页不重复");
            Source.ChapterPage p2 = src.chapterPage(book, 2);
            check(p2.chapters.size() == 20 && !p2.hasMore && p2.total == 120,
                    "整本目录最后一页 20 条、hasMore=false");

            Source.ChapterPage repoP1 = ChapterRepository.refresh(book, 1);
            check(repoP1.chapters.size() == 50 && "c51".equals(repoP1.chapters.get(0).id),
                    "ChapterRepository 分页校验通过且跨页正确");

            Bundle out = new Bundle();
            out.putString("result", results.toString());
            finish(0, out);
        } catch (Throwable t) {
            results.append("FAIL ").append(t).append('\n');
            android.util.Log.e("ChapterSlicingTest", "FAIL", t);
            Bundle out = new Bundle();
            out.putString("result", results.toString());
            finish(1, out);
        } finally {
            if (server != null) try { server.close(); } catch (Throwable ignored) { }
            try {
                java.lang.reflect.Field mf = com.shiyin.app.source.Sources.class.getDeclaredField("MAP");
                mf.setAccessible(true);
                @SuppressWarnings("unchecked")
                java.util.Map<String, Source> map = (java.util.Map<String, Source>) mf.get(null);
                map.remove("slice_test");
            } catch (Throwable ignored) { }
        }
    }
}
