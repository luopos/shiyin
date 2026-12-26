package com.shiyin.app.ui;

import android.content.Context;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.shiyin.app.R;
import com.shiyin.app.model.Book;
import com.shiyin.app.source.Source;
import com.shiyin.app.source.Sources;
import com.shiyin.app.util.ImgView;
import com.shiyin.app.util.Ui;

/**
 * 全代码建 UI 的零件库：书卡、书行、标题、标签、精选卡、入口卡。
 *
 * <p>尺寸与字号按 Apple HIG 校过：可点区域最小 44×44dp，正文 15-17sp，
 * 标题 20-28sp，圆角跟随卡片层级（小圆角 12 / 卡片 18 / 胶囊 24）。
 */
public final class Widgets {

    /** 横向滚动里书卡的默认宽度（触控目标 112×180 左右，儿童也好点）。 */
    public static final int CARD_W = 112;

    private Widgets() {
    }

    /* ---------------- 封面 ---------------- */

    public static ImgView cover(Context c, String url, int wDp, int hDp, float radius) {
        ImgView iv = new ImgView(c);
        iv.radius(radius);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                Ui.dp(c, wDp), Ui.dp(c, hDp));
        iv.setLayoutParams(lp);
        iv.load(url);
        return iv;
    }

    /* ---------------- 竖版书卡（横向滚动里用） ---------------- */

    public static View bookCard(Context c, Book b, int widthDp, View.OnClickListener onClick) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setLayoutParams(new ViewGroup.LayoutParams(
                Ui.dp(c, widthDp), ViewGroup.LayoutParams.WRAP_CONTENT));
        box.setPadding(Ui.dp(c, 4), Ui.dp(c, 4), Ui.dp(c, 4), Ui.dp(c, 4));
        box.setOnClickListener(onClick);
        box.setClickable(true);
        box.setContentDescription(b.title);

        ImgView iv = new ImgView(c);
        iv.radius(14);
        iv.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(c, widthDp * 1.34f)));
        iv.load(b.cover);
        box.addView(iv);

        TextView t = Ui.text(c, b.title, 14f, Ui.TEXT);
        t.setMaxLines(2);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setLineSpacing(Ui.dp(c, 1), 1f);
        t.setPadding(Ui.dp(c, 2), Ui.dp(c, 8), Ui.dp(c, 2), 0);
        box.addView(t);

        String sub = b.narrator.length() > 0 ? b.narrator : b.author;
        if (sub.length() > 0) {
            TextView s = Ui.text(c, sub, 11.5f, Ui.DIM2);
            s.setMaxLines(1);
            s.setEllipsize(TextUtils.TruncateAt.END);
            s.setPadding(Ui.dp(c, 2), Ui.dp(c, 2), Ui.dp(c, 2), 0);
            box.addView(s);
        }
        return box;
    }

    /* ---------------- 今日精选（大卡） ---------------- */

    /**
     * 首页顶部的大卡：封面 + 标签 + 标题 + 作者 + 「立即收听」。
     * 一个页面只放一张，用来给儿童内容一个明确的视觉入口。
     */
    public static View featureCard(Context c, Book b, String eyebrow,
                                   View.OnClickListener onClick) {
        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(Ui.dp(c, 14), Ui.dp(c, 14), Ui.dp(c, 14), Ui.dp(c, 14));
        card.setBackground(Ui.roundStroke(Ui.BG2, Ui.STROKE, 22, 1, c));
        card.setOnClickListener(onClick);
        card.setClickable(true);
        card.setContentDescription("精选：" + b.title);

        ImgView iv = new ImgView(c);
        iv.radius(16);
        iv.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(c, 100), Ui.dp(c, 132)));
        iv.load(b.cover);
        card.addView(iv);

        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.leftMargin = Ui.dp(c, 14);
        col.setLayoutParams(clp);

        if (eyebrow != null && eyebrow.length() > 0) {
            TextView tag = Ui.bold(c, eyebrow, 11.5f, Ui.AMBER);
            tag.setPadding(Ui.dp(c, 9), Ui.dp(c, 4), Ui.dp(c, 9), Ui.dp(c, 4));
            tag.setBackground(Ui.round(Ui.ACCENT_SOFT, 10, c));
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.bottomMargin = Ui.dp(c, 8);
            tag.setLayoutParams(tlp);
            col.addView(tag);
        }

        TextView title = Ui.bold(c, b.title, 19f, Ui.TEXT);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setLineSpacing(Ui.dp(c, 2), 1f);
        col.addView(title);

        String sub = join(b.narrator, b.author);
        if (sub.length() > 0) {
            TextView s = Ui.text(c, sub, 13f, Ui.DIM);
            s.setMaxLines(1);
            s.setEllipsize(TextUtils.TruncateAt.END);
            s.setPadding(0, Ui.dp(c, 4), 0, 0);
            col.addView(s);
        }

        TextView go = Ui.bold(c, "▶  立即收听", 13.5f, Ui.ON_ACCENT);
        go.setGravity(Gravity.CENTER);
        go.setPadding(Ui.dp(c, 14), Ui.dp(c, 9), Ui.dp(c, 16), Ui.dp(c, 9));
        go.setBackground(Ui.round(Ui.AMBER, 22, c));
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        glp.topMargin = Ui.dp(c, 10);
        go.setLayoutParams(glp);
        col.addView(go);

        card.addView(col);
        return card;
    }

    /* ---------------- 分类入口卡（两列网格里用） ---------------- */

    public static View entryCard(Context c, int iconRes, String title, String sub,
                                 int tintBg, int tintInk, View.OnClickListener onClick) {
        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(Ui.dp(c, 12), Ui.dp(c, 12), Ui.dp(c, 12), Ui.dp(c, 12));
        card.setBackground(Ui.round(tintBg, 18, c));
        card.setMinimumHeight(Ui.dp(c, 64));
        card.setOnClickListener(onClick);
        card.setClickable(true);
        card.setContentDescription(title);

        ImageView ic = Ui.icon(c, iconRes, 26, tintInk);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(Ui.dp(c, 32),
                Ui.dp(c, 32));
        ic.setLayoutParams(ilp);
        card.addView(ic);

        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.leftMargin = Ui.dp(c, 8);
        col.setLayoutParams(clp);

        TextView t = Ui.bold(c, title, 15f, tintInk);
        t.setMaxLines(1);
        t.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(t);

        if (sub != null && sub.length() > 0) {
            TextView s = Ui.text(c, sub, 11.5f, tintInk);
            s.setAlpha(0.75f);
            s.setMaxLines(1);
            s.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(s);
        }
        card.addView(col);
        return card;
    }

    /* ---------------- 横版书行（列表里用） ---------------- */

    /**
     * 搜索历史行：只有关键词，没有封面。
     *
     * <p>历史项不是书目，之前复用 {@link #bookRow} 会占一个 58x77 的封面位、
     * 显示成空白方块。这里改成放大镜图标 + 关键词，语义和视觉都对齐。
     */
    public static View historyRow(Context c, String keyword, View.OnClickListener onClick) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(Ui.dp(c, 52));
        row.setPadding(Ui.dp(c, 20), Ui.dp(c, 12), Ui.dp(c, 20), Ui.dp(c, 12));
        row.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        row.setClickable(true);
        row.setOnClickListener(onClick);
        row.setBackground(ripple(Ui.BG));

        ImageView icon = Ui.icon(c, R.drawable.ic_search, 18, Ui.DIM2);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(Ui.dp(c, 24),
                Ui.dp(c, 24));
        icon.setLayoutParams(ilp);
        row.addView(icon);

        TextView t = Ui.text(c, keyword, 15.5f, Ui.TEXT);
        t.setMaxLines(1);
        t.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.leftMargin = Ui.dp(c, 8);
        t.setLayoutParams(lp);
        row.addView(t);

        TextView arrow = Ui.text(c, "\u203A", 18f, Ui.DIM2);
        row.addView(arrow);
        return row;
    }

    public static View bookRow(Context c, Book b, View.OnClickListener onClick) {
        return bookRow(c, b, onClick, true);
    }

    /** showSource=false 用于首页综合推荐：不暴露「源1/源2」这类内部来源编号。 */
    public static View bookRow(Context c, Book b, View.OnClickListener onClick, boolean showSource) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(Ui.dp(c, 76));
        row.setPadding(Ui.dp(c, 20), Ui.dp(c, 10), Ui.dp(c, 20), Ui.dp(c, 10));
        row.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        row.setClickable(true);
        row.setOnClickListener(onClick);
        row.setBackground(ripple(Ui.BG));

        ImgView iv = new ImgView(c);
        iv.radius(12);
        iv.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(c, 62), Ui.dp(c, 82)));
        iv.load(b.cover);
        row.addView(iv);

        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.leftMargin = Ui.dp(c, 14);
        col.setLayoutParams(clp);

        TextView t = Ui.text(c, b.title, 16f, Ui.TEXT);
        t.setMaxLines(2);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setLineSpacing(Ui.dp(c, 1), 1f);
        col.addView(t);

        String line2 = join(b.narrator, b.author);
        if (line2.length() > 0) {
            TextView s = Ui.text(c, line2, 13f, Ui.DIM);
            s.setMaxLines(1);
            s.setEllipsize(TextUtils.TruncateAt.END);
            s.setPadding(0, Ui.dp(c, 4), 0, 0);
            col.addView(s);
        }

        String line3 = join(b.status, showSource ? srcName(b.source) : "");
        if (com.shiyin.app.store.Prefs.offlineBook(b.source, b.id) != null) {
            line3 = line3.length() == 0 ? "已离线" : line3 + " · 已离线";
        }
        if (line3.length() > 0) {
            TextView s = Ui.text(c, line3, 12f, Ui.DIM2);
            s.setMaxLines(1);
            s.setPadding(0, Ui.dp(c, 3), 0, 0);
            col.addView(s);
        }
        row.addView(col);
        return row;
    }

    private static String join(String a, String b) {
        String x = a == null ? "" : a.trim();
        String y = b == null ? "" : b.trim();
        if (x.length() > 0 && y.length() > 0) return x + " · " + y;
        return x.length() > 0 ? x : y;
    }

    public static String srcName(String id) {
        try {
            Source s = Sources.byId(id);
            return s == null ? "" : s.name();
        } catch (Exception e) {
            return "";
        }
    }

    /* ---------------- 区块标题 ---------------- */

    /**
     * 区块标题：大标题（title2 级，20sp 粗体）+ 可选的右侧动作。
     * 去掉了旧版的左侧色条 —— Apple 用字号与留白建立层级，不靠装饰条。
     */
    public static View sectionHeader(Context c, String title, String action,
                                     View.OnClickListener onAction) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(Ui.dp(c, 44));
        row.setPadding(Ui.dp(c, 20), Ui.dp(c, 20), Ui.dp(c, 20), Ui.dp(c, 6));

        TextView t = Ui.bold(c, title, 20f, Ui.TEXT);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        t.setLayoutParams(tlp);
        row.addView(t);

        if (action != null) {
            TextView a = Ui.bold(c, action, 14f, Ui.AMBER);
            a.setPadding(Ui.dp(c, 12), Ui.dp(c, 10), 0, Ui.dp(c, 10));
            a.setOnClickListener(onAction);
            row.addView(a);
        }
        return row;
    }

    /* ---------------- 横向滚动容器 ---------------- */

    public static HorizontalScrollView hscroll(Context c, View content) {
        HorizontalScrollView h = new HorizontalScrollView(c);
        h.setHorizontalScrollBarEnabled(false);
        h.setClipToPadding(false);
        h.setPadding(Ui.dp(c, 16), 0, Ui.dp(c, 16), 0);
        h.addView(content);
        return h;
    }

    public static LinearLayout hbox(Context c) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.HORIZONTAL);
        return box;
    }

    /* ---------------- 标签 chip ---------------- */

    public static TextView chip(Context c, String text, boolean selected,
                                View.OnClickListener onClick) {
        TextView t = Ui.text(c, text, 14f, selected ? Ui.ON_ACCENT : Ui.TEXT);
        t.setGravity(Gravity.CENTER);
        t.setPadding(Ui.dp(c, 16), Ui.dp(c, 9), Ui.dp(c, 16), Ui.dp(c, 9));
        t.setBackground(selected ? Ui.round(Ui.AMBER, 20, c)
                : Ui.roundStroke(Ui.BG2, Ui.STROKE, 20, 1, c));
        if (selected) t.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = Ui.dp(c, 8);
        t.setLayoutParams(lp);
        t.setOnClickListener(onClick);
        return t;
    }

    /** 切换 chip 的选中态（颜色、字重、背景一起换，不能只靠颜色区分）。 */
    public static void setChipSelected(TextView t, boolean selected) {
        t.setTextColor(selected ? Ui.ON_ACCENT : Ui.TEXT);
        t.setTypeface(selected ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        t.setBackground(selected ? Ui.round(Ui.AMBER, 20, t.getContext())
                : Ui.roundStroke(Ui.BG2, Ui.STROKE, 20, 1, t.getContext()));
    }

    /* ---------------- 按钮 ---------------- */

    public static TextView button(Context c, String text, boolean primary,
                                  View.OnClickListener onClick) {
        TextView t = Ui.bold(c, text, 15.5f, primary ? Ui.ON_ACCENT : Ui.AMBER);
        t.setGravity(Gravity.CENTER);
        t.setMinimumHeight(Ui.dp(c, 48));
        t.setMinimumWidth(Ui.dp(c, 88));
        t.setPadding(Ui.dp(c, 22), Ui.dp(c, 12), Ui.dp(c, 22), Ui.dp(c, 12));
        t.setBackground(primary ? Ui.round(Ui.AMBER, 24, c)
                : Ui.round(Ui.ACCENT_SOFT, 24, c));
        t.setOnClickListener(onClick);
        return t;
    }

    /* ---------------- 杂项 ---------------- */

    public static android.graphics.drawable.Drawable ripple(int color) {
        return new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x14000000),
                new android.graphics.drawable.ColorDrawable(color), null);
    }

    public static LinearLayout vbox(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    public static LinearLayout fill(Context c, View v) {
        LinearLayout l = vbox(c);
        l.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        l.addView(v, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return l;
    }

    public static TextView empty(Context c, String msg) {
        TextView t = Ui.text(c, msg, 15f, Ui.DIM2);
        t.setGravity(Gravity.CENTER);
        t.setLineSpacing(Ui.dp(c, 4), 1f);
        t.setPadding(Ui.dp(c, 28), Ui.dp(c, 60), Ui.dp(c, 28), Ui.dp(c, 60));
        return t;
    }

    public static TextView loading(Context c, String msg) {
        TextView t = Ui.text(c, msg, 15f, Ui.DIM);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, Ui.dp(c, 60), 0, Ui.dp(c, 60));
        return t;
    }
}
