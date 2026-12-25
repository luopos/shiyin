package com.shiyin.app.source;

import com.shiyin.app.model.Book;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 搜索结果的本地过滤与排序：只按书名匹配，按源优先级展示。 */
public final class SearchMatch {

    private SearchMatch() {
    }

    /** 只匹配书名：书名归一化后包含关键词归一化结果才算命中。 */
    public static boolean matchesTitle(String title, String keyword) {
        String k = norm(keyword);
        if (k.length() == 0) return true;
        String t = norm(title);
        return t.contains(k);
    }

    /** 只按书名过滤掉不相关结果。 */
    public static List<Book> filterTitle(String keyword, List<Book> books) {
        List<Book> out = new ArrayList<>();
        if (books == null) return out;
        for (Book b : books) {
            if (b == null) continue;
            if (matchesTitle(b.title, keyword)) out.add(b);
        }
        return out;
    }

    /**
     * 按源优先级稳定排序：排在前面的源（订阅源 源1/源2/源3）结果优先展示；
     * 同一源内保留原有顺序（洛雪渠道已做过精准排序）。
     */
    public static List<Book> sortBySourceOrder(List<Book> books, List<String> sourceOrder) {
        final List<Book> copy = books == null ? new ArrayList<>() : new ArrayList<>(books);
        final Map<String, Integer> rank = new HashMap<>();
        if (sourceOrder != null) {
            for (int i = 0; i < sourceOrder.size(); i++) {
                String id = sourceOrder.get(i);
                if (id != null && !rank.containsKey(id)) rank.put(id, i);
            }
        }
        Collections.sort(copy, new Comparator<Book>() {
            @Override public int compare(Book a, Book b) {
                int ra = rank.getOrDefault(a == null ? null : a.source, Integer.MAX_VALUE);
                int rb = rank.getOrDefault(b == null ? null : b.source, Integer.MAX_VALUE);
                return Integer.compare(ra, rb);
            }
        });
        return copy;
    }

    /** 书名号、空格、标点、大小写差异不参与比较。 */
    public static String norm(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = Character.toLowerCase(s.charAt(i));
            if (Character.isLetterOrDigit(c)) sb.append(c);
        }
        return sb.toString();
    }

    public static List<String> idsOf(List<Source> sources) {
        List<String> out = new ArrayList<>();
        if (sources != null) {
            for (Source s : sources) if (s != null) out.add(s.id());
        }
        return out;
    }
}
