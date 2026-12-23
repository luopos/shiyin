package com.shiyin.app.source;

import com.shiyin.app.model.Chapter;
import com.shiyin.app.net.Http;

import org.json.JSONArray;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 本地目录分页规则执行器：订阅只下发规则，App 在本机直连上游拉取单页目录并解析。
 *
 * <p>规则挂在订阅 {@code detail.chapters.paged.rules} 数组里，按顺序执行，第一条返回
 * 非空章节列表的规则生效；失败（网络错误、非 2xx、上游 error/apiStatus 异常、解析为空）
 * 自动换下一条；全部失败由 {@link JsonSource} 回退到 {@code paged.url} 代理兜底。
 *
 * <p>URL 模板变量（注意 page 与既有 paged.url 一致，是从 0 开始的页码）：
 * <pre>
 *   {id} / {bookId}  书籍 id（URL 编码）
 *   {page} / {page0} 从 0 开始的页码（第 1 页 = 0）
 *   {page1} / {pageNum} 从 1 开始的页码（第 1 页 = 1）
 *   {pageSize}       每页条数（50）
 * </pre>
 *
 * <p>字段映射 fields 支持 id、title、duration、paid、paidAny：
 * <ul>
 *   <li>普通字符串为 JSON 点路径（如 "name"）或 HTML 提取对象 {selector, attr, regex}。</li>
 *   <li>id 字符串里若含 {@code {...}} 则按模板拼接：优先取当前条目的同名字段，
 *       取不到再取上下文变量（bookId/id）。例如 "{bookId}*{section}"。</li>
 *   <li>paid 支持布尔 true、数字大于 0、"1"；paidAny 为点路径数组，任一成立即付费。</li>
 * </ul>
 */
public final class ChapterRules {

    /** 请求接口：与 Http 解耦，便于纯 JVM 单元测试。 */
    public interface Fetcher {
        String get(String url, Map<String, String> headers) throws IOException;
    }

    private static final Fetcher DEFAULT_FETCHER = new Fetcher() {
        @Override public String get(String url, Map<String, String> headers) throws IOException {
            Map<String, String> h = headers == null
                    ? new HashMap<String, String>() : new HashMap<>(headers);
            boolean hasUa = false;
            for (String k : h.keySet()) {
                if ("User-Agent".equalsIgnoreCase(k)) { hasUa = true; break; }
            }
            if (!hasUa) h.put("User-Agent", Http.UA_DESKTOP);
            if (!h.containsKey("Accept")) h.put("Accept", "application/json, text/plain, */*");
            // 目录用单次请求：失败立即换下一条规则或代理兜底，避免 4 轮重试把等待拉长到一分钟
            Http.Resp r = Http.once(url, h);
            if (!r.ok()) throw new IOException("HTTP " + r.code);
            String text = r.text == null ? "" : r.text.trim();
            if (text.length() == 0) throw new IOException("空响应");
            return text;
        }
    };

    private ChapterRules() {
    }

    public static boolean hasRules(JSONObject paged) {
        return paged != null && paged.optJSONArray("rules") != null
                && paged.optJSONArray("rules").length() > 0;
    }

    public static Source.ChapterPage run(JSONObject paged, Map<String, String> urlVars,
                                         Map<String, String> rawVars, Map<String, String> baseHeaders,
                                         int page, int pageSize) throws Exception {
        return run(paged, urlVars, rawVars, baseHeaders, page, pageSize, DEFAULT_FETCHER);
    }

    public static Source.ChapterPage run(JSONObject paged, Map<String, String> urlVars,
                                         Map<String, String> rawVars, Map<String, String> baseHeaders,
                                         int page, int pageSize, Fetcher fetcher) throws Exception {
        JSONArray rules = paged == null ? null : paged.optJSONArray("rules");
        if (rules == null || rules.length() == 0) throw new IOException("未配置本地目录规则");
        String lastError = "无可用规则";
        for (int i = 0; i < rules.length(); i++) {
            JSONObject rule = rules.optJSONObject(i);
            if (rule == null) continue;
            try {
                Source.ChapterPage out = execute(rule, urlVars, rawVars, baseHeaders, page, pageSize, fetcher);
                if (out.chapters != null && !out.chapters.isEmpty()) return out;
                lastError = "规则 " + i + " 返回空目录";
            } catch (Exception e) {
                lastError = String.valueOf(e.getMessage() == null ? e : e.getMessage());
            }
        }
        throw new IOException("所有本地目录规则均失败：" + lastError);
    }

    private static Source.ChapterPage execute(JSONObject rule, Map<String, String> urlVars,
                                               Map<String, String> rawVars, Map<String, String> baseHeaders,
                                               int page, int pageSize, Fetcher fetcher) throws Exception {
        String url = expandTemplate(rule.optString("url", ""), urlVars);
        if (url.length() == 0) throw new IOException("目录规则缺少 url");
        Map<String, String> headers = new HashMap<>();
        if (baseHeaders != null) headers.putAll(baseHeaders);
        JSONObject rh = rule.optJSONObject("headers");
        if (rh != null) {
            Iterator<String> it = rh.keys();
            while (it.hasNext()) {
                String k = it.next();
                headers.put(k, rh.optString(k, ""));
            }
        }
        String body = fetcher.get(url, headers);
        Source.ChapterPage out = new Source.ChapterPage();
        out.page = page;
        out.networkPaged = true;
        if ("html".equalsIgnoreCase(rule.optString("type", "json"))) {
            parseHtml(body, rule, out.chapters, rawVars, page, pageSize);
        } else {
            parseJson(body, rule, out, rawVars, page, pageSize);
        }
        return out;
    }

    private static void parseJson(String body, JSONObject rule, Source.ChapterPage out,
                                  Map<String, String> rawVars, int page, int pageSize) throws Exception {
        JSONObject root = new JSONObject(body);
        String err = root.optString("error", "");
        if (err.length() > 0 && !"null".equals(err)) throw new IOException("上游 error: " + err);
        if (root.has("apiStatus") && root.optInt("apiStatus", 0) != 0) {
            throw new IOException("上游 apiStatus=" + root.optInt("apiStatus"));
        }
        String st = root.optString("status", "");
        if (st.matches("(?i)^n\\d+$")) throw new IOException("上游繁忙 " + st);

        Object picked = SearchRules.pick(root, rule.optString("items", "items"));
        if (!(picked instanceof JSONArray)) throw new IOException("目录数组路径不存在");
        JSONArray arr = (JSONArray) picked;
        JSONObject fields = rule.optJSONObject("fields");
        long offset = (long) page * pageSize;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject item = arr.optJSONObject(i);
            if (item == null) continue;
            Chapter c = fromJson(item, fields, rawVars);
            if (c == null) continue;
            c.index = (int) Math.min(Integer.MAX_VALUE, offset + out.chapters.size());
            out.chapters.add(c);
        }
        int total = -1;
        String totalPath = rule.optString("total", "");
        if (totalPath.length() > 0) total = intVal(SearchRules.pick(root, totalPath), -1);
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
            Object mv = SearchRules.pick(root, morePath);
            if (mv != null && mv != JSONObject.NULL) out.hasMore = truthy(mv);
        }
    }

    private static Chapter fromJson(JSONObject item, JSONObject fields, Map<String, String> rawVars) {
        String id = jsonField(item, fields, "id", rawVars);
        String title = jsonField(item, fields, "title", rawVars);
        if (title.length() == 0 && id.length() == 0) return null;
        Chapter c = new Chapter(title.length() == 0 ? id : clean(title), id);
        c.id = id;
        c.title = clean(title);
        c.bookId = rawVars.get("id") != null ? rawVars.get("id") : "";
        String duration = jsonField(item, fields, "duration", rawVars);
        try {
            c.duration = (int) Double.parseDouble(duration.trim());
        } catch (Exception ignored) {
            c.duration = 0;
        }
        boolean paid = truthy(jsonField(item, fields, "paid", rawVars));
        if (!paid && fields != null) {
            JSONArray any = fields.optJSONArray("paidAny");
            if (any != null) {
                for (int i = 0; i < any.length(); i++) {
                    Object v = SearchRules.pick(item, any.optString(i));
                    if (v != null && truthy(String.valueOf(v))) { paid = true; break; }
                }
            }
        }
        c.paid = paid;
        return c;
    }

    private static String jsonField(JSONObject item, JSONObject fields, String key,
                                    Map<String, String> rawVars) {
        if (fields == null) return "";
        Object spec = fields.opt(key);
        if (spec == null) return "";
        String path;
        if (spec instanceof JSONObject) {
            JSONObject fs = (JSONObject) spec;
            path = fs.optString("path", key);
        } else {
            path = String.valueOf(spec);
        }
        String value = "";
        if (path.indexOf('{') >= 0) {
            value = expandItemTemplate(path, item, rawVars);
        } else if (path.length() > 0) {
            Object v = SearchRules.pick(item, path);
            value = v == null || v == JSONObject.NULL ? "" : String.valueOf(v);
        }
        if (spec instanceof JSONObject) {
            String regex = ((JSONObject) spec).optString("regex", "");
            if (regex.length() > 0 && value.length() > 0) {
                Matcher m = Pattern.compile(regex).matcher(value);
                value = m.find() ? (m.groupCount() >= 1 ? m.group(1) : m.group()) : "";
            }
        }
        return value.trim();
    }

    /** 模板里的 {key} 先查当前条目字段，查不到再查上下文（bookId/id/page 等）。 */
    private static String expandItemTemplate(String template, JSONObject item, Map<String, String> rawVars) {
        Matcher m = Pattern.compile("\\{([^{}]+)\\}").matcher(template);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String key = m.group(1);
            Object v = item.opt(key);
            String replacement = v != null && v != JSONObject.NULL ? String.valueOf(v) : "";
            if (replacement.length() == 0 && rawVars != null && rawVars.get(key) != null) {
                replacement = rawVars.get(key);
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static void parseHtml(String body, JSONObject rule, List<Chapter> out,
                                  Map<String, String> rawVars, int page, int pageSize) throws IOException {
        String selector = rule.optString("itemSelector", "");
        if (selector.length() == 0) throw new IOException("html 目录规则缺少 itemSelector");
        JSONObject fields = rule.optJSONObject("fields");
        long offset = (long) page * pageSize;
        for (Element el : Jsoup.parse(body).select(selector)) {
            String id = htmlField(el, fields == null ? null : fields.optJSONObject("id"));
            String title = htmlField(el, fields == null ? null : fields.optJSONObject("title"));
            if (title.length() == 0 && id.length() == 0) continue;
            Chapter c = new Chapter(clean(title.length() == 0 ? id : title), id);
            c.id = id;
            c.bookId = rawVars.get("id") != null ? rawVars.get("id") : "";
            String duration = htmlField(el, fields == null ? null : fields.optJSONObject("duration"));
            try { c.duration = (int) Double.parseDouble(duration.trim()); } catch (Exception ignored) { }
            c.paid = truthy(htmlField(el, fields == null ? null : fields.optJSONObject("paid")));
            c.index = (int) Math.min(Integer.MAX_VALUE, offset + out.size());
            out.add(c);
        }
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

    public static String expandTemplate(String template, Map<String, String> vars) {
        String out = template == null ? "" : template;
        if (vars != null) {
            for (Map.Entry<String, String> e : vars.entrySet()) {
                out = out.replace("{" + e.getKey() + "}", e.getValue() == null ? "" : e.getValue());
            }
        }
        return out;
    }

    private static int intVal(Object v, int fallback) {
        if (v instanceof Number) return ((Number) v).intValue();
        try { return (int) Double.parseDouble(String.valueOf(v).trim()); } catch (Exception e) { return fallback; }
    }

    private static boolean truthy(Object v) {
        if (v == null || v == JSONObject.NULL) return false;
        if (v instanceof Boolean) return (Boolean) v;
        String s = String.valueOf(v).trim();
        if ("true".equalsIgnoreCase(s)) return true;
        if ("false".equalsIgnoreCase(s) || s.length() == 0) return false;
        try { return Double.parseDouble(s) > 0; } catch (Exception e) { return false; }
    }

    private static String clean(String s) {
        return s == null ? "" : s.replaceAll("<[^>]+>", "").replaceAll("\\s+", " ").trim();
    }
}
