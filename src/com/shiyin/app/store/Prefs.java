package com.shiyin.app.store;

import android.content.Context;
import android.content.SharedPreferences;

import com.shiyin.app.compat.Utf8;
import com.shiyin.app.model.Book;
import com.shiyin.app.model.Cat;
import com.shiyin.app.model.Chapter;
import com.shiyin.app.source.JsonSource.HomeSection;
import com.shiyin.app.source.Source;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * 本地存储：书架、播放进度、设置。
 *
 * 没有数据库 —— 书架几十本、进度几百条，SharedPreferences 里塞 JSON 完全够，
 * 还省掉一个 SQLite 的样板代码。
 */
public final class Prefs {

    private static final String FILE = "shiyin";
    private static final String PAGE_FILE = "shiyin_chapter_pages";
    private static volatile SharedPreferences sp;
    private static volatile SharedPreferences pageSp;
    private static volatile SharedPreferences homeSp;
    private static volatile SharedPreferences categorySp;

    public static void init(Context ctx) {
        Context app = ctx.getApplicationContext();
        sp = app.getSharedPreferences(FILE, Context.MODE_PRIVATE);
        pageSp = app.getSharedPreferences(PAGE_FILE, Context.MODE_PRIVATE);
        homeSp = app.getSharedPreferences("shiyin_home", Context.MODE_PRIVATE);
        categorySp = app.getSharedPreferences("shiyin_categories", Context.MODE_PRIVATE);
    }

    private Prefs() {
    }

    /* ---------------- 设置 ---------------- */

    /**
     * 码率模式：auto / 128 / 320。默认 auto：Wi-Fi 先试音源支持的最高音质，
     * 蜂窝网络则走用户选择的蜂窝码率（默认 128）。保留旧版本 128/320 设置兼容。
     */
    public static String quality() {
        String q = sp.getString("quality", "auto");
        if ("128".equals(q) || "320".equals(q) || "auto".equals(q)) return q;
        return "auto";
    }

    public static void setQuality(String q) {
        if (!"128".equals(q) && !"320".equals(q) && !"auto".equals(q)) q = "auto";
        sp.edit().putString("quality", q).apply();
    }

    /** 手动下载不跟随网络类型，默认选用节省空间的 128 kbps。 */
    public static String downloadQuality() {
        return normalizeDownloadQuality(sp.getString("quality.download", "128"));
    }

    private static String normalizeDownloadQuality(String q) {
        return "auto".equals(q) || "320".equals(q) ? q : "128";
    }

    public static void setDownloadQuality(String q) {
        sp.edit().putString("quality.download", normalizeDownloadQuality(q)).apply();
    }

    public static int offlineLimitMb() {
        return sp.getInt("offline.limitMb", 10 * 1024);
    }

    public static void setOfflineLimitMb(int mb) {
        if (mb > 0) sp.edit().putInt("offline.limitMb", mb).apply();
    }

    /** 蜂窝网络偏好音质；仅允许 128/320，默认省流的 128 kbps。 */
    public static String mobileQuality() {
        String q = sp.getString("quality.mobile", "128");
        return "320".equals(q) ? "320" : "128";
    }

    public static void setMobileQuality(String q) {
        sp.edit().putString("quality.mobile", "320".equals(q) ? "320" : "128").apply();
    }

    /** 洛雪 / 订阅源播放失败时自动换到其它可用源；默认开。 */
    public static boolean autoSwitch() {
        return sp.getBoolean("autoSwitch", true);
    }

    public static void setAutoSwitch(boolean on) {
        sp.edit().putBoolean("autoSwitch", on).apply();
    }

    /** 播放节点，远程配置会改它；拿不到就用内置默认。 */
    public static String playHost() {
        return sp.getString("playHost", "");
    }

    public static void setPlayHost(String host) {
        if (host != null && host.length() > 0) {
            sp.edit().putString("playHost", host).apply();
        }
    }

    /** 洛雪兼容层：精准搜索（按标题相关性排序并过滤无关结果），默认开。 */
    public static boolean lxPreciseSearch() {
        return sp.getBoolean("lx.precise", true);
    }

    public static void setLxPreciseSearch(boolean on) {
        sp.edit().putBoolean("lx.precise", on).apply();
    }

    public static long lastSync() {
        return sp.getLong("lastSync", 0L);
    }

    public static void setLastSync(long t) {
        sp.edit().putLong("lastSync", t).apply();
    }

    /* ---------------- 订阅源 ---------------- */

    private static final String SUB_URLS = "sub.urls";

    private static String subKey(String url) {
        return "sub.body." + Integer.toHexString(url.hashCode()) + "." + url.length();
    }

    private static String subStampKey(String url) {
        return "sub.at." + Integer.toHexString(url.hashCode()) + "." + url.length();
    }

    /** 已添加的订阅地址，保持添加顺序。 */
    public static List<String> subscriptionUrls() {
        List<String> out = new ArrayList<>();
        if (sp == null) return out;
        String raw = sp.getString(SUB_URLS, "");
        if (raw == null || raw.length() == 0) return out;
        try {
            JSONArray a = new JSONArray(raw);
            for (int i = 0; i < a.length(); i++) {
                String url = a.optString(i, "");
                if (url.length() > 0 && !out.contains(url)) out.add(url);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    public static String subscription(String url) {
        return url == null ? "" : sp.getString(subKey(url), "");
    }

    /** 订阅缓存的写入时间；0 表示老版本留下的缓存，没有时间戳。 */
    public static long subscriptionSavedAt(String url) {
        if (url == null || url.length() == 0) return 0L;
        return sp.getLong(subStampKey(url), 0L);
    }

    /** 自动刷新失败也等下个周期；手动刷新不受影响。 */
    public static boolean subscriptionRefreshDue(String url, long now, long cycle) {
        long written = subscriptionSavedAt(url);
        long attempted = sp.getLong("sub.try." + subStampKey(url), 0);
        // 2.8 分类订阅结构升级仅补刷一次，之后仍按24小时周期。
        if (sp.getInt("sub.schema." + subStampKey(url), 0) < 2) {
            return attempted <= 0 || now - attempted >= cycle;
        }
        if (written > 0 && now - written < cycle) return false;
        return attempted <= 0 || now - attempted >= cycle;
    }

    public static void markSubscriptionAttempt(String url, long now) {
        sp.edit().putLong("sub.try." + subStampKey(url), now).apply();
    }

    /** 升级时仅一次迁移：拉新订阅结构，并后台更新旧版保存的空封面推荐。 */
    public static void migrateSubscriptionSchema() {
        if (sp.getInt("sub.appSchema", 0) >= 2) return;
        expireHome();
        sp.edit().putInt("sub.appSchema", 2).apply();
    }

    public static void putSubscription(String url, String json) {
        if (url == null || url.length() == 0) return;
        List<String> urls = subscriptionUrls();
        if (!urls.contains(url)) urls.add(url);
        JSONArray a = new JSONArray();
        for (String u : urls) a.put(u);
        sp.edit().putString(SUB_URLS, a.toString())
                .putString(subKey(url), json == null ? "" : json)
                .putLong(subStampKey(url), System.currentTimeMillis())
                .putInt("sub.schema." + subStampKey(url), 2)
                .remove("sub.try." + subStampKey(url)).apply();
    }

    public static void removeSubscription(String url) {
        if (url == null || url.length() == 0) return;
        List<String> urls = subscriptionUrls();
        urls.remove(url);
        JSONArray a = new JSONArray();
        for (String u : urls) a.put(u);
        sp.edit().putString(SUB_URLS, a.toString())
                .remove(subKey(url)).remove(subStampKey(url))
                .remove("sub.try." + subStampKey(url))
                .remove("sub.schema." + subStampKey(url)).apply();
    }

    /* ---------------- 首页推荐缓存 ---------------- */

    public static final class CachedHome {
        public final List<HomeSection> sections;
        public final long savedAt;

        CachedHome(List<HomeSection> sections, long savedAt) {
            this.sections = sections;
            this.savedAt = savedAt;
        }
    }

    private static String homeKey(String source) {
        return android.util.Base64.encodeToString(Utf8.bytes(source), android.util.Base64.NO_WRAP);
    }

    private static String recommendationKey(String source, String version) {
        return (version.endsWith("+kid") ? "kid." : "general.") + homeKey(source);
    }

    /** 首页综合推荐缓存，与播放源 id 解耦，按模式与推荐版本独立保存。 */
    public static CachedHome recommendation(String key, String version) {
        try {
            JSONObject data = new JSONObject(homeSp.getString("feed." + homeKey(key), ""));
            if (!version.equals(data.optString("version"))) return null;
            JSONArray stored = data.getJSONArray("sections");
            List<HomeSection> sections = new ArrayList<>();
            for (int i = 0; i < stored.length(); i++) {
                JSONObject section = stored.getJSONObject(i);
                JSONArray items = section.getJSONArray("books");
                List<Book> books = new ArrayList<>();
                for (int j = 0; j < items.length(); j++) {
                    Book book = chapterPageMeta(items.getJSONObject(j));
                    if (book != null && book.valid()) books.add(book);
                }
                if (!books.isEmpty()) sections.add(new HomeSection(section.optString("label"), books));
            }
            return sections.isEmpty() ? null : new CachedHome(sections, data.optLong("savedAt"));
        } catch (Exception ignored) { return null; }
    }

    public static void saveRecommendation(String key, String version, List<HomeSection> sections, long now) {
        try {
            JSONArray stored = new JSONArray();
            for (HomeSection section : sections) {
                JSONArray books = new JSONArray();
                for (Book book : section.books) if (book != null && book.valid()) books.put(chapterPageMeta(book));
                if (books.length() > 0) stored.put(new JSONObject().put("label", section.label).put("books", books));
            }
            if (stored.length() > 0) homeSp.edit().putString("feed." + homeKey(key),
                    new JSONObject().put("version", version).put("savedAt", now).put("sections", stored).toString()).apply();
        } catch (Exception ignored) { }
    }

    public static boolean recommendationRefreshDue(String key, String version, long now, long cycle) {
        CachedHome cached = recommendation(key, version);
        if (cached != null && cached.savedAt > 0 && now - cached.savedAt < cycle) return false;
        // 没有任何缓存时必须放行重试，否则首次加载失败会空屏一整个更新周期。
        if (cached == null) return true;
        // 有旧缓存但刷新失败也记录尝试时间，避免每次切页都重试网络；
        // expireHome 会清掉 attempt.* 让下次立刻刷新。
        long attempted = homeSp.getLong("attempt." + recommendationKey(key, version) + "." + version, 0);
        return attempted <= 0 || now - attempted >= cycle;
    }

    /** 与源配置绑定；过期仍可展示，只有成功的新结果才覆盖旧推荐。 */
    public static CachedHome cachedHome(String source, String version) {
        try {
            JSONObject data = new JSONObject(homeSp.getString(recommendationKey(source, version), ""));
            if (!version.equals(data.optString("version"))) return null;
            List<HomeSection> sections = new ArrayList<>();
            JSONArray stored = data.getJSONArray("sections");
            for (int i = 0; i < stored.length(); i++) {
                JSONObject section = stored.getJSONObject(i);
                JSONArray items = section.getJSONArray("books");
                List<Book> books = new ArrayList<>();
                for (int j = 0; j < items.length(); j++) {
                    Book book = chapterPageMeta(items.getJSONObject(j));
                    if (book != null && book.valid()) books.add(book);
                }
                if (!books.isEmpty()) sections.add(new HomeSection(section.optString("label"), books));
            }
            return sections.isEmpty() ? null : new CachedHome(sections, data.optLong("savedAt"));
        } catch (Exception ignored) {
            return null;
        }
    }

    public static void cacheHome(String source, String version, List<HomeSection> sections, long now) {
        if (sections == null || sections.isEmpty()) return;
        try {
            JSONArray stored = new JSONArray();
            for (HomeSection section : sections) {
                JSONArray books = new JSONArray();
                for (Book book : section.books) {
                    if (book != null && book.valid() && source.equals(book.source)) {
                        books.put(chapterPageMeta(book));
                    }
                }
                if (books.length() > 0) stored.put(new JSONObject()
                        .put("label", section.label).put("books", books));
            }
            if (stored.length() == 0) return;
            String value = new JSONObject().put("version", version).put("savedAt", now)
                    .put("sections", stored).toString();
            if (value.length() > 2 * 1024 * 1024) return;
            homeSp.edit().putString(recommendationKey(source, version), value).apply();
        } catch (Exception ignored) {
            // 缓存失败不影响本次成功的加载结果。
        }
    }

    /** 失败也记录尝试时间，避免每切一次页面就重试网络。 */
    public static boolean homeRefreshDue(String source, String version, long now, long cycle) {
        CachedHome cached = cachedHome(source, version);
        if (cached != null && cached.savedAt > 0 && now - cached.savedAt < cycle) return false;
        long attempted = homeSp.getLong("attempt." + recommendationKey(source, version) + "." + version, 0);
        return attempted <= 0 || now - attempted >= cycle;
    }

    public static void markHomeAttempt(String source, String version, long now) {
        homeSp.edit().putLong("attempt." + recommendationKey(source, version) + "." + version, now).apply();
    }

    /** 手动刷新订阅后让首页下次静默更新；保留已有内容供即时显示。 */
    public static void expireHome() {
        SharedPreferences.Editor editor = homeSp.edit();
        for (Map.Entry<String, ?> entry : homeSp.getAll().entrySet()) {
            try {
                if (entry.getKey().startsWith("attempt.")) editor.remove(entry.getKey());
                else if (entry.getValue() instanceof String) {
                    JSONObject data = new JSONObject((String) entry.getValue());
                    editor.putString(entry.getKey(), data.put("savedAt", 0).toString());
                }
            } catch (Exception ignored) { }
        }
        editor.apply();
    }

    /* ---------------- 分类树缓存 ---------------- */

    public static final class CachedCategories {
        public final List<Cat> categories;
        public final long savedAt;
        CachedCategories(List<Cat> categories, long savedAt) {
            this.categories = categories;
            this.savedAt = savedAt;
        }
    }

    public static CachedCategories cachedCategories(String source, String version) {
        try {
            JSONObject data = new JSONObject(categorySp.getString(homeKey(source), ""));
            if (!version.equals(data.optString("version"))) return null;
            List<Cat> categories = readCats(data.getJSONArray("items"), source, 0);
            return categories.isEmpty() ? null : new CachedCategories(categories, data.optLong("savedAt"));
        } catch (Exception ignored) { return null; }
    }

    private static List<Cat> readCats(JSONArray items, String source, int depth) throws Exception {
        List<Cat> out = new ArrayList<>();
        if (depth > 8) return out;
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.getJSONObject(i);
            Cat cat = new Cat(source, item.getString("id"), item.getString("name"));
            cat.icon = item.optString("icon");
            cat.desc = item.optString("desc");
            JSONArray children = item.optJSONArray("children");
            if (children != null) cat.children.addAll(readCats(children, source, depth + 1));
            out.add(cat);
        }
        return out;
    }

    private static JSONArray writeCats(List<Cat> categories, int depth) throws Exception {
        JSONArray out = new JSONArray();
        if (depth > 8) return out;
        for (Cat cat : categories) {
            out.put(new JSONObject().put("id", cat.id).put("name", cat.name)
                    .put("icon", cat.icon).put("desc", cat.desc)
                    .put("children", writeCats(cat.children, depth + 1)));
        }
        return out;
    }

    public static void cacheCategories(String source, String version, List<Cat> cats, long now) {
        if (cats == null || cats.isEmpty()) return;
        try {
            String body = new JSONObject().put("version", version).put("savedAt", now)
                    .put("items", writeCats(cats, 0)).toString();
            categorySp.edit().putString(homeKey(source), body).apply();
        } catch (Exception ignored) { }
    }

    public static boolean categoryRefreshDue(String source, String version, long now, long cycle) {
        CachedCategories cached = cachedCategories(source, version);
        if (cached != null && cached.savedAt > 0 && now - cached.savedAt < cycle) return false;
        long attempted = categorySp.getLong("attempt." + homeKey(source) + "." + version, 0);
        return attempted <= 0 || now - attempted >= cycle;
    }

    public static void markCategoryAttempt(String source, String version, long now) {
        categorySp.edit().putLong("attempt." + homeKey(source) + "." + version, now).apply();
    }

    public static boolean bootReminder() { return sp.getBoolean("bootReminder", false); }

    public static void setBootReminder(boolean enabled) {
        sp.edit().putBoolean("bootReminder", enabled).apply();
    }

    public static boolean backgroundHintShown() { return sp.getBoolean("backgroundHintShown", false); }

    public static void markBackgroundHintShown() {
        sp.edit().putBoolean("backgroundHintShown", true).apply();
    }

    public static void rememberLastBook(Book book) {
        try {
            JSONObject data = new JSONObject();
            data.put("source", book.source);
            data.put("id", book.id);
            data.put("title", book.title);
            data.put("cover", book.cover);
            data.put("author", book.author);
            data.put("narrator", book.narrator);
            data.put("bookUrl", book.bookUrl);
            sp.edit().putString("lastBook", data.toString()).apply();
        } catch (Exception ignored) { }
    }

    public static Book lastBook() {
        try {
            JSONObject data = new JSONObject(sp.getString("lastBook", ""));
            Book book = new Book(data.optString("source"), data.optString("id"), data.optString("title"));
            book.cover = data.optString("cover");
            book.author = data.optString("author");
            book.narrator = data.optString("narrator");
            book.bookUrl = data.optString("bookUrl");
            return book.valid() ? book : null;
        } catch (Exception ignored) { return null; }
    }

    /* ---------------- 书架 ---------------- */

    public static List<Book> shelf() {
        List<Book> out = new ArrayList<>();
        String raw = sp.getString("shelf", "[]");
        try {
            JSONArray a = new JSONArray(raw);
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Book b = new Book();
                b.id = o.optString("id");
                b.source = o.optString("source");
                b.title = o.optString("title");
                b.author = o.optString("author");
                b.narrator = o.optString("narrator");
                b.cover = o.optString("cover");
                b.desc = o.optString("desc");
                b.status = o.optString("status");
                b.songNum = o.optInt("songNum");
                b.bookUrl = o.optString("bookUrl");
                b.shelfKey = o.optString("shelfKey", "");
                b.kidSafe = o.optBoolean("kidSafe", false);
                out.add(b);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private static void saveShelf(List<Book> list) {
        JSONArray a = new JSONArray();
        for (Book b : list) {
            JSONObject o = new JSONObject();
            try {
                o.put("id", b.id);
                o.put("source", b.source);
                o.put("title", b.title);
                o.put("author", b.author);
                o.put("narrator", b.narrator);
                o.put("cover", b.cover);
                o.put("desc", b.desc);
                o.put("status", b.status);
                o.put("songNum", b.songNum);
                o.put("bookUrl", b.bookUrl);
                o.put("shelfKey", b.shelfKey == null ? "" : b.shelfKey);
                o.put("kidSafe", b.kidSafe);
                a.put(o);
            } catch (Exception ignored) {
            }
        }
        sp.edit().putString("shelf", a.toString()).apply();
    }

    public static boolean inShelf(Book b) {
        for (Book x : shelf()) {
            if (same(x, b)) return true;
        }
        return false;
    }

    public static boolean toggleShelf(Book b) {
        List<Book> list = shelf();
        for (int i = 0; i < list.size(); i++) {
            if (same(list.get(i), b)) {
                list.remove(i);
                saveShelf(list);
                return false;
            }
        }
        list.add(0, b);
        saveShelf(list);
        return true;
    }

    private static boolean same(Book a, Book b) {
        if (a == null || b == null) return false;
        if (eq(a.source, b.source) && eq(a.id, b.id)) return true;
        // 只对明确标记了 lx_album 平台身份的曲目做跨渠道合并；
        // 不同平台 id / 普通用户订阅仍然按 source+id 严格区分。
        return a.shelfKey != null && a.shelfKey.length() > 0
                && b.shelfKey != null && a.shelfKey.equals(b.shelfKey);
    }

    private static boolean eq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    /* ---------------- 播放进度 ---------------- */

    public static final class Prog {
        public int chapterIndex;
        public int position;     // 毫秒
        public int duration;     // 毫秒
        public long updated;
        public String chapterTitle = "";
    }

    public static Prog progress(String source, String bookId) {
        String raw = sp.getString("p." + source + "." + bookId, null);
        if (raw == null) return null;
        try {
            JSONObject o = new JSONObject(raw);
            Prog p = new Prog();
            p.chapterIndex = o.optInt("ci");
            p.position = o.optInt("pos");
            p.duration = o.optInt("dur");
            p.updated = o.optLong("t");
            p.chapterTitle = o.optString("ct");
            return p;
        } catch (Exception e) {
            return null;
        }
    }

    public static void saveProgress(String source, String bookId, int chapterIndex,
                                    int position, int duration, String chapterTitle) {
        try {
            JSONObject o = new JSONObject();
            o.put("ci", chapterIndex);
            o.put("pos", position);
            o.put("dur", duration);
            o.put("t", System.currentTimeMillis());
            o.put("ct", chapterTitle == null ? "" : chapterTitle);
            sp.edit().putString("p." + source + "." + bookId, o.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    /** 最近在听的（按更新时间倒序）。 */
    public static List<Book> recent() {
        List<Book> all = shelf();
        final List<Book> withTime = new ArrayList<>();
        for (Book b : all) {
            Prog p = progress(b.source, b.id);
            if (p != null) withTime.add(b);
        }
        java.util.Collections.sort(withTime, new java.util.Comparator<Book>() {
            @Override
            public int compare(Book a, Book b) {
                Prog pa = progress(a.source, a.id);
                Prog pb = progress(b.source, b.id);
                long ta = pa == null ? 0 : pa.updated;
                long tb = pb == null ? 0 : pb.updated;
                // Long.compare 是 API19 才有的，4.1 上会 NoSuchMethodError。
                return tb < ta ? 1 : (tb == ta ? 0 : -1);
            }
        });
        return withTime;
    }

    /* ---------------- 搜索历史 ---------------- */

    public static List<String> searchHistory() {
        List<String> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(sp.getString("sh", "[]"));
            for (int i = 0; i < a.length(); i++) out.add(a.optString(i));
        } catch (Exception ignored) {
        }
        return out;
    }

    public static void addSearchHistory(String kw) {
        if (kw == null || kw.trim().length() == 0) return;
        List<String> list = searchHistory();
        list.remove(kw);
        list.add(0, kw);
        while (list.size() > 12) list.remove(list.size() - 1);
        JSONArray a = new JSONArray();
        for (String s : list) a.put(s);
        sp.edit().putString("sh", a.toString()).apply();
    }

    public static void clearSearchHistory() {
        sp.edit().putString("sh", "[]").apply();
    }

    /* ---------------- 源开关 ---------------- */

    public static boolean sourceEnabled(String id) {
        return sp.getBoolean("src." + id, true);
    }

    public static void setSourceEnabled(String id, boolean on) {
        sp.edit().putBoolean("src." + id, on).apply();
    }

    /* ---------------- 章节缓存（详情页离线可看目录） ---------------- */

    public static void cacheChapters(String source, String bookId, List<Chapter> list) {
        if (list == null) return;
        JSONArray a = new JSONArray();
        for (Chapter c : list) {
            JSONObject o = new JSONObject();
            try {
                o.put("t", c.title);
                o.put("u", c.url);
                o.put("i", c.index);
                o.put("id", c.id);
                o.put("dur", c.duration);
                o.put("paid", c.paid);
                a.put(o);
            } catch (Exception ignored) {
            }
        }
        String key = "ch." + source + "." + bookId;
        sp.edit().putString(key, a.toString())
                .putLong("cht." + source + "." + bookId, System.currentTimeMillis()).apply();
    }

    public static List<Chapter> cachedChapters(String source, String bookId) {
        List<Chapter> out = new ArrayList<>();
        String raw = sp.getString("ch." + source + "." + bookId, null);
        if (raw == null) return out;
        try {
            JSONArray a = new JSONArray(raw);
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Chapter c = new Chapter();
                c.title = o.optString("t");
                c.url = o.optString("u");
                c.index = o.optInt("i", i);
                c.id = o.optString("id", "");
                c.duration = o.optInt("dur", 0);
                c.paid = o.optBoolean("paid", false);
                c.bookId = bookId;
                // 章节没有任何标识就没法取播放地址，跳过。
                if (c.id.isEmpty() && c.url.isEmpty()) continue;
                out.add(c);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    /* ---------------- 离线下载 ---------------- */

    private static final String OFFLINE_PREFIX = "dl.";

    /** 一本书的离线缓存记录（音频文件本身在 files/audio/，这里只记元数据）。 */
    public static final class OfflineBook {
        public String source = "";
        public String bookId = "";
        public String title = "";
        public String author = "";
        public String cover = "";
        public String bookUrl = "";
        public String shelfKey = "";
        public boolean kidSafe;
        public int total;
        public long updated;
        /** 已缓存章节：章节 id → 文件大小（字节）。 */
        public final java.util.LinkedHashMap<String, Long> chapters =
                new java.util.LinkedHashMap<>();

        private JSONObject catalog = new JSONObject();

        public void cacheCatalog(List<Chapter> chapters) {
            catalog = new JSONObject();
            if (chapters == null) return;
            for (Chapter c : chapters) {
                if (c == null) continue;
                String id = com.shiyin.app.play.AudioStore.chapterId(c);
                try {
                    catalog.put(id, new JSONObject().put("i", c.index).put("t", c.title)
                            .put("d", c.duration).put("p", c.paid));
                } catch (org.json.JSONException ignored) { }
            }
        }

        public List<Chapter> playlist(android.content.Context ctx) {
            List<Chapter> result = new ArrayList<>();
            for (String id : chapters.keySet()) {
                JSONObject item = catalog.optJSONObject(id);
                Chapter c = new Chapter();
                c.id = id;
                c.bookId = bookId;
                c.index = item == null ? result.size() : item.optInt("i");
                c.duration = item == null ? 0 : item.optInt("d");
                c.paid = item != null && item.optBoolean("p");
                c.title = item == null ? "" : item.optString("t");
                if (c.title.isEmpty()) c.title = "第 " + (c.index + 1) + " 集";
                if (com.shiyin.app.play.AudioStore.has(ctx, source, bookId, c)) result.add(c);
            }
            Collections.sort(result, (a, b) -> Integer.compare(a.index, b.index));
            return result;
        }

        public int done() {
            return chapters.size();
        }

        public long bytes() {
            long sum = 0;
            for (Long v : chapters.values()) sum += v == null ? 0 : v;
            return sum;
        }

        public Book book() {
            Book b = new Book(source, bookId, title);
            b.author = author;
            b.cover = cover;
            b.bookUrl = bookUrl;
            b.shelfKey = shelfKey;
            b.kidSafe = kidSafe;
            return b;
        }
    }

    /** 是否开启「播放时自动缓存」（默认开）：听过的集自动存一份到本地。 */
    public static boolean autoCache() {
        return sp.getBoolean("autoCache", true);
    }

    public static void setAutoCache(boolean on) {
        sp.edit().putBoolean("autoCache", on).apply();
    }

    private static String offlineKey(String source, String bookId) {
        return OFFLINE_PREFIX + (source == null ? "" : source) + "." + (bookId == null ? "" : bookId);
    }

    private static OfflineBook parseOffline(String raw) {
        if (raw == null) return null;
        try {
            JSONObject o = new JSONObject(raw);
            OfflineBook ob = new OfflineBook();
            ob.source = o.optString("source");
            ob.bookId = o.optString("bookId");
            ob.title = o.optString("t");
            ob.author = o.optString("a");
            ob.cover = o.optString("c");
            ob.bookUrl = o.optString("url");
            ob.shelfKey = o.optString("shelf");
            ob.kidSafe = o.optBoolean("kid");
            if (o.has("catalog")) ob.catalog = o.getJSONObject("catalog");
            ob.total = o.optInt("total");
            ob.updated = o.optLong("u");
            JSONObject ch = o.optJSONObject("ch");
            if (ch != null) {
                java.util.Iterator<String> it = ch.keys();
                while (it.hasNext()) {
                    String id = it.next();
                    ob.chapters.put(id, ch.optLong(id));
                }
            }
            return ob;
        } catch (Exception e) {
            return null;
        }
    }

    private static void saveOffline(OfflineBook ob) {
        if (ob == null || ob.bookId == null || ob.bookId.length() == 0) return;
        try {
            JSONObject o = new JSONObject();
            o.put("source", ob.source);
            o.put("bookId", ob.bookId);
            o.put("t", ob.title);
            o.put("a", ob.author);
            o.put("c", ob.cover);
            o.put("url", ob.bookUrl);
            o.put("shelf", ob.shelfKey);
            o.put("kid", ob.kidSafe);
            o.put("catalog", ob.catalog);
            o.put("total", ob.total);
            o.put("u", ob.updated);
            JSONObject ch = new JSONObject();
            for (Map.Entry<String, Long> e : ob.chapters.entrySet()) {
                ch.put(e.getKey(), e.getValue() == null ? 0L : e.getValue());
            }
            o.put("ch", ch);
            sp.edit().putString(offlineKey(ob.source, ob.bookId), o.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    /** 全部离线书目，最近下载的在前。 */
    public static List<OfflineBook> offlineBooks() {
        List<OfflineBook> out = new ArrayList<>();
        try {
            for (Map.Entry<String, ?> e : sp.getAll().entrySet()) {
                if (e.getKey() == null || !e.getKey().startsWith(OFFLINE_PREFIX)) continue;
                if (!(e.getValue() instanceof String)) continue;
                OfflineBook ob = parseOffline((String) e.getValue());
                if (ob != null && ob.chapters.size() > 0) out.add(ob);
            }
        } catch (Exception ignored) {
        }
        Collections.sort(out, new java.util.Comparator<OfflineBook>() {
            @Override public int compare(OfflineBook a, OfflineBook b) {
                return a.updated < b.updated ? 1 : (a.updated == b.updated ? 0 : -1);
            }
        });
        return out;
    }

    public static OfflineBook offlineBook(String source, String bookId) {
        return parseOffline(sp.getString(offlineKey(source, bookId), null));
    }

    /** 某本书已缓存的章节 id 集合（用于目录里标记「已缓存」）。 */
    public static java.util.Set<String> offlineChapterIds(String source, String bookId) {
        java.util.HashSet<String> out = new java.util.HashSet<>();
        OfflineBook ob = offlineBook(source, bookId);
        if (ob != null) out.addAll(ob.chapters.keySet());
        return out;
    }

    /**
     * 记录一集已缓存到本地。total &lt;= 0 时保留原有总集数。
     * 首次写入会创建书目记录；同一集重复调用只更新大小，不重复计数。
     */
    public static synchronized void saveOfflineCatalog(Book book, int total, List<Chapter> catalog) {
        if (book == null || book.id == null || book.id.isEmpty()) return;
        OfflineBook ob = offlineBook(book.source, book.id);
        if (ob == null) ob = new OfflineBook();
        ob.source = book.source == null ? "" : book.source;
        ob.bookId = book.id;
        ob.title = book.title;
        ob.author = book.author;
        ob.cover = book.cover;
        ob.bookUrl = book.bookUrl;
        ob.shelfKey = book.shelfKey;
        ob.kidSafe = book.kidSafe;
        if (total > 0) ob.total = total;
        ob.cacheCatalog(catalog);
        ob.updated = System.currentTimeMillis();
        saveOffline(ob);
    }

    public static synchronized void markOffline(Book book, int total, Chapter chapter, long size) {
        if (book == null || chapter == null) return;
        String cid = com.shiyin.app.play.AudioStore.chapterId(chapter);
        if (cid == null || cid.length() == 0) return;
        OfflineBook ob = offlineBook(book.source, book.id);
        if (ob == null) {
            ob = new OfflineBook();
            ob.source = book.source == null ? "" : book.source;
            ob.bookId = book.id == null ? "" : book.id;
        }
        if (book.title != null && book.title.length() > 0) ob.title = book.title;
        if (book.author != null && book.author.length() > 0) ob.author = book.author;
        if (book.cover != null && book.cover.length() > 0) ob.cover = book.cover;
        if (book.bookUrl != null && book.bookUrl.length() > 0) ob.bookUrl = book.bookUrl;
        if (book.shelfKey != null && book.shelfKey.length() > 0) ob.shelfKey = book.shelfKey;
        ob.kidSafe = book.kidSafe;
        if (total > 0) ob.total = total;
        JSONObject catalogItem = new JSONObject();
        try {
            catalogItem.put("i", chapter.index);
            catalogItem.put("t", chapter.title);
            catalogItem.put("d", chapter.duration);
            catalogItem.put("p", chapter.paid);
            ob.catalog.put(cid, catalogItem);
        } catch (org.json.JSONException ignored) { }
        ob.chapters.put(cid, size);
        ob.updated = System.currentTimeMillis();
        saveOffline(ob);
    }

    /** 删除某本书的离线记录，返回被删掉的记录（调用方据此清理音频文件）。 */
    public static OfflineBook removeOffline(String source, String bookId) {
        OfflineBook ob = offlineBook(source, bookId);
        sp.edit().remove(offlineKey(source, bookId)).apply();
        return ob;
    }

    /** 清空全部离线记录（调用方同时清理音频文件）。 */
    public static void clearOffline() {
        try {
            SharedPreferences.Editor ed = sp.edit();
            for (String key : new ArrayList<>(sp.getAll().keySet())) {
                if (key != null && key.startsWith(OFFLINE_PREFIX)) ed.remove(key);
            }
            ed.apply();
        } catch (Exception ignored) {
        }
    }

    /* ---------------- 分页目录缓存 ---------------- */

    public static final long CHAPTER_PAGE_MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000;
    private static final int MAX_BOOK_PAGES = 24;
    private static final int MAX_PAGES = 96;
    private static final Object PAGE_CACHE_LOCK = new Object();

    public static final class CachedChapterPage {
        public final Source.ChapterPage page;
        public final long savedAt;

        private CachedChapterPage(Source.ChapterPage page, long savedAt) {
            this.page = page;
            this.savedAt = savedAt;
        }
    }

    public static void cacheChapterPage(Book book, Source.ChapterPage page, long savedAt) {
        SharedPreferences pages = pageSp;
        if (pages == null) return;
        try {
            JSONObject data = new JSONObject();
            data.put("page", page.page);
            data.put("total", page.total);
            data.put("hasMore", page.hasMore);
            data.put("networkPaged", page.networkPaged);
            if (page.meta != null) data.put("meta", chapterPageMeta(page.meta));
            JSONArray chapters = new JSONArray();
            for (Chapter c : page.chapters) {
                JSONObject chapter = new JSONObject();
                chapter.put("t", c.title);
                chapter.put("u", c.url);
                chapter.put("i", c.index);
                chapter.put("id", c.id);
                chapter.put("b", c.bookId);
                chapter.put("dur", c.duration);
                chapter.put("paid", c.paid);
                chapters.put(chapter);
            }
            data.put("chapters", chapters);
            String bookPrefix = chapterPageBookPrefix(book);
            String key = bookPrefix + page.page;
            String value = savedAt + "\n" + data;
            synchronized (PAGE_CACHE_LOCK) {
                SharedPreferences.Editor editor = pages.edit().putString(key, value);
                List<PageStamp> stamps = new ArrayList<>();
                long now = System.currentTimeMillis();
                for (Map.Entry<String, ?> entry : pages.getAll().entrySet()) {
                    if (key.equals(entry.getKey())) continue;
                    long written = pageStamp(entry.getValue());
                    if (validChapterPageTime(written, now)) {
                        stamps.add(new PageStamp(entry.getKey(), written));
                    } else {
                        editor.remove(entry.getKey());
                    }
                }
                // 按写入时间倒序淘汰；Long.compare 是 API19，这里手写比较。
                Collections.sort(stamps, new java.util.Comparator<PageStamp>() {
                    @Override public int compare(PageStamp a, PageStamp b) {
                        long left = b.savedAt;
                        long right = a.savedAt;
                        return left < right ? 1 : (left == right ? 0 : -1);
                    }
                });
                int bookPages = 1;
                int totalPages = 1;
                for (PageStamp stamp : stamps) {
                    boolean sameBook = stamp.key.startsWith(bookPrefix);
                    if (totalPages >= MAX_PAGES || (sameBook && bookPages >= MAX_BOOK_PAGES)) {
                        editor.remove(stamp.key);
                    } else {
                        totalPages++;
                        if (sameBook) bookPages++;
                    }
                }
                editor.apply();
            }
        } catch (Exception ignored) {
            // 缓存失败不影响已成功加载的目录。
        }
    }

    public static CachedChapterPage cachedChapterPage(Book book, int page) {
        SharedPreferences pages = pageSp;
        if (pages == null) return null;
        try {
            String raw = pages.getString(chapterPageBookPrefix(book) + page, null);
            long savedAt = pageStamp(raw);
            if (!validChapterPageTime(savedAt, System.currentTimeMillis())) return null;
            JSONObject data = new JSONObject(raw.substring(raw.indexOf('\n') + 1));
            if (data.getInt("page") != page) return null;
            Source.ChapterPage result = new Source.ChapterPage();
            result.page = page;
            result.total = data.getInt("total");
            result.hasMore = data.getBoolean("hasMore");
            result.networkPaged = data.getBoolean("networkPaged");
            result.meta = chapterPageMeta(data.optJSONObject("meta"));
            JSONArray chapters = data.getJSONArray("chapters");
            long offset = (long) page * Source.CHAPTER_PAGE_SIZE;
            if (page < 0 || chapters.length() > Source.CHAPTER_PAGE_SIZE) return null;
            for (int i = 0; i < chapters.length(); i++) {
                JSONObject item = chapters.getJSONObject(i);
                Chapter chapter = new Chapter(item.getString("t"), item.optString("u"));
                chapter.index = item.getInt("i");
                if (chapter.index != offset + i) return null;
                chapter.id = item.optString("id");
                chapter.bookId = item.optString("b", book.id);
                chapter.duration = item.optInt("dur");
                chapter.paid = item.getBoolean("paid");
                result.chapters.add(chapter);
            }
            return new CachedChapterPage(result, savedAt);
        } catch (Exception ignored) {
            return null;
        }
    }

    /** 旧版只缓存整本目录。只读取非空且逐条有效的记录，不用它阻止在线刷新。 */
    public static CachedChapterPage cachedLegacyChapterPage(Book book, int page) {
        SharedPreferences legacy = sp;
        if (legacy == null || page < 0) return null;
        try {
            String key = book.source + "." + book.id;
            String raw = legacy.getString("ch." + key, null);
            if (raw == null) return null;
            long now = System.currentTimeMillis();
            String stampKey = "cht." + key;
            long savedAt = legacy.getLong(stampKey, 0);
            if (savedAt != 0 && !validChapterPageTime(savedAt, now)) return null;
            JSONArray stored = new JSONArray(raw);
            long offset = (long) page * Source.CHAPTER_PAGE_SIZE;
            if (offset >= stored.length() || (book.songNum > 0 && stored.length() < book.songNum)) {
                return null;
            }
            Source.ChapterPage result = new Source.ChapterPage();
            result.page = page;
            result.total = stored.length();
            int end = (int) Math.min(stored.length(), offset + Source.CHAPTER_PAGE_SIZE);
            result.hasMore = end < result.total;
            for (int i = 0; i < stored.length(); i++) {
                JSONObject item = stored.getJSONObject(i);
                String title = item.optString("t").trim();
                String id = item.optString("id").trim();
                String url = item.optString("u").trim();
                if (title.isEmpty() || (id.isEmpty() && url.isEmpty())) {
                    return null;
                }
                if (i < offset || i >= end) continue;
                Chapter chapter = new Chapter(title, url);
                chapter.index = i;
                chapter.id = id;
                chapter.bookId = book.id;
                chapter.duration = item.optInt("dur");
                chapter.paid = item.optBoolean("paid");
                result.chapters.add(chapter);
            }
            if (savedAt == 0) {
                // 老版本没有时间戳，只能从首次读取时起计算离线保留期。
                synchronized (PAGE_CACHE_LOCK) {
                    savedAt = legacy.getLong(stampKey, 0);
                    if (savedAt == 0) {
                        savedAt = now;
                        legacy.edit().putLong(stampKey, savedAt).apply();
                    }
                }
            }
            return new CachedChapterPage(result, savedAt);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String chapterPageBookPrefix(Book book) {
        String source = book.source == null ? "" : book.source;
        String id = book.id == null || book.id.isEmpty() ? book.bookUrl : book.id;
        if (id == null) id = "";
        return source.length() + ":" + source + id.length() + ":" + id + ":";
    }

    private static boolean validChapterPageTime(long savedAt, long now) {
        return savedAt > 0 && savedAt <= now && now - savedAt <= CHAPTER_PAGE_MAX_AGE_MS;
    }

    private static long pageStamp(Object value) {
        if (!(value instanceof String)) return 0;
        String text = (String) value;
        int end = text.indexOf('\n');
        if (end < 0) return 0;
        try {
            return Long.parseLong(text.substring(0, end));
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private static final class PageStamp {
        final String key;
        final long savedAt;

        PageStamp(String key, long savedAt) {
            this.key = key;
            this.savedAt = savedAt;
        }
    }

    private static JSONObject chapterPageMeta(Book meta) throws org.json.JSONException {
        JSONObject data = new JSONObject();
        data.put("source", meta.source);
        data.put("id", meta.id);
        data.put("title", meta.title);
        data.put("author", meta.author);
        data.put("narrator", meta.narrator);
        data.put("cover", meta.cover);
        data.put("desc", meta.desc);
        data.put("status", meta.status);
        data.put("songNum", meta.songNum);
        data.put("rating", meta.rating);
        data.put("listeners", meta.listeners);
        data.put("bookUrl", meta.bookUrl);
        return data;
    }

    private static Book chapterPageMeta(JSONObject data) {
        if (data == null) return null;
        Book meta = new Book(data.optString("source"), data.optString("id"), data.optString("title"));
        meta.author = data.optString("author");
        meta.narrator = data.optString("narrator");
        meta.cover = data.optString("cover");
        meta.desc = data.optString("desc");
        meta.status = data.optString("status");
        meta.songNum = data.optInt("songNum");
        meta.rating = (float) data.optDouble("rating", 0);
        meta.listeners = data.optString("listeners");
        meta.bookUrl = data.optString("bookUrl");
        return meta;
    }
}
