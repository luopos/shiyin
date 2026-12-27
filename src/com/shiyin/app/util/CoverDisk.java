package com.shiyin.app.util;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import com.shiyin.app.net.Http;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.Arrays;

/** 封面从下载成功起缓存七天，读缓存不会续期。 */
final class CoverDisk {
    private static final long TTL = 7L * 24 * 60 * 60 * 1000;
    private static final long CAPACITY = 64L * 1024 * 1024;
    private static final int MAX_IMAGE = 8 * 1024 * 1024;
    private final File dir;
    private volatile int generation;

    CoverDisk(File cacheDir) { dir = new File(cacheDir, "covers-v1"); }

    static final class Entry {
        final Bitmap bitmap;
        final long savedAt;
        Entry(Bitmap bitmap, long savedAt) { this.bitmap = bitmap; this.savedAt = savedAt; }
        boolean fresh() { return CoverDisk.fresh(savedAt); }
        long expiresAt() { return savedAt + TTL; }
    }

    int generation() { return generation; }

    private static boolean fresh(long time) {
        long age = System.currentTimeMillis() - time;
        return time > 0 && age >= 0 && age < TTL;
    }

    Entry load(String url, int epoch) {
        if (epoch != generation() || (!url.startsWith("https://") && !url.startsWith("http://"))) return null;
        File file = new File(dir, key(url));
        long savedAt = file.lastModified();
        if (fresh(savedAt) && file.length() <= MAX_IMAGE) {
            Bitmap bitmap = decode(file, null);
            if (bitmap != null) return new Entry(bitmap, savedAt);
        }
        byte[] bytes = fetch(url);
        Bitmap bitmap = decode(null, bytes);
        if (bitmap == null && url.startsWith("https://")) {
            bytes = fetch("http://" + url.substring(8));
            bitmap = decode(null, bytes);
        }
        if (bitmap == null) return null;
        savedAt = System.currentTimeMillis();
        save(file, bytes, savedAt, epoch);
        return new Entry(bitmap, savedAt);
    }

    private static byte[] fetch(String url) {
        try { return Http.imageBytes(url, MAX_IMAGE); }
        catch (IOException | RuntimeException ignored) { return null; }
    }

    private static Bitmap decode(File file, byte[] bytes) {
        if (file == null && (bytes == null || bytes.length == 0)) return null;
        try {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            decode(file, bytes, options);
            if (options.outWidth <= 0 || options.outHeight <= 0) return null;
            options.inSampleSize = 1;
            while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > 640) {
                options.inSampleSize *= 2;
            }
            options.inJustDecodeBounds = false;
            return decode(file, bytes, options);
        } catch (RuntimeException ignored) { return null; }
    }

    private static Bitmap decode(File file, byte[] bytes, BitmapFactory.Options options) {
        return file != null ? BitmapFactory.decodeFile(file.getPath(), options)
                : BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
    }

    private static String key(String url) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(url.getBytes("UTF-8"));
            StringBuilder name = new StringBuilder(68);
            for (byte b : digest) {
                name.append(Character.forDigit((b >>> 4) & 15, 16));
                name.append(Character.forDigit(b & 15, 16));
            }
            return name.append(".img").toString();
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    private synchronized void save(File file, byte[] bytes, long time, int epoch) {
        if (generation != epoch || (!dir.isDirectory() && !dir.mkdirs())) return;
        File temp = new File(dir, file.getName() + ".tmp");
        try {
            try (FileOutputStream stream = new FileOutputStream(temp)) { stream.write(bytes); }
            if (temp.setLastModified(time) && temp.renameTo(file)) trim();
        } catch (IOException ignored) {
            // 磁盘不足时，当前页面仍可显示已下载的封面。
        } finally { temp.delete(); }
    }

    synchronized void cleanOnStart() {
        File[] temps = dir.listFiles((parent, name) -> name.endsWith(".tmp"));
        if (temps != null) for (File file : temps) file.delete();
        trim();
    }

    private void trim() {
        File[] files = dir.listFiles((parent, name) -> name.endsWith(".img"));
        if (files == null) return;
        long total = 0;
        for (File file : files) {
            if (!fresh(file.lastModified())) file.delete();
            total += file.length();
        }
        if (total <= CAPACITY) return;
        Arrays.sort(files, (a, b) -> Long.valueOf(a.lastModified()).compareTo(b.lastModified()));
        for (File file : files) {
            if (total <= CAPACITY) break;
            long bytes = file.length();
            if (file.delete()) total -= bytes;
        }
    }

    synchronized void clear() {
        generation++;
        File[] files = dir.listFiles();
        if (files != null) for (File file : files) file.delete();
    }
}
