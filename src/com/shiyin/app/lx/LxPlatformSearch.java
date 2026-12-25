package com.shiyin.app.lx;

import com.shiyin.app.model.Book;
import com.shiyin.app.net.Http;
import com.shiyin.app.source.Source;
import com.shiyin.app.store.Prefs;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 洛雪脚本只定义 musicUrl，不定义搜索。这里在 App 本地补齐对应平台的公开搜索，
 * 再把结果转换成标准 musicInfo；播放时仍由用户导入的洛雪脚本决定如何取地址。
 */
public final class LxPlatformSearch {

    private static final Map<String, String> NAMES = new LinkedHashMap<>();
    static {
        NAMES.put("kw", "酷我音乐");
        NAMES.put("tx", "QQ音乐");
        NAMES.put("wy", "网易云音乐");
        NAMES.put("kg", "酷狗音乐");
        NAMES.put("mg", "咪咕音乐");
        NAMES.put("xm", "喜马拉雅");
    }

    /** 搜索渠道标签与设置页用的简短播放渠道名，不带「音乐」后缀与脚本名。 */
    private static final Map<String, String> SHORT = new LinkedHashMap<>();
    static {
        SHORT.put("kw", "酷我");
        SHORT.put("tx", "QQ音乐");
        SHORT.put("wy", "网易云");
        SHORT.put("kg", "酷狗");
        SHORT.put("mg", "咪咕");
        SHORT.put("xm", "喜马拉雅");
    }

    private LxPlatformSearch() {
    }

    public static boolean supported(String key) {
        return NAMES.containsKey(key);
    }

    public static Map<String, String> supportedNames() {
        return new LinkedHashMap<>(NAMES);
    }

    public static String label(String key) {
        String s = NAMES.get(key);
        return s == null ? key : s;
    }

    public static String shortLabel(String key) {
        String s = SHORT.get(key);
        return s == null ? label(key) : s;
    }

    /**
     * 专辑（书目）搜索：每个结果是一张专辑/有声书，进入详情后按 albumId 拉取曲目目录。
     * 这样搜索结果 → 章节目录与拾音的「书 → 多集」结构一致。
     */
    public static List<Book> search(String platform, String keyword, int page) throws Exception {
        String kw = keyword == null ? "" : keyword.trim();
        if (kw.length() == 0) return new ArrayList<>();
        int pn = Math.max(1, page);
        List<Book> raw;
        switch (platform) {
            case "kw": raw = searchKuwoAlbums(kw, pn); break;
            case "tx": raw = searchQqAlbums(kw, pn); break;
            case "wy": raw = searchNeteaseAlbums(kw, pn); break;
            case "kg": raw = searchKugouAlbums(kw, pn); break;
            case "mg": raw = searchMigu(kw, pn); break; // 咪咕暂无公开专辑曲目接口，保留单曲
            case "xm": raw = searchXmAlbums(kw, pn); break;
            default: throw new IOException("暂不支持搜索平台：" + platform);
        }
        return Prefs.lxPreciseSearch() ? precise(kw, raw) : raw;
    }

    /**
     * 精准搜索：按标题与关键词的相关性打分排序，过滤「影视原声/主题曲/插曲」等噪音，
     * 并把多集有声书（songNum 大）优先。音乐平台模糊搜索会把同名歌曲、原声带排在前面，
     * 这里按书名意图重新排序，减少翻找。
     */
    static List<Book> precise(String kw, List<Book> raw) {
        if (raw == null || raw.isEmpty()) return raw == null ? new ArrayList<>() : raw;
        String k = norm(kw);
        List<Scored> list = new ArrayList<>();
        for (Book b : raw) {
            String title = norm(b.title);
            String author = norm(b.author);
            int score = 0;
            if (title.equals(k)) score = 1000;
            else if (title.startsWith(k)) score = 800 - Math.min(title.length() - k.length(), 200);
            else if (title.contains(k)) score = 600 - Math.min(title.indexOf(k) * 4, 200);
            else if (k.length() >= 2 && title.length() >= 2 && title.indexOf(k.charAt(0)) >= 0) {
                // 关键词首字命中且作者或标题有较高重合
                int overlap = 0;
                for (int i = 0; i < k.length() && i < title.length(); i++) {
                    if (title.charAt(i) == k.charAt(i)) overlap++;
                }
                score = overlap * 40;
            }
            if (author.contains(k)) score += 60;
            // 精准模式：过滤「原声带/主题曲/插曲/伴奏」等音乐噪音（关掉开关可看全部）
            if (isNoise(title)) continue;
            // 多集有声书优先
            if (b.songNum >= 8) score += Math.min(b.songNum, 200) / 4;
            // 标题/作者完全不含关键词，且不是多集有声书的，直接过滤
            boolean matched = title.contains(k) || author.contains(k)
                    || (k.length() >= 2 && score >= 120);
            if (!matched && b.songNum < 8) continue;
            list.add(new Scored(b, score));
        }
        Collections.sort(list, (a, b) -> {
            int c = Integer.compare(b.score, a.score);
            if (c != 0) return c;
            return Integer.compare(b.book.songNum, a.book.songNum);
        });
        List<Book> out = new ArrayList<>();
        for (Scored s : list) out.add(s.book);
        return out;
    }

    private static final String[] NOISE = {
        "原声", "主题曲", "片尾曲", "片头曲", "插曲", "伴奏", "ost", "soundtrack", "配乐", "纯音乐", "bgm"
    };

    private static boolean isNoise(String normTitle) {
        for (String n : NOISE) if (normTitle.contains(n)) return true;
        return false;
    }

    private static String norm(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = Character.toLowerCase(s.charAt(i));
            if (Character.isLetterOrDigit(c)) sb.append(c);
        }
        return sb.toString();
    }

    private static final class Scored {
        final Book book;
        final int score;
        Scored(Book book, int score) { this.book = book; this.score = score; }
    }

    /** 该平台是否按「专辑 → 曲目目录」组织（决定 chapterPage 是否走服务端分页）。 */
    public static boolean albumCatalog(String platform) {
        return "kw".equals(platform) || "tx".equals(platform) || "wy".equals(platform)
                || "kg".equals(platform) || "xm".equals(platform);
    }

    /** 从 Book 解析专辑标识，兼容旧的 xm_album: 与新的 lx_album: 前缀。 */
    static String albumIdOf(Book book) {
        if (book == null) return "";
        String u = book.bookUrl;
        if (u != null) {
            if (u.startsWith("lx_album:")) {
                String[] parts = u.split(":", 3);
                return parts.length >= 3 ? parts[2] : book.id;
            }
            if (u.startsWith("xm_album:")) return u.substring(9);
            if (u.trim().startsWith("{")) {
                try {
                    String id = new JSONObject(u).optString("albumId", "");
                    if (id.length() > 0) return id;
                } catch (Throwable ignored) { }
            }
        }
        return book.id;
    }

    /** 专辑搜索结果统一封装成 Book，bookUrl 记录平台与专辑 ID。 */
    private static Book albumBook(String platform, String albumId, String title, String author,
                                  String cover, String desc, int songNum) {
        Book b = new Book("", albumId, title);
        b.author = author;
        b.narrator = author;
        b.cover = cover == null ? "" : cover;
        b.desc = desc == null ? "" : desc;
        b.songNum = songNum;
        b.bookUrl = "lx_album:" + platform + ":" + albumId;
        return b;
    }

    public static String platformOf(Book book) {
        if (book == null || book.source == null || !book.source.startsWith("lx_")) return "";
        int p = book.source.lastIndexOf('_');
        return p < 0 ? "" : book.source.substring(p + 1);
    }

    // ---------------- 专辑（书目）搜索 ----------------

    private static List<Book> searchKuwoAlbums(String kw, int pn) throws Exception {
        String url = "http://search.kuwo.cn/r.s?all=" + enc(kw)
                + "&ft=album&itemset=web_2013&client=kt&pn=" + (pn - 1)
                + "&rn=20&rformat=json&encoding=utf8";
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Referer", "http://www.kuwo.cn/");
        Http.Resp r = Http.get(url, h, Http.UA);
        if (!r.ok()) throw new IOException("酷我专辑搜索 HTTP " + r.code);
        JSONObject root = new JSONObject(looseJson(r.text));
        JSONArray arr = root.optJSONArray("albumlist");
        List<Book> out = new ArrayList<>();
        for (int i = 0; arr != null && i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String id = o.optString("albumid", o.optString("id", ""));
            String title = clean(o.optString("name", ""));
            if (id.length() == 0 || id.equals("0") || title.length() == 0) continue;
            String author = clean(o.optString("artist", ""));
            String cover = clean(o.optString("img", o.optString("hts_img", ""))).replace("http://", "https://");
            out.add(albumBook("kw", id, title, author, cover, "", o.optInt("songnum", 0)));
        }
        return out;
    }

    private static List<Book> searchQqAlbums(String kw, int pn) throws Exception {
        String url = "https://c.y.qq.com/soso/fcgi-bin/client_search_cp?w=" + enc(kw)
                + "&t=8&p=" + pn + "&n=20&format=json";
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Referer", "https://y.qq.com/");
        Http.Resp r = Http.get(url, h, Http.UA);
        if (!r.ok()) throw new IOException("QQ 专辑搜索 HTTP " + r.code);
        JSONObject root = new JSONObject(r.text);
        JSONArray arr = obj(obj(root, "data"), "album").optJSONArray("list");
        List<Book> out = new ArrayList<>();
        for (int i = 0; arr != null && i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String mid = o.optString("albumMID", "");
            String title = clean(o.optString("albumName", ""));
            if (mid.length() == 0 || title.length() == 0) continue;
            String author = clean(o.optString("singerName", ""));
            String cover = clean(o.optString("albumPic", "")).replace("http://", "https://");
            out.add(albumBook("tx", mid, title, author, cover, "", o.optInt("songnum", 0)));
        }
        return out;
    }

    private static List<Book> searchNeteaseAlbums(String kw, int pn) throws Exception {
        String body = "s=" + enc(kw) + "&type=10&offset=" + ((pn - 1) * 20) + "&limit=20";
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Referer", "https://music.163.com/");
        Http.Resp r = Http.post("https://music.163.com/api/cloudsearch/pc", body,
                "application/x-www-form-urlencoded", h);
        if (!r.ok()) throw new IOException("网易云专辑搜索 HTTP " + r.code);
        JSONObject root = new JSONObject(r.text);
        JSONArray arr = root.optJSONObject("result") == null ? null
                : root.optJSONObject("result").optJSONArray("albums");
        List<Book> out = new ArrayList<>();
        for (int i = 0; arr != null && i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String id = String.valueOf(o.optLong("id", 0));
            String title = clean(o.optString("name", ""));
            if (id.equals("0") || title.length() == 0) continue;
            String author = singers(o.optJSONArray("artists"));
            String cover = clean(o.optString("picUrl", "")).replace("http://", "https://");
            out.add(albumBook("wy", id, title, author, cover, "", o.optInt("size", 0)));
        }
        return out;
    }

    private static List<Book> searchKugouAlbums(String kw, int pn) throws Exception {
        String url = "http://mobilecdnbj.kugou.com/api/v3/search/album?format=json&keyword="
                + enc(kw) + "&page=" + pn + "&pagesize=20";
        Http.Resp r = Http.get(url, null, Http.UA);
        if (!r.ok()) throw new IOException("酷狗专辑搜索 HTTP " + r.code);
        JSONArray arr = obj(new JSONObject(r.text), "data").optJSONArray("info");
        List<Book> out = new ArrayList<>();
        for (int i = 0; arr != null && i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String id = o.optString("albumid", "");
            String title = clean(o.optString("albumname", ""));
            if (id.length() == 0 || title.length() == 0) continue;
            String author = clean(o.optString("singername", ""));
            String cover = clean(o.optString("imgurl", ""))
                    .replace("{size}", "400").replace("http://", "https://");
            out.add(albumBook("kg", id, title, author, cover, "", o.optInt("songcount", 0)));
        }
        return out;
    }

    /**
     * 专辑曲目目录：返回该专辑每首曲目的 musicInfo（带 musicUrl 所需的 rid/songmid/hash 等）。
     * 统一交给 LxPlatformSource.chapterPage 生成 Chapter 列表。
     */
    static List<ChapterTrack> albumTracks(String platform, String albumId, int page, String albumTitle) throws Exception {
        int pn = Math.max(0, page);
        switch (platform) {
            case "kw": return kuwoAlbumTracks(albumId, pn, albumTitle);
            case "tx": return qqAlbumTracks(albumId, pn, albumTitle);
            case "wy": return neteaseAlbumTracks(albumId, pn, albumTitle);
            case "kg": return kugouAlbumTracks(albumId, pn, albumTitle);
            default: throw new IOException("该平台无专辑目录接口：" + platform);
        }
    }

    private static List<ChapterTrack> kuwoAlbumTracks(String id, int page, String albumTitle) throws Exception {
        String url = "http://search.kuwo.cn/r.s?stype=albuminfo&albumid=" + enc(id)
                + "&pn=" + (page * 50) + "&rn=50&rformat=json&encoding=utf8";
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Referer", "http://www.kuwo.cn/");
        Http.Resp r = Http.get(url, h, Http.UA);
        if (!r.ok()) throw new IOException("酷我专辑目录 HTTP " + r.code);
        JSONObject root = new JSONObject(looseJson(r.text));
        JSONArray arr = root.optJSONArray("musiclist");
        String album = clean(root.optString("name", albumTitle));
        int total = root.optInt("songnum", arr == null ? 0 : arr.length());
        List<ChapterTrack> out = new ArrayList<>();
        for (int i = 0; arr != null && i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String rid = clean(o.optString("musicrid", o.optString("id", "")));
            String title = clean(o.optString("songname", o.optString("name", "")));
            if (rid.length() == 0 || title.length() == 0) continue;
            String singer = clean(o.optString("artist", ""));
            int duration = parseInt(o.optString("duration", "0"));
            JSONObject mi = baseInfo("kw", rid, title, singer, album, duration);
            mi.put("rid", rid);
            JSONObject types = new JSONObject();
            types.put("128k", new JSONObject().put("hash", rid));
            mi.put("_types", types);
            out.add(new ChapterTrack(rid, title, duration, false, mi.toString(), total));
        }
        return out;
    }

    private static List<ChapterTrack> qqAlbumTracks(String mid, int page, String albumTitle) throws Exception {
        String url = "https://c.y.qq.com/v8/fcg-bin/fcg_v8_album_info_cp.fcg?albummid="
                + enc(mid) + "&format=json";
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Referer", "https://y.qq.com/");
        Http.Resp r = Http.get(url, h, Http.UA);
        if (!r.ok()) throw new IOException("QQ 专辑目录 HTTP " + r.code);
        JSONObject data = obj(new JSONObject(r.text), "data");
        JSONArray arr = data.optJSONArray("list");
        String album = clean(data.optString("albumname", albumTitle));
        int total = arr == null ? 0 : arr.length();
        List<ChapterTrack> out = new ArrayList<>();
        int from = page * Source.CHAPTER_PAGE_SIZE;
        for (int i = from; arr != null && i < arr.length() && i < from + Source.CHAPTER_PAGE_SIZE; i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String songmid = o.optString("songmid", "");
            String title = clean(o.optString("songname", ""));
            if (songmid.length() == 0 || title.length() == 0) continue;
            String singer = singers(o.optJSONArray("singer"));
            String mediaMid = o.optString("strMediaMid", o.optString("media_mid", songmid));
            JSONObject mi = baseInfo("tx", songmid, title, singer, album, o.optInt("interval", 0));
            mi.put("songId", o.optLong("songid", 0));
            mi.put("strMediaMid", mediaMid);
            mi.put("mediaMid", mediaMid);
            mi.put("albumMid", mid);
            out.add(new ChapterTrack(songmid, title, o.optInt("interval", 0), false, mi.toString(), total));
        }
        return out;
    }

    private static List<ChapterTrack> neteaseAlbumTracks(String id, int page, String albumTitle) throws Exception {
        String url = "https://music.163.com/api/v1/album/" + enc(id);
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Referer", "https://music.163.com/");
        Http.Resp r = Http.get(url, h, Http.UA);
        if (!r.ok()) throw new IOException("网易云专辑目录 HTTP " + r.code);
        JSONObject root = new JSONObject(r.text);
        JSONArray arr = root.optJSONArray("songs");
        String album = obj(root, "album").optString("name", albumTitle);
        int total = arr == null ? 0 : arr.length();
        List<ChapterTrack> out = new ArrayList<>();
        int from = page * Source.CHAPTER_PAGE_SIZE;
        for (int i = from; arr != null && i < arr.length() && i < from + Source.CHAPTER_PAGE_SIZE; i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String sid = String.valueOf(o.optLong("id", 0));
            String title = clean(o.optString("name", ""));
            if (sid.equals("0") || title.length() == 0) continue;
            String singer = singers(o.optJSONArray("ar"));
            JSONObject mi = baseInfo("wy", sid, title, singer, album, o.optInt("dt", 0) / 1000);
            mi.put("songId", o.optLong("id", 0));
            mi.put("copyrightId", sid);
            out.add(new ChapterTrack(sid, title, o.optInt("dt", 0) / 1000, false, mi.toString(), total));
        }
        return out;
    }

    private static List<ChapterTrack> kugouAlbumTracks(String id, int page, String albumTitle) throws Exception {
        String url = "http://mobilecdnbj.kugou.com/api/v3/album/song?albumid=" + enc(id)
                + "&page=" + (page + 1) + "&pagesize=50&format=json";
        Http.Resp r = Http.get(url, null, Http.UA);
        if (!r.ok()) throw new IOException("酷狗专辑目录 HTTP " + r.code);
        JSONObject data = obj(new JSONObject(r.text), "data");
        JSONArray arr = data.optJSONArray("info");
        int total = data.optInt("total", arr == null ? 0 : arr.length());
        List<ChapterTrack> out = new ArrayList<>();
        for (int i = 0; arr != null && i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String hash = o.optString("hash", "");
            String title = clean(o.optString("songname", ""));
            String singer = clean(o.optString("singername", ""));
            String filename = clean(o.optString("filename", ""));
            if (title.length() == 0) {
                int dash = filename.indexOf(" - ");
                if (dash > 0) {
                    if (singer.length() == 0) singer = clean(filename.substring(0, dash));
                    title = clean(filename.substring(dash + 3));
                } else {
                    title = filename;
                }
            }
            if (hash.length() == 0 || title.length() == 0) continue;
            JSONObject mi = baseInfo("kg", hash, title, singer, albumTitle, o.optInt("duration", 0));
            mi.put("hash", hash);
            JSONObject types = new JSONObject();
            types.put("128k", new JSONObject().put("hash", hash));
            if (o.optString("sqhash", "").length() > 0) {
                types.put("flac", new JSONObject().put("hash", o.optString("sqhash")));
            }
            mi.put("_types", types);
            out.add(new ChapterTrack(hash, title, o.optInt("duration", 0), false, mi.toString(), total));
        }
        return out;
    }

    // ---------------- 保留的原单曲搜索（咪咕兜底） ----------------

    private static List<Book> searchKuwo(String kw, int pn) throws Exception {
        String url = "http://search.kuwo.cn/r.s?all=" + enc(kw)
                + "&ft=music&itemset=web_2013&client=kt&pn=" + (pn - 1)
                + "&rn=20&rformat=json&encoding=utf8";
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Referer", "http://www.kuwo.cn/");
        Http.Resp r = Http.get(url, h, Http.UA);
        if (!r.ok()) throw new IOException("酷我搜索 HTTP " + r.code);
        JSONObject root = new JSONObject(looseJson(r.text));
        JSONArray arr = root.optJSONArray("abslist");
        List<Book> out = new ArrayList<>();
        for (int i = 0; arr != null && i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String rid = o.optString("MUSICRID", "");
            if (rid.startsWith("MUSIC_")) rid = rid.substring(6);
            String title = clean(o.optString("SONGNAME", o.optString("NAME", "")));
            if (rid.length() == 0 || title.length() == 0) continue;
            String singer = clean(o.optString("ARTIST", ""));
            JSONObject mi = baseInfo("kw", rid, title, singer, o.optString("ALBUM", ""),
                    o.optInt("DURATION", 0));
            mi.put("rid", rid);
            JSONObject types = new JSONObject();
            types.put("128k", new JSONObject().put("hash", rid));
            mi.put("_types", types);
            Book b = new Book("", rid, title);
            b.author = singer;
            b.desc = clean(o.optString("ALBUM", ""));
            b.songNum = 1;
            b.bookUrl = mi.toString();
            out.add(b);
        }
        return out;
    }

    private static List<Book> searchQq(String kw, int pn) throws Exception {
        String url = "https://c.y.qq.com/soso/fcgi-bin/client_search_cp?w=" + enc(kw)
                + "&format=json&p=" + pn + "&n=20&cr=1";
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Referer", "https://y.qq.com/");
        Http.Resp r = Http.get(url, h, Http.UA);
        if (!r.ok()) throw new IOException("QQ 搜索 HTTP " + r.code);
        JSONObject root = new JSONObject(r.text);
        JSONArray arr = obj(obj(root, "data"), "song").optJSONArray("list");
        List<Book> out = new ArrayList<>();
        for (int i = 0; arr != null && i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String mid = o.optString("songmid", "");
            String title = clean(o.optString("songname", ""));
            if (mid.length() == 0 || title.length() == 0) continue;
            String singer = singers(o.optJSONArray("singer"));
            String mediaMid = o.optString("strMediaMid", o.optString("media_mid", mid));
            JSONObject mi = baseInfo("tx", mid, title, singer, o.optString("albumname", ""),
                    o.optInt("interval", 0));
            mi.put("songId", o.optLong("songid", 0));
            mi.put("strMediaMid", mediaMid);
            mi.put("mediaMid", mediaMid);
            mi.put("albumMid", o.optString("albummid", ""));
            Book b = new Book("", mid, title);
            b.author = singer;
            b.cover = o.optString("albummid", "").length() > 0
                    ? "https://y.gtimg.cn/music/photo_new/T002R300x300M000" + o.optString("albummid") + ".jpg" : "";
            b.desc = clean(o.optString("albumname", ""));
            b.songNum = 1;
            b.bookUrl = mi.toString();
            out.add(b);
        }
        return out;
    }

    private static List<Book> searchNetease(String kw, int pn) throws Exception {
        String body = "s=" + enc(kw) + "&type=1&offset=" + ((pn - 1) * 20) + "&limit=20";
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Referer", "https://music.163.com/");
        Http.Resp r = Http.post("https://music.163.com/api/cloudsearch/pc", body,
                "application/x-www-form-urlencoded", h);
        if (!r.ok()) throw new IOException("网易云搜索 HTTP " + r.code);
        JSONObject root = new JSONObject(r.text);
        JSONArray arr = root.optJSONObject("result") == null ? null
                : root.optJSONObject("result").optJSONArray("songs");
        List<Book> out = new ArrayList<>();
        for (int i = 0; arr != null && i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String id = String.valueOf(o.optLong("id", 0));
            String title = clean(o.optString("name", ""));
            if (id.equals("0") || title.length() == 0) continue;
            String singer = singers(o.optJSONArray("ar"));
            JSONObject al = o.optJSONObject("al");
            String album = al == null ? "" : clean(al.optString("name", ""));
            JSONObject mi = baseInfo("wy", id, title, singer, album, o.optInt("dt", 0) / 1000);
            mi.put("songId", o.optLong("id", 0));
            mi.put("copyrightId", id);
            Book b = new Book("", id, title);
            b.author = singer;
            b.cover = al == null ? "" : al.optString("picUrl", "").replace("http://", "https://");
            b.desc = album;
            b.songNum = 1;
            b.bookUrl = mi.toString();
            out.add(b);
        }
        return out;
    }

    private static List<Book> searchKugou(String kw, int pn) throws Exception {
        String url = "http://mobilecdnbj.kugou.com/api/v3/search/song?format=json&keyword="
                + enc(kw) + "&page=" + pn + "&pagesize=20";
        Http.Resp r = Http.get(url, null, Http.UA);
        if (!r.ok()) throw new IOException("酷狗搜索 HTTP " + r.code);
        JSONArray arr = obj(new JSONObject(r.text), "data").optJSONArray("info");
        List<Book> out = new ArrayList<>();
        for (int i = 0; arr != null && i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String hash = o.optString("hash", "");
            String title = clean(o.optString("songname", o.optString("songname_original", "")));
            if (hash.length() == 0 || title.length() == 0) continue;
            String singer = clean(o.optString("singername", ""));
            if (singer.length() == 0 && o.optString("filename", "").indexOf(" - ") >= 0) {
                singer = clean(o.optString("filename").split(" - ")[0]);
            }
            JSONObject mi = baseInfo("kg", hash, title, singer, o.optString("album_name", ""),
                    o.optInt("duration", 0));
            mi.put("hash", hash);
            JSONObject types = new JSONObject();
            types.put("128k", new JSONObject().put("hash", hash));
            if (o.optString("sqhash", "").length() > 0) {
                types.put("flac", new JSONObject().put("hash", o.optString("sqhash")));
            }
            mi.put("_types", types);
            Book b = new Book("", hash, title);
            b.author = singer;
            b.cover = o.optString("imgUrl", "");
            b.desc = clean(o.optString("album_name", ""));
            b.songNum = 1;
            b.bookUrl = mi.toString();
            out.add(b);
        }
        return out;
    }

    private static List<Book> searchMigu(String kw, int pn) throws Exception {
        String switchJson = "{\"word\":\"true\",\"song\":\"true\"}";
        String url = "https://c.musicapp.migu.cn/MIGUM3.0/v1.0/content/search_all.do?text=" + enc(kw)
                + "&pageNo=" + pn + "&pageSize=20&searchSwitch=" + enc(switchJson);
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Referer", "https://m.music.migu.cn/");
        Http.Resp r = Http.get(url, h, Http.UA);
        if (!r.ok()) throw new IOException("咪咕搜索 HTTP " + r.code);
        JSONObject root = new JSONObject(r.text);
        JSONArray arr = root.optJSONObject("songResultData") == null ? null
                : root.optJSONObject("songResultData").optJSONArray("result");
        List<Book> out = new ArrayList<>();
        for (int i = 0; arr != null && i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String id = o.optString("id", "");
            String title = clean(o.optString("name", ""));
            if (id.length() == 0 || title.length() == 0) continue;
            String singer = "";
            JSONArray ss = o.optJSONArray("singers");
            if (ss != null && ss.length() > 0 && ss.optJSONObject(0) != null) {
                singer = ss.optJSONObject(0).optString("name", "");
            }
            String album = "";
            JSONArray as = o.optJSONArray("albums");
            if (as != null && as.length() > 0 && as.optJSONObject(0) != null) {
                album = as.optJSONObject(0).optString("name", "");
            }
            JSONObject mi = baseInfo("mg", id, title, singer, album, 0);
            mi.put("copyrightId", o.optString("copyrightId", id));
            Book b = new Book("", id, title);
            b.author = singer;
            b.desc = album;
            b.songNum = 1;
            b.bookUrl = mi.toString();
            out.add(b);
        }
        return out;
    }

    private static List<Book> searchXmAlbums(String kw, int pn) throws Exception {
        String url = "https://search.ximalaya.com/front/v1?kw=" + enc(kw)
                + "&page=" + pn + "&rows=20&core=album";
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Referer", "https://www.ximalaya.com/");
        Http.Resp r = Http.get(url, h, Http.UA);
        if (!r.ok()) throw new IOException("喜马拉雅搜索 HTTP " + r.code);
        JSONObject resp = new JSONObject(r.text).optJSONObject("response");
        JSONArray arr = resp == null ? null : resp.optJSONArray("docs");
        List<Book> out = new ArrayList<>();
        for (int i = 0; arr != null && i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String id = String.valueOf(o.optLong("id", 0));
            String title = clean(o.optString("title", o.optString("highLightTitle", "")));
            if (id.equals("0") || title.length() == 0) continue;
            String author = clean(o.optString("anchor_nick_name", o.optString("nickname", "")));
            String cover = clean(o.optString("cover_path", ""));
            int bang = cover.indexOf("!op_type");
            if (bang > 0) cover = cover.substring(0, bang);
            Book b = new Book("", id, title);
            b.author = author;
            b.narrator = author;
            b.cover = cover;
            b.desc = clean(o.optString("intro", ""));
            b.songNum = o.optInt("tracks", o.optInt("trackCount", 0));
            b.status = o.optInt("is_serial", 0) == 1 ? "连载" : "";
            b.bookUrl = "xm_album:" + id;
            out.add(b);
        }
        return out;
    }

    static ChapterTrack parseXmTrack(JSONObject o, String albumId, String albumTitle, int total) throws Exception {
        String id = String.valueOf(o.optLong("trackId", 0));
        String title = clean(o.optString("title", ""));
        String singer = clean(o.optString("anchorName", ""));
        int duration = o.optInt("duration", o.optInt("length", 0));
        JSONObject mi = baseInfo("xm", id, title, singer, albumTitle, duration);
        mi.put("trackId", Long.parseLong(id));
        mi.put("albumId", Long.parseLong(albumId));
        return new ChapterTrack(id, title, duration, o.optBoolean("isPaid", false), mi.toString(), total);
    }

    static final class ChapterTrack {
        final String id, title, info;
        final int duration;
        final boolean paid;
        final int total;
        ChapterTrack(String id, String title, int duration, boolean paid, String info, int total) {
            this.id = id; this.title = title; this.duration = duration;
            this.paid = paid; this.info = info; this.total = total;
        }
    }

    static int parseInt(String s) {
        try { return Integer.parseInt(s.trim()); } catch (Throwable t) { return 0; }
    }

    private static JSONObject baseInfo(String source, String id, String name, String singer,
                                       String album, int interval) throws Exception {
        JSONObject o = new JSONObject();
        o.put("source", source);
        o.put("id", id);
        o.put("songmid", id);
        o.put("name", name);
        o.put("songname", name);
        o.put("singer", singer);
        o.put("singers", singer);
        o.put("albumName", clean(album));
        o.put("interval", interval > 0 ? interval : 0);
        o.put("duration", interval > 0 ? interval : 0);
        return o;
    }

    static JSONObject obj(JSONObject o, String key) {
        return o == null || o.optJSONObject(key) == null ? new JSONObject() : o.optJSONObject(key);
    }

    private static String singers(JSONArray arr) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; arr != null && i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            if (sb.length() > 0) sb.append('/');
            sb.append(o.optString("name", ""));
        }
        return sb.toString();
    }

    static String clean(String s) {
        if (s == null) return "";
        return s.replaceAll("<[^>]+>", "")
                .replace("&nbsp;", " ").replace("&amp;", "&")
                .replace("&quot;", "\"").replace("&#39;", "'").trim();
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    private static String looseJson(String raw) {
        if (raw == null) return "{}";
        String s = raw.trim();
        if (s.startsWith("{")) return s;
        return s.replace('\'', '"');
    }
}
