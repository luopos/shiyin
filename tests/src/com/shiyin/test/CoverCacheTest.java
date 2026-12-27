package com.shiyin.test;

import android.app.Instrumentation;
import android.graphics.Bitmap;
import android.os.Bundle;
import com.shiyin.app.util.ImgView;
import java.io.*;
import java.net.*;
import java.security.MessageDigest;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Run with -e phase seed, reuse, expire in three separate instrumentation processes. */
public class CoverCacheTest extends Instrumentation {
    private String phase;
    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        phase = args.getString("phase", "seed");
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        String url = "http://127.0.0.1:38627/cover.png";
        AtomicInteger hits = new AtomicInteger();
        try (ServerSocket server = new ServerSocket(38627, 8, InetAddress.getByName("127.0.0.1"))) {
            StringBuilder name = new StringBuilder();
            for (byte b : MessageDigest.getInstance("SHA-256").digest(url.getBytes("UTF-8")))
                name.append(String.format("%02x", b));
            File file = new File(getTargetContext().getCacheDir(), "covers-v1/" + name + ".img");
            if ("seed".equals(phase)) file.delete();
            if ("expire".equals(phase) && !file.setLastModified(System.currentTimeMillis() - 604800001L))
                throw new AssertionError("cannot age fixture");
            long before = file.lastModified();
            ByteArrayOutputStream png = new ByteArrayOutputStream();
            Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, png);
            new Thread(() -> {
                while (!server.isClosed()) {
                    try (Socket client = server.accept()) {
                        hits.incrementAndGet();
                        BufferedReader in = new BufferedReader(new InputStreamReader(client.getInputStream()));
                        while (!in.readLine().isEmpty()) {}
                        OutputStream out = client.getOutputStream();
                        out.write(("HTTP/1.1 200 OK\r\nContent-Type: image/png\r\nConnection: close\r\nContent-Length: "
                                + png.size() + "\r\n\r\n").getBytes("US-ASCII"));
                        png.writeTo(out);
                    } catch (IOException stopped) { break; }
                }
            }).start();
            CountDownLatch done = new CountDownLatch(8);
            for (int i = 0; i < 8; i++) ImgView.loadBitmap(url, bitmap -> {
                if (bitmap != null && bitmap.getWidth() == 8) done.countDown();
            });
            boolean reuse = "reuse".equals(phase);
            if (!done.await(10, TimeUnit.SECONDS) || !file.isFile() || hits.get() != (reuse ? 0 : 1)
                    || (reuse && before != file.lastModified())) throw new AssertionError("hits=" + hits);
            if ("expire".equals(phase)) file.delete();
            result.putString("stream", "PASS " + phase + " hits=" + hits);
            finish(-1, result);
        } catch (Throwable e) {
            result.putString("stream", "FAIL " + phase + " " + e);
            finish(0, result);
        }
    }
}
