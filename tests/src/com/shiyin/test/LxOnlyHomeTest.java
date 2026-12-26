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
            final FakeLx lxFixture = new FakeLx(lxId, "测试洛雪");
            final Map<String, Source> fixture = new LinkedHashMap<>();
            fixture.put(lxId, lxFixture);
            main(() -> {
                synchronized (Sources.class) {
                    registry.clear();
                    registry.putAll(fixture);
                }
            });

            // 1) 普通模式：只有洛雪渠道时首页照样有独立综合推荐，且洛雪不参与造榜。
            Prefs.expireHome();
            activity = startHome();
            awaitSections(activity, "经典名著");
            final Activity opened = activity;
            check(onMain(() -> findText(opened.getWindow().getDecorView(),
                    "订阅源暂时没有返回内容") == null),
                    "只装洛雪渠道时首页不再显示「订阅源暂时没有返回内容」");
            check(onMain(() -> findText(opened.getWindow().getDecorView(), "测试洛雪") == null),
                    "洛雪首页板块标题不带渠道名");
            check(onMain(() -> findText(opened.getWindow().getDecorView(), "霸道总裁") == null),
                    "标题命中黑名单的洛雪搜索结果不上首页");
            check(onMain(() -> findText(opened.getWindow().getDecorView(), "三国演义") != null),
                    "只有洛雪内容入口时首页仍展示独立综合推荐");
            check(onMain(() -> !hasHorizontalScroll(opened.getWindow().getDecorView())),
                    "首页综合推荐改为竖版书单，不再横向一排卡片");
            check(lxFixture.searchCalls == 0,
                    "首页综合推荐不向洛雪发搜索请求（洛雪只作内容入口）");
            check(onMain(() -> findText(opened.getWindow().getDecorView(), "有声书") == null),
                    "标题净化删除营销关键词");

            // 1b) 分类页：只有洛雪内容入口时给主题搜索入口，不出现内部渠道名。
            selectMainTab(opened, 1);
            await("分类页出现主题入口", () -> onMain(() ->
                    findText(opened.getWindow().getDecorView(), "热门主题") != null));
            check(onMain(() -> findText(opened.getWindow().getDecorView(), "落雪渠道") == null),
                    "分类页空态不再点名内部渠道");
            check(onMain(() -> findText(opened.getWindow().getDecorView(), "经典名著") != null),
                    "分类页给出主题搜索入口");
            selectMainTab(opened, 0);

            // 2) 有 lrts 时：综合推荐汇聚 lrts 内容，点书卡进搜索（跨源找同一本书）。
            final Map<String, Source> mixed = new LinkedHashMap<>();
            mixed.put(lxId, lxFixture);
            mixed.put("lrts", fakeLrts());
            main(() -> {
                synchronized (Sources.class) {
                    registry.clear();
                    registry.putAll(mixed);
                }
            });
            Prefs.expireHome();
            final Activity first = activity;
            main(() -> first.finish());
            activity = startHome();
            awaitSections(activity, "LRST招牌推荐");
            final Activity mixedOpened = activity;
            check(onMain(() -> findText(mixedOpened.getWindow().getDecorView(), "LX兜底") == null),
                    "首页有 lrts 时不混入洛雪兜底板块");
            check(onMain(() -> findText(mixedOpened.getWindow().getDecorView(), "第二本推荐") != null),
                    "首页多源汇聚订阅源的书目");
            check(lxFixture.searchCalls == 0,
                    "多源综合推荐也不会向洛雪发搜索请求");
            final View targetView = onMainView(activity, "LRST招牌推荐");
            final Instrumentation.ActivityMonitor monitor =
                    addMonitor(com.shiyin.app.ui.SearchActivity.class.getName(), null, false);
            main(() -> {
                View clickable = clickableAncestor(targetView);
                if (clickable != null) clickable.performClick();
            });
            Activity search = monitor.waitForActivityWithTimeout(5000);
            removeMonitor(monitor);
            check(search != null, "点击首页推荐卡片打开搜索页");
            check(search != null && "LRST招牌推荐".equals(
                    search.getIntent().getStringExtra("q")), "搜索页收到的关键词就是点击的书名");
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
            awaitSections(activity, "童话寓言");
            final Activity kidOpened = activity;
            check(KidMode.enabled(), "青少年模式已开启（随后关闭）");
            check(onMain(() -> findText(kidOpened.getWindow().getDecorView(), "安徒生童话") != null),
                    "青少年模式有独立的儿童综合推荐");
            check(onMain(() -> findText(kidOpened.getWindow().getDecorView(), "三国演义") == null),
                    "青少年模式不混入普通内容书单");
            check(lxFixture.searchCalls == 0,
                    "青少年模式首页也不向洛雪发搜索请求");
            Book marked = new Book(lxId, "x", "睡前故事精选");
            marked.kidSafe = true;
            check(KidMode.allowsBook(marked), "洛雪内容入口的儿童关键词书在青少年模式下可打开");
            check(!KidMode.allowsBook(new Book(lxId, "y", "睡前故事精选")),
                    "没带 kidSafe 的洛雪书在青少年模式下仍被拦截");
        } finally {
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
