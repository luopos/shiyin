package com.shiyin.test;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import com.shiyin.app.MainActivity;
import com.shiyin.app.model.Book;
import com.shiyin.app.store.Prefs;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** Regression: removing a book from DetailActivity refreshes the shelf on return. */
public final class ShelfRefreshTest extends Instrumentation {
    private final StringBuilder results = new StringBuilder();

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        start();
    }

    private void check(boolean pass, String message) {
        if (!pass) throw new AssertionError(message);
        results.append("PASS ").append(message).append('\n');
        android.util.Log.i("ShiyinRegression", "PASS " + message);
    }

    private void main(Runnable action) { runOnMainSync(action); }

    private Book book(String id, String title) {
        Book b = new Book();
        b.id = id;
        b.source = "shelf_test";
        b.title = title;
        b.author = "测试作者";
        return b;
    }

    private boolean containsText(View view, String text) {
        if (view instanceof TextView && ((TextView) view).getText() != null
                && ((TextView) view).getText().toString().contains(text)) return true;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (containsText(group.getChildAt(i), text)) return true;
            }
        }
        return false;
    }

    @Override public void onStart() {
        Bundle out = new Bundle();
        try {
            // 与前面用例隔离：确保青少年模式关闭，否则书架会被白名单过滤掉。
            getTargetContext().getSharedPreferences("shiyin_kid", 0).edit().clear().commit();
            com.shiyin.app.kid.KidMode.init(getTargetContext());
            // 幂等：清掉上次失败可能残留的书架数据，否则 toggleShelf 会把已存在的书切掉。
            getTargetContext().getSharedPreferences("shiyin", 0).edit().remove("shelf").apply();
            Prefs.init(getTargetContext());
            final Book removed = book("shelf_remove", "即时移除测试书");
            final Book kept = book("shelf_keep", "保留测试书");
            Prefs.toggleShelf(removed);
            Prefs.toggleShelf(kept);

            final Activity[] launched = new Activity[1];
            Intent intent = new Intent(getTargetContext(), MainActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            launched[0] = startActivitySync(intent);
            check(launched[0] instanceof MainActivity, "MainActivity launched");
            final MainActivity activity = (MainActivity) launched[0];

            Field tabField = MainActivity.class.getDeclaredField("tab");
            tabField.setAccessible(true);
            tabField.setInt(activity, 1);
            Method showShelf = MainActivity.class.getDeclaredMethod("showShelf");
            showShelf.setAccessible(true);
            main(() -> {
                try { showShelf.invoke(activity); } catch (Exception e) { throw new RuntimeException(e); }
            });
            Field contentField = MainActivity.class.getDeclaredField("content");
            contentField.setAccessible(true);
            ViewGroup content = (ViewGroup) contentField.get(activity);
            check(containsText(content, "即时移除测试书"), "shelf initially contains the book");

            check(!Prefs.toggleShelf(removed), "book removed from persisted shelf");
            Method onResume = MainActivity.class.getDeclaredMethod("onResume");
            onResume.setAccessible(true);
            main(() -> {
                try { onResume.invoke(activity); } catch (Exception e) { throw new RuntimeException(e); }
            });
            check(!containsText(content, "即时移除测试书"), "removed book disappears immediately on resume");
            check(containsText(content, "保留测试书"), "other shelf books remain visible");

            Prefs.toggleShelf(kept);
            main(activity::finish);
            finish(0, out);
        } catch (Throwable failure) {
            out.putString("stream", results + "FAIL " + failure);
            finish(1, out);
        }
    }
}
