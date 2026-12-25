package com.shiyin.app.ui;

import android.content.Context;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.shiyin.app.model.Book;
import com.shiyin.app.source.Source;
import com.shiyin.app.source.SourceNames;
import com.shiyin.app.source.Sources;
import com.shiyin.app.util.Ui;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 按源分组的书单适配器。
 *
 * <p>搜索结果同时来自多个源时，每个源一个分区标题（源名 + 本数 + 「只看」按钮），
 * 标题下面是该源的书行。用户一眼能看出每本书来自哪个源，也能一键只看某一个源。
 */
public final class GroupedBookAdapter extends BaseAdapter {

    private static final int TYPE_HEADER = 0;
    private static final int TYPE_BOOK = 1;

    /** 分区标题点击回调：传入源 id，让界面切到该源。 */
    public interface OnHeaderAction {
        void onFilterSource(String sourceId);
    }

    private static final class Item {
        String headerSourceId = "";
        String headerTitle = "";
        int headerCount;
        Book book;
    }

    private final Context ctx;
    private final BookAdapter.OnPick onPick;
    private final OnHeaderAction onHeaderAction;
    private final List<Item> items = new ArrayList<>();

    public GroupedBookAdapter(Context ctx, BookAdapter.OnPick onPick, OnHeaderAction onHeaderAction) {
        this.ctx = ctx;
        this.onPick = onPick;
        this.onHeaderAction = onHeaderAction;
    }

    /**
     * 按源分组展示。顺序沿用传入列表里源首次出现的顺序（上游已按源优先级排好序）。
     *
     * @param books   已经过滤/排序好的结果
     * @param nameOf  源 id → 显示名（空串取默认显示名）
     */
    public void setGrouped(List<Book> books, Map<String, String> nameOf) {
        items.clear();
        if (books == null || books.isEmpty()) {
            notifyDataSetChanged();
            return;
        }
        Map<String, List<Book>> groups = new LinkedHashMap<>();
        for (Book book : books) {
            if (book == null) continue;
            String key = book.source == null ? "" : book.source;
            List<Book> list = groups.get(key);
            if (list == null) {
                list = new ArrayList<>();
                groups.put(key, list);
            }
            list.add(book);
        }
        for (Map.Entry<String, List<Book>> entry : groups.entrySet()) {
            Item header = new Item();
            header.headerSourceId = entry.getKey();
            String label = nameOf == null ? "" : nameOf.get(entry.getKey());
            if (label == null || label.length() == 0) {
                Source source = Sources.byId(entry.getKey());
                label = source == null ? "" : SourceNames.display(source);
            }
            if (label == null || label.length() == 0) label = entry.getKey();
            header.headerTitle = label;
            header.headerCount = entry.getValue().size();
            items.add(header);
            for (Book book : entry.getValue()) {
                Item row = new Item();
                row.book = book;
                items.add(row);
            }
        }
        notifyDataSetChanged();
    }

    public void clear() {
        items.clear();
        notifyDataSetChanged();
    }

    @Override public int getCount() { return items.size(); }
    @Override public Object getItem(int i) { return items.get(i).book; }
    @Override public long getItemId(int i) { return i; }
    @Override public int getItemViewType(int i) { return items.get(i).book == null ? TYPE_HEADER : TYPE_BOOK; }
    @Override public int getViewTypeCount() { return 2; }
    @Override public boolean isEnabled(int i) { return getItemViewType(i) == TYPE_BOOK; }
    @Override public boolean areAllItemsEnabled() { return false; }

    @Override
    public View getView(final int i, View convertView, ViewGroup parent) {
        final Item item = items.get(i);
        if (item.book == null) return header(item);

        final Book book = item.book;
        return Widgets.bookRow(ctx, book, new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (onPick != null) onPick.onPick(book, i);
            }
        });
    }

    private View header(final Item item) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(ctx, 20), Ui.dp(ctx, 14), Ui.dp(ctx, 20), Ui.dp(ctx, 8));
        row.setBackgroundColor(Ui.BG);

        TextView title = Ui.bold(ctx, item.headerTitle, 16f, Ui.TEXT);
        title.setMaxLines(1);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(title);

        TextView count = Ui.text(ctx, item.headerCount + " 本", 13f, Ui.DIM);
        row.addView(count);

        if (onHeaderAction != null) {
            TextView only = Ui.bold(ctx, "只看", 13f, Ui.AMBER);
            only.setGravity(Gravity.CENTER);
            only.setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 8), Ui.dp(ctx, 4), Ui.dp(ctx, 8));
            only.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    onHeaderAction.onFilterSource(item.headerSourceId);
                }
            });
            row.addView(only);
        }
        return row;
    }
}
