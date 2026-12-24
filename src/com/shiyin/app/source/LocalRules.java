package com.shiyin.app.source;

import com.shiyin.app.model.Book;
import com.shiyin.app.model.Chapter;
import com.shiyin.app.net.Http;

import org.json.JSONArray;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;

import java.io.IOException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 本地规则引擎：订阅只下发规则，App 在本机直连上游取数并解析。
 *
 * <p>统一承接三类数据请求：搜索（search.rules）、目录（detail.chapters.paged.rules）、
 * 播放（play.rules）。三类规则的差别只在「取什么字段」，请求与降级逻辑共用一份实现。
 *
 * <p>为什么要放到本地：源站对中转不友好 —— 经服务器访问会遇到证书链拒绝（525）、
 * 出口 IP 限制（403）、并发上限（429），以及中转站自身故障（空返回 / 403 请验证）。
 * 在手机本机请求时每个用户走自己的出口 IP，成功率与速度都更好，也不容易一起被限。
 *
 * <p>规则数组按顺序逐条执行，第一条返回「非空结果」的规则生效；某条规则网络失败、
 * 超时、返回非 2xx、响应里带 error 字段、解析为空时自动换下一条。
 *
 * <p>支持的规则字段：
 * <pre>
 *   type      "json"(默认) | "text" | "html"
 *   method    "GET"(默认) | "POST"
 *   url       请求地址模板
 *   body      POST 请求体模板（method=POST 时可用，支持 {kw} {page} 等变量）
 *   headers   可选请求头，与源级 headers 合并（同名以规则内为准）
 *             值支持 {session} 占位：每次请求生成新的会话 UUID
 *   items     json：结果数组的点路径
 *   field     json：单值字段的点路径（播放地址这类）
 *   fieldBy   json：数组里每条记录取地址的字段名
 *   itemSelector  html：每条结果的 CSS 选择器
 *   total     json：总数字段的点路径
 *   hasMore   json：是否还有更多的字段点路径
 *   errorKeys json：这些字段非空即视为失败（如上游自报的 msg）
 *   urlRegex  从响应正文用正则提取地址
 *   fields    字段映射（id/title/author/narrator/cover/desc/duration/paid/paidAny）
 * </pre>
 *
 * <p>模板变量（url 与 body 通用）：
 * <pre>
 *   {kw} {page} {page0} {page1} {pagePrefix}   搜索场景
 *   {id} {bookId} {page} {pageSize}             目录场景
 *   {chapterId} {section} {rid}                 播放场景
 * </pre>
 */
public final class LocalRules {

    /** 请求接口：把执行与 Http 解耦，便于纯 JVM 单元测试。 */
    public interface Fetcher {
        String request(String method, String url, String body, Map<String, String> headers)
                throws IOException;
    }

    private static final Fetcher DEFAULT_FETCHER = new Fetcher() {
        @Override public String request(String method, String url, String body,
                                        Map<String, String> headers) throws IOException {
            Map<String, String> h = headers == null
                    ? new HashMap<String, String>() : new HashMap<>(headers);
            boolean hasUa = false;
            for (String k : h.keySet()) {
                if ("User-Agent".equalsIgnoreCase(k)) { hasUa = true; break; }
            }
            if (!hasUa) h.put("User-Agent", Http.UA_DESKTOP);
            if (!h.containsKey("Accept")) h.put("Accept", "*/*");
            Http.Resp r;
            if ("POST".equalsIgnoreCase(method)) {
                r = Http.postOnce(url, body, "application/json; charset=utf-8", h, Http.UA_DESKTOP);
            } else {
                r = Http.once(url, h);
            }
            if (!r.ok()) throw new IOException("HTTP " + r.code);
            String text = r.text == null ? "" : r.text.trim();
            if (text.length() == 0) throw new IOException("空响应");
            return text;
        }
    };

    /** 单条规则的超时上限（毫秒）：某个上游挂起时不能拖垮整条降级链。 */
    public static final int RULE_TIMEOUT_MS = 6000;

    /**
     * 上游给的提示（例如官方接口对未购买的付费集回「收费章节未购买」）。
     *
     * <p>只用于最后一条路也失败时的错误文案，不参与降级判断 —— 判定标准很简单：
     * 谁真的返回了地址就用谁。
     */
    private static final ThreadLocal<String> LAST_HINT = new ThreadLocal<String>();

    /** 单条规则超时。 */
    public static final class TimeoutException extends IOException {
        public TimeoutException(String message) { super(message); }
    }

    private LocalRules() {
    }

    /* ---------------- 搜索 ---------------- */

    public static List<Book> search(JSONArray rules, String keyword, int page,
                                    Map<String, String> baseHeaders) throws Exception {
        return search(rules, keyword, page, baseHeaders, DEFAULT_FETCHER);
    }

    public static List<Book> search(JSONArray rules, String keyword, int page,
                                    Map<String, String> baseHeaders, Fetcher fetcher) throws Exception {
        Map<String, String> vars = new HashMap<>();
        vars.put("kw", enc(keyword));
        vars.put("page", String.valueOf(page));
        vars.put("page0", String.valueOf(page - 1));
        vars.put("page1", String.valueOf(page + 1));
        vars.put("pagePrefix", page > 1 ? (page + "/") : "");
        String lastError = "无可用规则";
        for (int i = 0; i < rules.length(); i++) {
            JSONObject rule = rules.optJSONObject(i);
            if (rule == null) continue;
            try {
                String body = fetch(rule, vars, baseHeaders, fetcher);
                List<Book> items = "html".equalsIgnoreCase(rule.optString("type", "json"))
                        ? parseBooksHtml(body, rule) : parseBooksJson(body, rule);
                if (!items.isEmpty()) return items;
                lastError = "规则 " + i + " 未匹配到结果";
            } catch (Exception e) {
                lastError = message(e);
            }
        }
        throw new IOException("所有搜索规则均失败：" + lastError);
    }

    /* ---------------- 目录 ---------------- */

    public static Source.ChapterPage chapters(JSONObject paged, Map<String, String> urlVars,
                                             Map<String, String> rawVars, int page, int pageSize,
                                             Map<String, String> baseHeaders) throws Exception {
        return chapters(paged, urlVars, rawVars, page, pageSize, baseHeaders, DEFAULT_FETCHER);
    }

    public static Source.ChapterPage chapters(JSONObject paged, Map<String, String> urlVars,
                                             Map<String, String> rawVars, int page, int pageSize,
                                             Map<String, String> baseHeaders,
                                             Fetcher fetcher) throws Exception {
        JSONArray rules = paged == null ? null : paged.optJSONArray("rules");
        if (rules == null || rules.length() == 0) throw new IOException("未配置本地目录规则");
        Map<String, String> vars = new HashMap<>(urlVars);
        vars.put("page", String.valueOf(page));
        vars.put("page0", String.valueOf(page));
        vars.put("page1", String.valueOf(page + 1));
        vars.put("pageSize", String.valueOf(pageSize));
        String lastError = "无可用规则";
        for (int i = 0; i < rules.length(); i++) {
            JSONObject rule = rules.optJSONObject(i);
            if (rule == null) continue;
            try {
                String body = fetch(rule, vars, baseHeaders, fetcher);
                Source.ChapterPage out = "html".equalsIgnoreCase(rule.optString("type", "json"))
                        ? parseChaptersHtml(body, rule, rawVars, page, pageSize)
                        : parseChaptersJson(body, rule, rawVars, page, pageSize);
                if (out.chapters != null && !out.chapters.isEmpty()) return out;
                lastError = "规则 " + i + " 返回空目录";
            } catch (Exception e) {
                lastError = message(e);
            }
        }
        throw new IOException("所有本地目录规则均失败：" + lastError);
    }

    /* ---------------- 播放 ---------------- */

    public static String play(JSONObject play, Chapter chapter, Map<String, String> rawVars,
                              Map<String, String> baseHeaders) throws Exception {
        return play(play, chapter, rawVars, baseHeaders, DEFAULT_FETCHER);
    }

    public static String play(JSONObject play, Chapter chapter, Map<String, String> rawVars,
                              Map<String, String> baseHeaders, Fetcher fetcher) throws Exception {
        JSONArray rules = play == null ? null : play.optJSONArray("rules");
        if (rules == null || rules.length() == 0) throw new IOException("未配置本地播放规则");
        LAST_HINT.remove();

        // 多通道并发竞速：谁先真的返回地址就用谁。
        // 不做付费预判 —— 官方接口对未购买的付费集不给地址，但中转站与秒哒照样给，
        // 所以「有没有地址」是唯一判据，不能提前根据提示下结论。
        final java.util.List<java.util.concurrent.Future<String>> futures =
                new java.util.ArrayList<>();
        final java.util.List<String> errors =
                java.util.Collections.synchronizedList(new java.util.ArrayList<String>());
        final java.util.concurrent.ExecutorService pool =
                java.util.concurrent.Executors.newFixedThreadPool(Math.max(1, rules.length()));
        try {
            for (int i = 0; i < rules.length(); i++) {
                final JSONObject rule = rules.optJSONObject(i);
                if (rule == null) continue;
                futures.add(pool.submit(new java.util.concurrent.Callable<String>() {
                    @Override public String call() {
                        try {
                            String body = fetchWithTimeout(rule, rawVars, baseHeaders, fetcher);
                            String address = extractAddress(rule, body);
                            if (address != null && address.length() > 0) return address;
                            errors.add("未返回地址");
                        } catch (Exception e) {
                            errors.add(message(e));
                        }
                        return null;
                    }
                }));
            }
            // 谁先完成用谁（不按规则顺序等，否则慢的那条会挡住已经成功的那条）
            String answer = null;
            long deadline = System.currentTimeMillis()
                    + RULE_TIMEOUT_MS + 1500;
            while (System.currentTimeMillis() < deadline && answer == null) {
                for (java.util.concurrent.Future<String> f : futures) {
                    if (!f.isDone() || answer != null) continue;
                    try {
                        String v = f.get(0, java.util.concurrent.TimeUnit.MILLISECONDS);
                        if (v != null && v.length() > 0) { answer = v; break; }
                    } catch (java.util.concurrent.TimeoutException ignored) {
                        // 还没完成，下一轮再看
                    } catch (java.util.concurrent.CancellationException ignored) {
                        // 被超时取消
                    } catch (Exception e) {
                        errors.add(message(e));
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

        // 所有上游都没给出地址：把上游的提示带上，用户能看懂是什么问题
        String hint = LAST_HINT.get();
        String detail = errors.isEmpty() ? "无可用规则" : errors.get(0);
        if (hint != null && hint.length() > 0) {
            throw new IOException("所有播放通道都没有拿到地址（" + hint + "）");
        }
        throw new IOException("所有本地播放规则均失败：" + detail);
    }

    /* ---------------- 请求 ---------------- */

    /** 执行一条规则并返回响应正文；带单条超时。 */
    private static String fetchWithTimeout(JSONObject rule, Map<String, String> vars,
                                           Map<String, String> baseHeaders,
                                           final Fetcher fetcher) throws Exception {
        final java.util.concurrent.Callable<String> task =
                new java.util.concurrent.Callable<String>() {
                    @Override public String call() throws Exception {
                        return fetch(rule, vars, baseHeaders, fetcher);
                    }
                };
        java.util.concurrent.ExecutorService pool =
                java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            java.util.concurrent.Future<String> f = pool.submit(task);
            try {
                return f.get(RULE_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
            } catch (java.util.concurrent.TimeoutException timeout) {
                f.cancel(true);
                throw new TimeoutException("请求超时");
            } catch (java.util.concurrent.ExecutionException e) {
                Throwable cause = e.getCause();
                if (cause instanceof Exception) throw (Exception) cause;
                if (cause instanceof Error) throw (Error) cause;
                throw new IOException(cause);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw e;
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private static String fetch(JSONObject rule, Map<String, String> vars,
                                Map<String, String> baseHeaders, Fetcher fetcher) throws Exception {
        String url = expand(rule.optString("url", ""), vars);
        if (url.length() == 0) throw new IOException("规则缺少 url");
        String method = rule.optString("method", "GET");
        String body = rule.optString("body", "");
        if (body.length() > 0) body = expand(body, vars);

        Map<String, String> headers = new HashMap<>();
        if (baseHeaders != null) headers.putAll(baseHeaders);
        JSONObject rh = rule.optJSONObject("headers");
        if (rh != null) {
            Iterator<String> it = rh.keys();
            while (it.hasNext()) {
                String k = it.next();
                headers.put(k, expand(rh.optString(k, ""), vars));
            }
        }
        return fetcher.request(method, url, body, headers);
    }

    /* ---------------- 播放地址提取 ---------------- */

    private static String extractAddress(JSONObject rule, String body) throws Exception {
        String type = rule.optString("type", "json").toLowerCase();
        if ("text".equals(type) || "url".equals(type)) {
            String regex = rule.optString("urlRegex", "");
            if (regex.length() > 0) {
                Matcher m = Pattern.compile(regex).matcher(body);
                if (m.find()) {
                    String v = (m.groupCount() >= 1 ? m.group(1) : m.group()).trim();
                    if (isUrl(v)) return v;
                }
                throw new IOException("响应里没有匹配到地址");
            }
            String trimmed = body.trim();
            if (!isUrl(trimmed)) throw new IOException("响应不是播放地址");
            return trimmed;
        }
        JSONObject root = new JSONObject(body);
        String err = root.optString("error", "");
        if (err.length() > 0 && !"null".equals(err)) throw new IOException("上游错误：" + err);

        // errorKeys 只是提示信息（例如官方接口对未购买的付费集回「收费章节未购买」）。
        // 这里不能当成致命错误直接终止降级链 —— 后面的上游往往照样能拿到地址
        // （实测官方不给付费集地址，秒哒与中转站都能给）。
        // 所以只记录提示，继续往下找地址；只有所有上游都拿不到才报错。
        String hint = "";
        JSONArray errorKeys = rule.optJSONArray("errorKeys");
        if (errorKeys != null) {
            for (int i = 0; i < errorKeys.length(); i++) {
                String key = errorKeys.optString(i, "");
                if (key.length() == 0) continue;
                Object v = pick(root, key);
                if (v == null || v == JSONObject.NULL) continue;
                String text = String.valueOf(v).trim();
                if (text.length() == 0) continue;
                hint = text;
                break;
            }
        }
        LAST_HINT.set(hint);

        String field = rule.optString("field", "");
        if (field.length() > 0) {
            Object v = pick(root, field);
            if (v == null || v == JSONObject.NULL) throw new IOException("响应里没有播放地址字段");
            String url = String.valueOf(v).trim();
            if (!isUrl(url)) throw new IOException("播放地址字段不是有效链接");
            return url;
        }

        String itemsPath = rule.optString("items", "");
        if (itemsPath.length() > 0) {
            Object picked = pick(root, itemsPath);
            if (!(picked instanceof JSONArray)) throw new IOException("播放列表路径不存在");
            JSONArray arr = (JSONArray) picked;
            String fieldBy = rule.optString("fieldBy", "path");
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item == null) continue;
                Object v = pick(item, fieldBy);
                if (v == null || v == JSONObject.NULL) continue;
                String url = String.valueOf(v).trim();
                if (isUrl(url)) return url;
            }
            throw new IOException("播放列表里没有可用地址");
        }

        String regex = rule.optString("urlRegex", "");
        if (regex.length() > 0) {
            Matcher m = Pattern.compile(regex).matcher(body);
            if (m.find()) {
                String url = (m.groupCount() >= 1 ? m.group(1) : m.group()).trim();
                if (isUrl(url)) return url;
            }
        }
        throw new IOException("响应里没有播放地址");
    }

    /* ---------------- 搜索结果解析 ---------------- */

    private static List<Book> parseBooksJson(String body, JSONObject rule) throws Exception {
        JSONObject root = new JSONObject(body);
        String err = root.optString("error", "");
        if (err.length() > 0 && !"null".equals(err)) throw new IOException("上游错误：" + err);
        Object picked = pick(root, rule.optString("items", "items"));
        if (!(picked instanceof JSONArray)) return new ArrayList<>();
        JSONArray arr = (JSONArray) picked;
        JSONObject fields = rule.optJSONObject("fields");
        List<Book> out = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject item = arr.optJSONObject(i);
            if (item == null) continue;
            String title = field(item, fields, "title");
            if (title.length() == 0) continue;
            Book b = new Book("", field(item, fields, "id"), clean(title));
            b.author = clean(field(item, fields, "author"));
            b.narrator = clean(field(item, fields, "narrator"));
            b.cover = absUrl(field(item, fields, "cover"));
            b.desc = clean(field(item, fields, "desc"));
            out.add(b);
        }
        return out;
    }

    private static List<Book> parseBooksHtml(String body, JSONObject rule) {
        String selector = rule.optString("itemSelector", "");
        if (selector.length() == 0) return new ArrayList<>();
        JSONObject fields = rule.optJSONObject("fields");
        List<Book> out = new ArrayList<>();
        for (Element item : Jsoup.parse(body).select(selector)) {
            String id = htmlField(item, fields == null ? null : fields.optJSONObject("id"));
            String title = htmlField(item, fields == null ? null : fields.optJSONObject("title"));
            if (title.length() == 0) continue;
            Book b = new Book("", id, clean(title));
            b.author = clean(htmlField(item, fields == null ? null : fields.optJSONObject("author")));
            b.narrator = clean(htmlField(item, fields == null ? null : fields.optJSONObject("narrator")));
            b.cover = absUrl(htmlField(item, fields == null ? null : fields.optJSONObject("cover")));
            b.desc = clean(htmlField(item, fields == null ? null : fields.optJSONObject("desc")));
            out.add(b);
        }
        return out;
    }

    /* ---------------- 目录解析 ---------------- */

    private static Source.ChapterPage parseChaptersJson(String body, JSONObject rule,
                                                         Map<String, String> rawVars,
                                                         int page, int pageSize) throws Exception {
        JSONObject root = new JSONObject(body);
        String err = root.optString("error", "");
        if (err.length() > 0 && !"null".equals(err)) throw new IOException("上游错误：" + err);
        if (root.has("apiStatus") && root.optInt("apiStatus", 0) != 0) {
            throw new IOException("上游 apiStatus=" + root.optInt("apiStatus"));
        }
        String st = root.optString("status", "");
        if (st.matches("(?i)^n\\d+$")) throw new IOException("上游繁忙 " + st);

        Object picked = pick(root, rule.optString("items", "items"));
        if (!(picked instanceof JSONArray)) throw new IOException("目录数组路径不存在");
        JSONArray arr = (JSONArray) picked;
        JSONObject fields = rule.optJSONObject("fields");
        Source.ChapterPage out = new Source.ChapterPage();
        out.page = page;
        out.networkPaged = true;
        long offset = (long) page * pageSize;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject item = arr.optJSONObject(i);
            if (item == null) continue;
            Chapter c = chapterOf(item, fields, rawVars);
            if (c == null) continue;
            c.index = (int) Math.min(Integer.MAX_VALUE, offset + out.chapters.size());
            out.chapters.add(c);
        }
        int total = -1;
        String totalPath = rule.optString("total", "");
        if (totalPath.length() > 0) total = intVal(pick(root, totalPath), -1);
        if (total < 0) {
            total = out.chapters.isEmpty() ? (int) Math.min(Integer.MAX_VALUE, offset)
                    : (int) Math.min(Integer.MAX_VALUE, offset + out.chapters.size());
            out.total = total;
            out.hasMore = out.chapters.size() >= pageSize;
        } else {
            out.total = total;
            out.hasMore = offset + out.chapters.size() < total;
        }
        String morePath = rule.optString("hasMore", "");
        if (morePath.length() > 0) {
            Object mv = pick(root, morePath);
            if (mv != null && mv != JSONObject.NULL) out.hasMore = truthy(mv);
        }
        return out;
    }

    private static Source.ChapterPage parseChaptersHtml(String body, JSONObject rule,
                                                         Map<String, String> rawVars,
                                                         int page, int pageSize) {
        Source.ChapterPage out = new Source.ChapterPage();
        out.page = page;
        out.networkPaged = true;
        String selector = rule.optString("itemSelector", "");
        if (selector.length() == 0) return out;
        JSONObject fields = rule.optJSONObject("fields");
        long offset = (long) page * pageSize;
        for (Element el : Jsoup.parse(body).select(selector)) {
            String id = htmlField(el, fields == null ? null : fields.optJSONObject("id"));
            String title = htmlField(el, fields == null ? null : fields.optJSONObject("title"));
            if (title.length() == 0 && id.length() == 0) continue;
            Chapter c = new Chapter(clean(title.length() == 0 ? id : title), id);
            c.id = id;
            c.bookId = rawVars.get("id") == null ? "" : rawVars.get("id");
            String duration = htmlField(el, fields == null ? null : fields.optJSONObject("duration"));
            try { c.duration = (int) Double.parseDouble(duration.trim()); } catch (Exception ignored) { }
            c.paid = truthy(htmlField(el, fields == null ? null : fields.optJSONObject("paid")));
            c.index = (int) Math.min(Integer.MAX_VALUE, offset + out.chapters.size());
            out.chapters.add(c);
        }
        return out;
    }

    private static Chapter chapterOf(JSONObject item, JSONObject fields, Map<String, String> rawVars) {
        String id = field(item, fields, "id", rawVars);
        String title = field(item, fields, "title", rawVars);
        if (title.length() == 0 && id.length() == 0) return null;
        Chapter c = new Chapter(title.length() == 0 ? id : clean(title), id);
        c.id = id;
        c.title = clean(title);
        c.bookId = rawVars.get("id") == null ? "" : rawVars.get("id");
        String duration = field(item, fields, "duration", rawVars);
        try {
            c.duration = (int) Double.parseDouble(duration.trim());
        } catch (Exception ignored) {
            c.duration = 0;
        }
        boolean paid = truthy(field(item, fields, "paid", rawVars));
        if (!paid && fields != null) {
            // paidAny：付费标志分散在多个字段时任一成立即付费。
            // listenPrice 常为 0 而 payType!=0 也表示付费，只看 listenPrice 会漏标，
            // 导致付费集被当免费集，取地址时被上游拒绝。
            JSONArray any = fields.optJSONArray("paidAny");
            if (any != null) {
                for (int i = 0; i < any.length(); i++) {
                    Object v = pick(item, any.optString(i));
                    if (v != null && truthy(String.valueOf(v))) { paid = true; break; }
                }
            }
        }
        c.paid = paid;
        return c;
    }

    /* ---------------- 字段工具 ---------------- */

    /** 字段映射：普通字符串是 JSON 点路径；对象形式支持 path/regex；含 {x} 走模板拼接。 */
    private static String field(JSONObject item, JSONObject fields, String key) {
        return field(item, fields, key, null);
    }

    private static String field(JSONObject item, JSONObject fields, String key,
                                Map<String, String> ctx) {
        if (fields == null) return "";
        Object spec = fields.opt(key);
        if (spec == null) return "";
        String path;
        String regex = "";
        if (spec instanceof JSONObject) {
            JSONObject fs = (JSONObject) spec;
            path = fs.optString("path", key);
            regex = fs.optString("regex", "");
        } else {
            path = String.valueOf(spec);
        }
        String value;
        if (path.indexOf('{') >= 0) {
            value = expandItemTemplate(path, item, ctx);
        } else if (path.length() > 0) {
            Object v = pick(item, path);
            value = v == null || v == JSONObject.NULL ? "" : String.valueOf(v);
        } else {
            value = "";
        }
        if (regex.length() > 0 && value.length() > 0) {
            Matcher m = Pattern.compile(regex).matcher(value);
            value = m.find() ? (m.groupCount() >= 1 ? m.group(1) : m.group()) : "";
        }
        return value.trim();
    }

    /**
     * 模板里的 {key} 先查当前条目字段，查不到再查上下文变量（bookId/id 等）。
     *
     * <p>例如章节 id 写成 {@code {bookId}*{section}}：{@code section} 来自条目本身，
     * {@code bookId} 来自请求上下文 —— 两者合起来才是可用的章节标识。
     */
    private static String expandItemTemplate(String template, JSONObject item,
                                             Map<String, String> ctx) {
        Matcher m = Pattern.compile("\\{([^{}]+)\\}").matcher(template);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String key = m.group(1);
            Object v = item.opt(key);
            String replacement = v != null && v != JSONObject.NULL ? String.valueOf(v) : "";
            if (replacement.length() == 0 && ctx != null && ctx.get(key) != null) {
                replacement = ctx.get(key);
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String htmlField(Element item, JSONObject spec) {
        if (spec == null) return "";
        try {
            Element target = item;
            String selector = spec.optString("selector", "");
            if (selector.length() > 0 && !"@".equals(selector)) target = item.selectFirst(selector);
            if (target == null) return "";
            String attr = spec.optString("attr", "");
            String raw = attr.length() > 0 ? target.attr(attr) : target.text();
            String regex = spec.optString("regex", "");
            if (regex.length() > 0 && raw.length() > 0) {
                Matcher m = Pattern.compile(regex).matcher(raw);
                if (!m.find()) return "";
                raw = m.groupCount() >= 1 ? m.group(1) : m.group();
            }
            return raw == null ? "" : raw.trim();
        } catch (Exception e) {
            return "";
        }
    }

    /** 点路径取值。 */
    public static Object pick(Object root, String path) {
        if (root == null || path == null || path.length() == 0) return root;
        Object cur = root;
        for (String seg : path.split("\\.")) {
            if (cur instanceof JSONObject) {
                cur = ((JSONObject) cur).opt(seg);
            } else if (cur instanceof JSONArray) {
                int idx;
                try {
                    idx = Integer.parseInt(seg);
                } catch (NumberFormatException e) {
                    return null;
                }
                JSONArray a = (JSONArray) cur;
                cur = idx >= 0 && idx < a.length() ? a.opt(idx) : null;
            } else {
                return null;
            }
            if (cur == null) return null;
        }
        return cur;
    }

    /** 模板替换：{key} 换成变量值；{session} 每次生成新的会话 UUID。 */
    public static String expand(String template, Map<String, String> vars) {
        String out = template == null ? "" : template;
        if (vars != null) {
            for (Map.Entry<String, String> e : vars.entrySet()) {
                out = out.replace("{" + e.getKey() + "}", e.getValue() == null ? "" : e.getValue());
            }
        }
        if (out.indexOf("{session}") >= 0) {
            out = out.replace("{session}", UUID.randomUUID().toString());
        }
        return out;
    }

    private static boolean isUrl(String value) {
        return value != null && (value.startsWith("http://") || value.startsWith("https://"));
    }

    private static int intVal(Object v, int fallback) {
        if (v instanceof Number) return ((Number) v).intValue();
        try {
            return (int) Double.parseDouble(String.valueOf(v).trim());
        } catch (Exception e) {
            return fallback;
        }
    }

    private static boolean truthy(Object v) {
        if (v == null || v == JSONObject.NULL) return false;
        if (v instanceof Boolean) return (Boolean) v;
        String s = String.valueOf(v).trim();
        if ("true".equalsIgnoreCase(s)) return true;
        if ("false".equalsIgnoreCase(s) || s.length() == 0) return false;
        try {
            return Double.parseDouble(s) > 0;
        } catch (Exception e) {
            return false;
        }
    }

    private static String clean(String s) {
        return s == null ? "" : s.replaceAll("<[^>]+>", "").replaceAll("\\s+", " ").trim();
    }

    private static String absUrl(String url) {
        if (url == null || url.length() == 0) return "";
        if (url.startsWith("//")) return "https:" + url;
        return url;
    }

    private static String message(Exception e) {
        String m = e.getMessage();
        return m == null ? String.valueOf(e) : m;
    }

    static String enc(String value) {
        try {
            return URLEncoder.encode(value == null ? "" : value, "UTF-8");
        } catch (Exception e) {
            return value == null ? "" : value;
        }
    }
}
