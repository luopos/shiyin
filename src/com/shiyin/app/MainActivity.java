package com.shiyin.app;

import static com.shiyin.app.source.Recommendations.*;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.shiyin.app.kid.KidMode;
import com.shiyin.app.lx.LxPluginManager;
import com.shiyin.app.model.Book;
import com.shiyin.app.net.AppUpdate;
import com.shiyin.app.net.UpdateInstaller;
import com.shiyin.app.play.Downloader;
import com.shiyin.app.play.Player;
import com.shiyin.app.source.Source;
import com.shiyin.app.source.SourceHealth;
import com.shiyin.app.source.Sources;
import com.shiyin.app.source.Subscriptions;
import com.shiyin.app.store.Prefs;
import com.shiyin.app.ui.DetailActivity;
import com.shiyin.app.ui.PlayerActivity;
import com.shiyin.app.ui.Widgets;
import com.shiyin.app.util.Bg;
import com.shiyin.app.util.ImgView;
import com.shiyin.app.util.Ui;

import java.util.ArrayList;
import java.util.List;

/** 主界面：首页 / 书架 / 我的 三个 tab + 底部迷你播放条。 */
public class MainActivity extends Activity implements Player.Listener, KidMode.Listener {

    private FrameLayout content;
    private LinearLayout mini;
    private ImgView miniCover;
    private TextView miniTitle;
    private TextView miniSub;
    private ImageView miniBtn;
    private final TextView[] tabs = new TextView[3];

    private int tab = 0;
    private volatile int updateRequestGeneration;
    private volatile boolean checkingUpdate;
    private LinearLayout homePage;
    private LinearLayout homeBody;
    private ScrollView homeScroll;
    private String homeVersion = "";
    private boolean homeLoading;

    /** 首页顶部的青少年模式提示条，开关状态变化时重建。 */
    private LinearLayout kidBanner;
    /** 顶部搜索入口；青少年模式下同样显示，靠搜索结果过滤保证安全。 */
    private LinearLayout searchBox;
    /** 顶部副标题（问候语），青少年模式开关变化时换文案。 */
    private TextView greetView;
    /** 常驻的紧凑导航条：首页滚过大标题后出现，其它 tab 一直显示。 */
    private LinearLayout compactBar;
    private TextView compactTitle;
    private static final java.util.concurrent.ExecutorService HOME_POOL =
            java.util.concurrent.Executors.newFixedThreadPool(4);

    /** 上次渲染时的青少年模式状态，用来判断是否需要整体重建首页。 */
    private boolean renderedKidMode;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        renderedKidMode = KidMode.enabled();
        setContentView(buildRoot());
        Player.get().addListener(this);
        KidMode.addListener(this);
        selectTab(0);

        // 外部唤起直接搜：am start -n com.shiyin.app/.MainActivity --es q "三国"
        String q = getIntent() == null ? null : getIntent().getStringExtra("q");
        if (q != null && q.length() > 0) {
            Intent i = new Intent(this, com.shiyin.app.ui.SearchActivity.class);
            i.putExtra("q", q);
            String src = getIntent().getStringExtra("src");
            if (src != null) i.putExtra("src", src);
            startActivity(i);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshMini();
        // 详情页可能刚加入/移出书架；主 Activity 仍在栈中，返回时需重读持久化书架并重建页。
        if (tab == 1) showShelf();
    }

    @Override
    protected void onPause() {
        super.onPause();
        Player.get().saveProgress();
    }

    @Override
    protected void onDestroy() {
        Player.get().removeListener(this);
        KidMode.removeListener(this);
        super.onDestroy();
    }

    /* ---------------- 青少年模式 ---------------- */

    /**
     * 开关状态一变就把整个内容视图重建：首页缓存 key、分类白名单、书架过滤、
     * 搜索入口全部依赖这个状态，就地打补丁容易漏一条。
     */
    @Override
    public void onKidModeChanged(boolean enabled) {
        if (isFinishing() || isDestroyed()) return;
        renderedKidMode = enabled;
        homePage = null;
        homeBody = null;
        homeScroll = null;
        homeVersion = "";
        homeLoading = false;
        applyKidChrome();
        selectTab(tab);
    }

    /**
     * 顶部提示条的显隐，不重建页面就能生效。
     *
     * <p>搜索入口在青少年模式下照样显示：搜索是找内容的主要方式，
     * 关掉会让模式难用；安全性由搜索结果逐本过滤保证。
     */
    private void applyKidChrome() {
        if (kidBanner != null) {
            kidBanner.setVisibility(KidMode.enabled() ? View.VISIBLE : View.GONE);
        }
        if (greetView != null) {
            greetView.setText(greetingText());
        }
    }

    /* ---------------- 骨架 ---------------- */

    private View buildRoot() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);
        root.setFitsSystemWindows(true);

        root.addView(buildCompactBar());

        content = new FrameLayout(this);
        content.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(content);

        root.addView(buildMini());
        root.addView(buildTabs());
        return root;
    }

    /**
     * 青少年模式提示条。不可关闭、不可点击取消 —— 只有关掉模式才消失。
     * 常驻在布局里靠 visibility 切换，避免开关时重建整棵视图。
     */
    private View buildKidBanner() {
        kidBanner = new LinearLayout(this);
        kidBanner.setOrientation(LinearLayout.HORIZONTAL);
        kidBanner.setGravity(Gravity.CENTER_VERTICAL);
        kidBanner.setPadding(Ui.dp(this, 14), Ui.dp(this, 10), Ui.dp(this, 14), Ui.dp(this, 10));
        kidBanner.setBackground(Ui.round(Ui.KID_BG, 16, this));
        kidBanner.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        kidBanner.setVisibility(View.VISIBLE);

        ImageView mark = Ui.icon(this, R.drawable.ic_kid_shield, 18, Ui.TEAL);
        kidBanner.addView(mark);

        TextView text = Ui.bold(this, "青少年模式 · 仅显示儿童内容", 13.5f, Ui.TEAL);
        text.setMaxLines(1);
        text.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.leftMargin = Ui.dp(this, 6);
        text.setLayoutParams(tlp);
        kidBanner.addView(text);
        return kidBanner;
    }

    /** 按时间段给一句问候，首页大标题下的副标题。 */
    private String greetingText() {
        if (KidMode.enabled()) return "小朋友，今天想听什么故事？";
        int h = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY);
        if (h < 6) return "夜深了，听个故事入睡吧";
        if (h < 12) return "早上好，今天想听点什么？";
        if (h < 18) return "下午好，来听个故事吧";
        return "晚上好，今天想听什么故事？";
    }

    /**
     * 常驻的紧凑导航条（iOS 的 inline title）：52dp 高，左边标题右边搜索按钮。
     * 首页在顶部时隐藏（留白由大标题占据），滚过大标题后出现；其它 tab 一直显示。
     */
    private View buildCompactBar() {
        compactBar = new LinearLayout(this);
        compactBar.setOrientation(LinearLayout.HORIZONTAL);
        compactBar.setGravity(Gravity.CENTER_VERTICAL);
        compactBar.setBackgroundColor(Ui.BG);
        compactBar.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 52)));
        compactBar.setPadding(Ui.dp(this, 20), 0, Ui.dp(this, 8), 0);

        compactTitle = Ui.bold(this, "拾音", 17f, Ui.TEXT);
        compactTitle.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
        compactBar.addView(compactTitle);

        View gap = new View(this);
        gap.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        compactBar.addView(gap);

        ImageView icon = Ui.icon(this, R.drawable.ic_search, 22, Ui.AMBER);
        icon.setContentDescription("搜索");
        icon.setBackground(Ui.round(Ui.BG2, 22, this));
        icon.setPadding(Ui.dp(this, 11), Ui.dp(this, 11), Ui.dp(this, 11), Ui.dp(this, 11));
        icon.setLayoutParams(new LinearLayout.LayoutParams(
                Ui.dp(this, 44), Ui.dp(this, 44)));
        icon.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, com.shiyin.app.ui.SearchActivity.class));
            }
        });
        compactBar.addView(icon);
        compactBar.setVisibility(View.INVISIBLE);
        return compactBar;
    }

    /**
     * 首页大标题区（随页面滚动）：大标题 + 一句问候 + 44dp 高的搜索胶囊。
     * 搜索入口青少年模式下照常显示，安全靠结果过滤。
     */
    private View buildHomeHeader() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(Ui.dp(this, 20), Ui.dp(this, 2), Ui.dp(this, 20), Ui.dp(this, 2));

        TextView brand = Ui.bold(this, "拾音", 32f, Ui.TEXT);
        brand.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
        col.addView(brand);

        greetView = Ui.text(this, greetingText(), 14.5f, Ui.DIM);
        greetView.setPadding(0, Ui.dp(this, 2), 0, Ui.dp(this, 14));
        col.addView(greetView);

        // 搜索胶囊：46dp 高，圆角 23，白底细描边。
        searchBox = new LinearLayout(this);
        searchBox.setOrientation(LinearLayout.HORIZONTAL);
        searchBox.setGravity(Gravity.CENTER_VERTICAL);
        searchBox.setBackground(Ui.roundStroke(Ui.BG2, Ui.STROKE, 23, 1, this));
        searchBox.setContentDescription("搜索书名、作者、分类");
        searchBox.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 46)));
        searchBox.setPadding(Ui.dp(this, 16), 0, Ui.dp(this, 16), 0);
        searchBox.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, com.shiyin.app.ui.SearchActivity.class));
            }
        });
        ImageView searchIcon = Ui.icon(this, R.drawable.ic_search, 19, Ui.DIM2);
        searchBox.addView(searchIcon);

        TextView hint = Ui.text(this, "搜索书名、作者、分类", 15f, Ui.DIM2);
        hint.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.leftMargin = Ui.dp(this, 9);
        hint.setLayoutParams(hlp);
        searchBox.addView(hint);
        col.addView(searchBox);

        // 青少年模式提示条跟着大标题走：在顶部时看得见，滚下去后紧凑条里有盾牌图标标识。
        if (KidMode.enabled()) {
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.topMargin = Ui.dp(this, 12);
            View banner = buildKidBanner();
            banner.setLayoutParams(blp);
            col.addView(banner);
        }
        return col;
    }

    /** 首页滚动后显示紧凑导航条，回到顶部再隐藏（占位不变，不跳动）。 */
    private void updateCompactBar() {
        if (compactBar == null) return;
        if (tab != 0) {
            compactBar.setVisibility(View.VISIBLE);
            return;
        }
        boolean scrolled = homeScroll != null && homeScroll.getScrollY() > Ui.dp(this, 84);
        compactBar.setVisibility(scrolled ? View.VISIBLE : View.INVISIBLE);
    }

    private View buildMini() {
        mini = new LinearLayout(this);
        mini.setOrientation(LinearLayout.HORIZONTAL);
        mini.setGravity(Gravity.CENTER_VERTICAL);
        mini.setPadding(Ui.dp(this, 10), Ui.dp(this, 8),
                Ui.dp(this, 12), Ui.dp(this, 8));
        mini.setBackground(Ui.roundStroke(Ui.BG2, Ui.STROKE, 18, 1, this));
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mlp.setMargins(Ui.dp(this, 10), Ui.dp(this, 6), Ui.dp(this, 10), Ui.dp(this, 6));
        mini.setLayoutParams(mlp);
        mini.setVisibility(View.GONE);
        mini.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, PlayerActivity.class));
            }
        });

        miniCover = new ImgView(this);
        miniCover.radius(12);
        miniCover.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(this, 46), Ui.dp(this, 46)));
        mini.addView(miniCover);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.leftMargin = Ui.dp(this, 12);
        col.setLayoutParams(clp);

        miniTitle = Ui.bold(this, "", 14.5f, Ui.TEXT);
        miniTitle.setMaxLines(1);
        miniTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        col.addView(miniTitle);

        miniSub = Ui.text(this, "", 12f, Ui.DIM);
        miniSub.setMaxLines(1);
        miniSub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        col.addView(miniSub);
        mini.addView(col);

        miniBtn = Ui.icon(this, R.drawable.ic_mini_play, 22, Ui.AMBER);
        miniBtn.setContentDescription("播放");
        miniBtn.setPadding(Ui.dp(this, 10), 0, Ui.dp(this, 10), 0);
        miniBtn.setLayoutParams(new LinearLayout.LayoutParams(
                Ui.dp(this, 44), Ui.dp(this, 44)));
        miniBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Player.get().toggle(MainActivity.this);
            }
        });
        mini.addView(miniBtn);

        ImageView next = Ui.icon(this, R.drawable.ic_mini_next, 22, Ui.DIM);
        next.setContentDescription("下一集");
        next.setPadding(Ui.dp(this, 11), 0, Ui.dp(this, 11), 0);
        next.setLayoutParams(new LinearLayout.LayoutParams(
                Ui.dp(this, 44), Ui.dp(this, 44)));
        next.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Player.get().next(MainActivity.this);
            }
        });
        mini.addView(next);
        return mini;
    }

    private View buildTabs() {
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.addView(Ui.hline(this, Ui.STROKE));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackgroundColor(Ui.BG2);
        bar.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 8));

        String[] names = {"首页", "书架", "我的"};
        // 矢量图标：不依赖系统 emoji 字体，老机型 / 精简 ROM 上不会缺字变成豆腐块。
        int[] icons = {R.drawable.ic_tab_home, R.drawable.ic_tab_shelf, R.drawable.ic_tab_profile};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setMinimumHeight(Ui.dp(this, 48));
            item.setLayoutParams(new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            item.setContentDescription(names[i]);
            item.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    selectTab(idx);
                }
            });

            ImageView ic = Ui.icon(this, icons[i], 24, Ui.DIM);
            ic.setAlpha(0.55f);
            item.addView(ic);

            TextView t = Ui.text(this, names[i], 11.5f, Ui.DIM);
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, Ui.dp(this, 1), 0, 0);
            item.addView(t);

            tabs[i] = t;
            item.setTag(ic);
            bar.addView(item);
        }
        outer.addView(bar);
        return outer;
    }

    private void selectTab(int i) {
        tab = i;
        for (int k = 0; k < tabs.length; k++) {
            boolean on = k == i;
            tabs[k].setTextColor(on ? Ui.AMBER : Ui.DIM);
            tabs[k].setTypeface(on ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            View parent = (View) tabs[k].getParent();
            View ic = (View) parent.getTag();
            if (ic instanceof ImageView) {
                ((ImageView) ic).setColorFilter(on ? Ui.AMBER : Ui.DIM);
                ic.setAlpha(on ? 1f : 0.55f);
            }
        }
        if (compactTitle != null) {
            compactTitle.setText(new String[]{"拾音", "书架", "我的"}[i]);
        }
        if (i == 0) showHome();
        else if (i == 1) showShelf();
        else showMine();
        updateCompactBar();
    }

    private void setPage(View v) {
        content.removeAllViews();
        content.addView(v, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    /**
     * 唯一的「打开一本书」入口。青少年模式下拦住不在白名单的书 ——
     * 书架、历史、最近收听这些旁路都从这里过，堵一处就够。
     */
    private void openBook(Book b) {
        if (!KidMode.allowsBook(b)) {
            Ui.toast(this, "青少年模式下不显示这本书");
            return;
        }
        startActivity(DetailActivity.intent(this, b));
    }

    /* ---------------- 首页 ---------------- */

    private void showHome() {
        final boolean kid = KidMode.enabled();
        final String version = homeVersion();
        if (homePage == null || !version.equals(homeVersion)) {
            homeVersion = version;
            homePage = Widgets.vbox(this);
            homeScroll = new ScrollView(this);
            homeScroll.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            homeBody = Widgets.vbox(this);
            homeScroll.addView(homeBody);
            homeScroll.setOnScrollChangeListener(new View.OnScrollChangeListener() {
                @Override public void onScrollChange(View v, int x, int y, int ox, int oy) {
                    updateCompactBar();
                }
            });
            homePage.addView(homeScroll);
            renderHome(homeBody, cachedHome());
        }
        if (homePage.getParent() != content) setPage(homePage);
        if (homeLoading || !Prefs.recommendationRefreshDue(aggregateHomeKey(), version,
                System.currentTimeMillis(), Subscriptions.CACHE_MAX_AGE_MS)) return;
        homeLoading = true;
        final LinearLayout target = homeBody;
        final ScrollView scroll = homeScroll;
        HOME_POOL.execute(() -> {
            List<Section> loaded;
            try {
                loaded = loadHome(kid);
            } catch (Exception error) {
                android.util.Log.w("ShiyinHome", "推荐刷新失败", error);
                loaded = null;
            }
            final List<Section> result = loaded;
            runOnUiThread(() -> {
                if (target != homeBody || isFinishing() || isDestroyed()) return;
                homeLoading = false;
                if (result == null || !version.equals(homeVersion())) return;
                int position = scroll.getScrollY();
                renderHome(target, result);
                scroll.post(() -> scroll.scrollTo(0, position));
            });
        });
    }

    private void renderHome(LinearLayout body, List<Section> sections) {
        body.removeAllViews();
        body.addView(buildHomeHeader());
        if (!sections.isEmpty()) {
            // 今日精选：第一本书做大卡，第一板块里就不再重复出现。
            Section first = sections.get(0);
            Book hero = first.books.isEmpty() ? null : first.books.get(0);
            if (hero != null) {
                body.addView(Widgets.sectionHeader(this, "今日精选", null, null));
                LinearLayout wrap = Widgets.vbox(this);
                wrap.setPadding(Ui.dp(this, 16), 0, Ui.dp(this, 16), Ui.dp(this, 4));
                final Book hb = hero;
                wrap.addView(Widgets.featureCard(this, hb,
                        KidMode.enabled() ? "给小朋友" : "编辑推荐",
                        new View.OnClickListener() {
                            @Override public void onClick(View view) { searchForBook(hb); }
                        }));
                body.addView(wrap);
            }
            // 各分类竖版书单：一行一本，带分类标题，不再横向一排卡片。
            for (int i = 0; i < sections.size(); i++) {
                Section section = sections.get(i);
                int skip = (i == 0 && hero != null) ? 1 : 0;
                if (section.books.size() <= skip) continue;
                List<Book> books = skip == 0 ? section.books
                        : section.books.subList(skip, section.books.size());
                addVerticalBookSection(body, section.label, books);
            }
            body.addView(Ui.spacer(this, 24));
        }
    }

    private void addBookSection(LinearLayout body, String title, List<Book> books, int limit) {
        addBookSection(body, title, books, limit, false);
    }

    /**
     * @param direct true：点卡片直接进这本书的详情页（书架「继续收听」用）；
     *               false：点卡片走跨源搜索（首页推荐用，哪家能播听哪家）
     */
    private void addBookSection(LinearLayout body, String title, List<Book> books, int limit,
                                final boolean direct) {
        body.addView(Widgets.sectionHeader(this, title, null, null));
        LinearLayout row = Widgets.hbox(this);
        for (int i = 0; i < Math.min(limit, books.size()); i++) {
            final Book book = books.get(i);
            row.addView(Widgets.bookCard(this, book, Widgets.CARD_W, new View.OnClickListener() {
                @Override public void onClick(View view) {
                    if (direct) openBook(book);
                    else searchForBook(book);
                }
            }));
        }
        body.addView(Widgets.hscroll(this, row));
    }

    /**
     * 首页分类竖版书单：分类标题 + 一行一本的书目，点卡片走跨源搜索。
     * 每类最多显示 6 本，避免一屏塞满；不显示「源1/源2」内部来源编号。
     */
    private void addVerticalBookSection(LinearLayout body, String title, List<Book> books) {
        body.addView(Widgets.sectionHeader(this, title, null, null));
        int limit = Math.min(6, books.size());
        for (int i = 0; i < limit; i++) {
            final Book book = books.get(i);
            body.addView(Widgets.bookRow(this, book, new View.OnClickListener() {
                @Override public void onClick(View view) { searchForBook(book); }
            }, false));
        }
    }

    private void searchForBook(Book book) {
        if (book == null) return;
        String title = cleanRecommendationTitle(book.title);
        if (title.length() == 0) return;
        if (!KidMode.allowsBook(book) && KidMode.enabled()) {
            Ui.toast(this, "青少年模式下不显示这本书");
            return;
        }
        startActivity(new Intent(this, com.shiyin.app.ui.SearchActivity.class)
                .putExtra("q", title));
    }

    /* ---------------- 书架 ---------------- */

    private void showShelf() {
        LinearLayout page = Widgets.vbox(this);
        List<Book> recent = Prefs.recent();
        List<Book> shelf = Prefs.shelf();
        if (KidMode.enabled()) {
            // 书架和历史都是旁路，用 allowsBook 兜底过滤；不删除数据，关掉模式原样回来。
            recent = filterAllowed(recent);
            shelf = filterAllowed(shelf);
        }

        ScrollView sv = new ScrollView(this);
        LinearLayout body = Widgets.vbox(this);
        sv.addView(body);
        page.addView(sv);

        if (!recent.isEmpty()) {
            // 继续收听是「回到这本书接着听」，直接进详情页（有「继续第 N 集」），不再绕去搜索
            addBookSection(body, "继续收听", recent, recent.size(), true);
        }

        body.addView(Widgets.sectionHeader(this, "我的书架",
                shelf.isEmpty() ? null : shelf.size() + " 本", null));

        if (shelf.isEmpty()) {
            body.addView(Widgets.empty(this, KidMode.enabled()
                    ? "青少年模式下书架没有可显示的内容\n可到「我的 → 青少年模式」关闭后查看全部"
                    : "书架还是空的\n去首页或分类里点开一本书，详情页点「加入书架」"));
        } else {
            for (final Book b : shelf) {
                body.addView(Widgets.bookRow(this, b, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        openBook(b);
                    }
                }));
            }
        }
        body.addView(Ui.spacer(this, 30));
        setPage(page);
    }

    /**
     * 青少年模式下的旁路过滤：不属于白名单源的书直接不显示。
     * 只影响显示，不动 SharedPreferences 里的原始数据。
     */
    private static List<Book> filterAllowed(List<Book> books) {
        List<Book> out = new ArrayList<>();
        if (books == null) return out;
        for (Book book : books) {
            if (KidMode.allowsBook(book)) out.add(book);
        }
        return out;
    }

    /* ---------------- 我的 ---------------- */

    private void showMine() {
        ++updateRequestGeneration;
        checkingUpdate = false;
        ScrollView sv = new ScrollView(this);
        LinearLayout body = Widgets.vbox(this);
        sv.addView(body);

        body.addView(Widgets.sectionHeader(this, "播放", null, null));
        body.addView(settingRow("后台播放设置", "通知 / 电池 / 自启动",
                view -> startActivity(new Intent(this, com.shiyin.app.ui.BackgroundActivity.class))));

        body.addView(Widgets.sectionHeader(this, "儿童", null, null));
        body.addView(settingRow("青少年模式",
                KidMode.enabled() ? "已开启 · 仅儿童内容" : "未开启",
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        showKidPanel();
                    }
                }));

        body.addView(settingRow("Wi-Fi 音质", qualityModeLabel(),
                new View.OnClickListener() {
                    @Override public void onClick(View v) { showQualityModeDialog(); }
                }));
        body.addView(settingRow("蜂窝网络音质", "320".equals(Prefs.mobileQuality())
                        ? "优先 320 kbps（不支持自动降档）" : "优先 128 kbps（省流量）",
                new View.OnClickListener() {
                    @Override public void onClick(View v) { showMobileQualityDialog(); }
                }));
        body.addView(settingRow("播放失败自动换源",
                        Prefs.autoSwitch() ? "已开启 · 失败时自动找同名书换源" : "已关闭",
                new View.OnClickListener() {
                    @Override public void onClick(View v) { showAutoSwitchDialog(); }
                }));
        body.addView(Widgets.sectionHeader(this, "离线下载", null, null));
        String download = Prefs.downloadQuality();
        body.addView(settingRow("离线下载音质", "auto".equals(download)
                ? "按音源推荐顺序" : "优先 " + download + " kbps",
                v -> showDownloadQualityDialog()));
        body.addView(settingRow("离线容量上限", quotaLabel(Prefs.offlineLimitMb()) + " · 优先存储卡，含自动缓存",
                v -> showQuotaDialog()));
        body.addView(settingRow("离线缓存", offlineSummary(),
                new View.OnClickListener() {
                    @Override public void onClick(View v) { showOfflineDialog(); }
                }));
        body.addView(settingRow("播放时自动缓存",
                        Prefs.autoCache() ? "已开启 · 在线听过的集自动存本地" : "已关闭 · 只用手动下载",
                new View.OnClickListener() {
                    @Override public void onClick(View v) { showAutoCacheDialog(); }
                }));

        body.addView(Widgets.sectionHeader(this, "内容源", null, null));
        // 统一在内容源列表展示：订阅源在前（源1/源2/源3），洛雪渠道在后；点行可检测/屏蔽/恢复。
        List<Source> installed = Sources.installed();
        if (installed.isEmpty()) {
            TextView tip = Ui.text(this, "还没有内容源。点「添加订阅」粘贴订阅 JSON 或洛雪 .js 音源地址。",
                    12f, Ui.DIM2);
            tip.setPadding(Ui.dp(this, 16), Ui.dp(this, 2), Ui.dp(this, 16), Ui.dp(this, 10));
            tip.setLineSpacing(Ui.dp(this, 3), 1f);
            body.addView(tip);
        } else {
            for (final Source s : installed) {
                body.addView(sourceRow(s));
            }
        }
        body.addView(settingRow("添加订阅", "订阅 JSON 或 洛雪 .js 地址",
                v -> promptAddSubscription()));
        List<Subscriptions.ManageEntry> entries = Subscriptions.manageEntries();
        body.addView(settingRow("管理订阅", entries.size() + " 个来源（含洛雪脚本）",
                v -> showSubscriptions()));
        if (!entries.isEmpty()) {
            body.addView(settingRow("刷新全部订阅",
                    "每 " + (Subscriptions.CACHE_MAX_AGE_MS / 3600000L) + " 小时自动更新，首页优先读本地",
                    v -> refreshAllSubscriptions()));
        }
        body.addView(settingRow("洛雪脚本设置", lxScriptSummary(),
                v -> showLxPlugins()));
        body.addView(settingRow("洛雪渠道定时检测", healthSummary(),
                v -> showHealthSettings()));

        body.addView(Widgets.sectionHeader(this, "其他", null, null));
        body.addView(settingRow("清空图片缓存", "", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                com.shiyin.app.util.CoverLoader.clear(() -> Ui.toast(MainActivity.this, "已清空"));
            }
        }));

        body.addView(settingRow("清空搜索历史", "", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Prefs.clearSearchHistory();
                Ui.toast(MainActivity.this, "已清空");
            }
        }));

        body.addView(Widgets.sectionHeader(this, "关于", null, null));
        String version = installedVersion();
        TextView about = Ui.text(this, "拾音 " + version + " · 原生版\n"
                        + "应用本身不内置内容源，内容由你自行添加的订阅提供。\n"
                        + "仅供学习研究使用，请确保你有权访问相应内容。",
                12f, Ui.DIM2);
        about.setPadding(Ui.dp(this, 16), Ui.dp(this, 4), Ui.dp(this, 16), Ui.dp(this, 10));
        about.setLineSpacing(Ui.dp(this, 3), 1f);
        body.addView(about);
        body.addView(settingRow("检查更新", "GitHub 发布", v -> checkForUpdate(version)));
        body.addView(settingRow("GitHub 项目", "github.com/luopos/shiyin",
                v -> openProjectPage(AppUpdate.PROJECT_URL)));
        body.addView(Ui.spacer(this, 24));

        setPage(sv);
    }

    /* ---------------- 青少年模式：管理面板 ---------------- */

    /**
     * 管理面板。四个分支按「有没有密码 / 开没开」走，
     * 所有会改变状态的按钮都必须先过密码，否则小孩自己就能关。
     */
    private void showKidPanel() {
        String state = KidMode.enabled() ? "已开启" : "未开启";
        String detail = KidMode.enabled()
                ? "首页、分类、书架和搜索都只显示儿童内容。"
                : "开启后只显示儿童内容，搜索也只会搜到儿童内容。";
        String message = "当前状态：" + state + "\n" + detail;

        if (!KidMode.hasPassword()) {
            new AlertDialog.Builder(this).setTitle("青少年模式").setMessage(message)
                    .setNegativeButton("关闭", null)
                    .setPositiveButton("设置密码", (d, w) -> promptSetPassword())
                    .show();
            return;
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle("青少年模式").setMessage(message)
                .setNegativeButton("关闭", null);
        if (KidMode.enabled()) {
            builder.setNeutralButton("修改密码", (d, w) -> promptChangePassword())
                    .setPositiveButton("关闭青少年模式", (d, w) -> promptDisable());
        } else {
            builder.setPositiveButton("开启青少年模式", (d, w) -> promptEnable());
        }
        builder.show();
    }

    /* ---- 密码输入框 ---- */

    /** 数字键盘 + 密码变体，不回显明文。 */
    private EditText passwordField(String hint) {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint(hint);
        input.setHintTextColor(Ui.DIM2);
        input.setTextColor(Ui.TEXT);
        input.setTextSize(16f);
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER
                | android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        return input;
    }

    private LinearLayout passwordBox(EditText... fields) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int side = Ui.dp(this, 20);
        box.setPadding(side, Ui.dp(this, 8), side, 0);
        for (EditText field : fields) {
            box.addView(field, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        return box;
    }

    /** 统一的密码错误提示，密码错时带上锁定剩余秒数。 */
    private void showPasswordError(String title) {
        int wait = KidMode.lockRemainingSeconds();
        String message = wait > 0
                ? "密码连续错误次数过多，请等 " + wait + " 秒后再试。"
                : "密码不正确。";
        new AlertDialog.Builder(this).setTitle(title).setMessage(message)
                .setPositiveButton("知道了", null).show();
    }

    private boolean checkNewPassword(String password, String confirm) {
        if (password == null || password.length() == 0) {
            Ui.toast(this, "请填写密码");
            return false;
        }
        if (password.length() < 4 || password.length() > 16) {
            Ui.toast(this, "密码需要 4 到 16 位");
            return false;
        }
        if (!password.equals(confirm)) {
            Ui.toast(this, "两次输入的密码不一致");
            return false;
        }
        return true;
    }

    /* ---- 首次设置密码 ---- */

    private void promptSetPassword() {
        if (KidMode.hasPassword()) {
            Ui.toast(this, "已经设置过密码，请用「修改密码」");
            return;
        }
        final EditText pw = passwordField("密码（4-16 位数字）");
        final EditText confirm = passwordField("再输入一次");
        new AlertDialog.Builder(this).setTitle("设置青少年模式密码")
                .setView(passwordBox(pw, confirm))
                .setNegativeButton("取消", null)
                .setPositiveButton("设置", (d, w) -> {
                    String password = pw.getText().toString().trim();
                    if (!checkNewPassword(password, confirm.getText().toString().trim())) return;
                    if (!KidMode.setPassword(password)) {
                        new AlertDialog.Builder(this).setTitle("设置失败")
                                .setMessage("密码没能保存，请重试。")
                                .setPositiveButton("知道了", null).show();
                        return;
                    }
                    Ui.toast(this, "密码已设置");
                    askEnableNow(password);
                }).show();
    }

    /** 设置成功后问一句要不要立刻开启；这一步不再要密码，刚设置时已验过。 */
    private void askEnableNow(final String password) {
        new AlertDialog.Builder(this)
                .setTitle("现在开启青少年模式？")
                .setMessage("开启后只显示儿童内容，搜索也只会搜到儿童内容。")
                .setNegativeButton("以后再说", (d, w) -> showMine())
                .setPositiveButton("立即开启", (d, w) -> {
                    if (KidMode.enableWith(password)) {
                        Ui.toast(this, "青少年模式已开启");
                    } else {
                        showPasswordError("开启失败");
                    }
                    showMine();
                }).show();
    }

    /* ---- 开启 ---- */

    private void promptEnable() {
        final EditText pw = passwordField("密码");
        new AlertDialog.Builder(this).setTitle("开启青少年模式")
                .setView(passwordBox(pw))
                .setNegativeButton("取消", null)
                .setPositiveButton("开启", (d, w) -> {
                    if (KidMode.enableWith(pw.getText().toString().trim())) {
                        Ui.toast(this, "青少年模式已开启");
                        showMine();
                    } else {
                        showPasswordError("开启失败");
                    }
                }).show();
    }

    /* ---- 关闭 ---- */

    private void promptDisable() {
        final EditText pw = passwordField("密码");
        new AlertDialog.Builder(this).setTitle("关闭青少年模式")
                .setView(passwordBox(pw))
                .setNegativeButton("取消", null)
                .setPositiveButton("关闭", (d, w) -> {
                    if (KidMode.disableWith(pw.getText().toString().trim())) {
                        Ui.toast(this, "青少年模式已关闭");
                        showMine();
                    } else {
                        showPasswordError("关闭失败");
                    }
                }).show();
    }

    /* ---- 修改密码 ---- */

    private void promptChangePassword() {
        final EditText oldPw = passwordField("当前密码");
        final EditText newPw = passwordField("新密码（4-16 位）");
        final EditText confirm = passwordField("再输入一次新密码");
        new AlertDialog.Builder(this).setTitle("修改密码")
                .setView(passwordBox(oldPw, newPw, confirm))
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", (d, w) -> {
                    String next = newPw.getText().toString().trim();
                    if (!checkNewPassword(next, confirm.getText().toString().trim())) return;
                    if (KidMode.changePassword(oldPw.getText().toString().trim(), next)) {
                        Ui.toast(this, "密码已更新");
                        showMine();
                    } else {
                        showPasswordError("修改失败");
                    }
                }).show();
    }

    private static final int REQ_LX_FILE = 7713;

    /** 洛雪脚本摘要：全部停用时明确提示，否则用户看不到「渠道消失」的原因。 */
    private String lxScriptSummary() {
        List<LxPluginManager.Plugin> plugins = LxPluginManager.list();
        int off = 0;
        for (LxPluginManager.Plugin p : plugins) if (!p.enabled) off++;
        String base = plugins.size() + " 个脚本 · 精准搜索" + (Prefs.lxPreciseSearch() ? "开" : "关");
        if (off > 0) base += " · " + off + " 个已停用（渠道不显示）";
        return base;
    }

    private void showLxPlugins() {
        final List<LxPluginManager.Plugin> plugins = LxPluginManager.list();
        List<String> labels = new ArrayList<>();
        labels.add("从链接导入 .js 音源");
        labels.add("从本机选择 .js 文件");
        labels.add((Prefs.lxPreciseSearch() ? "✓ " : "　") + "精准搜索（只按书名匹配，过滤原声/主题曲）");
        for (LxPluginManager.Plugin p : plugins) {
            labels.add((p.enabled ? "✓ " : "停用 ") + p.name + (p.version.length() > 0 ? " v" + p.version : "")
                    + "\n" + p.platformsLabel());
        }
        new AlertDialog.Builder(this).setTitle("洛雪音源兼容（仅 App 本地）")
                .setItems(labels.toArray(new String[0]), (dialog, which) -> {
                    if (which == 0) promptImportLxUrl();
                    else if (which == 1) pickLxFile();
                    else if (which == 2) {
                        Prefs.setLxPreciseSearch(!Prefs.lxPreciseSearch());
                        Ui.toast(this, Prefs.lxPreciseSearch() ? "已开启精准搜索" : "已关闭精准搜索（保留平台原始顺序）");
                        showLxPlugins();
                    } else showLxPluginActions(plugins.get(which - 3));
                })
                .setNegativeButton("关闭", null).show();
    }

    private void promptImportLxUrl() {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint("https://…/source.js");
        input.setTextColor(Ui.TEXT);
        input.setHintTextColor(Ui.DIM2);
        LinearLayout box = new LinearLayout(this);
        int side = Ui.dp(this, 20);
        box.setPadding(side, Ui.dp(this, 8), side, 0);
        box.addView(input);
        new AlertDialog.Builder(this).setTitle("导入洛雪音源脚本")
                .setMessage("脚本会在 App 本地 QuickJS 沙箱执行，在线订阅不会改变。")
                .setView(box).setNegativeButton("取消", null)
                .setPositiveButton("导入", (d, w) -> {
                    String url = input.getText().toString().trim();
                    if (url.length() > 0) runImportLx(() -> LxPluginManager.importFromUrl(url));
                }).show();
    }

    private void pickLxFile() {
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            startActivityForResult(intent, REQ_LX_FILE);
        } catch (ActivityNotFoundException e) {
            Ui.toast(this, "当前设备没有文件选择器，请改用链接导入");
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_LX_FILE && resultCode == RESULT_OK && data != null) {
            final Uri uri = data.getData();
            if (uri != null) runImportLx(() -> LxPluginManager.importFromUri(this, uri));
        }
    }

    private interface LxImportTask {
        LxPluginManager.Plugin run() throws Exception;
    }

    private void runImportLx(LxImportTask task) {
        Ui.toast(this, "正在本地沙箱校验音源…");
        Bg.run(task::run, new Bg.Cb<LxPluginManager.Plugin>() {
            @Override public void ok(LxPluginManager.Plugin p) {
                if (isFinishing() || isDestroyed()) return;
                Ui.toast(MainActivity.this, "已导入，覆盖 " + p.sourceCount() + " 个播放渠道（同渠道多源竞速）");
                showLxPluginActions(p);
            }
            @Override public void fail(Exception e) {
                if (isFinishing() || isDestroyed()) return;
                new AlertDialog.Builder(MainActivity.this).setTitle("音源导入失败")
                        .setMessage(e.getMessage() == null ? "脚本无法初始化" : e.getMessage())
                        .setPositiveButton("知道了", null).show();
            }
        });
    }

    private void showLxPluginActions(final LxPluginManager.Plugin p) {
        String[] actions = {"自检链路（搜索→目录→取链→拉流）", p.enabled ? "停用（保留脚本）" : "重新启用", "删除脚本"};
        actionDialog(p.name + (p.version.length() > 0 ? " v" + p.version : ""),
                "已声明：\n" + p.platformsLabel() + "\n\n导入后已出现在搜索页的对应平台入口中。",
                actions, which -> {
                    if (which == 0) runLxSelfTest(p);
                    else if (which == 1) toggleLxPlugin(p);
                    else confirmDeleteLx(p);
                });
    }

    private void runLxSelfTest(final LxPluginManager.Plugin p) {
        Ui.toast(this, "正在实测搜索、取链与拉流…");
        Bg.run(() -> LxPluginManager.test(p.id), new Bg.Cb<String>() {
            @Override public void ok(String s) {
                if (isFinishing() || isDestroyed()) return;
                new AlertDialog.Builder(MainActivity.this).setTitle("链路自检成功")
                        .setMessage(s).setPositiveButton("知道了", null).show();
            }
            @Override public void fail(Exception e) {
                if (isFinishing() || isDestroyed()) return;
                new AlertDialog.Builder(MainActivity.this).setTitle("链路自检未通过")
                        .setMessage(e.getMessage() == null ? "脚本当前通道不可用" : e.getMessage())
                        .setPositiveButton("知道了", null).show();
            }
        });
    }

    private void toggleLxPlugin(LxPluginManager.Plugin p) {
        Bg.run(() -> { LxPluginManager.setEnabled(p.id, !p.enabled); return true; }, new Bg.Cb<Boolean>() {
            @Override public void ok(Boolean v) { showMine(); }
            @Override public void fail(Exception e) { Ui.toast(MainActivity.this, e.getMessage()); }
        });
    }

    private void confirmDeleteLx(LxPluginManager.Plugin p) {
        new AlertDialog.Builder(this).setTitle("删除这个本地音源？")
                .setMessage(p.name + "\n只删除 App 里的脚本与对应搜索入口，不影响在线订阅。")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", (d, w) -> Bg.run(() -> {
                    LxPluginManager.remove(p.id);
                    return true;
                }, new Bg.Cb<Boolean>() {
                    @Override public void ok(Boolean v) { showMine(); }
                    @Override public void fail(Exception e) { Ui.toast(MainActivity.this, e.getMessage()); }
                })).show();
    }

    private void promptAddSubscription() {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint("https://…/sources.json 或 https://…/source.js");
        input.setHintTextColor(Ui.DIM2);
        input.setTextColor(Ui.TEXT);
        input.setTextSize(14f);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        LinearLayout box = new LinearLayout(this);
        int side = Ui.dp(this, 20);
        box.setPadding(side, Ui.dp(this, 8), side, 0);
        box.addView(input, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("添加订阅源")
                .setMessage("支持拾音订阅 JSON 地址和落雪 .js 音源地址，自动识别格式。")
                .setView(box).setNegativeButton("取消", null)
                .setNeutralButton("本机 .js 文件", (d, w) -> pickLxFile())
                .setPositiveButton("添加", null).create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    String url = input.getText().toString().trim();
                    if (url.length() == 0) { Ui.toast(this, "先填订阅地址"); return; }
                    dialog.dismiss();
                    installSubscription(url);
                }));
        dialog.show();
    }

    private void installSubscription(final String url) {
        if (url.length() == 0) {
            Ui.toast(this, "先填订阅地址");
            return;
        }
        Ui.toast(this, "正在下载并识别订阅…");
        Bg.run(() -> Subscriptions.installAuto(url), new Bg.Cb<String>() {
            @Override public void ok(String msg) {
                if (isFinishing() || isDestroyed()) return;
                Ui.toast(MainActivity.this, msg + "，现共 " + Sources.installed().size() + " 个渠道");
                showMine();
            }

            @Override public void fail(Exception e) {
                if (isFinishing() || isDestroyed()) return;
                new AlertDialog.Builder(MainActivity.this).setTitle("订阅添加失败")
                        .setMessage(e.getMessage() == null ? "下载或解析失败" : e.getMessage())
                        .setPositiveButton("知道了", null).show();
            }
        });
    }

    private void showSubscriptions() {
        final List<Subscriptions.ManageEntry> entries = Subscriptions.manageEntries();
        if (entries.isEmpty()) {
            Ui.toast(this, "还没有订阅，点「添加订阅」添加 JSON 或洛雪 .js 地址");
            return;
        }
        LinearLayout box = Widgets.vbox(this);
        TextView hint = Ui.text(this, "点一项可刷新或删除", 12.5f, Ui.DIM2);
        hint.setPadding(Ui.dp(this, 20), Ui.dp(this, 4), Ui.dp(this, 20), Ui.dp(this, 8));
        box.addView(hint);
        final AlertDialog[] holder = new AlertDialog[1];
        for (int i = 0; i < entries.size(); i++) {
            final Subscriptions.ManageEntry e = entries.get(i);
            box.addView(subscriptionDialogRow(e, holder));
            if (i < entries.size() - 1) box.addView(Ui.hline(this, 0xFFEDEAE3));
        }
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(box);
        AlertDialog d = new AlertDialog.Builder(this)
                .setTitle("管理订阅（含洛雪脚本）")
                .setView(sv)
                .setNegativeButton("关闭", null)
                .create();
        holder[0] = d;
        d.show();
    }

    /** 管理订阅弹窗的一行：类型标签 + 标题 + 地址/渠道 + 更新时间，点整行进操作菜单。 */
    private View subscriptionDialogRow(final Subscriptions.ManageEntry e,
                                       final AlertDialog[] holder) {
        boolean lx = "lx".equals(e.kind);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(this, 20), Ui.dp(this, 12), Ui.dp(this, 16), Ui.dp(this, 12));
        row.setBackground(Widgets.ripple(Ui.BG2));
        row.setOnClickListener(v -> {
            if (holder[0] != null) holder[0].dismiss();
            showEntryActions(e);
        });

        TextView badge = Ui.bold(this, lx ? "洛雪" : "订阅", 11f,
                lx ? 0xFF6B3FA0 : Ui.ACCENT);
        badge.setGravity(Gravity.CENTER);
        badge.setPadding(Ui.dp(this, 7), Ui.dp(this, 3), Ui.dp(this, 7), Ui.dp(this, 3));
        badge.setBackground(Ui.round(lx ? 0xFFEFE7F8 : Ui.ACCENT_SOFT, 8, this));
        row.addView(badge);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.leftMargin = Ui.dp(this, 12);
        col.setLayoutParams(clp);

        TextView title = Ui.bold(this, e.label, 15f, Ui.TEXT);
        title.setMaxLines(2);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setLineSpacing(Ui.dp(this, 2), 1f);
        col.addView(title);

        String sub = e.sub == null ? "" : e.sub.replace("\n", " · ");
        if (sub.length() > 0) {
            TextView subView = Ui.text(this, sub, 12.5f, Ui.DIM2);
            subView.setMaxLines(4);
            subView.setEllipsize(android.text.TextUtils.TruncateAt.END);
            subView.setLineSpacing(Ui.dp(this, 3), 1f);
            subView.setPadding(0, Ui.dp(this, 4), 0, 0);
            col.addView(subView);
        }
        row.addView(col);

        TextView chevron = Ui.text(this, "›", 20f, Ui.DIM2);
        chevron.setPadding(Ui.dp(this, 8), 0, 0, 0);
        row.addView(chevron);
        return row;
    }

    private void showEntryActions(final Subscriptions.ManageEntry e) {
        final boolean lx = "lx".equals(e.kind);
        actionDialog(e.label, e.sub,
                new String[]{lx ? "刷新（重新下载脚本）" : "立即刷新", "删除"},
                which -> {
                    if (which == 0) refreshEntry(e);
                    else confirmRemoveEntry(e);
                });
    }

    private void refreshEntry(final Subscriptions.ManageEntry e) {
        Ui.toast(this, "正在刷新…");
        Bg.run(() -> Subscriptions.refreshEntry(e), new Bg.Cb<String>() {
            @Override public void ok(String msg) {
                if (isFinishing() || isDestroyed()) return;
                Ui.toast(MainActivity.this, msg);
                showMine();
            }

            @Override public void fail(Exception e2) {
                if (isFinishing() || isDestroyed()) return;
                new AlertDialog.Builder(MainActivity.this).setTitle("刷新失败")
                        .setMessage(e2.getMessage() == null ? "下载或解析失败" : e2.getMessage())
                        .setPositiveButton("知道了", null).show();
            }
        });
    }

    private void confirmRemoveEntry(final Subscriptions.ManageEntry e) {
        new AlertDialog.Builder(this).setTitle("删除这个来源？")
                .setMessage(e.label + "\n" + e.sub
                        + "\n\n移除后对应内容源不再出现，书架里的书将无法继续播放。")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", (dialog, which) -> {
                    Bg.run(() -> {
                        Subscriptions.removeEntry(e);
                        return true;
                    }, new Bg.Cb<Boolean>() {
                        @Override public void ok(Boolean v) {
                            Ui.toast(MainActivity.this, "已删除");
                            showMine();
                        }
                        @Override public void fail(Exception ex) {
                            Ui.toast(MainActivity.this, ex.getMessage());
                        }
                    });
                }).show();
    }

    private void refreshAllSubscriptions() {
        if (Subscriptions.manageEntries().isEmpty()) {
            Ui.toast(this, "还没有订阅");
            return;
        }
        Ui.toast(this, "正在刷新订阅…");
        Bg.run(Subscriptions::refreshAll, new Bg.Cb<List<String>>() {
            @Override public void ok(List<String> failed) {
                if (isFinishing() || isDestroyed()) return;
                if (failed.isEmpty()) {
                    Ui.toast(MainActivity.this, "订阅已全部更新");
                } else {
                    new AlertDialog.Builder(MainActivity.this).setTitle("部分订阅刷新失败")
                            .setMessage(android.text.TextUtils.join("\n\n", failed))
                            .setPositiveButton("知道了", null).show();
                }
                showMine();
            }

            @Override public void fail(Exception e) {
                if (isFinishing() || isDestroyed()) return;
                Ui.toast(MainActivity.this, e.getMessage() == null ? "刷新失败" : e.getMessage());
            }
        });
    }

    private String installedVersion() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "未知";
        }
    }

    private void checkForUpdate(String version) {
        if (checkingUpdate) return;
        checkingUpdate = true;
        final int request = ++updateRequestGeneration;
        Ui.toast(this, "正在检查更新…");
        Bg.run(AppUpdate::latest, new Bg.Cb<AppUpdate.Release>() {
            @Override public void ok(AppUpdate.Release release) {
                if (!canShowUpdateResult(request)) return;
                final int comparison;
                try {
                    comparison = AppUpdate.compareVersions(release.version, version);
                } catch (IllegalArgumentException e) {
                    showUpdateDialog("无法比较版本", "当前版本：" + version
                            + "\nGitHub 正式版本：" + release.version, release.pageUrl);
                    return;
                }
                if (comparison > 0) {
                    showInstallDialog(version, release);
                } else {
                    showUpdateDialog(comparison == 0 ? "已是最新版本" : "当前版本比正式发布更新",
                            "当前版本：" + version + "\nGitHub 正式版本：" + release.version,
                            release.pageUrl);
                }
            }

            @Override public void fail(Exception e) {
                if (canShowUpdateResult(request)) {
                    showUpdateDialog("检查更新失败", e.getMessage(), AppUpdate.RELEASES_URL);
                }
            }
        });
    }

    private boolean canShowUpdateResult(int request) {
        if (request != updateRequestGeneration) return false;
        checkingUpdate = false;
        return !isFinishing() && !isDestroyed() && tab == 2;
    }

    /**
     * 发现新版本：优先应用内下载安装。
     *
     * <p>拿得到 APK 直链就用 DownloadManager 在应用内下载，下完直接拉起安装器，
     * 不跳浏览器。拿不到直链（比如 API 限流后走 HTML 兜底失败）才退回发布页。
     */
    private void showInstallDialog(final String currentVersion, final AppUpdate.Release release) {
        String size = release.apkSize > 0
                ? String.format(java.util.Locale.US, "%.1f MB", release.apkSize / 1048576.0)
                : "未知大小";
        String message = "当前版本：" + currentVersion
                + "\n可更新到：" + release.version
                + "\n安装包大小：" + size
                + "\n\n点「立即更新」会在后台下载，完成后自动弹出安装。"
                + "\n订阅、书架和设置都会保留。";

        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle("发现新版本 " + release.version)
                .setMessage(message)
                .setNegativeButton("稍后再说", null);

        if (release.hasApk()) {
            builder.setNeutralButton("打开发布页", (dialog, which) -> openProjectPage(release.pageUrl));
            builder.setPositiveButton("立即更新", (dialog, which) -> {
                if (!UpdateInstaller.start(MainActivity.this, release)) {
                    Ui.toast(MainActivity.this, "无法开始下载，改为打开发布页");
                    openProjectPage(release.pageUrl);
                }
            });
        } else {
            // 没直链时不要假装能内部更新
            builder.setPositiveButton("打开发布页", (dialog, which) -> openProjectPage(release.pageUrl));
        }
        builder.show();
    }

    private void showUpdateDialog(String title, String message, String pageUrl) {
        new AlertDialog.Builder(this).setTitle(title).setMessage(message)
                .setNegativeButton("关闭", null)
                .setPositiveButton("打开发布页", (dialog, which) -> openProjectPage(pageUrl))
                .show();
    }

    private void openProjectPage(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    .addCategory(Intent.CATEGORY_BROWSABLE));
        } catch (ActivityNotFoundException e) {
            new AlertDialog.Builder(this).setTitle("无法打开链接").setMessage(url)
                    .setNegativeButton("关闭", null)
                    .setPositiveButton("复制链接", (dialog, which) -> {
                        ClipboardManager clipboard = getSystemService(ClipboardManager.class);
                        if (clipboard != null) {
                            clipboard.setPrimaryClip(ClipData.newPlainText("GitHub", url));
                            Ui.toast(this, "已复制链接");
                        }
                    }).show();
        }
    }

    private String qualityModeLabel() {
        String q = Prefs.quality();
        if ("128".equals(q)) return "固定 128 kbps";
        if ("320".equals(q)) return "固定 320 kbps（音源不支持会降档）";
        return "自动最高（Wi-Fi）";
    }

    private void showQualityModeDialog() {
        String[] labels = {"自动最高音质（Wi-Fi 下优先无损 / 最高档）",
                "固定 128 kbps", "固定 320 kbps（不支持时自动降档）"};
        String current = Prefs.quality();
        int checked = "128".equals(current) ? 1 : ("320".equals(current) ? 2 : 0);
        new AlertDialog.Builder(this).setTitle("Wi-Fi 音质")
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    Prefs.setQuality(which == 1 ? "128" : (which == 2 ? "320" : "auto"));
                    dialog.dismiss();
                    showMine();
                    Ui.toast(MainActivity.this, "音质偏好已更新，下一集生效");
                }).setNegativeButton("取消", null).show();
    }

    private static String quotaLabel(int mb) { return (mb / 1024) + " GB"; }

    private void showQuotaDialog() {
        int[] limits = {1024, 2048, 5120, 10240, 20480, 51200};
        String[] labels = new String[limits.length];
        int selected = -1;
        for (int i = 0; i < limits.length; i++) {
            labels[i] = quotaLabel(limits[i]) + (limits[i] == 10240 ? "（默认）" : "");
            if (limits[i] == Prefs.offlineLimitMb()) selected = i;
        }
        new AlertDialog.Builder(this).setTitle("离线容量上限（含自动缓存）")
                .setSingleChoiceItems(labels, selected, (dialog, which) -> {
                    Prefs.setOfflineLimitMb(limits[which]);
                    dialog.dismiss();
                    showMine();
                    Ui.toast(this, "已保存，超出上限时停止下载，不删除已有文件");
                }).setNegativeButton("取消", null).show();
    }

    private void showDownloadQualityDialog() {
        String[] modes = {"128", "320", "auto"};
        String[] labels = {"128 kbps（默认，节省空间）", "320 kbps（优先高音质）", "自动（按音源推荐顺序）"};
        String current = Prefs.downloadQuality();
        int selected = "auto".equals(current) ? 2 : "320".equals(current) ? 1 : 0;
        new AlertDialog.Builder(this).setTitle("离线下载音质")
                .setSingleChoiceItems(labels, selected, (dialog, which) -> {
                    Prefs.setDownloadQuality(modes[which]);
                    dialog.dismiss();
                    showMine();
                    Ui.toast(this, "仅对新手动下载生效，已缓存章节不变");
                }).setNegativeButton("取消", null).show();
    }

    private void showMobileQualityDialog() {
        String[] labels = {"128 kbps（省流量，推荐）", "320 kbps（优先高音质）"};
        int checked = "320".equals(Prefs.mobileQuality()) ? 1 : 0;
        new AlertDialog.Builder(this).setTitle("蜂窝网络音质")
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    Prefs.setMobileQuality(which == 1 ? "320" : "128");
                    dialog.dismiss();
                    showMine();
                    Ui.toast(MainActivity.this, "蜂窝音质偏好已更新，下一集生效");
                }).setNegativeButton("取消", null).show();
    }

    private void showAutoSwitchDialog() {
        String[] labels = {"开启（推荐）· 播放失败时自动换到可用的同名书", "关闭 · 只报当前源错误"};
        int checked = Prefs.autoSwitch() ? 0 : 1;
        new AlertDialog.Builder(this).setTitle("播放失败自动换源")
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    Prefs.setAutoSwitch(which == 0);
                    dialog.dismiss();
                    showMine();
                    Ui.toast(MainActivity.this, "自动换源已" + (which == 0 ? "开启" : "关闭"));
                }).setNegativeButton("取消", null).show();
    }

    private static String sizeText(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024L * 1024L) return (bytes / 1024) + " KB";
        if (bytes < 1024L * 1024L * 1024L) {
            return String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
        }
        return String.format(java.util.Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0));
    }

    private String offlineSummary() {
        List<Prefs.OfflineBook> list = Prefs.offlineBooks();
        if (list.isEmpty()) return "暂无离线内容";
        long bytes = 0;
        for (Prefs.OfflineBook ob : list) bytes += ob.bytes();
        return list.size() + " 本 · " + sizeText(bytes);
    }

    private void showAutoCacheDialog() {
        String[] labels = {"开启（推荐）· 在线听过的集自动存一份到本地", "关闭 · 只用手动下载"};
        int checked = Prefs.autoCache() ? 0 : 1;
        new AlertDialog.Builder(this).setTitle("播放时自动缓存")
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    Prefs.setAutoCache(which == 0);
                    dialog.dismiss();
                    showMine();
                    Ui.toast(MainActivity.this, "自动缓存已" + (which == 0 ? "开启" : "关闭"));
                }).setNegativeButton("取消", null).show();
    }

    /** 离线缓存管理：查看每本书占用的空间，可单独删除或清空全部。 */
    private void showOfflineDialog() {
        final List<Prefs.OfflineBook> list = Prefs.offlineBooks();
        if (list.isEmpty()) {
            Ui.toast(this, "还没有离线内容，去详情页点「下载离线」");
            return;
        }
        final String[] labels = new String[list.size()];
        long total = 0;
        for (int i = 0; i < list.size(); i++) {
            Prefs.OfflineBook ob = list.get(i);
            total += ob.bytes();
            labels[i] = ob.title + "\n已缓存 " + ob.done() + (ob.total > 0 ? "/" + ob.total : "")
                    + " 集 · " + sizeText(ob.bytes());
        }
        final long totalBytes = total;
        new AlertDialog.Builder(this).setTitle("离线缓存")
                .setItems(labels, (dialog, which) -> {
                    final Prefs.OfflineBook ob = list.get(which);
                    new AlertDialog.Builder(MainActivity.this)
                            .setTitle(ob.title)
                            .setMessage("已缓存 " + ob.done() + " 集 · " + sizeText(ob.bytes()))
                            .setNeutralButton("离线选集", (d, w) -> {
                                List<com.shiyin.app.model.Chapter> queue = ob.playlist(this);
                                if (queue.isEmpty()) { Ui.toast(this, "文件已丢失，请重新下载"); return; }
                                String[] names = new String[queue.size()];
                                for (int i = 0; i < names.length; i++) names[i] = queue.get(i).title;
                                new AlertDialog.Builder(this).setTitle(ob.title)
                                        .setItems(names, (picker, n) -> {
                                            com.shiyin.app.play.Player.get().setOfflinePlaylist(this, ob.book(), queue, n);
                                            startActivity(new Intent(this, PlayerActivity.class));
                                        }).show();
                            })
                            .setNegativeButton("取消", null)
                            .setPositiveButton("删除", (d2, w2) -> {
                                Downloader.get().deleteBook(MainActivity.this, ob.book());
                                showMine();
                                Ui.toast(MainActivity.this, "已删除离线缓存");
                            }).show();
                })
                .setNeutralButton("清空全部", (dialog, which) ->
                        new AlertDialog.Builder(MainActivity.this)
                                .setTitle("清空离线缓存")
                                .setMessage("将删除全部离线音频（" + sizeText(totalBytes) + "）。")
                                .setNegativeButton("取消", null)
                                .setPositiveButton("清空", (d2, w2) -> {
                                    Downloader.get().clearAll(MainActivity.this);
                                    showMine();
                                    Ui.toast(MainActivity.this, "已清空离线缓存");
                                }).show())
                .setNegativeButton("关闭", null)
                .show();
    }

    private View settingRow(String title, String value, View.OnClickListener onClick) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(Ui.dp(this, 52));
        row.setPadding(Ui.dp(this, 20), Ui.dp(this, 14), Ui.dp(this, 20), Ui.dp(this, 14));
        row.setBackground(Widgets.ripple(Ui.BG));
        row.setOnClickListener(onClick);

        TextView t = Ui.text(this, title, 16f, Ui.TEXT);
        t.setMaxLines(1);
        t.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        row.addView(t);

        TextView v = Ui.text(this, value, 13f, Ui.DIM);
        v.setGravity(Gravity.RIGHT);
        v.setMaxLines(1);
        v.setEllipsize(android.text.TextUtils.TruncateAt.END);
        v.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(v);
        return row;
    }

    private String healthSummary() {
        SourceHealth.init(this);
        String run = SourceHealth.lastSummary();
        String auto = SourceHealth.autoEnabled()
                ? "每 " + SourceHealth.intervalLabel(SourceHealth.intervalMs()) + " 自动测"
                : "已关闭";
        return auto + (run.length() > 0 ? "\n" + run : "");
    }

    private View sourceRow(Source s) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(Ui.dp(this, 56));
        row.setPadding(Ui.dp(this, 20), Ui.dp(this, 12), Ui.dp(this, 20), Ui.dp(this, 12));
        row.setBackground(Widgets.ripple(Ui.BG));
        row.setOnClickListener(v -> showSourceActions(s));

        boolean blocked = SourceHealth.isBlocked(s.id());
        long testAt = SourceHealth.testAt(s.id());
        boolean lastOk = SourceHealth.lastOk(s.id());
        boolean localLx = s.id().startsWith("lx_");
        String stateLine;
        if (blocked) {
            stateLine = "已屏蔽：" + SourceHealth.reason(s.id());
        } else if (testAt > 0) {
            stateLine = lastOk ? "最近检测正常 · " + SourceHealth.timeText(testAt)
                    // 订阅源不会自动屏蔽，只提示「这次没测通」；渠道则会直接被自动屏蔽。
                    : (localLx ? "最近检测未通过 · " : "最近检测未通过（不自动屏蔽）· ")
                    + SourceHealth.timeText(testAt);
        } else {
            stateLine = s.desc() == null ? "" : s.desc();
        }

        LinearLayout col = Widgets.vbox(this);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        col.setLayoutParams(clp);

        col.addView(Ui.text(this, s.name(), 15.5f, blocked ? Ui.DIM2 : Ui.TEXT));
        TextView d = Ui.text(this, stateLine, 12.5f, blocked ? Ui.RED : Ui.DIM2);
        d.setMaxLines(2);
        col.addView(d);
        row.addView(col);

        boolean localLxTag = localLx;
        TextView tag = Ui.text(this, blocked ? "已屏蔽" : (localLxTag ? "渠道" : "订阅"), 11f,
                blocked ? Ui.RED : (localLxTag ? Ui.AMBER : Ui.TEAL));
        tag.setPadding(Ui.dp(this, 8), Ui.dp(this, 3), Ui.dp(this, 8), Ui.dp(this, 3));
        tag.setBackground(Ui.round(blocked ? 0xFFFCE8E6 : (localLxTag ? 0xFFE3EFFD : 0xFFE4F3EA), 10, this));
        row.addView(tag);
        return row;
    }

    private interface Pick { void onPick(int which); }

    /** 这个主题下 setMessage 会把 setItems 列表挤掉，改为显式「说明 + 选项行」布局。 */
    private void actionDialog(String title, String message, String[] labels, Pick pick) {
        LinearLayout box = Widgets.vbox(this);
        if (message != null && message.length() > 0) {
            TextView m = Ui.text(this, message, 12.5f, Ui.DIM2);
            m.setLineSpacing(Ui.dp(this, 4), 1f);
            m.setPadding(Ui.dp(this, 20), Ui.dp(this, 4), Ui.dp(this, 20), Ui.dp(this, 8));
            box.addView(m);
        }
        final AlertDialog[] holder = new AlertDialog[1];
        for (int i = 0; i < labels.length; i++) {
            final int index = i;
            TextView row = Ui.text(this, labels[i], 14.5f, Ui.TEXT);
            row.setPadding(Ui.dp(this, 20), Ui.dp(this, 13), Ui.dp(this, 20), Ui.dp(this, 13));
            row.setBackground(Widgets.ripple(Ui.BG2));
            row.setOnClickListener(v -> {
                holder[0].dismiss();
                pick.onPick(index);
            });
            box.addView(row);
        }
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(box);
        AlertDialog d = new AlertDialog.Builder(this).setTitle(title).setView(sv)
                .setNegativeButton("关闭", null).create();
        holder[0] = d;
        d.show();
    }

    private void showSourceActions(final Source s) {
        final boolean blocked = SourceHealth.isBlocked(s.id());
        actionDialog(s.name(),
                "渠道 ID：" + s.id() + "\n"
                        + (blocked ? "当前已屏蔽：" + SourceHealth.reason(s.id())
                            : "当前未屏蔽，可被首页/搜索使用"),
                new String[]{"立即测试这个源", blocked ? "恢复这个源" : "手动屏蔽这个源"},
                which -> {
                    if (which == 0) runSingleSourceTest(s);
                    else if (blocked) {
                        SourceHealth.restore(s.id());
                        Ui.toast(this, "已恢复「" + s.name() + "」");
                        showMine();
                    } else {
                        SourceHealth.blockManual(s.id());
                        Ui.toast(this, "已屏蔽「" + s.name() + "」，首页与搜索不再出现");
                        showMine();
                    }
                });
    }

    private void runSingleSourceTest(final Source s) {
        Ui.toast(this, "正在实测「" + s.name() + "」…");
        final boolean autoBlockable = SourceHealth.autoBlockable(s.id());
        Bg.run(() -> SourceHealth.testOne(s), new Bg.Cb<SourceHealth.Result>() {
            @Override public void ok(SourceHealth.Result r) {
                if (isFinishing() || isDestroyed()) return;
                showMine();
                String title = r.ok ? "测试通过"
                        : (autoBlockable ? "测试未通过（已自动屏蔽）" : "测试未通过（订阅源不自动屏蔽）");
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle(title)
                        .setMessage(r.toString()).setPositiveButton("知道了", null).show();
            }
            @Override public void fail(Exception e) {
                if (isFinishing() || isDestroyed()) return;
                Ui.toast(MainActivity.this, e.getMessage());
            }
        });
    }

    private void showHealthSettings() {
        SourceHealth.init(this);
        final boolean auto = SourceHealth.autoEnabled();
        long interval = SourceHealth.intervalMs();
        int blocked = SourceHealth.blockedCount();
        String[] labels = {
                "自动定时测试：" + (auto ? "已开启（点击关闭）" : "已关闭（点击开启）"),
                "检测周期：每 " + SourceHealth.intervalLabel(interval) + "（点击切换）",
                "立即检测全部洛雪渠道",
                "恢复全部被屏蔽的源（当前 " + blocked + " 个）"
        };
        actionDialog("洛雪渠道定时检测",
                "测试链路：搜索 → 目录 → 取播放地址 → 拉音频首字节。\n"
                        + "只检测洛雪渠道：测不通的自动屏蔽（首页/搜索不再出现），测通自动放回。\n"
                        + "订阅源不参与自动检测，也不会被自动屏蔽；单独看某个订阅源可在内容源列表里点「立即测试这个源」。",
                labels, which -> {
                    if (which == 0) {
                        SourceHealth.setAutoEnabled(!auto);
                        SourceHealth.schedule(this);
                        showMine();
                    } else if (which == 1) {
                        long[] choices = SourceHealth.INTERVAL_CHOICES_MS;
                        long next = choices[0];
                        for (long c : choices) if (interval < c) { next = c; break; }
                        SourceHealth.setIntervalMs(next);
                        SourceHealth.schedule(this);
                        Ui.toast(this, "检测周期改为每 " + SourceHealth.intervalLabel(next));
                        showMine();
                    } else if (which == 2) {
                        runAllSourceTest();
                    } else {
                        int n = SourceHealth.restoreAll();
                        Ui.toast(this, "已恢复 " + n + " 个源");
                        showMine();
                    }
                });
    }

    private void runAllSourceTest() {
        Ui.toast(this, "正在检测洛雪渠道，请稍候…");
        Bg.run(SourceHealth::runManual, new Bg.Cb<List<SourceHealth.Result>>() {
            @Override public void ok(List<SourceHealth.Result> list) {
                if (isFinishing() || isDestroyed()) return;
                showMine();
                StringBuilder sb = new StringBuilder();
                for (SourceHealth.Result r : list) sb.append(r.toString()).append('\n');
                new AlertDialog.Builder(MainActivity.this).setTitle("洛雪渠道检测结果")
                        .setMessage(sb.length() == 0 ? "还没有洛雪渠道（导入落雪 .js 音源后才会出现）" : sb.toString().trim())
                        .setPositiveButton("知道了", null).show();
            }
            @Override public void fail(Exception e) {
                if (isFinishing() || isDestroyed()) return;
                Ui.toast(MainActivity.this, "检测失败：" + e.getMessage());
            }
        });
    }

    /* ---------------- 迷你条 ---------------- */

    private void refreshMini() {
        Player p = Player.get();
        Book b = p.book();
        if (b == null) {
            mini.setVisibility(View.GONE);
            return;
        }
        mini.setVisibility(View.VISIBLE);
        miniCover.load(b);
        miniTitle.setText(b.title);
        com.shiyin.app.model.Chapter c = p.chapter();
        miniSub.setText(c == null ? "" : c.title);
        int st = p.state();
        int icon;
        String desc;
        if (st == Player.LOADING) {
            icon = R.drawable.ic_mini_loading;
            desc = "正在加载";
        } else if (st == Player.PLAYING) {
            icon = R.drawable.ic_mini_pause;
            desc = "暂停";
        } else {
            icon = R.drawable.ic_mini_play;
            desc = "播放";
        }
        miniBtn.setImageResource(icon);
        miniBtn.setContentDescription(desc);
        miniBtn.setColorFilter(Ui.AMBER);
    }

    @Override
    public void onState(int state, String message) {
        refreshMini();
    }

    @Override
    public void onProgress(int positionMs, int durationMs) {
    }

    @Override
    public void onTrack(int index, com.shiyin.app.model.Chapter chapter) {
        refreshMini();
    }
}
