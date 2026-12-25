package com.shiyin.test;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ListView;
import android.widget.TextView;

import com.shiyin.app.model.Book;
import com.shiyin.app.ui.GroupedBookAdapter;
import com.shiyin.app.ui.SearchActivity;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 搜索结果按源分组：分区头、行类型、只看回调，以及 SearchActivity 实际挂载分组适配器。 */
public final class SearchGroupedTest extends Instrumentation {
    private final StringBuilder results = new StringBuilder();

    private void check(boolean pass, String name) {
        if (!pass) throw new AssertionError(name);
        results.append("PASS ").append(name).append('\n');
        android.util.Log.i("SearchGroupedTest", "PASS " + name);
    }

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        start();
    }

    private static ListView findListView(View root) {
        if (root instanceof ListView) return (ListView) root;
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                ListView found = findListView(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private static TextView findText(View root, String text) {
        if (root instanceof TextView && ((TextView) root).getText().toString().contains(text)) {
            return (TextView) root;
        }
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView found = findText(group.getChildAt(i), text);
                if (found != null) return found;
            }
        }
        return null;
    }

    @Override public void onStart() {
        super.onStart();
        Bundle out = new Bundle();
        Activity launched = null;
        try {
            final List<Book> books = new ArrayList<>();
            books.add(new Book("lrts", "1", "三体 有声书"));
            books.add(new Book("lx_kw", "2", "三体 广播剧"));
            books.add(new Book("lrts", "3", "三体前传"));
            books.add(new Book("kuwo", "4", "三体 评书"));

            final GroupedBookAdapter[] holder = new GroupedBookAdapter[1];
            final String[] filtered = {""};
            final Map<String, String> names = new LinkedHashMap<>();
            names.put("lrts", "懒人听书");
            names.put("kuwo", "酷我");
            runOnMainSync(new Runnable() {
                @Override public void run() {
                    GroupedBookAdapter adapter = new GroupedBookAdapter(
                            getTargetContext(), null, new GroupedBookAdapter.OnHeaderAction() {
                        @Override public void onFilterSource(String sourceId) {
                            filtered[0] = sourceId;
                        }
                    });
                    holder[0] = adapter;
                    adapter.setGrouped(books, names);
                }
            });
            final GroupedBookAdapter adapter = holder[0];

            // 3 个分区头 + 4 本书行
            check(adapter.getCount() == 7, "按源分组后条目数 = 书数 + 分区数 (实际 " + adapter.getCount() + ")");
            check(adapter.getItemViewType(0) != adapter.getItemViewType(1),
                    "首行是源分区头，其后是该源的书行");
            check(!adapter.isEnabled(0) && adapter.isEnabled(1), "分区头不可点击，书行可点击");
            final View[] headerViews = new View[2];
            runOnMainSync(new Runnable() {
                @Override public void run() {
                    headerViews[0] = adapter.getView(0, null, null);
                    headerViews[1] = adapter.getView(3, null, null);
                }
            });
            check(findText(headerViews[0], "懒人听书") != null && findText(headerViews[0], "2 本") != null,
                    "传入源名映射时分区头显示友好源名与本数");
            check(findText(headerViews[1], "酷我") != null && findText(headerViews[1], "1 本") != null,
                    "洛雪渠道分区头使用对应平台短名并显示命中数");
            TextView only = findText(headerViews[1], "只看");
            check(only != null, "分区头带「只看」按钮");
            runOnMainSync(new Runnable() {
                @Override public void run() { only.performClick(); }
            });
            check("lx_kw".equals(filtered[0]), "点击「只看」回调传出对应源 id (实际 " + filtered[0] + ")");

            // 真实 SearchActivity 挂载的应是 GroupedBookAdapter
            Intent intent = new Intent();
            intent.setClassName(getTargetContext(), "com.shiyin.app.ui.SearchActivity");
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            launched = startActivitySync(intent);
            final ListView lv = findListView(launched.getWindow().getDecorView());
            check(lv != null && lv.getAdapter() instanceof GroupedBookAdapter,
                    "SearchActivity 结果列表已接入按源分组适配器");

            results.append("OK ").append(results.toString().split("\n").length).append(" assertions\n");
            finish(0, out);
        } catch (Throwable failure) {
            out.putString("stream", results.toString() + "FAIL " + failure);
            android.util.Log.e("SearchGroupedTest", "FAIL", failure);
            finish(-1, out);
        }
    }
}
