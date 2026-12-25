package com.shiyin.app.lx;

import com.shiyin.app.model.Book;
import com.shiyin.app.net.Http;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.net.URLEncoder;
import java.util.ArrayList;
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

    public static List<Book> search(String platform, String keyword, int page) throws Exception {
        String kw = keyword == null ? "" : keyword.trim();
        if (kw.length() == 0) return new ArrayList<>();
        int pn = Math.max(1, page);
        switch (platform) {
            case "kw": return searchKuwo(kw, pn);
            case "tx": return searchQq(kw, pn);
            case "wy": return searchNetease(kw, pn);
            case "kg": return searchKugou(kw, pn);
            case "mg": return searchMigu(kw, pn);
            case "xm": return searchXmAlbums(kw, pn);
            default: throw new IOException("暂不支持搜索平台：" + platform);
        }
    }

    public static String platformOf(Book book) {
        if (book == null || book.source == null || !book.source.startsWith("lx_")) return "";
        int p = book.source.lastIndexOf('_');
        return p < 0 ? "" : book.source.substring(p + 1);
    }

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

    static ChapterTrack parseXmTrack(JSONObject o, String albumId, String albumTitle) throws Exception {
        String id = String.valueOf(o.optLong("trackId", 0));
        String title = clean(o.optString("title", ""));
        String singer = clean(o.optString("anchorName", ""));
        int duration = o.optInt("duration", o.optInt("length", 0));
        JSONObject mi = baseInfo("xm", id, title, singer, albumTitle, duration);
        mi.put("trackId", Long.parseLong(id));
        mi.put("albumId", Long.parseLong(albumId));
        return new ChapterTrack(id, title, duration, o.optBoolean("isPaid", false), mi.toString());
    }

    static final class ChapterTrack {
        final String id, title, info;
        final int duration;
        final boolean paid;
        ChapterTrack(String id, String title, int duration, boolean paid, String info) {
            this.id = id; this.title = title; this.duration = duration;
            this.paid = paid; this.info = info;
        }
    }

    static String albumIdOf(Book book) {
        if (book == null || book.bookUrl == null) return book == null ? "" : book.id;
        return book.bookUrl.startsWith("xm_album:") ? book.bookUrl.substring(9) : book.id;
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
