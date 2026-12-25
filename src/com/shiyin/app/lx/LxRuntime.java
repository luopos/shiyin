package com.shiyin.app.lx;

import android.content.Context;
import android.util.Base64;

import com.quickjs.JSArray;
import com.quickjs.JSContext;
import com.quickjs.JavaCallback;
import com.quickjs.JavaVoidCallback;
import com.quickjs.QuickJS;
import com.shiyin.app.compat.Tls12;
import com.shiyin.app.net.Http;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.spec.X509EncodedKeySpec;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;
import java.util.Collections;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * App 本地运行的洛雪脚本沙箱（QuickJS 引擎，不依赖 WebView）。
 *
 * <p>引擎在独立线程事件队列执行 ES6/Async/Promise；脚本网络请求全部由 Java 线程发出，
 * 定时器、Promise 回调再投递回同一个 QuickJS 线程，避免线程不安全。
 */
final class LxRuntime {

    private static final int MAX_HTTP_BYTES = 8 * 1024 * 1024;

    static {
        System.loadLibrary("shiyin-qjsjob");
    }

    /** 循环排空 QuickJS 的 Promise/async 微任务队列，直到无待执行 job。 */
    private static native int drainJobs(long runtimePtr);

    private final Context appContext;
    private final String script;
    private final String scriptName;
    private final String version;
    private final String description;

    private final ExecutorService httpPool = Executors.newFixedThreadPool(12);
    private final ExecutorService initPool = Executors.newSingleThreadExecutor();
    private final ScheduledExecutorService timerPool = Executors.newScheduledThreadPool(3);
    private final Map<String, FutureTask<?>> httpTasks = new ConcurrentHashMap<>();
    private final Map<String, HttpURLConnection> connections = new ConcurrentHashMap<>();
    private final Set<String> cancelled = Collections.synchronizedSet(new HashSet<String>());
    private final Map<String, ScheduledFuture<?>> timers = new ConcurrentHashMap<>();
    private final Map<String, CompletableFuture<String>> pending = new ConcurrentHashMap<>();
    private final CompletableFuture<JSONObject> ready = new CompletableFuture<>();
    private final SecureRandom random = new SecureRandom();

    private volatile QuickJS quick;
    private volatile JSContext context;
    private volatile long runtimePtr;
    private volatile boolean started;
    private volatile boolean destroyed;

    LxRuntime(Context context, String script, String name, String version, String description) {
        this.appContext = context.getApplicationContext();
        this.script = script;
        this.scriptName = name == null ? "LX 音源" : name;
        this.version = version == null ? "" : version;
        this.description = description == null ? "" : description;
        Tls12.enable();
    }

    JSONObject awaitSources(long timeoutMs) throws Exception {
        ensureStarted();
        try {
            return ready.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new IOException("洛雪脚本初始化超时（未收到 inited）");
        } catch (ExecutionException e) {
            throw asIOException(e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("等待脚本初始化被中断");
        }
    }

    String musicUrl(String platform, String musicInfoJson, String quality, long timeoutMs) throws Exception {
        awaitSources(timeoutMs);
        String id = "m" + System.nanoTime();
        CompletableFuture<String> f = new CompletableFuture<>();
        pending.put(id, f);
        try {
            postJs("window.__shiyinMusicUrl(" + JSONObject.quote(id) + ","
                    + JSONObject.quote(platform) + "," + JSONObject.quote(quality) + ","
                    + JSONObject.quote(musicInfoJson) + ");", "musicUrl");
            return f.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new IOException("取播放地址超时");
        } catch (ExecutionException e) {
            throw asIOException(e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("取播放地址被中断");
        } finally {
            pending.remove(id);
        }
    }

    void close() {
        if (destroyed) return;
        destroyed = true;
        ready.completeExceptionally(new IOException("脚本沙箱已关闭"));
        for (CompletableFuture<String> f : pending.values()) {
            f.completeExceptionally(new IOException("脚本沙箱已关闭"));
        }
        pending.clear();
        for (HttpURLConnection c : connections.values()) {
            try { c.disconnect(); } catch (Throwable ignored) { }
        }
        connections.clear();
        for (FutureTask<?> t : httpTasks.values()) t.cancel(true);
        httpTasks.clear();
        for (ScheduledFuture<?> t : timers.values()) t.cancel(true);
        timers.clear();
        httpPool.shutdownNow();
        timerPool.shutdownNow();
        final QuickJS q = quick;
        final JSContext c = context;
        if (q != null && c != null) {
            try {
                q.postEventQueue(() -> {
                    try { c.close(); } catch (Throwable ignored) { }
                    try { q.close(); } catch (Throwable ignored) { }
                });
            } catch (Throwable ignored) { }
        }
        initPool.shutdownNow();
    }

    private void ensureStarted() {
        synchronized (this) {
            if (started || destroyed) return;
            started = true;
        }
        initPool.execute(this::initJs);
    }

    private void initJs() {
        try {
            QuickJS q = QuickJS.createRuntimeWithEventQueue();
            quick = q;
            runtimePtr = resolveRuntimePtr(q);
            q.postEventQueue(() -> {
                if (destroyed) return;
                try {
                    JSContext c = q.createContext();
                    context = c;
                    registerNative(c);
                    execAndDrain(c, HOST_JS, "shiyin-lx-host.js");
                    JSONObject meta = new JSONObject();
                    meta.put("name", scriptName);
                    meta.put("version", version);
                    meta.put("description", description);
                    meta.put("rawScript", script);
                    execAndDrain(c, "__lx.currentScriptInfo=JSON.parse(" + JSONObject.quote(meta.toString()) + ");", "meta.js");
                    execAndDrain(c, script, "lx-source.js");
                } catch (Throwable t) {
                    ready.completeExceptionally(new IOException("脚本执行失败："
                            + (t.getMessage() == null ? t : t.getMessage()), t));
                }
            });
        } catch (Throwable t) {
            ready.completeExceptionally(new IOException("脚本执行失败："
                    + (t.getMessage() == null ? t : t.getMessage()), t));
        }
    }

    private static long resolveRuntimePtr(QuickJS q) {
        try {
            Field f = QuickJS.class.getDeclaredField("runtimePtr");
            f.setAccessible(true);
            return f.getLong(q);
        } catch (Throwable t) { return 0L; }
    }

    /** 在 QuickJS 事件队列线程执行脚本并立刻排空 Promise/async 微任务队列。 */
    private void execAndDrain(JSContext c, String js, String tag) {
        c.executeVoidScript(js, tag);
        long rp = runtimePtr;
        if (rp != 0L) drainJobs(rp);
    }

    private void registerNative(JSContext c) {
        c.registerJavaMethod((JavaVoidCallback) (self, args) -> {
            String ev = arg(args, 0, "");
            String json = arg(args, 1, "{}");
            try {
                JSONObject data = new JSONObject(json);
                if ("inited".equals(ev) && !ready.isDone()) {
                    JSONObject sources = data.optJSONObject("sources");
                    if (sources != null && sources.length() > 0) ready.complete(sources);
                    else ready.completeExceptionally(new IOException("脚本未声明 sources"));
                }
            } catch (Throwable t) {
                ready.completeExceptionally(new IOException("inited 数据异常：" + t.getMessage()));
            }
        }, "__jSend");

        c.registerJavaMethod((JavaVoidCallback) (self, args) -> {
            String id = arg(args, 0, "");
            String ok = arg(args, 1, "0");
            String url = arg(args, 2, "");
            String error = arg(args, 3, "");
            CompletableFuture<String> f = pending.remove(id);
            if (f != null) {
                if ("1".equals(ok) && url != null && url.startsWith("http")) f.complete(url);
                else f.completeExceptionally(new IOException(error.length() > 0 ? error : "脚本未返回可用播放地址"));
            }
        }, "__jComplete");

        c.registerJavaMethod((JavaVoidCallback) (self, args) -> {
            String id = arg(args, 0, "");
            String url = arg(args, 1, "");
            String method = arg(args, 2, "GET");
            String headers = arg(args, 3, "{}");
            String body = nullableArg(args, 4);
            int timeout = (int) numArg(args, 5, 15000);
            startHttp(id, url, method, headers, body, timeout);
        }, "__jHttp");

        c.registerJavaMethod((JavaVoidCallback) (self, args) ->
                cancelHttp(arg(args, 0, "")), "__jCancelHttp");

        c.registerJavaMethod((JavaVoidCallback) (self, args) -> {
            final String id = arg(args, 0, "");
            long delay = (long) numArg(args, 1, 0);
            final QuickJS q = quick;
            final JSContext ctx = context;
            ScheduledFuture<?> future = timerPool.schedule(() -> {
                timers.remove(id);
                if (destroyed || q == null || ctx == null || cancelled.contains("timer:" + id)) return;
                q.postEventQueue(() -> {
                    if (destroyed || ctx.isReleased()) return;
                    try { execAndDrain(ctx, "window.__shiyinFireTimer(" + JSONObject.quote(id) + ")", "timer.js"); }
                    catch (Throwable ignored) { }
                });
            }, Math.max(0L, Math.min(delay, 600000L)), TimeUnit.MILLISECONDS);
            timers.put(id, future);
        }, "__jTimerSet");

        c.registerJavaMethod((JavaVoidCallback) (self, args) -> {
            String id = arg(args, 0, "");
            ScheduledFuture<?> f = timers.remove(id);
            if (f != null) f.cancel(false);
        }, "__jTimerClear");

        c.registerJavaMethod((JavaCallback) (self, args) -> md5(arg(args, 0, "")), "__jMd5");
        c.registerJavaMethod((JavaCallback) (self, args) ->
                bufFrom(arg(args, 0, ""), arg(args, 1, "utf8")), "__jBufFrom");
        c.registerJavaMethod((JavaCallback) (self, args) ->
                bufDecode(arg(args, 0, ""), arg(args, 1, "utf8")), "__jBufDecode");
        c.registerJavaMethod((JavaCallback) (self, args) ->
                randomB64((int) numArg(args, 0, 16)), "__jRandomB64");
        c.registerJavaMethod((JavaCallback) (self, args) -> aes(
                arg(args, 0, ""), arg(args, 1, "cbc"), arg(args, 2, ""), arg(args, 3, "")), "__jAes");
        c.registerJavaMethod((JavaCallback) (self, args) ->
                rsa(arg(args, 0, ""), arg(args, 1, "")), "__jRsa");
        c.registerJavaMethod((JavaCallback) (self, args) ->
                inflate(arg(args, 0, "")), "__jInflate");
        c.registerJavaMethod((JavaCallback) (self, args) ->
                deflate(arg(args, 0, "")), "__jDeflate");
    }

    private void startHttp(final String id, final String url, final String method,
                           final String headersJson, final String body, final int timeoutMs) {
        if (destroyed) return;
        FutureTask<?> task = new FutureTask<>(() -> {
            HttpURLConnection conn = null;
            try {
                if (cancelled.contains(id)) return null;
                URL u = new URL(url);
                String proto = u.getProtocol();
                if (!"http".equalsIgnoreCase(proto) && !"https".equalsIgnoreCase(proto)) {
                    throw new IOException("只允许 http/https 请求");
                }
                conn = (HttpURLConnection) u.openConnection();
                connections.put(id, conn);
                conn.setRequestMethod(method.length() == 0 ? "GET" : method.toUpperCase(Locale.US));
                int timeout = Math.max(2000, Math.min(45000, timeoutMs <= 0 ? 15000 : timeoutMs));
                conn.setConnectTimeout(timeout);
                conn.setReadTimeout(timeout);
                conn.setInstanceFollowRedirects(true);
                conn.setRequestProperty("User-Agent", Http.UA);
                if (headersJson != null && headersJson.length() > 0) {
                    JSONObject h = new JSONObject(headersJson);
                    Iterator<String> it = h.keys();
                    while (it.hasNext()) {
                        String k = it.next();
                        conn.setRequestProperty(k, h.optString(k, ""));
                    }
                }
                if (body != null && body.length() > 0) {
                    byte[] bytes = body.getBytes("UTF-8");
                    conn.setDoOutput(true);
                    conn.setFixedLengthStreamingMode(bytes.length);
                    OutputStream os = conn.getOutputStream();
                    os.write(bytes);
                    os.close();
                }
                int code = conn.getResponseCode();
                InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
                byte[] data = readAll(in);
                String text = decodeBody(data, conn.getContentType());
                JSONObject hs = new JSONObject();
                for (Map.Entry<String, List<String>> en : conn.getHeaderFields().entrySet()) {
                    if (en.getKey() == null) continue;
                    List<String> vals = en.getValue();
                    StringBuilder sb = new StringBuilder();
                    for (String v : vals) { if (sb.length() > 0) sb.append(", "); sb.append(v); }
                    hs.put(en.getKey().toLowerCase(Locale.US), sb.toString());
                }
                JSONObject resp = new JSONObject();
                resp.put("statusCode", code);
                resp.put("status", code);
                resp.put("code", code);
                resp.put("headers", hs);
                resp.put("body", text);
                JSONObject payload = new JSONObject();
                payload.put("error", JSONObject.NULL);
                payload.put("resp", resp);
                deliverHttp(id, payload);
            } catch (Throwable t) {
                deliverError(id, String.valueOf(t.getMessage() == null ? t : t.getMessage()));
            } finally {
                connections.remove(id);
                httpTasks.remove(id);
                if (conn != null) try { conn.disconnect(); } catch (Throwable ignored) { }
            }
            return null;
        });
        httpTasks.put(id, task);
        httpPool.execute(task);
    }

    private void deliverHttp(String id, JSONObject payload) {
        if (destroyed || cancelled.contains(id)) return;
        postJs("window.__shiyinHttpDone(" + JSONObject.quote(id) + ","
                + JSONObject.quote(payload.toString()) + ");", "http-callback.js");
    }

    private void deliverError(String id, String message) {
        if (destroyed || cancelled.contains(id)) return;
        try {
            JSONObject payload = new JSONObject();
            payload.put("error", message);
            payload.put("resp", JSONObject.NULL);
            deliverHttp(id, payload);
        } catch (Throwable ignored) { }
    }

    private void cancelHttp(String id) {
        cancelled.add(id);
        HttpURLConnection c = connections.get(id);
        if (c != null) try { c.disconnect(); } catch (Throwable ignored) { }
        FutureTask<?> t = httpTasks.get(id);
        if (t != null) t.cancel(true);
        connections.remove(id);
        httpTasks.remove(id);
    }

    private void postJs(final String js, final String tag) {
        final QuickJS q = quick;
        final JSContext c = context;
        if (q == null || c == null || destroyed) return;
        q.postEventQueue(() -> {
            if (destroyed || c.isReleased()) return;
            try { execAndDrain(c, js, tag); }
            catch (Throwable ignored) { }
        });
    }

    private static String arg(JSArray a, int i, String def) {
        String s = nullableArg(a, i);
        return s == null ? def : s;
    }

    private static String nullableArg(JSArray a, int i) {
        if (a == null || i >= a.length()) return null;
        try {
            Object o = a.get(i);
            return o == null ? null : String.valueOf(o);
        } catch (Throwable t) { return null; }
    }

    private static double numArg(JSArray a, int i, double def) {
        try { return a.getDouble(i); } catch (Throwable t) { return def; }
    }

    private static String md5(String s) {
        try { return hex(MessageDigest.getInstance("MD5").digest(s.getBytes("UTF-8"))); }
        catch (Throwable e) { return ""; }
    }

    private static String bufFrom(String s, String enc) {
        try {
            String e = enc.toLowerCase(Locale.US).replace("-", "");
            byte[] b = "base64".equals(e) ? Base64.decode(s, Base64.DEFAULT)
                    : "hex".equals(e) ? unhex(s) : s.getBytes("UTF-8");
            return Base64.encodeToString(b, Base64.NO_WRAP);
        } catch (Throwable t) { return ""; }
    }

    private static String bufDecode(String b64, String enc) {
        try {
            byte[] b = b64.length() == 0 ? new byte[0] : Base64.decode(b64, Base64.DEFAULT);
            String e = enc.toLowerCase(Locale.US).replace("-", "");
            if ("base64".equals(e)) return Base64.encodeToString(b, Base64.NO_WRAP);
            if ("hex".equals(e)) return hex(b);
            return new String(b, "UTF-8");
        } catch (Throwable t) { return ""; }
    }

    private String randomB64(int n) {
        byte[] b = new byte[Math.max(1, Math.min(4096, n))];
        random.nextBytes(b);
        return Base64.encodeToString(b, Base64.NO_WRAP);
    }

    private static String aes(String dataB64, String mode, String keyB64, String ivB64) {
        try {
            byte[] data = Base64.decode(dataB64, Base64.DEFAULT);
            byte[] key = Base64.decode(keyB64, Base64.DEFAULT);
            byte[] iv = ivB64.length() == 0 ? new byte[16] : Base64.decode(ivB64, Base64.DEFAULT);
            boolean cbc = mode.toLowerCase(Locale.US).contains("cbc");
            Cipher cipher = Cipher.getInstance(cbc ? "AES/CBC/PKCS5Padding" : "AES/ECB/PKCS5Padding");
            if (cbc) cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
            else cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"));
            return Base64.encodeToString(cipher.doFinal(data), Base64.NO_WRAP);
        } catch (Throwable t) { return ""; }
    }

    private static String rsa(String dataB64, String pem) {
        try {
            String clean = pem.replaceAll("-----[^-]+-----", "").replaceAll("\\s+", "");
            java.security.PublicKey key = KeyFactory.getInstance("RSA")
                    .generatePublic(new X509EncodedKeySpec(Base64.decode(clean, Base64.DEFAULT)));
            Cipher cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding");
            cipher.init(Cipher.ENCRYPT_MODE, key);
            return Base64.encodeToString(cipher.doFinal(Base64.decode(dataB64, Base64.DEFAULT)), Base64.NO_WRAP);
        } catch (Throwable t) { return ""; }
    }

    private static String inflate(String b64) {
        try {
            return Base64.encodeToString(readAll(new InflaterInputStream(
                    new java.io.ByteArrayInputStream(Base64.decode(b64, Base64.DEFAULT)))), Base64.NO_WRAP);
        } catch (Throwable t) { return ""; }
    }

    private static String deflate(String b64) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            DeflaterOutputStream ds = new DeflaterOutputStream(out);
            ds.write(Base64.decode(b64, Base64.DEFAULT));
            ds.close();
            return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
        } catch (Throwable t) { return ""; }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        if (in == null) return new byte[0];
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
                if (out.size() > MAX_HTTP_BYTES) throw new IOException("脚本响应过大");
            }
            return out.toByteArray();
        } finally {
            try { in.close(); } catch (Throwable ignored) { }
        }
    }

    private static String decodeBody(byte[] data, String ct) {
        String enc = "UTF-8";
        if (ct != null) {
            String low = ct.toLowerCase(Locale.US);
            int ci = low.indexOf("charset=");
            if (ci >= 0) {
                String cs = ct.substring(ci + 8).replace("\"", "").trim();
                int semi = cs.indexOf(';');
                if (semi >= 0) cs = cs.substring(0, semi).trim();
                if (cs.length() > 0) enc = cs;
            }
        }
        try { return new String(data, Charset.forName(enc)); }
        catch (Throwable e) { return new String(data, Charset.forName("UTF-8")); }
    }

    private static IOException asIOException(Throwable t) {
        if (t instanceof IOException) return (IOException) t;
        return new IOException(t == null || t.getMessage() == null ? "脚本执行失败" : t.getMessage(), t);
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format(Locale.US, "%02x", b & 255));
        return sb.toString();
    }

    private static byte[] unhex(String s) {
        String clean = s.replaceAll("[^0-9a-fA-F]", "");
        if ((clean.length() & 1) != 0) clean = "0" + clean;
        byte[] out = new byte[clean.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(clean.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    private static final String HOST_JS = joinLines(
        "var window=globalThis,self=globalThis;",
        "if(typeof console==='undefined')console={log:function(){},info:function(){},warn:function(){},error:function(){},debug:function(){}};",
        "var __lxHandlers={},__lxHttpCbs={},__lxTimers={},__lxHttpSeq=1,__lxTimerSeq=1;",
        "window.__shiyinHttpDone=function(id,json){var cb=__lxHttpCbs[id];if(!cb)return;delete __lxHttpCbs[id];try{var d=JSON.parse(json);cb(d.error,d.resp);}catch(e){cb(String(e));}};",
        "window.__shiyinFireTimer=function(id){var fn=__lxTimers[id];if(!fn)return;delete __lxTimers[id];try{fn();}catch(e){}};",
        "function __btoa(input){var chars='ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/',out='',i=0;input=String(input);while(i<input.length){var c1=input.charCodeAt(i++)&255,c2=i<input.length?input.charCodeAt(i++)&255:NaN,c3=i<input.length?input.charCodeAt(i++)&255:NaN,e1=c1>>2,e2=((c1&3)<<4)|(c2>>4),e3=isNaN(c2)?64:((c2&15)<<2)|(c3>>6),e4=isNaN(c3)?64:c3&63;out+=chars.charAt(e1)+chars.charAt(e2)+chars.charAt(e3)+chars.charAt(e4);}return out;}",
        "function __atob(input){var chars='ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/',str=String(input).replace(/\\s|=/g,''),out='',bs=0,bits=0;for(var i=0;i<str.length;i++){var v=chars.indexOf(str.charAt(i));if(v<0)continue;bs=(bs<<6)|v;bits+=6;if(bits>=8){bits-=8;out+=String.fromCharCode((bs>>bits)&255);}}return out;}",
        "if(typeof atob==='undefined')globalThis.atob=__atob;if(typeof btoa==='undefined')globalThis.btoa=__btoa;",
        "function __bytesStr(u){var s='';for(var i=0;i<u.length;i++)s+=String.fromCharCode(u[i]&255);return s;}",
        "function __toB64(b){if(b==null)return '';if(typeof b==='string'){try{return __btoa(unescape(encodeURIComponent(b)));}catch(e){return '';}}if(b instanceof ArrayBuffer)b=new Uint8Array(b);return __btoa(__bytesStr(b));}",
        "function __toU8(b64){var bin=__atob(b64||''),u=new Uint8Array(bin.length);for(var i=0;i<bin.length;i++)u[i]=bin.charCodeAt(i);u.toString=function(enc){return __jBufDecode(__btoa(__bytesStr(u)),enc||'utf8');};return u;}",
        "if(typeof TextEncoder==='undefined')globalThis.TextEncoder=function(){this.encode=function(s){return __toU8(__btoa(unescape(encodeURIComponent(String(s)))));};};",
        "if(typeof TextDecoder==='undefined')globalThis.TextDecoder=function(){this.decode=function(u){return decodeURIComponent(escape(__bytesStr(u||new Uint8Array(0))));};};",
        "if(typeof URLSearchParams==='undefined'){globalThis.URLSearchParams=function(init){var self=this,a=[];this.append=function(k,v){a.push([String(k),String(v)]);};this.set=function(k,v){this.delete(k);a.push([String(k),String(v)]);};this.get=function(k){for(var i=0;i<a.length;i++)if(a[i][0]===String(k))return a[i][1];return null;};this.has=function(k){return this.get(k)!==null;};this.delete=function(k){a=a.filter(function(x){return x[0]!==String(k);});};this.getAll=function(k){var r=[];for(var i=0;i<a.length;i++)if(a[i][0]===String(k))r.push(a[i][1]);return r;};this.toString=function(){return a.map(function(x){return encodeURIComponent(x[0])+'='+encodeURIComponent(x[1]);}).join('&');};if(typeof init==='string'){init.replace(/^\\?/,'').split('&').forEach(function(p){if(!p)return;var i=p.indexOf('='),k=i<0?p:p.slice(0,i),v=i<0?'':p.slice(i+1);self.append(decodeURIComponent(k.replace(/\\+/g,' ')),decodeURIComponent(v.replace(/\\+/g,' ')));});}else if(init&&typeof init==='object'){Object.keys(init).forEach(function(k){self.append(k,init[k]);});}};}",
        "if(typeof URL==='undefined'){globalThis.URL=function(u){var m=/^([a-z][a-z0-9+.-]*:)?\\/\\/([^/?#]+)([^?#]*)(\\?[^#]*)?(#.*)?$/i.exec(String(u));if(!m)throw new Error('Invalid URL');this.protocol=m[1]||'';this.host=m[2]||'';this.hostname=this.host.split(':')[0];var ci=this.host.indexOf(':');this.port=ci>=0?this.host.slice(ci+1):'';this.pathname=m[3]||'/';this.search=m[4]||'';this.hash=m[5]||'';this.searchParams=new URLSearchParams(this.search);this.href=u;this.origin=this.protocol+'//'+this.host;};URL.prototype.toString=function(){return this.href;};}",
        "function __clearTimer(id){delete __lxTimers[id];__jTimerClear(String(id));}",
        "function setTimeout(fn,ms){var id='t'+(++__lxTimerSeq),args=Array.prototype.slice.call(arguments,2);__lxTimers[id]=function(){fn.apply(null,args);};__jTimerSet(id,Number(ms)||0);return id;}",
        "function clearTimeout(id){__clearTimer(id);}",
        "function setInterval(fn,ms){var active={v:true},tick=function(){if(!active.v)return;fn();setTimeout(tick,Number(ms)||0);};setTimeout(tick,Number(ms)||0);return active;}",
        "function clearInterval(h){if(h)h.v=false;}",
        "globalThis.setTimeout=setTimeout;globalThis.clearTimeout=clearTimeout;globalThis.setInterval=setInterval;globalThis.clearInterval=clearInterval;",
        "var __lx={",
        " version:'2.9.0', env:{platform:'Android',version:'shiyin-quickjs'},",
        " currentScriptInfo:{name:'',version:'',description:'',rawScript:''},",
        " EVENT_NAMES:{request:'request',inited:'inited',updateAlert:'updateAlert'},",
        " on:function(ev,fn){__lxHandlers[ev]=fn;},",
        " send:function(ev,data){__jSend(String(ev),JSON.stringify(data||{}));},",
        " request:function(url,options,cb){",
        "  if(typeof options==='function'){cb=options;options={};} options=options||{};",
        "  var id='h'+(Date.now())+'_'+(++__lxHttpSeq),body=options.body,headers={},cancelled=false;",
        "  if(options.headers)for(var k in options.headers)headers[k]=String(options.headers[k]);",
        "  if(options.form){body=Object.keys(options.form).map(function(k){return encodeURIComponent(k)+'='+encodeURIComponent(options.form[k]);}).join('&');headers['Content-Type']='application/x-www-form-urlencoded';}",
        "  if(body&&typeof body==='object'&&!(body instanceof Uint8Array)){body=JSON.stringify(body);if(!headers['Content-Type'])headers['Content-Type']='application/json';}",
        "  if(body instanceof Uint8Array)body=__bytesStr(body);",
        "  __lxHttpCbs[id]=function(err,resp){if(!cancelled&&typeof cb==='function')cb(err?new Error(String(err)):null,resp);};",
        "  __jHttp(id,String(url),String(options.method||'GET'),JSON.stringify(headers),body==null?'':String(body),Number(options.timeout||15000));",
        "  return function(){cancelled=true;delete __lxHttpCbs[id];__jCancelHttp(id);};",
        " },",
        " utils:{",
        "  buffer:{from:function(s,e){return __toU8(__jBufFrom(String(s),e||'utf8'));},bufToString:function(b,e){return __jBufDecode(__toB64(b),e||'utf8');}},",
        "  crypto:{md5:function(s){return __jMd5(String(s));},aesEncrypt:function(b,m,k,iv){return __toU8(__jAes(__toB64(b),String(m||'cbc'),__toB64(k),__toB64(iv||'')));},rsaEncrypt:function(b,k){return __toU8(__jRsa(__toB64(b),String(k)));},randomBytes:function(n){return __toU8(__jRandomB64(Number(n)||16));}},",
        "  zlib:{inflate:function(b){return __toU8(__jInflate(__toB64(b)));},deflate:function(b){return __toU8(__jDeflate(__toB64(b)));}}",
        " }",
        "};",
        "globalThis.lx=__lx;",
        "window.fetch=function(url,opts){return new Promise(function(resolve,reject){__lx.request(url,opts||{},function(err,r){if(err)return reject(err);resolve({ok:r.statusCode>=200&&r.statusCode<400,status:r.statusCode,statusText:'',headers:{get:function(k){return r.headers[String(k).toLowerCase()]||null;}},text:function(){return Promise.resolve(r.body);},json:function(){return Promise.resolve(JSON.parse(r.body));}});});});};",
        "window.__shiyinMusicUrl=function(id,source,quality,infoJson){var fn=__lxHandlers.request;if(typeof fn!=='function'){__jComplete(id,'0','','脚本没有注册 musicUrl 处理器');return;}Promise.resolve().then(function(){return fn({source:source,action:'musicUrl',info:{type:quality,musicInfo:JSON.parse(infoJson)}});}).then(function(r){var u=typeof r==='string'?r:(r&&(r.url||(r.data&&r.data.url)))||'';if(u)__jComplete(id,'1',String(u),'');else __jComplete(id,'0','','脚本返回空地址');},function(e){__jComplete(id,'0','',String(e&&(e.message||e)||e));});};"
    );

    private static String joinLines(String... lines) {
        StringBuilder sb = new StringBuilder();
        for (String s : lines) { if (sb.length() > 0) sb.append('\n'); sb.append(s); }
        return sb.toString();
    }
}
