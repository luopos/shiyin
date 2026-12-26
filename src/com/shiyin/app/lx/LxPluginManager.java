package com.shiyin.app.lx;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;

import com.shiyin.app.model.Book;
import com.shiyin.app.model.Chapter;
import com.shiyin.app.net.Http;
import com.shiyin.app.source.Source;
import com.shiyin.app.source.Sources;
import com.shiyin.app.store.Prefs;
import com.shiyin.app.util.NetworkType;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * App 本地的洛雪脚本仓库。脚本只保存在应用私有目录，不进入在线订阅，也不上传。
 */
public final class LxPluginManager {

    private static final String PREFS = "shiyin_lx_plugins";
    private static final String KEY_LIST = "plugins";
    private static final int MAX_SCRIPT_BYTES = 4 * 1024 * 1024;

    public static final class Plugin {
        public final String id;
        public final String name;
        public final String version;
        public final String author;
        public final String description;
        public volatile boolean enabled;
        public volatile JSONObject sources;
        public volatile String filePath;
        /** 通过链接导入时的来源地址；本机文件导入时为空。 */
        public volatile String sourceUrl;

        Plugin(String id, String name, String version, String author, String description,
               boolean enabled, JSONObject sources) {
            this.id = id; this.name = name; this.version = version; this.author = author;
            this.description = description; this.enabled = enabled; this.sources = sources;
            this.sourceUrl = "";
        }

        public String platformsLabel() {
            List<String> labels = new ArrayList<>();
            for (String key : new LinkedHashMap<String, String>(LxPlatformSearch.supportedNames()).keySet()) {
                if (sources != null && sources.optJSONObject(key) != null) {
                    labels.add(LxPlatformSearch.label(key));
                }
            }
            return labels.isEmpty() ? "未声明支持的搜索平台" : join(labels, "、");
        }

        public int sourceCount() {
            int n = 0;
            for (String key : LxPlatformSearch.supportedNames().keySet()) {
                if (sources != null && sources.optJSONObject(key) != null) n++;
            }
            return n;
        }

        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("id", id); o.put("name", name); o.put("version", version);
            o.put("author", author); o.put("description", description);
            o.put("enabled", enabled); o.put("sources", sources);
            o.put("sourceUrl", sourceUrl == null ? "" : sourceUrl);
            return o;
        }
    }

    private static volatile Context appContext;
    private static final Map<String, Plugin> PLUGINS = new LinkedHashMap<>();
    private static final Map<String, LxRuntime> RUNTIMES = new HashMap<>();
    private static final Map<String, String> LAST_GOOD_QUALITY =
            java.util.Collections.synchronizedMap(new HashMap<String, String>());

    private LxPluginManager() {
    }

    public static synchronized void init(Context context) {
        if (context == null) return;
        appContext = context.getApplicationContext();
        loadIndex();
        syncSources();
    }

    private static SharedPreferences prefs() {
        if (appContext == null) throw new IllegalStateException("LX 插件管理器尚未初始化");
        return appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static File scriptDir() {
        return new File(appContext.getFilesDir(), "lx_scripts");
    }

    private static void loadIndex() {
        PLUGINS.clear();
        RUNTIMES.clear();
        String raw = prefs().getString(KEY_LIST, "[]");
        try {
            JSONArray arr = new JSONArray(raw == null ? "[]" : raw);
            File dir = scriptDir();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String id = o.optString("id", "");
                File f = new File(dir, id + ".js");
                if (id.length() == 0 || !f.isFile()) continue;
                Plugin p = new Plugin(id, o.optString("name", "洛雪音源"), o.optString("version", ""),
                        o.optString("author", ""), o.optString("description", ""),
                        o.optBoolean("enabled", true), o.optJSONObject("sources"));
                p.filePath = f.getAbsolutePath();
                p.sourceUrl = o.optString("sourceUrl", "");
                PLUGINS.put(id, p);
            }
        } catch (Exception ignored) {
        }
    }

    private static void saveIndex() throws Exception {
        JSONArray arr = new JSONArray();
        for (Plugin p : PLUGINS.values()) arr.put(p.toJson());
        // 用 commit() 同步落盘：脚本启用状态一旦写丢，用户会看到「渠道凭空消失」且无法自查。
        prefs().edit().putString(KEY_LIST, arr.toString()).commit();
    }

    /** 每个平台只注册一个搜索渠道；同一渠道下所有启用的脚本在播放时并发竞速。 */
    private static synchronized void syncSources() {
        Map<String, List<Plugin>> byPlatform = new LinkedHashMap<>();
        for (Plugin p : PLUGINS.values()) {
            if (!p.enabled || p.sources == null) continue;
            for (String key : LxPlatformSearch.supportedNames().keySet()) {
                if (p.sources.optJSONObject(key) != null) {
                    List<Plugin> list = byPlatform.get(key);
                    if (list == null) { list = new ArrayList<>(); byPlatform.put(key, list); }
                    list.add(p);
                }
            }
        }
        List<Source> local = new ArrayList<>();
        for (Map.Entry<String, List<Plugin>> e : byPlatform.entrySet()) {
            local.add(new LxPlatformSource(e.getKey(), e.getValue().size()));
        }
        Sources.setLocalSources(local);
    }

    public static List<Plugin> list() {
        List<Plugin> out;
        synchronized (LxPluginManager.class) {
            out = new ArrayList<>(PLUGINS.values());
        }
        return out;
    }

    public static Plugin find(String id) {
        synchronized (LxPluginManager.class) {
            return PLUGINS.get(id);
        }
    }

    public static synchronized void setEnabled(String id, boolean enabled) throws Exception {
        Plugin p = PLUGINS.get(id);
        if (p == null) throw new IOException("音源不存在");
        p.enabled = enabled;
        if (!enabled) closeRuntime(id);
        saveIndex();
        syncSources();
    }

    public static synchronized void remove(String id) throws Exception {
        closeRuntime(id);
        Plugin p = PLUGINS.remove(id);
        if (p != null && p.filePath != null) try { new File(p.filePath).delete(); } catch (Throwable ignored) { }
        saveIndex();
        syncSources();
    }

    private static void closeRuntime(String id) {
        LxRuntime r;
        synchronized (RUNTIMES) { r = RUNTIMES.remove(id); }
        if (r != null) r.close();
    }

    public static Plugin importFromUrl(String url) throws Exception {
        String script = downloadScript(url);
        return importScript(script, url.trim());
    }

    /** 从链接下载脚本（刷新时复用）。 */
    public static String downloadScript(String url) throws Exception {
        if (url == null || !(url.trim().startsWith("http://") || url.trim().startsWith("https://"))) {
            throw new IOException("请输入 http:// 或 https:// 音源脚本地址");
        }
        Http.Resp r = Http.get(url.trim(), null, Http.UA);
        if (!r.ok()) throw new IOException("下载音源失败 HTTP " + r.code);
        byte[] bytes = r.bytes;
        if (bytes == null || bytes.length == 0) throw new IOException("下载到的脚本为空");
        if (bytes.length > MAX_SCRIPT_BYTES) throw new IOException("脚本超过 4 MB 大小限制");
        return new String(bytes, "UTF-8");
    }

    /** 用来源链接重新导入刷新一个脚本；脚本哈希变了会替换掉旧条目，不留两份。 */
    public static synchronized Plugin refreshLx(String pluginId) throws Exception {
        Plugin p = PLUGINS.get(pluginId);
        if (p == null) throw new IOException("这个洛雪脚本已被删除");
        if (p.sourceUrl == null || p.sourceUrl.trim().length() == 0) {
            throw new IOException("这是本机导入的脚本，没有来源链接可刷新");
        }
        return importScript(downloadScript(p.sourceUrl), p.sourceUrl);
    }

    public static Plugin importFromUri(Context ctx, Uri uri) throws Exception {
        if (uri == null) throw new IOException("未选择文件");
        byte[] data;
        InputStream in = ctx.getContentResolver().openInputStream(uri);
        try {
            data = readBytes(in, MAX_SCRIPT_BYTES);
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) { }
        }
        return importScript(new String(data, "UTF-8"));
    }

    public static synchronized Plugin importScript(String script) throws Exception {
        return importScript(script, "");
    }

    public static synchronized Plugin importScript(String script, String sourceUrl) throws Exception {
        initContextIfNeeded();
        byte[] bytes = script.getBytes("UTF-8");
        if (script.trim().length() == 0) throw new IOException("脚本内容为空");
        if (bytes.length > MAX_SCRIPT_BYTES) throw new IOException("脚本超过 4 MB 大小限制");
        if (Build.VERSION.SDK_INT < 24) {
            throw new IOException("本地洛雪脚本引擎需要 Android 7.0 及以上");
        }
        String id = sha256(bytes).substring(0, 16);
        String name = meta(script, "name", "洛雪音源");
        String version = meta(script, "version", "");
        String author = meta(script, "author", "");
        String description = meta(script, "description", "");

        // 导入时在真实 WebView 沙箱里初始化一次，只保存脚本实际声明的能力。
        LxRuntime probe = new LxRuntime(appContext, script, name, version, description);
        JSONObject sources;
        try {
            sources = probe.awaitSources(25000L);
        } finally {
            probe.close();
        }
        List<String> supported = new ArrayList<>();
        for (String key : LxPlatformSearch.supportedNames().keySet()) {
            if (sources.optJSONObject(key) != null) supported.add(LxPlatformSearch.label(key));
        }
        if (supported.isEmpty()) {
            StringBuilder keys = new StringBuilder();
            java.util.Iterator<String> it = sources.keys();
            while (it.hasNext()) { if (keys.length() > 0) keys.append(','); keys.append(it.next()); }
            throw new IOException("脚本声明的平台（" + keys + "）暂不支持转换为拾音搜索源");
        }

        File dir = scriptDir();
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("无法创建本地音源目录");
        File target = new File(dir, id + ".js");
        File tmp = new File(dir, id + ".tmp");
        FileOutputStream out = new FileOutputStream(tmp);
        try {
            out.write(bytes);
            out.getFD().sync();
        } finally {
            try { out.close(); } catch (Throwable ignored) { }
        }
        if (target.exists() && !target.delete()) throw new IOException("无法替换旧脚本文件");
        if (!tmp.renameTo(target)) {
            FileOutputStream copy = new FileOutputStream(target);
            try { copy.write(bytes); } finally { try { copy.close(); } catch (Throwable ignored) { } }
            tmp.delete();
        }

        // 同来源链接的旧版本脚本（内容哈希不同）直接替换，避免同一来源留下两份。
        String url = sourceUrl == null ? "" : sourceUrl.trim();
        List<String> oldSameUrl = new ArrayList<>();
        for (Map.Entry<String, Plugin> e : PLUGINS.entrySet()) {
            Plugin q = e.getValue();
            if (url.length() > 0 && url.equals(q.sourceUrl) && !id.equals(q.id)) {
                oldSameUrl.add(q.id);
            }
        }
        for (String oldId : oldSameUrl) {
            closeRuntime(oldId);
            Plugin gone = PLUGINS.remove(oldId);
            if (gone != null && gone.filePath != null) {
                try { new File(gone.filePath).delete(); } catch (Throwable ignored) { }
            }
        }
        closeRuntime(id);
        Plugin old = PLUGINS.get(id);
        // 同 id 覆盖：内容变了就按「重新导入」处理，默认启用。
        // 否则用户重新导入一个之前停用过的脚本，渠道会继续不出现，且没有提示。
        boolean enabled = true;
        if (old != null && old.sources != null && sources != null
                && old.sources.toString().equals(sources.toString())) {
            enabled = old.enabled;
        }
        Plugin p = new Plugin(id, name, version, author, description, enabled, sources);
        p.filePath = target.getAbsolutePath();
        p.sourceUrl = url;
        PLUGINS.put(id, p);
        saveIndex();
        syncSources();
        return p;
    }

    private static void initContextIfNeeded() throws IOException {
        if (appContext == null) throw new IOException("应用上下文尚未就绪");
    }

    private static LxRuntime runtime(Plugin p) throws Exception {
        synchronized (RUNTIMES) {
            LxRuntime r = RUNTIMES.get(p.id);
            if (r != null) return r;
            InputStream in = new FileInputStream(p.filePath);
            String script;
            try { script = new String(readBytes(in, MAX_SCRIPT_BYTES), "UTF-8"); }
            finally { try { in.close(); } catch (Throwable ignored) { } }
            LxRuntime created = new LxRuntime(appContext, script, p.name, p.version, p.description);
            RUNTIMES.put(p.id, created);
            return created;
        }
    }

    /** 洛雪音源音质自适应：Wi-Fi 自动最高档；蜂窝按用户偏好起步，不支持则自动回退。 */
    public static String play(String pluginId, String platform, String musicInfoJson) throws Exception {
        return play(pluginId, platform, musicInfoJson, null);
    }

    private static String play(String pluginId, String platform, String musicInfoJson,
                               String downloadQuality) throws Exception {
        Plugin p = find(pluginId);
        if (p == null || !p.enabled) throw new IOException("这个洛雪音源已停用或被删除");
        JSONObject cap = p.sources == null ? null : p.sources.optJSONObject(platform);
        if (cap == null) throw new IOException("脚本未声明支持平台：" + platform);
        String qualityMode = downloadQuality != null ? downloadQuality : Prefs.quality();
        List<String> candidates = qualityCandidates(cap, qualityMode);
        // 手动下载每集从指定档开始，既不读取也不更新在线播放的成功档位。
        String prefKey = null;
        if (downloadQuality == null) {
            boolean wifi = NetworkType.isWifi(appContext);
            String mobile = Prefs.mobileQuality();
            if (!wifi) prioritizeForMobile(candidates, mobile);
            prefKey = pluginId + ":" + platform + ":" + qualityMode + ":"
                    + (wifi ? "wifi" : "mobile") + ":" + mobile;
            String lastGood = LAST_GOOD_QUALITY.get(prefKey);
            if (lastGood != null && candidates.remove(lastGood)) candidates.add(0, lastGood);
        }
        long deadline = System.currentTimeMillis() + 75000L;
        String firstUrl = null;
        String lastError = "";
        for (int i = 0; i < candidates.size(); i++) {
            long remaining = deadline - System.currentTimeMillis();
            if (remaining < 4000L) break;
            String quality = candidates.get(i);
            try {
                long timeout = Math.min(15000L, Math.max(5000L, remaining - 2000L));
                String url = runtime(p).musicUrl(platform, musicInfoJson, quality, timeout);
                if (url == null || !(url.startsWith("http://") || url.startsWith("https://"))) {
                    lastError = quality + " 未返回有效地址";
                    continue;
                }
                if (firstUrl == null) firstUrl = url;
                // 有地址不等于能播：拉取首字节验证；拉流失败换下一档音质，但保留地址兜底不武断判死。
                try {
                    int probeTimeout = (int) Math.min(5000L, Math.max(3000L, deadline - System.currentTimeMillis()));
                    probeFirstBytes(url, probeTimeout);
                    if (prefKey != null) LAST_GOOD_QUALITY.put(prefKey, quality);
                    return url;
                } catch (Exception probeFail) {
                    lastError = quality + " 拉流失败：" + (probeFail.getMessage() == null ? "" : probeFail.getMessage());
                }
            } catch (Exception e) {
                lastError = quality + "：" + (e.getMessage() == null ? "解析失败" : e.getMessage());
            }
        }
        if (firstUrl != null) return firstUrl;
        throw new IOException("音质自适应均未拿到播放地址（尝试 "
                + candidates.size() + " 档）：" + (lastError.length() == 0 ? "脚本未返回地址" : lastError));
    }

    /** 蜂窝下优先用户选的常见有损码率，之后仍回退到脚本声明的无损/其它可用档。 */
    public static void prioritizeForMobile(List<String> candidates, String mobilePreference) {
        if (candidates == null) return;
        String preferred = "320".equals(mobilePreference) ? "320k" : "128k";
        String fallback = "320k".equals(preferred) ? "128k" : "320k";
        if (candidates.remove(preferred)) candidates.add(0, preferred);
        if (candidates.remove(fallback)) candidates.add(Math.min(1, candidates.size()), fallback);
    }

    /**
     * Wi-Fi / 自动模式：按音源声明的顺序（洛雪规范通常最高音质在前）逐档试播，
     * 再补上常见有损档兜底。蜂窝模式会在调用处按用户偏好调整起步顺序。
     */
    public static List<String> qualityCandidates(JSONObject cap) {
        return qualityCandidates(cap, Prefs.quality());
    }

    public static List<String> qualityCandidates(JSONObject cap, String mode) {
        List<String> out = new ArrayList<>();
        JSONArray qs = cap == null ? null : cap.optJSONArray("qualitys");
        boolean automatic = "auto".equals(mode);
        if (automatic) {
            for (int i = 0; qs != null && i < qs.length(); i++) {
                addQuality(out, qs.optString(i, ""));
            }
            addQuality(out, "320k");
            addQuality(out, "128k");
        } else {
            String preferred = "320".equals(mode) ? "320k" : "128k";
            String fallback = "320k".equals(preferred) ? "128k" : "320k";
            addQuality(out, preferred);
            addQuality(out, fallback);
            // 无损 / 稀有档只在常见两档失败后再试。
            for (int i = 0; qs != null && i < qs.length(); i++) {
                addQuality(out, qs.optString(i, ""));
            }
        }
        if (out.isEmpty()) { addQuality(out, "320k"); addQuality(out, "128k"); }
        while (out.size() > 5) out.remove(out.size() - 1);
        return out;
    }

    private static void addQuality(List<String> out, String q) {
        if (q == null) return;
        String v = q.trim();
        if (v.length() == 0 || v.length() > 16) return;
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '_';
            if (!ok) return;
        }
        if (!out.contains(v)) out.add(v);
    }

    /**
     * 多源竞速：同一渠道下所有启用、且声明支持该平台的洛雪脚本同时解析，
     * 谁先返回有效的 http(s) 播放地址就用谁，其余任务立即取消。
     * 不做付费预判 —— 有地址就是唯一判据。
     */
    public static String playRace(String platform, String musicInfoJson) throws Exception {
        return playRace(platform, musicInfoJson, null);
    }

    static String playRace(String platform, String musicInfoJson, String downloadQuality) throws Exception {
        final List<Plugin> candidates = new ArrayList<>();
        synchronized (LxPluginManager.class) {
            for (Plugin p : PLUGINS.values()) {
                if (p.enabled && p.sources != null && p.sources.optJSONObject(platform) != null) {
                    candidates.add(p);
                }
            }
        }
        if (candidates.isEmpty()) {
            throw new IOException("没有启用的洛雪音源支持平台：" + LxPlatformSearch.shortLabel(platform));
        }
        if (candidates.size() == 1) {
            return play(candidates.get(0).id, platform, musicInfoJson, downloadQuality);
        }

        final List<java.util.concurrent.Future<String>> futures =
                new java.util.ArrayList<java.util.concurrent.Future<String>>();
        final List<String> errors = java.util.Collections.synchronizedList(new ArrayList<String>());
        java.util.concurrent.ExecutorService pool =
                java.util.concurrent.Executors.newFixedThreadPool(Math.min(candidates.size(), 6));
        try {
            for (final Plugin p : candidates) {
                futures.add(pool.submit(new java.util.concurrent.Callable<String>() {
                    @Override public String call() {
                        try {
                            String url = play(p.id, platform, musicInfoJson, downloadQuality);
                            if (url != null && (url.startsWith("http://") || url.startsWith("https://"))) {
                                return url;
                            }
                            errors.add(p.name + " 未返回地址");
                        } catch (Exception e) {
                            errors.add(p.name + "：" + (e.getMessage() == null ? "解析失败" : e.getMessage()));
                        }
                        return null;
                    }
                }));
            }
            String answer = null;
            long deadline = System.currentTimeMillis() + 32000L;
            while (System.currentTimeMillis() < deadline && answer == null) {
                for (java.util.concurrent.Future<String> f : futures) {
                    if (f.isDone() && answer == null) {
                        try {
                            String v = f.get(0, java.util.concurrent.TimeUnit.MILLISECONDS);
                            if (v != null && v.length() > 0) { answer = v; break; }
                        } catch (java.util.concurrent.TimeoutException ignored) {
                        } catch (java.util.concurrent.CancellationException ignored) {
                        } catch (Exception e) {
                            errors.add(e.getMessage());
                        }
                    }
                }
                if (answer == null) {
                    try { Thread.sleep(40); } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
            if (answer != null) return answer;
        } finally {
            pool.shutdownNow();
        }
        String hint = errors.isEmpty() ? "脚本未返回有效播放地址" : errors.get(0);
        throw new IOException("多源竞速均未拿到播放地址（" + candidates.size()
                + " 个脚本）：" + hint);
    }

    /** 导入后自检：真实搜索 → 目录取链 → 脚本解析 → 拉取音频首字节。 */
    public static String test(String pluginId) throws Exception {
        Plugin p = find(pluginId);
        if (p == null) throw new IOException("音源不存在");
        Exception last = null;
        for (String platform : LxPlatformSearch.supportedNames().keySet()) {
            if (p.sources == null || p.sources.optJSONObject(platform) == null) continue;
            List<Book> books = LxPlatformSearch.search(platform, "三国", 1);
            for (int i = 0; i < Math.min(books.size(), 5); i++) {
                Book b = books.get(i);
                b.source = "lx_" + platform;
                LxPlatformSource source = new LxPlatformSource(platform, 1);
                Source.ChapterPage page = source.chapterPage(b, 0);
                if (page.chapters.isEmpty()) continue;
                try {
                    String url = source.audio(page.chapters.get(0));
                    int n = probeFirstBytes(url);
                    return "✓ 链路跑通（" + LxPlatformSearch.shortLabel(platform) + "）\n"
                            + "搜索、目录、脚本解析和音频首字节拉取均成功\n" + url;
                } catch (Exception e) {
                    last = e;
                }
            }
        }
        throw last == null ? new IOException("没有可测试的平台") : last;
    }

    private static int probeFirstBytes(String url) throws IOException {
        return probeFirstBytes(url, 10000);
    }

    private static int probeFirstBytes(String url, int timeoutMs) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(timeoutMs);
            c.setReadTimeout(timeoutMs);
            c.setRequestProperty("User-Agent", Http.UA);
            c.setRequestProperty("Range", "bytes=0-63");
            int code = c.getResponseCode();
            if (code != 200 && code != 206) throw new IOException("音频地址拉流失败 HTTP " + code);
            InputStream in = c.getInputStream();
            try {
                int count = in.read(new byte[64]);
                if (count <= 0) throw new IOException("音频地址返回空内容");
            } finally { try { in.close(); } catch (Throwable ignored) { } }
            return code;
        } finally { c.disconnect(); }
    }

    private static String meta(String script, String key, String fallback) {
        String head = script.substring(0, Math.min(script.length(), 6000));
        Matcher m = Pattern.compile("@" + Pattern.quote(key) + "\\s+([^\\r\\n*]+)").matcher(head);
        return m.find() ? m.group(1).trim() : fallback;
    }

    private static byte[] readBytes(InputStream in, int limit) throws IOException {
        if (in == null) throw new IOException("无法读取文件");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
            if (out.size() > limit) throw new IOException("文件过大");
        }
        return out.toByteArray();
    }

    private static String sha256(byte[] bytes) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder sb = new StringBuilder(d.length * 2);
        for (byte b : d) sb.append(String.format(java.util.Locale.US, "%02x", b & 255));
        return sb.toString();
    }

    private static String join(List<String> list, String sep) {
        StringBuilder sb = new StringBuilder();
        for (String s : list) { if (sb.length() > 0) sb.append(sep); sb.append(s); }
        return sb.toString();
    }
}
