package com.shiyin.test;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.shiyin.app.kid.KidMode;
import com.shiyin.app.model.Book;
import com.shiyin.app.model.Chapter;
import com.shiyin.app.source.Source;
import com.shiyin.app.source.SourceHealth;
import com.shiyin.app.source.Sources;
import com.shiyin.app.store.Prefs;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/**
 * 洛雪只负责内容搜索；普通与青少年首页均独立于已安装音源存在，洛雪不参与造榜。
 *
 * <p>fake 渠道 id 刻意带 {@code _test} 后缀，避免在真实渠道上留下首页缓存。
 */
public final class LxOnlyHomeTest extends Instrumentation {

    private final StringBuilder results = new StringBuilder();

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        // 必须 start()：让 onStart 跑在独立 instrumentation 线程，
        // 否则 runOnMainSync 在主线程里自等死锁（第一次跑就是卡成 ANR）。
        start();
    }

    private void check(boolean pass, String name) {
        if (!pass) throw new AssertionError(name);
        results.append("PASS ").append(name).append('\n');
        android.util.Log.i("ShiyinRegression", "PASS " + name);
    }

    private void main(Runnable action) {
        runOnMainSync(action);
    }

    private void await(String description, BooleanSupplier ready) {
        long deadline = SystemClock.elapsedRealtime() + 15000;
        while (SystemClock.elapsedRealtime() < deadline) {
            if (ready.getAsBoolean()) return;
            SystemClock.sleep(50);
        }
        throw new AssertionError("等待超时：" + description);
    }

    private boolean onMain(BooleanSupplier condition) {
        final boolean[] result = {false};
        main(() -> result[0] = condition.getAsBoolean());
        return result[0];
    }

    private static <T> T field(Object target, String name) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        @SuppressWarnings("unchecked") T v = (T) f.get(target);
        return v;
    }

    private static View findText(View root, String text) {
        if (root.getVisibility() != View.VISIBLE) return null;
        if (root instanceof TextView && ((TextView) root).getText().toString().contains(text)) {
            return root;
        }
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findText(group.getChildAt(i), text);
                if (found != null) return found;
            }
        }
        return null;
    }

    /** 模拟一个洛雪渠道：没有分类，只有搜索；计数器用来验证首页造榜没有调用它。 */
    private static final class FakeLx extends Source {
        final String id;
        final String name;
        int searchCalls = 0;

        FakeLx(String id, String name) {
            this.id = id;
            this.name = name;
        }

        @Override public String id() { return id; }
        @Override public String name() { return name; }
        @Override public boolean hasCats() { return false; }
        @Override public List<Book> search(String keyword, int page) {
            searchCalls++;
            List<Book> out = new ArrayList<>();
            out.add(new Book(id, id + "-" + keyword + "-" + page, keyword + "精选 · 免费畅听 · 精品有声书"));
            out.add(new Book(id, id + "-adult", "霸道总裁的秘密"));
            return out;
        }
        @Override public String audio(Chapter chapter) {
            return "http://127.0.0.1/fake.mp3";
        }
    }

    /** 模拟懒人听书 lrts：有首页分类第一页推荐，点开应走搜索而不是详情。 */
    private static Source fakeLrts() {
        return new Source() {
            @Override public String id() { return "lrts"; }
            @Override public String name() { return "懒人听书测试"; }
            @Override public boolean hasCats() { return true; }
            @Override public List<com.shiyin.app.model.Cat> cats() {
                List<com.shiyin.app.model.Cat> out = new ArrayList<>();
                out.add(new com.shiyin.app.model.Cat("lrts", "c1", "榜单"));
                return out;
            }
            @Override public Page page(com.shiyin.app.model.Cat cat, int pn) {
                Page page = new Page();
                page.books.add(new Book("lrts", "lr-1", "LRST招牌推荐"));
                page.books.add(new Book("lrts", "lr-2", "第二本推荐"));
                return page;
            }
            @Override public String audio(Chapter chapter) {
                return "http://127.0.0.1/fake.mp3";
            }
        };
    }

    private static View clickableAncestor(View v) {
        View cur = v;
        while (cur != null) {
            if (cur.isClickable()) return cur;
            android.view.ViewParent p = cur.getParent();
            cur = p instanceof View ? (View) p : null;
        }
        return null;
    }

    private Activity startHome() {
        return startActivitySync(new Intent(getTargetContext(), com.shiyin.app.MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
    }

    private void awaitSections(Activity activity, String... headings) {
        await("首页出现综合推荐板块", () -> onMain(() -> {
            try {
                Boolean loading = field(activity, "homeLoading");
                if (loading != null && loading) return false;
                LinearLayout body = field(activity, "homeBody");
                if (body == null) return false;
                for (String heading : headings) {
                    if (findText(body, heading) == null) return false;
                }
                return true;
            } catch (Exception e) {
                return false;
            }
        }));
    }

    private void runScenario() throws Exception {
        Context ctx = getTargetContext();
        KidMode.init(ctx);
        Prefs.init(ctx);
        SourceHealth.init(ctx);
        ctx.getSharedPreferences("shiyin_kid", 0).edit().clear().commit();
        Prefs.expireHome();
        final java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        final java.util.concurrent.atomic.AtomicBoolean unexpected = new java.util.concurrent.atomic.AtomicBoolean();
        com.shiyin.app.source.Recommendations.setPlatformClientForTests((path, timeout) -> {
            calls.incrementAndGet();
            if (!KidMode.enabled()) {
                if (path.equals("lrts/home")) return new org.json.JSONObject(
                        "{\"sections\":[{\"label\":\"平台分类\",\"items\":[{\"id\":\"1\",\"source\":\"lrts\",\"title\":\"大唐明月|原著\"}]}]}");
                if (path.equals("tingyou/home")) return new org.json.JSONObject(
                        "{\"items\":[{\"id\":\"2\",\"source\":\"tingyou\",\"title\":\"鬼吹灯|牛大宝领衔演播|精品多人剧\","
                        + "\"cover\":\"https://fixture.invalid/cover.jpg\"},{\"id\":\"3\",\"source\":\"tingyou\",\"title\":\"第二本推荐\"}]}");
            } else {
                if (path.equals("tingyou/category?cat=cat%3Atype%3D20&page=1")) return new org.json.JSONObject(
                        "{\"items\":[{\"source\":\"tingyou\",\"id\":\"1\",\"title\":\"安徒生童话|儿童文学精选\"},"
                        + "{\"source\":\"tingyou\",\"id\":\"2\",\"title\":\"安全儿童故事\"},"
                        + "{\"source\":\"other\",\"id\":\"3\",\"title\":\"正规儿童童话故事\"},"
                        + "{\"source\":\"tingyou\",\"id\":\"4\",\"title\":\"成人恐怖故事\"},"
                        + "{\"source\":\"tingyou\",\"id\":\"5\",\"title\":\"误标内容|成人\"}]}");
                if (path.equals("lrts/category?cat=63&page=1")) return new org.json.JSONObject(
                        "{\"items\":[{\"source\":\"lrts\",\"id\":\"6\",\"title\":\"小熊历险记\"}]}");
                if (path.matches("lrts/category[?]cat=(3027|9031|9245|59|64|65|9029)&page=1"))
                    return new org.json.JSONObject("{}");
            }
            unexpected.set(true);
            throw new java.io.IOException("意外请求 " + path);
        });

        Field mapField = Sources.class.getDeclaredField("MAP");
        mapField.setAccessible(true);
        final Map<String, Source> registry;
        final Map<String, Source> original;
        synchronized (Sources.class) {
            @SuppressWarnings("unchecked")
            Map<String, Source> m = (Map<String, Source>) mapField.get(null);
            registry = m;
            original = new LinkedHashMap<>(registry);
        }

        final String lxId = "lx_kw_onlyhome_test";
        SourceHealth.restore(lxId);
        Activity activity = null;
        boolean kidTurnedOn = false;
        try {
            synchronized (Sources.class) { registry.clear(); }
            activity = startHome();
            awaitSections(activity, "鬼吹灯", "大唐明月");
            check(calls.get() == 2, "无订阅时并发加载两家平台");
            boolean cover = false;
            for (com.shiyin.app.source.Recommendations.Section section : com.shiyin.app.source.Recommendations.cachedHome())
                for (Book book : section.books) if ("鬼吹灯".equals(book.title))
                    cover = "https://fixture.invalid/cover.jpg".equals(book.cover);
            check(cover, "真实平台标识和封面通过缓存往返");
            final Activity empty = activity;
            main(() -> empty.finish());
            final FakeLx lxFixture = new FakeLx(lxId, "测试洛雪");
            final Map<String, Source> fixture = new LinkedHashMap<>();
            fixture.put(lxId, lxFixture);
            main(() -> {
                synchronized (Sources.class) {
                    registry.clear();
                    registry.putAll(fixture);
                }
            });

            // 1) 普通模式动态取平台推荐；洛雪只参与点击后的搜索，不参与造榜。
            activity = startHome();
            awaitSections(activity, "推荐精选");
            final Activity opened = activity;
            check(onMain(() -> findText(opened.getWindow().getDecorView(), "鬼吹灯") != null),
                    "首页展示动态平台推荐书目");
            check(onMain(() -> findText(opened.getWindow().getDecorView(), "牛大宝领衔") == null),
                    "标题清理删除演播和营销副标题");
            check(lxFixture.searchCalls == 0,
                    "首页动态推荐不向洛雪发搜索请求");
            check(onMain(() -> !hasHorizontalScroll(opened.getWindow().getDecorView())),
                    "首页动态推荐为竖版书单");

            // 2) 不论洛雪或播放源集合如何变化，固定平台推荐保持不变。
            final Map<String, Source> mixed = new LinkedHashMap<>();
            mixed.put(lxId, lxFixture);
            mixed.put("lrts", fakeLrts());
            main(() -> { synchronized (Sources.class) { registry.clear(); registry.putAll(mixed); } });
            final Activity first = activity;
            main(() -> first.finish());
            activity = startHome();
            awaitSections(activity, "推荐精选");
            final Activity dynamicHome = activity;
            check(onMain(() -> findText(dynamicHome.getWindow().getDecorView(), "鬼吹灯") != null),
                    "更换播放源不改变平台动态推荐内容");
            check(calls.get() == 2, "更换订阅不重复请求推荐");
            final View targetView = onMainView(activity, "鬼吹灯");
            final Instrumentation.ActivityMonitor monitor =
                    addMonitor(com.shiyin.app.ui.SearchActivity.class.getName(), null, false);
            main(() -> {
                View clickable = clickableAncestor(targetView);
                if (clickable != null) clickable.performClick();
            });
            Activity search = monitor.waitForActivityWithTimeout(5000);
            removeMonitor(monitor);
            check(search != null, "点击首页推荐卡片打开搜索页");
            check(search != null && "鬼吹灯".equals(
                    search.getIntent().getStringExtra("q")), "搜索页使用净化后的动态标题");
            if (search != null) {
                final Activity toClose = search;
                main(() -> toClose.finish());
            }

            // 3) 青少年模式：独立的儿童综合推荐，只用儿童书单，不向洛雪借内容。
            final Activity second = activity;
            main(() -> second.finish());
            KidMode.setPassword("1234");
            KidMode.enableWith("1234");
            kidTurnedOn = true;
            Prefs.expireHome();
            activity = startHome();
            awaitSections(activity, "童话寓言", "小熊历险记");
            check(!unexpected.get() && calls.get() == 11, "儿童模式只取两家平台的白名单分类");
            final Activity kidOpened = activity;
            check(onMain(() -> findText(kidOpened.getWindow().getDecorView(), "误标内容") == null),
                    "先检查原始标题再去掉营销后缀");
            check(KidMode.enabled(), "青少年模式已开启（随后关闭）");
            check(onMain(() -> findText(kidOpened.getWindow().getDecorView(), "安徒生童话") != null),
                    "青少年模式有独立的儿童综合推荐");
            check(onMain(() -> findText(kidOpened.getWindow().getDecorView(), "安全儿童故事") != null),
                    "青少年模式展示动态儿童平台推荐");
            check(onMain(() -> findText(kidOpened.getWindow().getDecorView(), "正规儿童童话故事") == null),
                    "青少年模式动态推荐过滤非白名单平台");
            check(onMain(() -> findText(kidOpened.getWindow().getDecorView(), "成人恐怖故事") == null),
                    "青少年模式动态推荐过滤不安全标题");
            check(onMain(() -> findText(kidOpened.getWindow().getDecorView(), "三国演义") == null),
                    "青少年模式不混入普通内容书单");
            check(lxFixture.searchCalls == 0,
                    "青少年模式首页也不向洛雪发搜索请求");
            Book marked = new Book(lxId, "x", "睡前故事精选");
            marked.kidSafe = true;
            check(KidMode.allowsBook(marked), "洛雪内容入口的儿童关键词书在青少年模式下可打开");
            check(!KidMode.allowsBook(new Book(lxId, "y", "睡前故事精选")),
                    "没带 kidSafe 的洛雪书在青少年模式下仍被拦截");

            // 青少年模式移除搜索限制：搜索池包含非白名单源，结果不再按青少年白名单过滤。
            final Activity searchAct = startActivitySync(new Intent(getTargetContext(),
                    com.shiyin.app.ui.SearchActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            try {
                @SuppressWarnings("unchecked")
                List<Source> pool = field(searchAct, "pool");
                boolean hasLx = false, hasLrts = false;
                for (Source src : pool) {
                    if (lxId.equals(src.id())) hasLx = true;
                    if ("lrts".equals(src.id())) hasLrts = true;
                }
                check(hasLx && hasLrts, "青少年模式搜索池包含全部可搜索源，不再按白名单裁剪");
                java.lang.reflect.Method viewOf = searchAct.getClass()
                        .getDeclaredMethod("viewOf", List.class);
                viewOf.setAccessible(true);
                List<Book> searchSample = new ArrayList<>();
                searchSample.add(new Book("kuwo", "k1", "都市言情：总裁的替身"));
                searchSample.add(new Book("lrts", "k2", "安徒生童话"));
                @SuppressWarnings("unchecked")
                List<Book> kept = (List<Book>) viewOf.invoke(searchAct, searchSample);
                check(kept.size() == 2, "青少年模式搜索结果不再过滤非白名单源和标题");
            } finally {
                main(() -> searchAct.finish());
            }
        } finally {
            com.shiyin.app.source.Recommendations.setPlatformClientForTests(null);
            // 清理回归注入的无封面假书目，避免污染真实首页缓存。
            getTargetContext().getSharedPreferences("shiyin_home", 0).edit().clear().apply();
            if (activity != null) {
                final Activity last = activity;
                main(() -> last.finish());
            }
            if (kidTurnedOn) KidMode.disableWith("1234");
            ctx.getSharedPreferences("shiyin_kid", 0).edit().clear().commit();
            Prefs.expireHome();
            main(() -> {
                synchronized (Sources.class) {
                    registry.clear();
                    registry.putAll(original);
                }
            });
        }
    }

    private void selectMainTab(Activity activity, int tab) {
        main(() -> {
            try {
                Field field = com.shiyin.app.MainActivity.class.getDeclaredField("tabs");
                field.setAccessible(true);
                TextView[] tabs = (TextView[]) field.get(activity);
                ((View) tabs[tab].getParent()).performClick();
            } catch (Exception e) { throw new AssertionError(e); }
        });
    }

    private static boolean hasHorizontalScroll(View root) {
        if (root == null || root.getVisibility() != View.VISIBLE) return false;
        if (root instanceof android.widget.HorizontalScrollView) return true;
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (hasHorizontalScroll(group.getChildAt(i))) return true;
            }
        }
        return false;
    }

    private View onMainView(final Activity activity, final String text) {
        final View[] out = new View[1];
        main(() -> out[0] = findText(activity.getWindow().getDecorView(), text));
        return out[0];
    }

    @Override public void onStart() {
        Bundle out = new Bundle();
        try {
            runScenario();
            out.putString("stream", results.toString());
            finish(-1, out);
        } catch (Throwable failure) {
            out.putString("stream", results.toString() + "FAIL " + failure);
            finish(0, out);
        }
    }
}
