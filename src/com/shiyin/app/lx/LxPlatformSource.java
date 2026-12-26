package com.shiyin.app.lx;

import com.shiyin.app.model.Book;
import com.shiyin.app.model.Chapter;
import com.shiyin.app.net.Http;
import com.shiyin.app.source.Source;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;

/** 一个播放渠道（平台）= 一个独立、可单独选择的拾音搜索源；同一渠道下多个洛雪脚本并发竞速。 */
final class LxPlatformSource extends Source {

    private final String platform;
    private final int pluginCount;
    private final String sourceId;
    private final String sourceName;

    LxPlatformSource(String platform, int pluginCount) {
        this.platform = platform;
        this.pluginCount = pluginCount;
        this.sourceId = "lx_" + platform;
        this.sourceName = LxPlatformSearch.shortLabel(platform);
    }

    @Override public String id() { return sourceId; }
    @Override public String name() { return sourceName; }
    @Override public String desc() {
        return pluginCount > 1
                ? "App 本地洛雪音源兼容 · " + pluginCount + " 个脚本竞速"
                : "App 本地洛雪音源兼容";
    }
    @Override public boolean searchable() { return true; }
    @Override public boolean hasCats() { return false; }

    @Override public List<Book> search(String keyword, int page) throws Exception {
        List<Book> books = LxPlatformSearch.search(platform, keyword, page);
        for (Book b : books) b.source = sourceId;
        return books;
    }

    @Override public Detail detail(Book book, boolean withEpisodes) throws Exception {
        if (LxPlatformSearch.albumCatalog(platform)) {
            ChapterPage p = chapterPage(book, 0);
            return new Detail(book, p.chapters);
        }
        List<Chapter> list = new ArrayList<>();
        list.add(singleChapter(book));
        return new Detail(book, list);
    }

    @Override public ChapterPage chapterPage(Book book, int page) throws Exception {
        ChapterPage out = new ChapterPage();
        out.meta = book;
        out.page = page;
        if (!LxPlatformSearch.albumCatalog(platform)) {
            out.chapters.add(singleChapter(book));
            out.total = 1;
            out.hasMore = false;
            out.networkPaged = false;
            return out;
        }
        if (!"xm".equals(platform)) {
            String albumId = LxPlatformSearch.albumIdOf(book);
            String albumTitle = book == null ? "" : book.title;
            List<LxPlatformSearch.ChapterTrack> tracks =
                    LxPlatformSearch.albumTracks(platform, albumId, page, albumTitle);
            int total = tracks.isEmpty() ? 0 : tracks.get(0).total;
            for (int i = 0; i < tracks.size(); i++) {
                LxPlatformSearch.ChapterTrack ct = tracks.get(i);
                Chapter ch = new Chapter(ct.title, ct.info);
                ch.id = ct.id;
                ch.bookId = albumId;
                ch.index = (page * Source.CHAPTER_PAGE_SIZE) + i;
                ch.duration = ct.duration;
                ch.paid = ct.paid;
                out.chapters.add(ch);
            }
            if (total <= 0) total = page * Source.CHAPTER_PAGE_SIZE + out.chapters.size();
            out.total = total;
            out.hasMore = (page * Source.CHAPTER_PAGE_SIZE + out.chapters.size()) < total
                    || out.chapters.size() >= Source.CHAPTER_PAGE_SIZE;
            out.networkPaged = true;
            return out;
        }
        String albumId = LxPlatformSearch.albumIdOf(book);
        int pn = Math.max(0, page) + 1;
        String url = "https://www.ximalaya.com/revision/album/getTracksList?albumId="
                + enc(albumId) + "&pageNum=" + pn + "&pageSize=50";
        String json;
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
        try {
            c.setConnectTimeout(15000);
            c.setReadTimeout(15000);
            c.setRequestProperty("User-Agent", Http.UA);
            c.setRequestProperty("Referer", "https://www.ximalaya.com/album/" + albumId);
            int code = c.getResponseCode();
            if (code != 200) throw new IOException("喜马拉雅目录 HTTP " + code);
            java.io.ByteArrayOutputStream outBytes = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            java.io.InputStream in = c.getInputStream();
            while ((n = in.read(buf)) >= 0) outBytes.write(buf, 0, n);
            try { in.close(); } catch (Throwable ignored) { }
            json = new String(outBytes.toByteArray(), "UTF-8");
        } finally { c.disconnect(); }
        JSONObject root = new JSONObject(json);
        JSONObject data = root.optJSONObject("data");
        if (data == null) throw new IOException(root.optString("msg", "喜马拉雅目录返回为空"));
        JSONArray tracks = data.optJSONArray("tracks");
        int total = data.optInt("trackTotalCount", data.optInt("total", 0));
        String albumTitle = tracks != null && tracks.length() > 0 && tracks.optJSONObject(0) != null
                ? tracks.optJSONObject(0).optString("albumTitle", book.title) : book.title;
        for (int i = 0; tracks != null && i < tracks.length(); i++) {
            JSONObject t = tracks.optJSONObject(i);
            if (t == null) continue;
            LxPlatformSearch.ChapterTrack ct = LxPlatformSearch.parseXmTrack(t, albumId, albumTitle, total);
            if (ct.id.equals("0")) continue;
            Chapter ch = new Chapter(ct.title, ct.info);
            ch.id = ct.id;
            ch.bookId = albumId;
            ch.index = (page * Source.CHAPTER_PAGE_SIZE) + i;
            ch.duration = ct.duration;
            ch.paid = ct.paid;
            out.chapters.add(ch);
        }
        if (total <= 0) total = page * Source.CHAPTER_PAGE_SIZE + out.chapters.size();
        out.total = total;
        out.hasMore = (page * Source.CHAPTER_PAGE_SIZE + out.chapters.size()) < total
                || (tracks != null && tracks.length() == 50);
        out.networkPaged = true;
        return out;
    }

    @Override public String audio(Chapter chapter) throws Exception {
        return LxPluginManager.playRace(platform, musicInfo(chapter));
    }

    @Override public String downloadAudio(Chapter chapter, String quality) throws Exception {
        return LxPluginManager.playRace(platform, musicInfo(chapter), quality);
    }

    static String musicInfo(Chapter chapter) throws Exception {
        String info = chapter == null ? "" : chapter.url;
        if (info == null || !info.trim().startsWith("{")) {
            JSONObject o = new JSONObject();
            String id = chapter == null ? "" : chapter.id;
            o.put("id", id).put("songmid", id).put("trackId", id)
                    .put("name", chapter == null ? "" : chapter.title)
                    .put("songname", chapter == null ? "" : chapter.title)
                    .put("interval", chapter == null ? 0 : chapter.duration);
            info = o.toString();
        }
        return info;
    }

    private Chapter singleChapter(Book book) throws Exception {
        String info = book == null ? "" : book.bookUrl;
        JSONObject o = info != null && info.trim().startsWith("{")
                ? new JSONObject(info) : new JSONObject().put("songmid", book == null ? "" : book.id);
        String id = book == null ? "" : book.id;
        String title = book == null ? "" : book.title;
        Chapter c = new Chapter(title, o.toString());
        c.id = id;
        c.bookId = id;
        c.duration = o.optInt("interval", 0);
        return c;
    }

    private static String enc(String s) {
        try { return URLEncoder.encode(s == null ? "" : s, "UTF-8"); }
        catch (Exception e) { return s == null ? "" : s; }
    }
}
