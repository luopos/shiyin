package com.shiyin.app.source;

import com.shiyin.app.model.Book;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 源注册表。
 *
 * <p>公开版不内置任何内容源：源全部来自用户自己添加的在线订阅
 * （见 {@link Subscriptions}），避免把第三方内容接口随安装包一起分发。
 *
 * <p>所有源始终按「订阅源（源1/源2/源3）在前、洛雪本地渠道在后」排序；被测试屏蔽的源
 * 不会出现在 {@link #all()} / {@link #searchable()}（首页、分类、搜索都不用它），
 * 设置页用 {@link #installed()} 看全部源（含被屏蔽的）以便恢复。
 */
public final class Sources {

    private static final Map<String, Source> MAP = new LinkedHashMap<>();
    private static final Set<String> SUBSCRIBED = new LinkedHashSet<>();
    private static final Set<String> LOCAL = new LinkedHashSet<>();

    private Sources() {
    }

    /** 用订阅结果替换所有订阅源；同 id 覆盖，并始终排在本地渠道之前。 */
    public static synchronized void setSubscriptions(List<Source> sources) {
        for (String id : new ArrayList<>(SUBSCRIBED)) MAP.remove(id);
        SUBSCRIBED.clear();
        if (sources == null) return;
        for (Source s : sources) {
            if (s == null) continue;
            SUBSCRIBED.add(s.id());
            MAP.put(s.id(), s);
        }
    }

    /** 注册 App 本地内容源；与在线订阅互相独立。 */
    public static synchronized void setLocalSources(List<Source> sources) {
        for (String id : new ArrayList<>(LOCAL)) MAP.remove(id);
        LOCAL.clear();
        if (sources == null) return;
        for (Source s : sources) {
            if (s == null) continue;
            LOCAL.add(s.id());
            MAP.put(s.id(), s);
        }
    }

    private static List<Source> rawOrdered() {
        List<Source> out = new ArrayList<>();
        for (String id : SUBSCRIBED) { Source s = MAP.get(id); if (s != null) out.add(s); }
        for (String id : LOCAL) {
            if (SUBSCRIBED.contains(id)) continue;
            Source s = MAP.get(id);
            if (s != null) out.add(s);
        }
        for (Source s : MAP.values()) if (!out.contains(s)) out.add(s);
        return out;
    }

    /** 已安装的订阅源 + 本地渠道（含被屏蔽的，按优先级排序）。 */
    public static synchronized List<Source> installed() {
        return rawOrdered();
    }

    /** 未屏蔽的内容源。 */
    public static synchronized List<Source> all() {
        List<Source> out = new ArrayList<>();
        for (Source s : rawOrdered()) if (!SourceHealth.isBlocked(s.id())) out.add(s);
        return out;
    }

    /** 没有注册的源返回 null（即使被屏蔽也能查到，供已缓存的书名解析来源名）。 */
    public static synchronized Source byId(String id) {
        return id == null ? null : MAP.get(id);
    }

    public static synchronized Source forBook(Book b) {
        return b == null ? null : byId(b.source);
    }

    /** 未屏蔽的内容源为空时视为没有可用内容源。 */
    public static synchronized boolean isEmpty() {
        return all().isEmpty();
    }

    /** 未屏蔽且可搜索的源。 */
    public static synchronized List<Source> searchable() {
        List<Source> out = new ArrayList<>();
        for (Source s : all()) if (s.searchable()) out.add(s);
        return out;
    }
}
