package com.shiyin.test;

import android.app.Instrumentation;
import android.os.Bundle;

import com.shiyin.app.lx.LxPluginManager;
import com.shiyin.app.store.Prefs;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** 验证洛雪音源音质自适应：320k 不支持/拉流失败时自动回退 128k 或 flac。仅装在测试设备。 */
public final class QualityAdaptiveTest extends Instrumentation {
    private final StringBuilder results = new StringBuilder();
    private volatile int q320Calls;
    private volatile int q128Calls;
    private volatile int flacCalls;

    private void check(boolean pass, String name) {
        if (!pass) throw new AssertionError(name);
        results.append("PASS ").append(name).append('\n');
    }

    private static String script(String name, String audioUrl, String flacUrl, String badUrl,
                                 String qualitys) {
        return "// @name " + name + "\n// @version 1.0.0\n"
                + "lx.on('request', function(ev){\n"
                + "  var t = ev.info && ev.info.type;\n"
                + "  if (t === '320k') {\n"
                + (badUrl != null
                    ? "    return '" + badUrl + "';\n"
                    : "    throw new Error('no 320k support');\n")
                + "  }\n"
                + "  if (t === '128k') return '" + audioUrl + "';\n"
                + "  if (t === 'flac') return '" + flacUrl + "';\n"
                + "  return '';\n"
                + "});\n"
                + "lx.send('inited', {sources:{kw:{name:'kw', qualitys:" + qualitys + "}}});\n";
    }

    private static void respond(Socket s, int code, String body) {
        try {
            byte[] data = body.getBytes(StandardCharsets.UTF_8);
            String head = "HTTP/1.1 " + code + " X\r\nContent-Type: audio/mpeg\r\nContent-Length: "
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
        final String[] urls = new String[3];
        Thread[] serverHolder = new Thread[1];
        String prevQ = null;
        LxPluginManager.Plugin p1 = null;
        LxPluginManager.Plugin p2 = null;
        try {
            Prefs.init(getTargetContext());
            LxPluginManager.init(getTargetContext());
            final ServerSocket ss = new ServerSocket(0, 16, java.net.InetAddress.getByName("127.0.0.1"));
            server = ss;
            final int port = ss.getLocalPort();
            final String base = "http://127.0.0.1:" + port;
            urls[0] = base + "/a128.mp3";
            urls[1] = base + "/aflac.mp3";
            urls[2] = base + "/bad.mp3";

            serverHolder[0] = new Thread(new Runnable() {
                @Override public void run() {
                    while (!ss.isClosed()) {
                        try {
                            final Socket s = ss.accept();
                            String line = "";
                            try {
                                byte[] buf = new byte[1024];
                                int n = s.getInputStream().read(buf);
                                if (n > 0) line = new String(buf, 0, n, StandardCharsets.ISO_8859_1);
                            } catch (Throwable ignored) { }
                            final String req = line;
                            Thread t = new Thread(new Runnable() {
                                @Override public void run() {
                                    if (req.contains("bad.mp3")) {
                                        respond(s, 403, "forbidden");
                                    } else if (req.contains("a128") || req.contains("aflac")) {
                                        respond(s, 200, "FAKE-MP3-FRAME-DATA-0123456789");
                                    } else {
                                        respond(s, 404, "not found");
                                    }
                                }
                            });
                            t.setDaemon(true);
                            t.start();
                        } catch (Throwable e) {
                            return;
                        }
                    }
                }
            });
            serverHolder[0].setDaemon(true);
            serverHolder[0].start();

            prevQ = Prefs.quality();
            Prefs.setQuality("320");

            // 场景 1：脚本声明 320k/128k，但 320k 返回拉流失败（HTTP 403）的地址 → 自动回退 128k 并拉流通过
            p1 = LxPluginManager.importScript(script("QaNo320", urls[0], urls[1], urls[2], "['128k','320k']"));
            String u1 = LxPluginManager.play(p1.id, "kw", "{}");
            check(u1.equals(urls[0]), "320k 拉流失败时回退到可拉流的 128k (actual=" + u1 + ")");

            // 场景 2：脚本完全不支持 320k（抛异常），只给 flac → 回退链走到 flac 也能出地址
            p2 = LxPluginManager.importScript(script("QaFlacOnly", urls[0], urls[1], null, "['flac']"));
            // 禁用 p1 避免干扰单独调用：play 是按插件 id 调用，互不影响
            String u2 = LxPluginManager.play(p2.id, "kw", "{}");
            check(u2.equals(urls[0]) || u2.equals(urls[1]),
                    "320k 报错后回退其它可用音质 (actual=" + u2 + ")");


            // 场景 3：320k 与 128k 都不支持，仅 flac 可用 → 回退到 flac
            String onlyFlac = "// @name QaFlacStrict\n// @version 1.0.0\n"
                    + "lx.on('request', function(ev){\n"
                    + "  var t = ev.info && ev.info.type;\n"
                    + "  if (t === 'flac') return '" + urls[1] + "';\n"
                    + "  throw new Error('unsupported quality ' + t);\n"
                    + "});\n"
                    + "lx.send('inited', {sources:{kw:{name:'kw', qualitys:['flac']}}});\n";
            LxPluginManager.Plugin p3 = null;
            try {
                p3 = LxPluginManager.importScript(onlyFlac);
                String u3 = LxPluginManager.play(p3.id, "kw", "{}");
                check(u3.equals(urls[1]), "320k/128k 均不支持时回退到 flac (actual=" + u3 + ")");
            } finally {
                if (p3 != null) LxPluginManager.remove(p3.id);
            }

            Bundle out = new Bundle();
            out.putString("result", results.toString());
            finish(0, out);
        } catch (Throwable t) {
            results.append("FAIL ").append(t).append('\n');
            android.util.Log.e("QualityAdaptiveTest", "FAIL", t);
            Bundle out = new Bundle();
            out.putString("result", results.toString());
            finish(1, out);
        } finally {
            if (p1 != null) try { LxPluginManager.remove(p1.id); } catch (Throwable ignored) { }
            if (p2 != null) try { LxPluginManager.remove(p2.id); } catch (Throwable ignored) { }
            if (prevQ != null) try { Prefs.setQuality(prevQ); } catch (Throwable ignored) { }
            if (server != null) try { server.close(); } catch (Throwable ignored) { }
        }
    }
}
