package com.shiyin.app.source;

import com.shiyin.app.kid.KidMode;
import com.shiyin.app.model.Book;
import com.shiyin.app.net.Http;
import com.shiyin.app.store.Prefs;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;

/** 手机和大屏共用推荐聚合与分模式缓存。 */
public final class Recommendations {
    private Recommendations() {}
    private static final String FEED_SOURCE = "feed";
    private static final String PLATFORM_LRTS = "lrts";
    private static final String PLATFORM_TINGYOU = "tingyou";
    private static final String API = "https://stock99.kdns.fr/shiyin/api/";
    private static final int REQUEST_TIMEOUT_MS = 11000;
    private static final long FEED_BUDGET_MS = 12500L;
    public interface PlatformClient { JSONObject get(String path, int timeoutMs) throws Exception; }
    private static volatile PlatformClient platformClient;
    public static void setPlatformClientForTests(PlatformClient client) { platformClient = client; }
    /** 内置综合书单按分类分组，竖版展示；不依赖任何订阅源的标题质量。 */
    private static final String[][] GENERAL_FEED = {
            {"经典名著", "三国演义", "西游记", "红楼梦", "水浒传", "茶馆", "骆驼祥子", "围城", "朝花夕拾"},
            {"悬疑推理", "福尔摩斯探案集", "盗墓笔记", "鬼吹灯", "无人生还", "东方快车谋杀案"},
            {"历史人文", "史记", "资治通鉴", "明朝那些事儿", "上下五千年", "曾国藩"},
    };
    private static final String[][] KID_FEED = {
            {"童话寓言", "安徒生童话", "格林童话", "伊索寓言", "小王子", "一千零一夜"},
            {"科普启蒙", "十万个为什么", "小蝌蚪找妈妈", "中国神话故事", "成语故事", "恐龙百科"},
    };
    public static final class Section {
        public String label = "";
        public List<Book> books = new ArrayList<>();
    }
    public static String homeVersion() {
        return version(KidMode.enabled());
    }

    private static String version(boolean kid) {
        return kid ? "kid-v5" : "general-v5";
    }

    public static String aggregateHomeKey() {
        return cacheKey(KidMode.enabled());
    }

    private static String cacheKey(boolean kid) {
        return kid ? "recommendation.kid.v5" : "recommendation.general.v5";
    }

    public static List<Section> cachedHome() {
        boolean kid = KidMode.enabled();
        List<Section> out = new ArrayList<>();
        Prefs.CachedHome cached = Prefs.recommendation(cacheKey(kid), version(kid));
        if (cached != null) appendHome(out, cached.sections, kid);
        return out.isEmpty() ? curatedHome(kid) : out;
    }

    private static void appendHome(List<Section> out,
            List<JsonSource.HomeSection> sections, boolean kid) {
        if (sections == null) return;
        for (JsonSource.HomeSection item : sections) {
            Section section = new Section();
            section.label = cleanCategoryLabel(item.label);
            if (section.label.isEmpty()) section.label = kid ? "儿童精选" : "综合精选";
            section.books = cleanAndDedupe(item.books, kid);
            if (!section.books.isEmpty()) out.add(section);
        }
    }

    private static JsonSource.HomeSection toHomeSection(Section section) {
        return new JsonSource.HomeSection(section.label, section.books);
    }

    private static void saveAggregatedHome(List<Section> sections, boolean kid, String version) {
        List<JsonSource.HomeSection> stored = new ArrayList<>();
        for (Section section : sections) stored.add(toHomeSection(section));
        Prefs.saveRecommendation(cacheKey(kid), version, stored, System.currentTimeMillis());
    }



    public static List<Section> loadHome(boolean kid) {
        final String version = version(kid);
        final String cacheKey = cacheKey(kid);
        final Prefs.CachedHome cached = Prefs.recommendation(cacheKey, version);
        List<Section> dynamic = fetchDynamic(kid);
        List<Section> result = dynamic;
        if (result.isEmpty() && cached != null) {
            result = new ArrayList<>();
            appendHome(result, cached.sections, kid);
        }
        if (result.isEmpty()) result = curatedHome(kid);
        if (!dynamic.isEmpty() && KidMode.enabled() == kid) saveAggregatedHome(dynamic, kid, version);
        Prefs.markHomeAttempt(cacheKey, version, System.currentTimeMillis());
        return result;
    }

    private static List<Section> fetchDynamic(final boolean kid) {
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(kid ? 5 : 2);
        java.util.concurrent.ExecutorCompletionService<List<JsonSource.HomeSection>> completed =
                new java.util.concurrent.ExecutorCompletionService<>(pool);
        int count = 0;
        if (kid) {
            completed.submit(() -> category(PLATFORM_TINGYOU, "cat:type=20", "童话寓言"));
            count++;
            String[][] children = {{"63", "益智故事"}, {"3027", "儿童文学"}, {"9031", "国学启蒙"},
                    {"9245", "少儿名著"}, {"59", "儿歌童谣"}, {"64", "少儿科普"}, {"65", "家教育儿"}, {"9029", "卡通动画"}};
            for (String[] child : children) {
                completed.submit(() -> category(PLATFORM_LRTS, child[0], child[1]));
                count++;
            }
        } else {
            completed.submit(() -> platformHome(PLATFORM_LRTS));
            completed.submit(() -> platformHome(PLATFORM_TINGYOU));
            count = 2;
        }
        java.util.LinkedHashMap<String, List<Book>> grouped = new java.util.LinkedHashMap<>();
        java.util.LinkedHashMap<String, Book> seen = new java.util.LinkedHashMap<>();
        try {
            long deadline = android.os.SystemClock.elapsedRealtime() + FEED_BUDGET_MS;
            for (int completedCount = 0; completedCount < count; completedCount++) {
                long left = deadline - android.os.SystemClock.elapsedRealtime();
                if (left <= 0) break;
                java.util.concurrent.Future<List<JsonSource.HomeSection>> job;
                try { job = completed.poll(left, java.util.concurrent.TimeUnit.MILLISECONDS); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); break; }
                if (job == null) break;
                try {
                    for (JsonSource.HomeSection section : job.get()) {
                        String label = cleanCategoryLabel(section.label);
                        if (label.isEmpty()) label = kid ? "儿童精选" : "综合精选";
                        List<Book> cleaned = cleanAndDedupe(section.books, kid);
                        if (cleaned.isEmpty()) continue;
                        List<Book> bucket = grouped.get(label);
                        if (bucket == null) { bucket = new ArrayList<>(); grouped.put(label, bucket); }
                        for (Book book : cleaned) {
                            String key = SearchMatch.norm(book.title);
                            if (!seen.containsKey(key)) { seen.put(key, book); bucket.add(book); }
                        }
                    }
                } catch (Exception failed) {
                    android.util.Log.w("ShiyinHome", "推荐请求失败", failed);
                }
            }
        } finally { pool.shutdownNow(); }
        List<Section> result = new ArrayList<>();
        for (java.util.Map.Entry<String, List<Book>> entry : grouped.entrySet()) {
            if (entry.getValue().isEmpty()) continue;
            Section section = new Section(); section.label = entry.getKey(); section.books.addAll(entry.getValue());
            result.add(section);
        }
        return result;
    }

    private static List<JsonSource.HomeSection> platformHome(String platform) throws Exception {
        JSONObject root = getPlatformJson(platform + "/home");
        JSONArray sections = root.optJSONArray("sections");
        List<JsonSource.HomeSection> out = new ArrayList<>();
        if (sections != null) for (int i = 0; i < sections.length(); i++) {
            JSONObject section = sections.optJSONObject(i);
            if (section == null) continue;
            List<Book> books = platformBooks(section.optJSONArray("items"), platform);
            if (!books.isEmpty()) out.add(new JsonSource.HomeSection(section.optString("label", "推荐精选"), books));
        }
        if (!out.isEmpty()) return out;
        return singletonPlatformSection("推荐精选", platformBooks(root.optJSONArray("items"), platform));
    }

    private static List<JsonSource.HomeSection> category(String platform, String id, String label) throws Exception {
        if (!KidMode.allowsChildCategory(platform, id)) return new ArrayList<>();
        String path = platform + "/category?cat=" + java.net.URLEncoder.encode(id, "UTF-8") + "&page=1";
        return singletonPlatformSection(label, platformBooks(getPlatformJson(path).optJSONArray("items"), platform, true));
    }

    private static List<JsonSource.HomeSection> singletonPlatformSection(String label, List<Book> books) {
        List<JsonSource.HomeSection> out = new ArrayList<>();
        if (!books.isEmpty()) out.add(new JsonSource.HomeSection(label, books));
        return out;
    }

    private static JSONObject getPlatformJson(String path) throws Exception {
        PlatformClient injected = platformClient;
        if (injected != null) return injected.get(path, REQUEST_TIMEOUT_MS);
        Http.Resp response = Http.once(API + path, null, Http.UA, REQUEST_TIMEOUT_MS);
        if (!response.ok()) throw new java.io.IOException("HTTP " + response.code + " " + path);
        return new JSONObject(response.text);
    }

    private static List<Book> platformBooks(JSONArray items, String source) {
        return platformBooks(items, source, false);
    }

    private static List<Book> platformBooks(JSONArray items, String source, boolean kid) {
        List<Book> out = new ArrayList<>();
        if (items == null) return out;
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i); if (item == null) continue;
            String id = item.optString("id", "").trim();
            String itemSource = item.optString("source", source).trim();
            if (!itemSource.equals(source)) continue;
            String title = item.isNull("title") ? "" : item.optString("title");
            if (id.isEmpty() || title.isEmpty()) continue;
            Book book = new Book(source, id, title);
            book.author = item.optString("author", "");
            book.narrator = item.optString("narrator", "");
            book.cover = item.isNull("cover") ? "" : item.optString("cover").trim();
            book.desc = item.optString("desc", "");
            book.status = item.optString("status", "");
            book.songNum = item.optInt("songNum", 0);
            book.bookUrl = item.optString("bookUrl", "");
            if (kid) {
                if (!KidMode.kidTitleAllowed(title)) continue;
                book.kidSafe = true;
            }
            out.add(book);
        }
        return out;
    }

    /** 上游全挂且无缓存时的内置精选兜底：仍与订阅源无关，保证首页永远有内容。 */
    public static List<Section> curatedHome(boolean kid) {
        List<Section> out = new ArrayList<>();
        for (JsonSource.HomeSection data : curatedSections(kid)) {
            Section section = new Section(); section.label = data.label; section.books.addAll(data.books); out.add(section);
        }
        return out;
    }


    public static String cleanCategoryLabel(String raw) {
        if (raw == null) return "";
        String label = raw.trim();
        label = label.replaceAll("[【】\\[\\]（）(){}<>《》]", " ");
        label = label.replaceAll("(?i)(?<![a-z])(?:高清|免费|正版|爆款|精品|全网热播|强烈推荐|热播中)(?![a-z])", " ");
        return label.replaceAll("\\s+", " ")
                .replaceAll("^[\\s:：,，、·•・|｜-]+|[\\s:：,，、·•・|｜-]+$", "").trim();
    }

    /** 内置综合书单按分类分组，独立于任何已安装音源。 */
    private static List<JsonSource.HomeSection> curatedSections(boolean kid) {
        String[][] feed = kid ? KID_FEED : GENERAL_FEED;
        List<JsonSource.HomeSection> out = new ArrayList<>();
        for (String[] group : feed) {
            List<Book> books = new ArrayList<>();
            for (int i = 1; i < group.length; i++) {
                String title = group[i];
                Book b = new Book(FEED_SOURCE, FEED_SOURCE + "-" + SearchMatch.norm(title), title);
                if (kid) b.kidSafe = true;
                books.add(b);
            }
            out.add(new JsonSource.HomeSection(group[0], books));
        }
        return out;
    }

    public static String cleanRecommendationTitle(String raw) {
        if (raw == null) return "";
        String text = raw.trim().replaceAll("[【】\\[\\]（）(){}<>《》]", " ");
        text = text.replaceAll("(?:[\\s·•|｜：:,-]*(?:全集|完结|全本|有声书|多人有声剧|精品|畅听|全网热播))+$", "").trim();
        String[] parts = text.split("\\s*[|｜丨：:]\\s*");
        String primary = parts.length == 0 ? "" : cleanRecommendationPart(parts[0]);
        if (primary.isEmpty() && parts.length > 1) primary = cleanRecommendationPart(parts[1]);
        return primary.length() > 36 ? primary.substring(0, 36).trim() : primary;
    }

    private static String cleanRecommendationPart(String raw) {
        String s = raw == null ? "" : raw.trim();
        s = s.replaceAll("(?i)(?<![a-z])(?:高清|免费|正版|全集|完结|全本|爆款|精品|有声书|多人有声剧|有声小说|全网热播|强烈推荐|热播中|畅听|已完结|精选|主播|演播|作者|原著)(?![a-z])", " ");
        return s.replaceAll("\\s+", " ")
                .replaceAll("^[\\s:：,，、·•・-]+|[\\s:：,，、·•・-]+$", "").trim();
    }

    private static List<Book> cleanAndDedupe(List<Book> books, boolean kid) {
        java.util.LinkedHashMap<String, Book> unique = new java.util.LinkedHashMap<>();
        if (books != null) for (Book b : books) {
            if (b == null || (kid && (!KidMode.hasKidContent(b.source) || !KidMode.kidTitleAllowed(b.title) || !KidMode.allowsBook(b)))) continue;
            String title = cleanRecommendationTitle(b.title);
            if (title.isEmpty() || (kid && !KidMode.kidTitleAllowed(title))) continue;
            b.kidSafe = kid;
            b.title = title;
            String key = SearchMatch.norm(title);
            if (key.isEmpty()) key = b.source + "|" + b.id;
            if (!unique.containsKey(key)) unique.put(key, b);
        }
        return new ArrayList<>(unique.values());
    }

}
