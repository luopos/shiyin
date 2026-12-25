package com.shiyin.app.source;

import com.shiyin.app.lx.LxPlatformSearch;

/**
 * 源的显示名。
 *
 * <p>订阅里配的 {@code name} 常常是「源1 / 源2 / 源3」这种编号，对用户没有信息量。
 * 这里按源 id 推断一个可读的名字：认识的内置 id 直接给中文名，
 * 其余用 {@code desc} 的第一段，再不行才回落到订阅里的名字。
 */
public final class SourceNames {

    private SourceNames() {
    }

    /** 内置源的友好名。 */
    private static String friendlyId(String id) {
        if (id == null) return "";
        if ("lrts".equals(id)) return "懒人听书";
        if ("kuwo".equals(id)) return "酷我";
        if ("tingyou".equals(id)) return "听友听书";
        if ("podcast".equals(id)) return "播客";
        return "";
    }

    /** 渠道短名（洛雪渠道：酷我 / QQ音乐 …）。 */
    private static String channelName(String id) {
        if (id == null || !id.startsWith("lx_")) return "";
        return LxPlatformSearch.shortLabel(id.substring(3));
    }

    /**
     * 展示用名字：订阅配置的名字若只是编号（如「源3」），换成可读的名字。
     *
     * @param source 源
     * @return 非空的名字
     */
    public static String display(Source source) {
        if (source == null) return "";
        String id = source.id();
        String name = source.name();
        String channel = channelName(id);
        if (channel.length() > 0) return channel;
        String friendly = friendlyId(id);
        if (friendly.length() > 0) return friendly;
        if (isPlaceholder(name)) {
            String desc = source.desc();
            if (desc != null && desc.length() > 0) {
                int cut = desc.indexOf('\n');
                String head = cut > 0 ? desc.substring(0, cut) : desc;
                head = head.trim();
                if (head.length() > 0 && head.length() <= 12) return head;
            }
            return friendlyFromId(id);
        }
        return name;
    }

    /** 「源1」「源2」「源3」这类纯编号名。 */
    private static boolean isPlaceholder(String name) {
        if (name == null) return true;
        String trimmed = name.trim();
        if (trimmed.length() < 2) return true;
        if (trimmed.charAt(0) != '源') return false;
        for (int i = 1; i < trimmed.length(); i++) {
            if (!Character.isDigit(trimmed.charAt(i))) return false;
        }
        return true;
    }

    /** 编号名时的兜底：把 id 转成可读文字，至少能区分不同源。 */
    private static String friendlyFromId(String id) {
        if (id == null || id.length() == 0) return "内容源";
        String cleaned = id.replace('_', ' ').trim();
        return cleaned.length() == 0 ? "内容源" : cleaned;
    }
}
