package com.shiyin.app.source;

import com.shiyin.app.compat.Utf8;
import com.shiyin.app.model.Book;
import com.shiyin.app.model.Cat;
import com.shiyin.app.model.Chapter;
import com.shiyin.app.net.Http;
import com.shiyin.app.store.Prefs;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * 订阅源引擎：接口地址用模板，字段用点路径描述，不执行任何脚本。
 *
 * <p>模板变量：{kw} 关键词（自动 URL 编码）、{page} 当前页、{page0} 页码减一、
 * {page1} 页码加一、{id} 书籍 ID、{cat} 分类 ID、{chapterId} 章节 ID。
 *
 * <p>路径用点号分隔，纯数字段表示数组下标，例如 {@code data.list}、
 * {@code data.list.0.name}。取不到时返回空串，不抛异常。
 */
public final class JsonSource extends Source {

    /**
     * 取播放地址的单次超时。源站挂了（连接超时）时不能像搜索那样退避重试 4 轮，
     * 否则用户要干等一分钟才等到自动换源；这里 6 秒拿不到就失败，交给上层换源。
     */
    private static final int PLAY_TIMEOUT_MS = 6000;

    private final JSONObject spec;
    private final String id;
    private final String name;
    private final String desc;
    private final Map<String, String> headers;

    public JsonSource(JSONObject spec) throws IOException {
        if (spec == null) throw new IOException("订阅源配置为空");
        this.spec = spec;
        this.id = text(spec, "id");
        this.name = text(spec, "name");
        this.desc = text(spec, "desc");
        if (id.length() == 0 || name.length() == 0) {
            throw new IOException("订阅源缺少 id 或 name");
        }
        Map<String, String> h = new HashMap<>();
        JSONObject hs = spec.optJSONObject("headers");
        if (hs != null) {
            Iterator<String> it = hs.keys();
            while (it.hasNext()) {
                String k = it.next();
                h.put(k, hs.optString(k));
            }
        }
        headers = h;
    }

    @Override public String id() { return id; }

    @Override public String name() { return name; }

    @Override public String desc() { return desc; }

    @Override public boolean searchable() { return spec.optJSONObject("search") != null; }

    @Override public boolean hasCats() { return spec.optJSONObject("categories") != null; }

    public boolean hasHome() { return spec.optJSONObject("home") != null; }

    /** 缓存随源配置变化失效，磁盘只保存摘要。 */
    public String homeCacheVersion() {
        try {
            byte[] bytes = Utf8.bytes(spec.toString());
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes);
            return android.util.Base64.encodeToString(digest, android.util.Base64.NO_WRAP);
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    /** 首页板块；订阅里配了 home.sections 就是多板块，否则单板块。 */
    public static final class HomeSection {
        public final String label;
        public final List<Book> books;

        public HomeSection(String label, List<Book> books) {
            this.label = label;
            this.books = books;
        }
    }

    /** 订阅里配了 home 才有；没配就让调用方退回分类第一页。 */
    public List<HomeSection> home() throws Exception {
        JSONObject block = spec.getJSONObject("home");
        String url = url(block, vars("page", 1, "page0", 0, "page1", 2,
                "kw", "", "id", "", "cat", "", "chapterId", ""));
        JSONObject root = fetch(url);
        JSONObject fields = block.optJSONObject("fields");
        List<HomeSection> out = new ArrayList<>();
        String sectionsPath = text(block, "sections");
        if (sectionsPath.length() > 0) {
            JSONArray arr = array(root, sectionsPath);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject sec = arr.optJSONObject(i);
                if (sec == null) continue;
                List<Book> books = booksOf(array(sec, "items"), fields);
                if (!books.isEmpty()) out.add(new HomeSection(string(sec, "label"), books));
            }
        }
        if (out.isEmpty()) {
            List<Book> books = booksOf(array(root, text(block, "items")), fields);
            if (!books.isEmpty()) out.add(new HomeSection("", books));
        }
        return out;
    }

    /* ---------------- 搜索 ---------------- */

    @Override public List<Book> search(String keyword, int page) throws Exception {
        JSONObject block = spec.getJSONObject("search");
        // 优先用订阅下发的本地规则直连上游（避开 Worker 的 525 / 429）；
        // 规则全部失败再回退到 Worker 代理接口。
        JSONArray localRules = block.optJSONArray("rules");
        if (localRules != null && localRules.length() > 0) {
            try {
                List<Book> local = LocalRules.search(localRules, keyword, page, headers);
                if (!local.isEmpty()) {
                    List<Book> out = new ArrayList<>();
                    for (Book b : local) {
                        if (b == null || !b.valid()) continue;
                        b.source = id;
                        out.add(b);
                    }
                    if (!out.isEmpty()) return out;
                }
            } catch (Exception ignored) {
                // 落到下面的 Worker 接口兜底
            }
        }
        String url = url(block, vars("kw", keyword, "page", page, "page0", page - 1,
                "page1", page + 1, "id", "", "cat", "", "chapterId", ""));
        return books(fetch(url), block);
    }

    /* ---------------- 分类 ---------------- */

    @Override public synchronized List<Cat> cats() throws Exception {
        return loadCategories(false);
    }

    public synchronized List<Cat> refreshCategories() throws Exception {
        return loadCategories(true);
    }

    private List<Cat> loadCategories(boolean force) throws Exception {
        String version = homeCacheVersion();
        Prefs.CachedCategories cached = Prefs.cachedCategories(id, version);
        long now = System.currentTimeMillis();
        if (!force && !Prefs.categoryRefreshDue(id, version, now,
                Subscriptions.CACHE_MAX_AGE_MS)) {
            if (cached != null) return cached.categories;
            throw new IOException("分类上次加载失败，将按更新周期自动重试；也可点击手动重试");
        }
        try {
            JSONObject block = spec.getJSONObject("categories");
            JSONArray items = array(fetch(expand(text(block, "url"), vars())), text(block, "items"));
            List<Cat> out = parseCategories(items, block.optJSONObject("fields"), 0);
            if (out.isEmpty()) throw new IOException("分类接口暂时没有返回分类");
            Prefs.cacheCategories(id, version, out, System.currentTimeMillis());
            return out;
        } catch (Exception failure) {
            if (cached != null) return cached.categories;
            throw failure;
        } finally {
            Prefs.markCategoryAttempt(id, version, System.currentTimeMillis());
        }
    }

    private List<Cat> parseCategories(JSONArray items, JSONObject fields, int depth) {
        List<Cat> out = new ArrayList<>();
        if (depth > 8) return out;
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            String cid = field(item, fields, "id");
            String cname = field(item, fields, "name");
            if (cid.length() == 0 || cname.length() == 0) continue;
            Cat c = new Cat(id, cid, cname);
            c.icon = field(item, fields, "icon");
            c.desc = field(item, fields, "desc");
            String childPath = fields == null ? "children" : fields.optString("children", "children");
            c.children.addAll(parseCategories(array(item, childPath), fields, depth + 1));
            out.add(c);
        }
        return out;
    }

    public List<Cat> cachedCategories() {
        Prefs.CachedCategories cached = Prefs.cachedCategories(id, homeCacheVersion());
        return cached == null ? new ArrayList<>() : cached.categories;
    }

    @Override public Page page(Cat cat, int pn) throws Exception {
        JSONObject block = spec.getJSONObject("categories").getJSONObject("page");
        String url = url(block, vars("cat", cat == null ? "" : cat.id, "page", pn,
                "page0", pn - 1, "page1", pn + 1, "kw", "", "id", "", "chapterId", ""));
        JSONObject root = fetch(url);
        Page p = new Page();
        p.page = pn;
        p.books = books(root, block);
        p.totalPage = totalPage(root, block, pn, p.books.size());
        return p;
    }

    /* ---------------- 详情 ---------------- */

    @Override public Detail detail(Book book, boolean withEpisodes) throws Exception {
        JSONObject block = spec.getJSONObject("detail");
        String url = url(block, vars("id", book == null ? "" : book.id, "page", 1,
                "page0", 0, "page1", 2, "kw", "", "cat", "", "chapterId", ""));
        JSONObject root = fetch(url);
        Detail d = new Detail();
        JSONObject fields = block.optJSONObject("fields");
        JSONObject meta = obj(root, text(block, "meta"));
        d.meta = meta == null ? copyBook(book) : book(meta, fields, id, book);
        if (withEpisodes) {
            JSONObject chapters = block.optJSONObject("chapters");
            if (chapters != null) {
                JSONArray items = array(root, text(chapters, "items"));
                JSONObject cf = chapters.optJSONObject("fields");
                for (int i = 0; i < items.length(); i++) {
                    JSONObject item = items.optJSONObject(i);
                    if (item == null) continue;
                    Chapter c = chapter(item, cf, book == null ? "" : book.id);
                    if (c != null) d.chapters.add(c);
                }
            }
        }
        return d;
    }

    /** 配了 chapters.paged 的源走服务端分页，否则沿用整本切片。 */
    @Override public ChapterPage chapterPage(Book book, int page) throws Exception {
        JSONObject chapters = spec.optJSONObject("detail") == null ? null
                : spec.getJSONObject("detail").optJSONObject("chapters");
        JSONObject paged = chapters == null ? null : chapters.optJSONObject("paged");
        if (paged == null) return super.chapterPage(book, page);

        String bookId = book == null ? "" : book.id;
        // 1) 本地目录规则优先：App 直连上游拉单页，不必等服务器拉整本目录
        JSONArray chapterRules = paged == null ? null : paged.optJSONArray("rules");
        if (chapterRules != null && chapterRules.length() > 0) {
            Map<String, String> urlVars = vars("id", bookId, "bookId", bookId,
                    "page", page, "page0", page, "page1", page + 1,
                    "pageNum", page + 1, "pageSize", CHAPTER_PAGE_SIZE);
            Map<String, String> rawVars = new HashMap<>();
            rawVars.put("id", bookId);
            rawVars.put("bookId", bookId);
            rawVars.put("page", String.valueOf(page));
            try {
                ChapterPage local = LocalRules.chapters(paged, urlVars, rawVars,
                        page, CHAPTER_PAGE_SIZE, headers);
                if (local != null && local.chapters != null && !local.chapters.isEmpty()) {
                    local.meta = book != null ? copyBook(book) : local.meta;
                    // 部分上游只提供「整本目录」接口，会无视 page/pageSize 一次返回全部章节。
                    // 统一在本地切片，确保 ChapterRepository 的 50 条分页约束与 ID 索引一致。
                    if (local.chapters.size() > CHAPTER_PAGE_SIZE) {
                        ChapterPage sliced = sliceLocalPage(local, page, book);
                        if (sliced != null) return sliced;
                    }
                    return local;
                }
            } catch (Exception ignored) {
                // 落到下面的 paged.url 代理兜底
            }
        }

        if (text(paged, "url").length() == 0) return super.chapterPage(book, page);
        String url = url(paged, vars("id", bookId, "page", page,
                "page0", page, "page1", page + 1, "kw", "", "cat", "", "chapterId", ""));
        JSONObject root = fetch(url);
        JSONArray items = array(root, text(paged, "items"));
        ChapterPage out = new ChapterPage();
        out.page = page;
        out.networkPaged = true;
        JSONObject cf = paged.optJSONObject("fields");
        if (cf == null) cf = chapters.optJSONObject("fields");
        int offset = page * CHAPTER_PAGE_SIZE;
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            Chapter c = chapter(item, cf, book == null ? "" : book.id);
            if (c == null) continue;
            c.index = offset + out.chapters.size();
            out.chapters.add(c);
        }
        out.total = intValue(root, text(paged, "total"), -1);
        if (out.total < 0) out.total = out.chapters.isEmpty() ? offset : offset + out.chapters.size();
        String more = text(paged, "hasMore");
        out.hasMore = more.length() > 0 ? bool(root, more) : offset + out.chapters.size() < out.total;
        if (book != null) out.meta = copyBook(book);
        return out;
    }

    /**
     * 上游「分页」规则实际返回整本目录时，按请求页本地切片。
     * 章节总数与 hasMore 以整本真实条数为准，章节 id 保持上游原样（如 {bookId}*{index} 已全局唯一）。
     */
    private static ChapterPage sliceLocalPage(ChapterPage full, int page, Book book) {
        if (full == null || full.chapters == null) return null;
        int all = full.chapters.size();
        int offset = (int) Source.chapterOffset(page);
        if (offset >= all) return null;
        ChapterPage out = new ChapterPage();
        out.page = page;
        out.meta = book != null ? copyBook(book) : (full.meta != null ? copyBook(full.meta) : null);
        out.total = all;
        out.networkPaged = false;
        int to = (int) Math.min((long) all, (long) offset + CHAPTER_PAGE_SIZE);
        for (int i = offset; i < to; i++) {
            Chapter src = full.chapters.get(i);
            Chapter c = new Chapter(src.title, src.url);
            c.id = src.id;
            c.bookId = src.bookId;
            c.duration = src.duration;
            c.paid = src.paid;
            c.index = i;
            out.chapters.add(c);
        }
        out.hasMore = to < all;
        return out;
    }

    /* ---------------- 播放地址 ---------------- */

    @Override public String audio(Chapter chapter) throws Exception {
        JSONObject block = spec.optJSONObject("play");
        if (block == null) throw new IOException("该订阅源未配置播放接口");

        // 1) 本地播放规则优先：App 直连上游取地址，成功率与速度都优于经服务器中转
        JSONArray playRules = block.optJSONArray("rules");
        if (playRules != null && playRules.length() > 0) {
            try {
                String local = LocalRules.play(block, chapter, playVars(chapter), headers);
                if (local != null && local.length() > 0) return local;
            } catch (Exception ignored) {
                // 落到下面的 play.url 代理兜底
            }
        }

        String url = url(block, vars("chapterId", chapter == null ? "" : chapter.id,
                "id", chapter == null ? "" : chapter.bookId, "page", 1,
                "page0", 0, "page1", 2, "kw", "", "cat", ""));
        // 播放地址走单次请求：源站不可达时快速失败，立即交给自动换源，不在这里耗一分钟
        JSONObject root = fetchOnce(url);
        String field = text(block, "field");
        String value = field.length() == 0 ? "" : string(root, field);
        if (value.length() == 0) throw new IOException("订阅源没有返回播放地址");
        return value;
    }

    /** 播放场景的模板变量：章节 id、书号、集号、rid。 */
    private static Map<String, String> playVars(Chapter chapter) {
        Map<String, String> out = new HashMap<>();
        String cid = chapter == null || chapter.id == null ? "" : chapter.id;
        String bookId = chapter == null || chapter.bookId == null ? "" : chapter.bookId;
        String[] parts = splitChapterId(cid);
        String book = parts[0].length() > 0 ? parts[0] : bookId;
        String section = parts[1];
        out.put("chapterId", LocalRules.enc(cid));
        out.put("id", LocalRules.enc(book));
        out.put("bookId", LocalRules.enc(book));
        out.put("section", section);
        out.put("rid", LocalRules.enc(parts[0].length() > 0 ? parts[0] : cid));
        return out;
    }

    /** 从章节 id 拆出书号与集号：支持「书号*集号」「书号#集号」与纯数字。 */
    private static String[] splitChapterId(String chapterId) {
        String id = chapterId == null ? "" : chapterId.trim();
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("^(\\d+)[*#](\\d+)$").matcher(id);
        if (m.find()) return new String[] {m.group(1), m.group(2)};
        if (id.matches("^\\d+$")) return new String[] {id, ""};
        return new String[] {"", ""};
    }

    /* ---------------- 请求与解析 ---------------- */

    private JSONObject fetch(String url) throws IOException {
        if (url == null || url.length() == 0) throw new IOException("订阅源未配置接口地址");
        Http.Resp r = Http.get(url, headers.isEmpty() ? null : headers, Http.UA);
        if (!r.ok()) throw new IOException("订阅源返回 HTTP " + r.code);
        return parseJson(r);
    }

    /** 播放地址专用：单次请求、短超时，不做 429/5xx 退避重试。 */
    private JSONObject fetchOnce(String url) throws IOException {
        if (url == null || url.length() == 0) throw new IOException("订阅源未配置接口地址");
        Http.Resp r = Http.once(url, headers.isEmpty() ? null : headers, Http.UA, PLAY_TIMEOUT_MS);
        if (!r.ok()) throw new IOException("订阅源返回 HTTP " + r.code);
        return parseJson(r);
    }

    private static JSONObject parseJson(Http.Resp r) throws IOException {
        String body = r.text == null ? "" : r.text.trim();
        if (body.length() == 0) throw new IOException("订阅源返回了空内容");
        try {
            return new JSONObject(body);
        } catch (Exception e) {
            throw new IOException("订阅源返回的不是 JSON", e);
        }
    }

    private List<Book> books(JSONObject root, JSONObject block) {
        return booksOf(array(root, text(block, "items")), block.optJSONObject("fields"));
    }

    private List<Book> booksOf(JSONArray items, JSONObject fields) {
        List<Book> out = new ArrayList<>();
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            Book b = book(item, fields, id, null);
            if (b != null && b.valid()) out.add(b);
        }
        return out;
    }

    private Book book(JSONObject item, JSONObject fields, String source, Book fallback) {
        String title = field(item, fields, "title");
        if (title.length() == 0) return fallback;
        Book b = new Book(source, field(item, fields, "id"), title);
        b.author = field(item, fields, "author");
        b.narrator = field(item, fields, "narrator");
        b.cover = field(item, fields, "cover");
        b.desc = field(item, fields, "desc");
        b.status = field(item, fields, "status");
        String num = field(item, fields, "songNum");
        if (num.length() > 0) {
            try {
                b.songNum = Integer.parseInt(num.trim());
            } catch (NumberFormatException ignored) {
            }
        }
        if (b.songNum > 0 && b.status.length() == 0) b.status = "共 " + b.songNum + " 集";
        return b;
    }

    private Chapter chapter(JSONObject item, JSONObject fields, String bookId) {
        String title = field(item, fields, "title");
        String cid = field(item, fields, "id");
        if (title.length() == 0 && cid.length() == 0) return null;
        Chapter c = new Chapter(title.length() == 0 ? cid : title, cid);
        c.id = cid;
        c.bookId = bookId;
        String duration = field(item, fields, "duration");
        if (duration.length() > 0) {
            try {
                c.duration = Integer.parseInt(duration.trim());
            } catch (NumberFormatException ignored) {
            }
        }
        String paid = field(item, fields, "paid");
        c.paid = "true".equalsIgnoreCase(paid) || "1".equals(paid);
        return c;
    }

    private int totalPage(JSONObject root, JSONObject block, int pn, int size) {
        String more = text(block, "hasMore");
        if (more.length() > 0) return bool(root, more) ? pn + 1 : pn;
        String total = text(block, "totalPage");
        if (total.length() > 0) {
            int value = intValue(root, total, -1);
            if (value >= pn) return value;
        }
        return size == 0 ? pn : pn + 1;
    }

    /* ---------------- 模板与路径 ---------------- */

    private String url(JSONObject block, Map<String, String> vars) {
        return expand(text(block, "url"), vars);
    }

    /** 公开给单测：验证 URL 模板替换后不会因特殊字符被截断。 */
    public static String expand(String template, Map<String, String> vars) {
        if (template == null) return "";
        String out = template;
        for (Map.Entry<String, String> e : vars.entrySet()) {
            out = out.replace("{" + e.getKey() + "}", e.getValue() == null ? "" : e.getValue());
        }
        return out;
    }

    /** 公开给单测：验证章节 id 里的 # 被正确编码。 */
    public static Map<String, String> vars(Object... pairs) {
        Map<String, String> out = new HashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            Object value = pairs[i + 1];
            String text = value == null ? "" : String.valueOf(value);
            // 所有变量都要编码：源3 的章节 id 形如 "3071503616#1"，
            // 不编码时 # 会被当成 URL fragment 截断，服务端收到缺 ID → 502「章节标识无效」。
            try {
                // URLEncoder 会把空格变成 '+'，查询串里这样也可接受；
                // 关键是 # & 空格 这些会破坏 URL 结构的字符必须转义。
                text = URLEncoder.encode(text, "UTF-8");
            } catch (Exception ignored) {
            }
            out.put(String.valueOf(pairs[i]), text);
        }
        return out;
    }

    public static Object pick(Object root, String path) {
        if (root == null || path == null || path.length() == 0) return root;
        Object cur = root;
        for (String seg : path.split("\\.")) {
            if (cur instanceof JSONObject) {
                cur = ((JSONObject) cur).opt(seg);
            } else if (cur instanceof JSONArray) {
                int index;
                try {
                    index = Integer.parseInt(seg);
                } catch (NumberFormatException e) {
                    return null;
                }
                JSONArray a = (JSONArray) cur;
                cur = index >= 0 && index < a.length() ? a.opt(index) : null;
            } else {
                return null;
            }
            if (cur == null) return null;
        }
        return cur;
    }

    public static String string(Object root, String path) {
        Object v = pick(root, path);
        if (v == null || v == JSONObject.NULL) return "";
        return String.valueOf(v);
    }

    private static JSONArray array(JSONObject root, String path) {
        Object v = pick(root, path);
        return v instanceof JSONArray ? (JSONArray) v : new JSONArray();
    }

    private static JSONObject obj(JSONObject root, String path) {
        Object v = pick(root, path);
        return v instanceof JSONObject ? (JSONObject) v : null;
    }

    private static int intValue(JSONObject root, String path, int fallback) {
        String v = string(root, path);
        if (v.length() == 0) return fallback;
        try {
            return (int) Double.parseDouble(v);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static boolean bool(JSONObject root, String path) {
        Object v = pick(root, path);
        if (v instanceof Boolean) return (Boolean) v;
        String s = v == null ? "" : String.valueOf(v);
        return "true".equalsIgnoreCase(s) || "1".equals(s);
    }

    private static String text(JSONObject o, String key) {
        if (o == null) return "";
        String v = o.optString(key, "");
        return v == null ? "" : v.trim();
    }

    private static String field(JSONObject item, JSONObject fields, String key) {
        String path = fields == null ? key : fields.optString(key, "");
        if (path.length() == 0) path = key;
        return string(item, path);
    }
}
