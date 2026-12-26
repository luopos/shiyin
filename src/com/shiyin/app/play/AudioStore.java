package com.shiyin.app.play;

import android.content.Context;

import com.shiyin.app.model.Chapter;

import java.io.File;
import java.security.MessageDigest;

/**
 * 本地音频缓存。
 *
 * <p>整本下载和自动缓存优先使用可移除存储的应用目录，否则使用内置 {@code files/audio/}，
 * 不需要存储权限，卸载即清。文件名由「源 + 书号 + 章节 id」的 SHA-256 前 32 位决定，
 * 不依赖章节标题，也不依赖在线地址；同一集无论走哪条线路都落同一个文件。
 *
 * <p>只要文件在，播放器就直接播本地文件，不再请求在线源 —— 在线源失效时照样能听。
 */
public final class AudioStore {

    private static final String DIR = "audio";
    /** 小于这个大小视为没下完 / 占位坏文件，不当作可播放缓存。 */
    private static final long MIN_BYTES = 1024L;

    private AudioStore() {
    }

    public static File dir(Context c) {
        File d = new File(c.getApplicationContext().getFilesDir(), DIR);
        if (!d.exists()) d.mkdirs();
        return d;
    }

    /** 章节的有效 id：优先 chapter.id，为空时退回标题（与缓存键保持一致）。 */
    public static String chapterId(Chapter chapter) {
        String cid = chapter == null ? "" : chapter.id;
        if (cid == null) cid = "";
        if (cid.length() == 0 && chapter != null && chapter.title != null) cid = chapter.title;
        return cid;
    }

    /** 缓存键：源 | 书号 | 章节 id（id 为空时退回标题）。 */
    public static String key(String source, String bookId, Chapter chapter) {
        return (source == null ? "" : source) + "|" + (bookId == null ? "" : bookId) + "|"
                + chapterId(chapter);
    }

    /** 该章节的本地缓存文件（不管存不存在）。 */
    public static File file(Context c, String source, String bookId, Chapter chapter) {
        String name = hash(key(source, bookId, chapter)) + ".audio";
        for (File root : roots(c)) {
            File f = new File(root, name);
            if (f.isFile() && f.canRead() && f.length() >= MIN_BYTES) return f;
        }
        return new File(dir(c), name);
    }

    static java.util.List<File> roots(Context c) {
        java.util.List<File> roots = new java.util.ArrayList<>();
        if (android.os.Build.VERSION.SDK_INT >= 21) {
            try {
                for (File base : c.getExternalFilesDirs(null)) {
                    if (base == null || !android.os.Environment.isExternalStorageRemovable(base)) continue;
                    File root = new File(base, DIR);
                    if ((root.isDirectory() || root.mkdirs()) && !roots.contains(root)) roots.add(root);
                }
            } catch (RuntimeException unavailable) { /* 卡已卸载 */ }
        }
        roots.add(dir(c));
        return roots;
    }

    /** 是否已有可用的本地缓存。 */
    public static boolean has(Context c, String source, String bookId, Chapter chapter) {
        if (c == null || chapter == null) return false;
        File f = file(c, source, bookId, chapter);
        return f.isFile() && f.length() >= MIN_BYTES;
    }

    /** 缓存文件大小（字节），没有则 0。 */
    public static long size(Context c, String source, String bookId, Chapter chapter) {
        if (c == null || chapter == null) return 0;
        File f = file(c, source, bookId, chapter);
        return f.isFile() ? f.length() : 0;
    }

    public static void delete(Context c, String source, String bookId, Chapter chapter) {
        if (c == null || chapter == null) return;
        try {
            String name = hash(key(source, bookId, chapter)) + ".audio";
            for (File root : roots(c)) {
                File f = new File(root, name);
                if (f.isFile()) f.delete();
            }
        } catch (Exception ignored) {
        }
    }

    /** 整个缓存目录占用（字节）。 */
    public static long totalBytes(Context c) {
        if (c == null) return 0;
        long sum = 0;
        for (File root : roots(c)) {
            File[] files = root.listFiles();
            if (files == null) continue;
            for (File f : files) if (f.isFile()) sum += f.length();
        }
        return sum;
    }

    /** 清空全部音频缓存。 */
    public static void clear(Context c) {
        if (c == null) return;
        for (File root : roots(c)) {
            File[] files = root.listFiles();
            if (files == null) continue;
            for (File f : files) if (f.isFile()) {
                try { f.delete(); } catch (Exception ignored) { }
            }
        }
    }

    /** 临时文件后缀：下载中的半成品，失败/取消时清掉。 */
    static File partFile(File target) {
        return new File(target.getParentFile(), target.getName() + "." + Thread.currentThread().getId() + ".part");
    }

    static boolean isUsable(long bytes) {
        return bytes >= MIN_BYTES;
    }

    private static String hash(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder(32);
            for (int i = 0; i < 16 && i < d.length; i++) {
                sb.append(Character.forDigit((d[i] >> 4) & 0xF, 16));
                sb.append(Character.forDigit(d[i] & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            // 理论上不会发生；退化成 hashCode 保证路径仍确定
            return Integer.toHexString(s.hashCode()) + Integer.toHexString(s.length());
        }
    }
}
