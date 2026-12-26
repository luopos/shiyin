package com.shiyin.app.model;

import java.io.Serializable;

/** 统一的书籍结构，所有源都归一化到这里。 */
public class Book implements Serializable {
    private static final long serialVersionUID = 1L;

    public String id = "";
    public String source = "";     // lrts / kuwo / tingyou / podcast / kwts
    public String title = "";
    public String author = "";
    public String narrator = "";
    public String cover = "";
    public String desc = "";
    public String status = "";
    public int songNum = 0;
    public float rating = 0f;
    public String listeners = "";
    /** 源内部用的详情地址（有的源是 URL，有的是自定义 scheme） */
    public String bookUrl = "";
    /**
     * 是否是「儿童关键词」取回来的书（只对没有分类树的洛雪渠道有意义）。
     * 不落盘，仅在同一次会话里告诉青少年模式：这本书来自儿童关键词，标题也过了黑名单，可以放行。
     */
    public transient boolean kidSafe = false;
    /**
     * 洛雪候选切换产生的独立缓存身份。UI 仍按 source+id 管理书架，
     * 这个稳定身份用于在 lx_kw/lx_qq/lx_wy 等候选间认出同一本已收藏的专辑。
     */
    public transient String shelfKey = "";

    public Book() {
    }

    public Book(String source, String id, String title) {
        this.source = source;
        this.id = id;
        this.title = title;
    }

    public boolean valid() {
        return title != null && title.length() > 0;
    }

    @Override
    public String toString() {
        return title + "[" + source + ":" + id + "]";
    }
}
