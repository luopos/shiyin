package com.shiyin.app.util;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 颜色、尺寸、圆角背景、Toast —— 全代码建 UI 要用的零碎。
 *
 * <p>设计令牌按 Apple HIG 组织：语义化命名（bg / label / accent / separator），
 * 浅色外观为默认。对比度按 WCAG AA 校过：正文 4.5:1 以上，大字号 3:1 以上。
 * 不要在业务代码里写死颜色，统一从这里取。
 */
public final class Ui {

    /* ---------------- 背景 ---------------- */

    /** 页面底色：暖白，比纯白柔和，长时间看不刺眼。 */
    public static final int BG = 0xFFF6F4EF;
    /** 卡片 / 顶栏 / 底栏：纯白。 */
    public static final int BG2 = 0xFFFFFFFF;
    /** 填充块：封面占位、未选中 chip、图标底。 */
    public static final int BG3 = 0xFFECE8E0;
    /** 分隔线 / 描边。 */
    public static final int STROKE = 0xFFE2DDD3;

    /* ---------------- 文字 ---------------- */

    /** 主文字（label），对白底 16.7:1。 */
    public static final int TEXT = 0xFF1C1C1E;
    /** 次文字（secondaryLabel），对白底 7.6:1。 */
    public static final int DIM = 0xFF4A4F57;
    /** 三级文字（tertiaryLabel），对白底 4.9:1，仍满足正文 AA。 */
    public static final int DIM2 = 0xFF6E737B;

    /* ---------------- 强调色 ---------------- */

    /** 主色（systemBlue 深一档，对白底 4.7:1）。保留 AMBER 名字兼容既有调用。 */
    public static final int AMBER = 0xFF0071E3;
    /** 主色别名。 */
    public static final int ACCENT = AMBER;
    /** 主色上的文字 / 图标。 */
    public static final int ON_ACCENT = 0xFFFFFFFF;
    /** 主色浅底（tinted button / chip 选中底）。 */
    public static final int ACCENT_SOFT = 0xFFE3EFFD;

    /** 成功 / 青少年模式标识（深绿，对白底 4.6:1）。 */
    public static final int TEAL = 0xFF0E7A5F;
    /** 错误 / 危险（对白底 4.9:1）。 */
    public static final int RED = 0xFFD93025;

    /* ---------------- 儿童向点缀色（只做色块底，不做小字前景） ---------------- */

    public static final int WARM = 0xFFFF9500;
    public static final int MINT = 0xFF34C759;
    public static final int GRAPE = 0xFFAF52DE;
    public static final int ROSE = 0xFFFF375F;
    public static final int SUN = 0xFFFFC83D;
    public static final int SKY = 0xFF32ADE6;

    /** 青少年模式提示条底色。 */
    public static final int KID_BG = 0xFFE4F3EA;
    /** 分类入口卡片底色（4 色轮换）。 */
    public static final int[] TINTS = {
            0xFFE3EFFD, 0xFFE4F3EA, 0xFFFFF0DB, 0xFFF2E8FD,
    };
    public static final int[] TINT_INK = {
            0xFF0B4F9E, 0xFF0E5F49, 0xFF9A4B00, 0xFF5E2A9E,
    };

    private Ui() {
    }

    public static int dp(Context c, float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                c.getResources().getDisplayMetrics());
    }

    public static int sp(Context c, float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v,
                c.getResources().getDisplayMetrics());
    }

    /** 圆角纯色背景。 */
    public static GradientDrawable round(int color, float radiusDp, Context c) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(c, radiusDp));
        return d;
    }

    /** 圆角描边背景。 */
    public static GradientDrawable roundStroke(int fill, int strokeColor, float radiusDp,
                                               float strokeDp, Context c) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(c, radiusDp));
        d.setStroke(dp(c, strokeDp), strokeColor);
        return d;
    }

    /** 顶部/底部圆角。 */
    public static GradientDrawable roundTop(int color, float radiusDp, Context c) {
        float r = dp(c, radiusDp);
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        return d;
    }

    public static TextView text(Context c, String s, float sizeSp, int color) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sizeSp);
        t.setTextColor(color);
        return t;
    }

    public static TextView bold(Context c, String s, float sizeSp, int color) {
        TextView t = text(c, s, sizeSp, color);
        t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
        return t;
    }

    /**
     * 矢量图标。emoji 在不同 ROM / 字体版本上会缺字或变成豆腐块，
     * 界面图标统一走 drawable + tint，不依赖系统 emoji 字体。
     *
     * @param resId  矢量 drawable 资源
     * @param sizeDp 图标边长（dp）
     * @param tint   着色（未选中/选中由调用方切换）
     */
    public static android.widget.ImageView icon(Context c, int resId, float sizeDp, int tint) {
        android.widget.ImageView iv = new android.widget.ImageView(c);
        iv.setImageResource(resId);
        iv.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        iv.setColorFilter(tint);
        iv.setLayoutParams(new ViewGroup.LayoutParams(dp(c, sizeDp), dp(c, sizeDp)));
        return iv;
    }

    public static View spacer(Context c, int hDp) {
        View v = new View(c);
        v.setLayoutParams(new ViewGroup.LayoutParams(1, dp(c, hDp)));
        return v;
    }

    public static View hline(Context c, int color) {
        View v = new View(c);
        v.setBackgroundColor(color);
        v.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(c, 0.5f))));
        return v;
    }

    public static void toast(Context c, String s) {
        if (c == null || s == null) return;
        Toast.makeText(c.getApplicationContext(), s, Toast.LENGTH_SHORT).show();
    }

    /** 从 #RRGGBB 解析，失败给 fallback。 */
    public static int parseColor(String s, int fallback) {
        try {
            return Color.parseColor(s);
        } catch (Exception e) {
            return fallback;
        }
    }

    /** 把秒数格式化成 mm:ss / h:mm:ss。 */
    public static String time(int seconds) {
        if (seconds < 0) seconds = 0;
        int h = seconds / 3600;
        int m = (seconds % 3600) / 60;
        int s = seconds % 60;
        if (h > 0) return String.format("%d:%02d:%02d", h, m, s);
        return String.format("%02d:%02d", m, s);
    }

    /** 毫秒版。 */
    public static String timeMs(int ms) {
        return time(ms / 1000);
    }
}
