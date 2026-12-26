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
    private static final int REQUEST_TIMEOUT_MS = 15000;
    private static final long FEED_BUDGET_MS = 18000L;
    public interface PlatformClient { JSONObject get(String path, int timeoutMs) throws Exception; }
    private static volatile PlatformClient platformClient;
    public static void setPlatformClientForTests(PlatformClient client) { platformClient = client; }
    /** 断网/动态失败时的内置快照（与平台同源，含真实封面），手机与 TV 完全一致。 */
private static final String[][] GENERAL_SNAPSHOT = {
  {"推荐精选","鬼吹灯|牛大宝领衔演播|精品多人剧|1-8部全集|东北风格演播","本物天下霸唱","https://file.tingyou8.vip/pic/25edb64b896d4beda0698416056cc5dd.jpg","tingyou","6602402979"},
  {"推荐精选","谁让他修仙的丨爆笑修仙&穿越反套路仙侠丨安燃旁白","最白的乌鸦","https://file.tingyou8.vip/pic/cb1c0a28155541669e696bb64dc4f053.jpg","tingyou","6136268023"},
  {"推荐精选","灵境行者丨头陀渊出品丨腾讯动漫原著丨都市异能精品","买报小郎君","https://file.tingyou8.vip/pic/1421f517303a4894af70805e35e85a29.jpg","tingyou","8513553762"},
  {"推荐精选","屌丝道士|牛大宝|悬疑灵异|搞笑东北话","小飞鹅","https://file.tingyou8.vip/pic/4df37067d1d94062a8b0303bbd3cdedc.jpg","tingyou","1488747148"},
  {"推荐精选","我在西游当群演丨爆笑西游丨全程高能丨牛大宝领衔丨多人有声剧","一梦黄梁","https://file.tingyou8.vip/pic/e9450996919d43ed82470838a118770b.jpg","tingyou","3867537184"},
  {"推荐精选","圣殊 | 轻松搞笑丨热血玄幻丨历史权谋丨大斌演播","知白","https://file.tingyou8.vip/pic/4fd2d29a8a8f46d6b7ecea5faa65782b.jpg","tingyou","4278914731"},
  {"听友推荐","大唐明月|《风起霓裳》原著","夙染白","https://bookpic.lrts.me/Vd48tJ5td3bc0O757p3YjbaBKenCdbP8-1-30011.png","lrts","30011"},
  {"听友推荐","鬼医郡王妃","L朵朵","https://bookpic.lrts.me/mPRdN6Ojp2lA4bAJBuDWeqzctLUwJXXe-1-41096.png","lrts","41096"},
  {"听友推荐","万道龙皇|暴爽玄幻","杨土豆_","https://bookpic.lrts.me/FbnFF2QNy8RIh4TjUQDwYpe47XA42ElF-1-85343766.png","lrts","85343766"},
  {"听友推荐","水乡人家|哑女穿越到农家","肖枫月Yue","https://bookpic.lrts.me/zdjUcboPyrjA1otcwtnYNfhUiYqNYWIZ-1-35123.png","lrts","35123"},
  {"听友推荐","史上最强赘婿|双播","时光流声工作室","https://bookpic.lrts.me/FSLaaQEh8llLSDJtpNTEG5LKl8z7AANV-1-47001.png","lrts","47001"},
  {"听友推荐","鬼帝宠妻：毒医逆天妃","爱吃鱼的猫","https://bookpic.lrts.me/zPTaso3M91BsAyemx7RVgGH7FSJn8Lwj-1-44917.png","lrts","44917"},
  {"悬疑爱情","罪无可赦|多人有声剧|刑侦破案","北冥有声","https://bookpic.lrts.me/xm0g6IOkdkvJHi7TEqj7CmJx6rdddRB6-1-41264.png","lrts","41264"},
  {"悬疑爱情","804特别调查组|多人剧","刘光溢彩有声工作室","https://bookpic.lrts.me/aybjmn39oeo8owlfjkrzm8p328hrtet0.png","lrts","40452"},
  {"悬疑爱情","731谜咒","红鸟","https://bookpic.lrts.me/1c4c1ca5b89e44cd8cf031e1e8555f10.png","lrts","34341"},
  {"悬疑爱情","诡案风云","灿林有声","https://bookpic.lrts.me/Os7JM3vRnetq6q14tdekVJNCSae1ENnm-1-39453.png","lrts","39453"},
  {"悬疑爱情","花的解剖学","羽小白","https://bookpic.lrts.me/d16c8e831cfe47769eca977e610d14bc.jpg","lrts","30370"},
  {"悬疑爱情","包公奇案|清廉刚正|铁面无私|拯民水火|猛将辅业","尘埃","https://bookpic.lrts.me/Ju5yOT4Uq2YzDmjGla1nilx9wvOJukpr-1-27246.png","lrts","27246"},
};
private static final String[][] KID_SNAPSHOT = {
  {"童话寓言","爆笑米小圈","北猫","https://file.tingyou8.vip/pic/8D14F8DDAAC6658.jpg","tingyou","3071503616"},
  {"童话寓言","大侦探福尔摩斯","佚名","https://file.tingyou8.vip/pic/B3ED0FA63C05942.jpg","tingyou","4939351879"},
  {"童话寓言","米小圈上学记合集","陈希","https://file.tingyou8.vip/pic/HBSLQHQLL43312.jpg","tingyou","4531310706"},
  {"童话寓言","凯叔_三国演义","罗贯中","https://file.tingyou8.vip/pic/54CFD85A1484330.jpg","tingyou","9063667009"},
  {"童话寓言","植物大战僵尸之星际大冒险","植物大战僵尸","https://file.tingyou8.vip/pic/66EE4BD4109CCD5.jpg","tingyou","6585398230"},
  {"童话寓言","父与子｜流行了80年感动了全世界","佚名","https://file.tingyou8.vip/pic/6c5d18e1649f4843ac374dbd8325fe2e.jpg","tingyou","1008473666"},
  {"童话寓言","芽芽爆笑星球|幽默笑话故事","芽芽故事团队","https://bookpic.lrts.me/KLNzTYr0vmvzBpWUI2kf9Z78RkvnCXIi-1-46985256.png","lrts","46985256"},
  {"童话寓言","屁屁大侦探第7季|小不点局长大对决|侦探冒险|晚安爸爸讲故事","佚名","https://bookpic.lrts.me/GWp0ABrYhi5GnmxKFQbpr4jiCMZDyO1h-1-21448284.png","lrts","21448284"},
  {"童话寓言","新一千零一夜|枕边书必备","芽芽故事团队","https://bookpic.lrts.me/mcR0gwijC0o0XxNPCHRIyYMZrDaG3EGJ-1-66137058.png","lrts","66137058"},
  {"童话寓言","父与子|新编幽默爆笑情景剧","卜劳恩","https://bookpic.lrts.me/b195ab996e414efa94f80e2550ba9581.png","lrts","32554790"},
  {"童话寓言","幼小必背古诗140首|国学经典|诗词|幼儿启蒙古诗|唐诗","佚名","https://bookpic.lrts.me/ZpCK0vvlVeH45ZB0kF4dtulgsQmHuIsb-1-20724088.png","lrts","20724088"},
};

    public static final class Section {
        public String label = "";
        public List<Book> books = new ArrayList<>();
    }
    public static String homeVersion() {
        return version(KidMode.enabled());
    }

    private static String version(boolean kid) {
        return kid ? "kid-v6" : "general-v6";
    }

    public static String aggregateHomeKey() {
        return cacheKey(KidMode.enabled());
    }

    private static String cacheKey(boolean kid) {
        return kid ? "recommendation.kid.v6" : "recommendation.general.v6";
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
        java.io.IOException last = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                Http.Resp response = Http.once(API + path, null, Http.UA, REQUEST_TIMEOUT_MS);
                if (!response.ok()) throw new java.io.IOException("HTTP " + response.code + " " + path);
                return new JSONObject(response.text);
            } catch (java.io.IOException e) {
                last = e;
            }
        }
        throw last;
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
        String[][] rows = kid ? KID_SNAPSHOT : GENERAL_SNAPSHOT;
        java.util.LinkedHashMap<String, List<Book>> grouped = new java.util.LinkedHashMap<>();
        for (String[] row : rows) {
            String label = cleanCategoryLabel(row[0]);
            String title = cleanRecommendationTitle(row[1]);
            if (title.isEmpty() || (kid && !KidMode.kidTitleAllowed(title))) continue;
            Book b = new Book(row[4], row[5], title);
            b.author = row[2];
            b.cover = row[3];
            if (kid) b.kidSafe = true;
            List<Book> bucket = grouped.get(label);
            if (bucket == null) { bucket = new ArrayList<>(); grouped.put(label, bucket); }
            bucket.add(b);
        }
        List<JsonSource.HomeSection> out = new ArrayList<>();
        for (java.util.Map.Entry<String, List<Book>> e : grouped.entrySet())
            out.add(new JsonSource.HomeSection(e.getKey(), e.getValue()));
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
