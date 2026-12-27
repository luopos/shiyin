package com.shiyin.tv.test;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.content.res.Configuration;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import com.shiyin.app.model.Book;
import com.shiyin.app.source.Source;
import com.shiyin.app.source.Sources;
import com.shiyin.app.source.Subscriptions;
import com.shiyin.app.store.Prefs;

import java.lang.reflect.Method;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * TV 版回归测试（instrumentation，无 AndroidX）。
 *
 * <p>用本地 HTTP fixture 当订阅源，走真实链路：订阅 JSON → Sources 注册 →
 * 首页请求 → 真实 D-pad 按键 → 搜索 Intent。
 * 断言点：横屏、首页书卡渲染、焦点移动与确认键、三项导航、书架/我的、订阅增删。
 */
public final class TvRegressionTest extends Instrumentation {

    private static final String TAG = "ShiyinTvRegression";
    private static final String FIXTURE_ID = "tv-fixture";
    private static final String FIXTURE_URL = "https://fixture.invalid/tv-sources.json";

    private final StringBuilder results = new StringBuilder();
    private Bundle launchArguments;

    /* ---------------- 基础工具 ---------------- */

    private void check(boolean pass, String name) {
        if (!pass) throw new AssertionError(name);
        results.append("PASS ").append(name).append('\n');
        Log.i(TAG, "PASS " + name);
    }

    private void note(String line) {
        results.append("NOTE ").append(line).append('\n');
        Log.i(TAG, "NOTE " + line);
    }

    private void main(Runnable action) {
        runOnMainSync(action);
    }

    private void await(String description, Condition condition) {
        long deadline = SystemClock.elapsedRealtime() + 12000;
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition.ok()) return;
            SystemClock.sleep(60);
        }
        throw new AssertionError("等待超时：" + description);
    }

    private interface Condition {
        boolean ok();
    }

    private boolean onMain(Condition condition) {
        final boolean[] value = {false};
        main(new Runnable() {
            @Override
            public void run() {
                value[0] = condition.ok();
            }
        });
        return value[0];
    }

    private <T extends View> T findView(View root, Class<T> type, String text) {
        if (root.getVisibility() != View.VISIBLE) return null;
        if (type.isInstance(root) && (text == null
                || (root instanceof TextView
                && ((TextView) root).getText().toString().contains(text)))) {
            return type.cast(root);
        }
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                T found = findView(group.getChildAt(i), type, text);
                if (found != null) return found;
            }
        }
        return null;
    }

    /** 找到文本所在的可聚焦祖先（书卡最外层才是 focusable）。 */
    private View focusableAncestor(View view) {
        View cur = view;
        while (cur != null) {
            if (cur.isFocusable()) return cur;
            android.view.ViewParent parent = cur.getParent();
            cur = parent instanceof View ? (View) parent : null;
        }
        return null;
    }

    private Activity startMain() {
        Intent intent = new Intent();
        intent.setClassName(getTargetContext(), "com.shiyin.tv.TvMainActivity");
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        return startActivitySync(intent);
    }

    /* ---------------- 本地 fixture ---------------- */

    private ServerSocket server;
    private Thread serverThread;
    private volatile boolean serving;
    private final List<String> requests = Collections.synchronizedList(new ArrayList<String>());

    private void startFixtureServer() throws Exception {
        server = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
        serving = true;
        serverThread = new Thread(new Runnable() {
            @Override
            public void run() {
                while (serving) {
                    Socket socket = null;
                    try {
                        socket = server.accept();
                        BufferedReader reader = new BufferedReader(
                                new InputStreamReader(socket.getInputStream(), "UTF-8"));
                        String request = reader.readLine();
                        requests.add(request == null ? "" : request);
                        String line;
                        while ((line = reader.readLine()) != null && line.length() > 0) {
                            // 吃掉请求头。
                        }
                        String body = responseFor(request == null ? "" : request);
                        byte[] bytes = body.getBytes("UTF-8");
                        String header = "HTTP/1.1 200 OK\r\n"
                                + "Content-Type: application/json; charset=utf-8\r\n"
                                + "Content-Length: " + bytes.length + "\r\n"
                                + "Connection: close\r\n\r\n";
                        OutputStream out = socket.getOutputStream();
                        out.write(header.getBytes("US-ASCII"));
                        out.write(bytes);
                        out.flush();
                    } catch (Exception ignored) {
                        if (!serving) break;
                    } finally {
                        if (socket != null) {
                            try {
                                socket.close();
                            } catch (Exception ignored) {
                            }
                        }
                    }
                }
            }
        }, "tv-fixture-http");
        serverThread.setDaemon(true);
        serverThread.start();
    }

    private String responseFor(String request) {
        if (request.contains("/home")) {
            return "{\"items\":["
                    + "{\"source\":\"lrts\",\"id\":\"b1\",\"title\":\"电视测试书一\",\"author\":\"作者甲\","
                    + "\"cover\":\"\"},"
                    + "{\"id\":\"b2\",\"title\":\"电视测试书二\",\"author\":\"作者乙\","
                    + "\"cover\":\"\"}]}";
        }
        if (request.contains("/cats")) {
            return "{\"items\":[{\"id\":\"c1\",\"name\":\"测试分类\",\"desc\":\"fixture\","
                    + "\"children\":[{\"id\":\"c1a\",\"name\":\"子分类甲\"}]}]}";
        }
        if (request.contains("/list")) {
            return "{\"items\":["
                    + "{\"id\":\"x1\",\"title\":\"分类书目甲\"},"
                    + "{\"id\":\"x2\",\"title\":\"分类书目乙\"}],\"totalPage\":1}";
        }
        return "{}";
    }

    private String fixtureSpec() {
        String base = "http://127.0.0.1:" + server.getLocalPort();
        return "{\"format\":\"shiyin-sources\",\"version\":1,\"sources\":[{"
                + "\"id\":\"" + FIXTURE_ID + "\",\"name\":\"电视测试源\","
                + "\"desc\":\"本地 fixture\","
                + "\"home\":{\"url\":\"" + base + "/home\",\"items\":\"items\","
                + "\"fields\":{\"id\":\"id\",\"title\":\"title\",\"author\":\"author\","
                + "\"cover\":\"cover\"}},"
                + "\"categories\":{\"url\":\"" + base + "/cats\",\"items\":\"items\","
                + "\"fields\":{\"id\":\"id\",\"name\":\"name\",\"desc\":\"desc\","
                + "\"children\":\"children\"},"
                + "\"page\":{\"url\":\"" + base + "/list?cat={cat}&page={page}\","
                + "\"items\":\"items\","
                + "\"fields\":{\"id\":\"id\",\"title\":\"title\"},"
                + "\"totalPage\":\"totalPage\"}}"
                + "}]}";
    }

    private void installFixture() {
        Prefs.putSubscription(FIXTURE_URL, fixtureSpec());
        Subscriptions.reload();
        if (Sources.byId(FIXTURE_ID) == null) throw new AssertionError("fixture 源未注册");
    }

    private void stopFixtureServer() {
        serving = false;
        if (server != null) {
            try {
                server.close();
            } catch (Exception ignored) {
            }
            server = null;
        }
        if (serverThread != null) {
            try {
                serverThread.join(1000);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            serverThread = null;
        }
    }

    /* ---------------- 测试项 ---------------- */

    private void apiInfo() {
        note("Build.VERSION.SDK_INT=" + Build.VERSION.SDK_INT
                + " release=" + Build.VERSION.RELEASE + " model=" + Build.MODEL);
        boolean hasChannel;
        try {
            Class.forName("android.app.NotificationChannel");
            hasChannel = true;
        } catch (Throwable missing) {
            hasChannel = false;
        }
        note("运行环境是否有 android.app.NotificationChannel（仅环境说明，不作断言）：" + hasChannel);
        check(Build.VERSION.SDK_INT >= 16, "target device is API16 or newer");
        check(getTargetContext().getPackageName().equals("com.shiyin.tv"),
                "instrumentation targets com.shiyin.tv");
    }

    private void subscriptionTest() {
        // 只清理本测试自己的 fixture，绝不动用户在 App 里添加的订阅：
        // 早前这里会删光所有订阅，导致真机上的订阅源凭空消失。
        Subscriptions.remove(FIXTURE_URL);
        String spec = fixtureSpec();
        Prefs.putSubscription(FIXTURE_URL, spec);
        Subscriptions.reload();
        Source added = Sources.byId(FIXTURE_ID);
        check(added != null, "adding a subscription registers its source");
        check(Sources.byId(FIXTURE_ID) != null, "fixture source is registered");
        check(Sources.all().size() >= 1, "source registry reflects the added subscription");
        check(Subscriptions.cacheAge(FIXTURE_URL).contains("更新"),
                "subscription cache age is human readable");
        Subscriptions.remove(FIXTURE_URL);
        check(Sources.byId(FIXTURE_ID) == null, "removing a subscription unregisters its source");
    }

    private void homeAndDpadTest() throws Exception {
        installFixture();
        Prefs.expireHome();
        com.shiyin.app.source.Recommendations.setPlatformClientForTests(
                new com.shiyin.app.source.Recommendations.PlatformClient() {
                    @Override
                    public org.json.JSONObject get(String path, int timeoutMs) throws Exception {
                        if (path.startsWith("lrts/")) {
                            return new org.json.JSONObject("{\"sections\":[{\"label\":\"推荐精选\",\"items\":["
                                    + "{\"source\":\"lrts\",\"id\":\"b1\",\"title\":\"鬼吹灯|牛大宝领衔演播|精品多人剧\",\"author\":\"天下霸唱\"},"
                                    + "{\"id\":\"b2\",\"source\":\"lrts\",\"title\":\"第二本推荐|精品多人剧\",\"author\":\"作者乙\"}"
                                    + "]}]}");
                        }
                        return new org.json.JSONObject("{}");
                    }
                });
        Activity main = startMain();
        try {
            check(onMain(new Condition() {
                @Override
                public boolean ok() {
                    return mainActivityOrientation(main) == Configuration.ORIENTATION_LANDSCAPE;
                }
            }), "main activity runs in landscape");
            // 按键注入要求目标窗口真的在前台；模拟器上偶尔会被系统弹窗抢焦点。
            await("主界面获得窗口焦点", new Condition() {
                @Override
                public boolean ok() {
                    return main.hasWindowFocus();
                }
            });

            await("首页渲染动态平台推荐书卡", new Condition() {
                @Override
                public boolean ok() {
                    return onMain(new Condition() {
                        @Override
                        public boolean ok() {
                            return findView(main.getWindow().getDecorView(), TextView.class,
                                    "鬼吹灯") != null;
                        }
                    });
                }
            });
            check(true, "home renders dynamic platform recommendations");
            check(onMain(new Condition() {
                @Override public boolean ok() {
                    View oldRoot = ((ViewGroup) main.findViewById(android.R.id.content)).getChildAt(0);
                    TextView title = findView(oldRoot, TextView.class, "鬼吹灯");
                    main.onConfigurationChanged(new Configuration(main.getResources().getConfiguration()));
                    View newRoot = ((ViewGroup) main.findViewById(android.R.id.content)).getChildAt(0);
                    return title != null && newRoot != oldRoot
                            && findView(newRoot, TextView.class, "鬼吹灯") == title;
                }
            }), "configuration change reattaches the existing home view");
            // 断网/动态失败时的兜底快照也必须带真实封面，且与手机版同源。
            boolean fallbackCover = true;
            for (com.shiyin.app.source.Recommendations.Section sec :
                    com.shiyin.app.source.Recommendations.curatedHome(false)) {
                for (com.shiyin.app.model.Book book : sec.books) {
                    if (book.cover == null || !book.cover.startsWith("https://")) fallbackCover = false;
                }
            }
            check(fallbackCover, "offline fallback snapshot carries real covers on TV");
            check(onMain(new Condition() {
                @Override
                public boolean ok() {
                    return findView(main.getWindow().getDecorView(), TextView.class,
                            "牛大宝领衔") == null;
                }
            }), "TV recommendation titles are cleaned");

            // 焦点放到第一本书卡，再用真实按键向下移动到下一本推荐。
            main(new Runnable() {
                @Override
                public void run() {
                    TextView title = findView(main.getWindow().getDecorView(), TextView.class,
                            "鬼吹灯");
                    View card = focusableAncestor(title);
                    if (card == null) throw new AssertionError("书卡不可聚焦");
                    check(card.requestFocusFromTouch(), "first book card accepts D-pad focus");
                }
            });
            final View[] before = new View[1];
            main(new Runnable() {
                @Override
                public void run() {
                    before[0] = main.getCurrentFocus();
                }
            });
            check(before[0] != null, "home has a focused view before key events");
            sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN);
            waitForIdleSync();
            ActivityMonitor monitor = addMonitor("com.shiyin.tv.TvSearchActivity", null, false);
            sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
            final Activity search = waitForMonitorWithTimeout(monitor, 4000);
            removeMonitor(monitor);
            check(search != null && "第二本推荐".equals(search.getIntent().getStringExtra("keyword")),
                    "DOWN then OK searches the next recommendation by title");
            if (search != null) {
                // 搜索页屏幕键盘按键必须够宽，不能被挤成竖条。
                await("搜索页键盘布局完成", new Condition() {
                    @Override public boolean ok() {
                        return onMain(new Condition() {
                            @Override public boolean ok() {
                                TextView k = findView(search.getWindow().getDecorView(), TextView.class, "Q");
                                return k != null && k.getWidth() >= 60 && k.getHeight() >= 60;
                            }
                        });
                    }
                });
                check(true, "search keyboard keys are wide enough to read");
                screenshot("tv-search.png");
                main(() -> search.finish());
            }
            waitForIdleSync();
            splashTabs(main);
        } finally {
            com.shiyin.app.source.Recommendations.setPlatformClientForTests(null);
            final Activity close = main;
            main(new Runnable() {
                @Override
                public void run() {
                    close.finish();
                }
            });
            waitForIdleSync();
        }
    }

    private int mainActivityOrientation(Activity activity) {
        return activity.getResources().getConfiguration().orientation;
    }

    /** 找到文本完全相等的 TextView（避免「分类」匹配到「返回分类」）。 */
    private TextView findExactText(View root, String text) {
        if (root.getVisibility() != View.VISIBLE) return null;
        if (root instanceof TextView) {
            String value = ((TextView) root).getText().toString();
            if (value.equals(text)) return (TextView) root;
        }
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView found = findExactText(group.getChildAt(i), text);
                if (found != null) return found;
            }
        }
        return null;
    }

    /** 真实按键切 tab：焦点落到左栏导航项，再按 OK。 */
    private void openNav(final Activity main, final String label) {
        main(new Runnable() {
            @Override
            public void run() {
                TextView text = findExactText(main.getWindow().getDecorView(), label);
                if (text == null) throw new AssertionError("找不到导航项：" + label);
                View item = (View) text.getParent();
                check(item.requestFocusFromTouch(), "nav item accepts focus: " + label);
            }
        });
        SystemClock.sleep(200);
        sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
        SystemClock.sleep(900);
    }

    private void splashTabs(Activity main) {
        check(onMain(() -> findExactText(main.getWindow().getDecorView(), "分类") == null),
                "no separate category tab");
        openNav(main, "我的");
        check(onMain(new Condition() {
            @Override
            public boolean ok() {
                return findView(main.getWindow().getDecorView(), TextView.class,
                        "添加订阅") != null;
            }
        }), "mine tab exposes subscription management");
        check(onMain(new Condition() {
            @Override
            public boolean ok() {
                return findView(main.getWindow().getDecorView(), TextView.class,
                        "电视测试源") != null;
            }
        }), "mine tab lists the installed source");
        screenshot("tv-mine.png");

        openNav(main, "书架");
        check(onMain(new Condition() {
            @Override
            public boolean ok() {
                return findView(main.getWindow().getDecorView(), TextView.class,
                        "我的书架") != null;
            }
        }), "shelf tab renders its own page");
        screenshot("tv-shelf.png");

        // 回归：书架移除后返回 TV 主页面应立即消失（onResume 重建书架页）。
        final Book keep = new Book();
        keep.id = "shelf_keep_tv";
        keep.source = FIXTURE_ID;
        keep.title = "书架保留书TV";
        final Book drop = new Book();
        drop.id = "shelf_drop_tv";
        drop.source = FIXTURE_ID;
        drop.title = "书架移除书TV";
        main(new Runnable() {
            @Override
            public void run() {
                Prefs.toggleShelf(drop);
                Prefs.toggleShelf(keep);
            }
        });
        check(onMain(new Condition() {
            @Override
            public boolean ok() {
                try {
                    Method m = main.getClass().getDeclaredMethod("onResume");
                    m.setAccessible(true);
                    m.invoke(main);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
                return findView(main.getWindow().getDecorView(), TextView.class, "书架移除书TV") != null
                        && findView(main.getWindow().getDecorView(), TextView.class, "书架保留书TV") != null;
            }
        }), "TV shelf renders newly saved books");
        main(new Runnable() {
            @Override
            public void run() {
                Prefs.toggleShelf(drop);
            }
        });
        check(onMain(new Condition() {
            @Override
            public boolean ok() {
                try {
                    Method m = main.getClass().getDeclaredMethod("onResume");
                    m.setAccessible(true);
                    m.invoke(main);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
                return findView(main.getWindow().getDecorView(), TextView.class, "书架移除书TV") == null
                        && findView(main.getWindow().getDecorView(), TextView.class, "书架保留书TV") != null;
            }
        }), "TV removed book disappears immediately on resume");
        main(new Runnable() {
            @Override
            public void run() {
                Prefs.toggleShelf(keep);
            }
        });
    }

    private void screenshot(String name) {
        try {
            waitForIdleSync();
            SystemClock.sleep(400);
            android.graphics.Bitmap image = getUiAutomation().takeScreenshot();
            if (image == null) return;
            java.io.File dir = getTargetContext().getExternalFilesDir(null);
            java.io.File file = new java.io.File(dir, name);
            java.io.FileOutputStream out = new java.io.FileOutputStream(file);
            try {
                image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
            } finally {
                out.close();
                image.recycle();
            }
            note("screenshot " + file.getAbsolutePath());
        } catch (Throwable failure) {
            note("screenshot failed: " + failure);
        }
    }

    /* ---------------- 入口 ---------------- */

    @Override
    public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        launchArguments = arguments;
        start();
    }

    @Override
    public void onStart() {
        Bundle outcome = new Bundle();
        Activity main = null;
        try {
            Prefs.init(getTargetContext());
            startFixtureServer();
            apiInfo();
            subscriptionTest();
            homeAndDpadTest();
            outcome.putString("stream", results.toString());
            finish(0, outcome);
        } catch (Throwable failure) {
            outcome.putString("stream", results.toString() + "FAIL " + failure);
            finish(-1, outcome);
        } finally {
            stopFixtureServer();
            // 回归注入的是无封面假书目，绝不能留在真实首页缓存里覆盖平台真实封面。
            Prefs.expireHome();
            getTargetContext().getSharedPreferences("shiyin_home", 0).edit().clear().apply();
            try {
                Subscriptions.remove(FIXTURE_URL);
            } catch (Throwable ignored) {
            }
        }
    }
}
