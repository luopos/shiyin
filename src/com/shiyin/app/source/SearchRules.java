package com.shiyin.app.source;

import com.shiyin.app.model.Book;
import com.shiyin.app.net.Http;

import org.json.JSONArray;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.io.IOException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 本地搜索规则执行器：订阅只下发「规则」，由 App 在本机直连上游执行。
 *
 * <p>为什么要放到本地：部分源站只对直连友好 —— 经中转服务器访问会因证书链
 * 或出口 IP 被拒（525 / 403 / 429）。放到手机本地执行时，每个用户走自己的出口 IP，
 * 受限概率小得多。
 *
 * <p>规则数组按顺序逐个执行，第一个返回「非空结果」的规则生效；某条规则网络报错、
 * 超时或解析为空时自动换下一条。全部失败才抛最后一个异常。
 *
 * <p>规则格式（search.rules 数组元素）：
 * <pre>
 * {
 *   "type": "html" | "json",          // 默认 json
 *   "url": "https://.../{kw}...",     // 支持 {kw} {page} {page0} {page1} {pagePrefix}
 *   "headers": { "Referer": "..." },   // 可选，与源级 headers 合并
 *   "itemSelector": "li.book-item",    // html：每条结果的 CSS 选择器
 *   "items": "books",                  // json：结果数组的点路径
 *   "fields": {                        // 字段映射
 *     "id":    { "selector": "a.title", "attr": "href", "regex": "id=(\\d+)" },      // html
 *     "title": { "selector": "a.title" },                                          // html
 *     "id": "id",                      // json：点路径，与 JsonSource 原有一致
 *     "title": "title"
 *   }
 * }
 * </pre>
 */
public final class SearchRules {

    /** 请求接口：把执行与 Http 解耦，便于纯 JVM 单元测试。 */
    public interface Fetcher {
        String get(String url, Map<String, String> headers) throws IOException;
    }

    private static final Fetcher DEFAULT_FETCHER = new Fetcher() {
        @Override public String get(String url, Map<String, String> headers) throws IOException {
            Map<String, String> h = headers == null ? new HashMap<String, String>() : new HashMap<>(headers);
            if (!h.containsKey("Accept")) {
                h.put("Accept", "*/*");
            }
            Http.Resp r = Http.get(url, h, Http.UA_DESKTOP);
            if (!r.ok()) throw new IOException("HTTP " + r.code);
            String text = r.text;
            if (text == null || text.trim().length() == 0) throw new IOException("空响应");
            return text;
        }
    };

    private SearchRules() {
    }

    public static boolean hasRules(JSONObject block) {
        return block != null && block.optJSONArray("rules") != null
                && block.optJSONArray("rules").length() > 0;
    }

    public static List<Book> run(JSONObject block, String keyword, int page,
                                 Map<String, String> baseHeaders) throws Exception {
        return run(block, keyword, page, baseHeaders, DEFAULT_FETCHER);
    }

    public static List<Book> run(JSONObject block, String keyword, int page,
                                 Map<String, String> baseHeaders, Fetcher fetcher) throws Exception {
        JSONArray rules = block.optJSONArray("rules");
        if (rules == null || rules.length() == 0) return new ArrayList<>();
        String lastError = "没有可用的搜索规则";
        List<Exception> failures = new ArrayList<>();
        for (int i = 0; i < rules.length(); i++) {
            JSONObject rule = rules.optJSONObject(i);
            if (rule == null) continue;
            try {
                List<Book> items = execute(rule, keyword, page, baseHeaders, fetcher);
                if (!items.isEmpty()) return items;
                lastError = "规则 " + i + " 未匹配到结果";
            } catch (Exception e) {
                lastError = String.valueOf(e.getMessage());
                failures.add(e);
            }
        }
        throw new IOException("所有搜索规则均失败：" + lastError);
    }

    private static List<Book> execute(JSONObject rule, String keyword, int page,
                                      Map<String, String> baseHeaders, Fetcher fetcher) throws Exception {
        String type = rule.optString("type", "json");
        String url = expand(rule.optString("url", ""), keyword, page);
        if (url.length() == 0) throw new IOException("规则缺少 url");

        Map<String, String> headers = new HashMap<>();
        if (baseHeaders != null) headers.putAll(baseHeaders);
        JSONObject ruleHeaders = rule.optJSONObject("headers");
        if (ruleHeaders != null) {
            Iterator<String> it = ruleHeaders.keys();
            while (it.hasNext()) {
                String k = it.next();
                headers.put(k, ruleHeaders.optString(k, ""));
            }
        }

        String body = fetcher.get(url, headers);
        return "html".equalsIgnoreCase(type)
                ? parseHtml(body, rule) : parseJson(body, rule, headers.get("User-Agent"));
    }

    /* ---------------- HTML ---------------- */

    private static List<Book> parseHtml(String body, JSONObject rule) throws Exception {
        Document doc = Jsoup.parse(body);
        String selector = rule.optString("itemSelector", "");
        if (selector.length() == 0) throw new IOException("html 规则缺少 itemSelector");
        List<Book> out = new ArrayList<>();
        for (Element item : doc.select(selector)) {
            Book b = htmlBook(item, rule.optJSONObject("fields"));
            if (b != null && b.valid()) out.add(b);
        }
        return out;
    }

    private static Book htmlBook(Element item, JSONObject fields) throws Exception {
        if (fields == null) return null;
        String id = htmlField(item, fields.optJSONObject("id"));
        String title = htmlField(item, fields.optJSONObject("title"));
        String author = htmlField(item, fields.optJSONObject("author"));
        String narrator = htmlField(item, fields.optJSONObject("narrator"));
        String cover = htmlField(item, fields.optJSONObject("cover"));
        String desc = htmlField(item, fields.optJSONObject("desc"));
        if (title.length() == 0) return null;
        Book b = new Book("", id, clean(title));
        b.author = clean(author);
        b.narrator = clean(narrator);
        b.cover = absUrl(cover);
        b.desc = clean(desc);
        return b;
    }

    private static String htmlField(Element item, JSONObject spec) {
        if (spec == null) return "";
        try {
            Element target = item;
            String selector = spec.optString("selector", "");
            if (selector.length() > 0 && !"@".equals(selector)) {
                target = item.selectFirst(selector);
            }
            if (target == null) return "";
            String attr = spec.optString("attr", "");
            String raw = attr.length() > 0 ? target.attr(attr) : target.text();
            String regex = spec.optString("regex", "");
            if (regex.length() > 0 && raw.length() > 0) {
                Matcher m = Pattern.compile(regex).matcher(raw);
                if (m.find()) {
                    raw = m.groupCount() >= 1 ? m.group(1) : m.group();
                } else {
                    return "";
                }
            }
            return raw == null ? "" : raw.trim();
        } catch (Exception e) {
            return "";
        }
    }

    /* ---------------- JSON ---------------- */

    private static List<Book> parseJson(String body, JSONObject rule, String ua) throws Exception {
        JSONObject root = new JSONObject(body);
        // 若返回里带非空 error 字段（接口自报错误），视为该规则失败，交给下一条
        String err = root.optString("error", "");
        if (err.length() > 0) throw new IOException("上游返回 error: " + err);
        String itemsPath = rule.optString("items", "items");
        Object picked = pick(root, itemsPath);
        if (!(picked instanceof JSONArray)) return new ArrayList<>();
        JSONArray arr = (JSONArray) picked;
        JSONObject fields = rule.optJSONObject("fields");
        List<Book> out = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject obj = arr.optJSONObject(i);
            if (obj == null) continue;
            String id = strField(obj, fields, "id");
            String title = strField(obj, fields, "title");
            if (title.length() == 0) continue;
            Book b = new Book("", id, clean(title));
            b.author = clean(strField(obj, fields, "author"));
            b.narrator = clean(strField(obj, fields, "narrator"));
            b.cover = absUrl(strField(obj, fields, "cover"));
            b.desc = clean(strField(obj, fields, "desc"));
            out.add(b);
        }
        return out;
    }

    private static String strField(JSONObject obj, JSONObject fields, String key) {
        String path = fields == null ? key : fields.optString(key, key);
        Object v = pick(obj, path);
        if (v == null || v == JSONObject.NULL) return "";
        String s = String.valueOf(v);
        if (v instanceof Number || v instanceof Boolean) return s;
        return s.trim();
    }

    /** 点路径取值（与 JsonSource.pick 行为一致）。 */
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

    public static String expand(String template, String keyword, int page) {
        String kw;
        try {
            kw = URLEncoder.encode(keyword, "UTF-8");
        } catch (Exception e) {
            kw = keyword;
        }
        // {pagePrefix}：部分站点第 1 页不带页码段、第 2 页起才是 /2/
        // 例如 https://example.com/search/{pagePrefix}{kw} -> .../search/词 与 .../search/2/词
        String pagePrefix = page > 1 ? (page + "/") : "";
        return template
                .replace("{kw}", kw)
                .replace("{page}", String.valueOf(page))
                .replace("{page0}", String.valueOf(page - 1))
                .replace("{page1}", String.valueOf(page + 1))
                .replace("{pagePrefix}", pagePrefix);
    }

    private static String clean(String s) {
        if (s == null) return "";
        return s.replaceAll("<[^>]+>", " ")
                .replace("&nbsp;", " ").replace("&amp;", "&")
                .replaceAll("\\s+", " ").trim();
    }

    private static String absUrl(String url) {
        if (url == null) return "";
        String u = url.trim();
        if (u.startsWith("//")) return "https:" + u;
        if (u.startsWith("http://bookpic")) return u.replaceFirst("http://", "https://");
        return u;
    }
}
