package yhjmew.no.ore.ui.cloud;

import java.util.HashMap;
import java.util.Map;

/**
 * 一次分享会话。
 *
 * <p>各家需要的字段不一样（夸克要 stoken，123 只要 shareKey），所以用
 * 一个元数据表存差异部分，避免为了三家各造一个子类。
 *
 * <p>会话是不可变的：list / resolve 都可能因为凭证过期而要求重建会话，
 * 那时由 Provider 返回新实例，而不是就地改这个对象的字段。
 */
public final class ShareSession {

    public final CloudLink.Platform platform;
    public final String shareId;
    /** 分享标题，列表页顶栏用 */
    public final String title;
    /** 根目录 ID；各家默认值不同，夸克是空串，123 是 "0" */
    public final String rootId;

    private final Map<String, String> meta;

    public ShareSession(CloudLink.Platform platform, String shareId,
                        String title, String rootId, Map<String, String> meta) {
        this.platform = platform;
        this.shareId = shareId;
        this.title = title;
        this.rootId = rootId;
        this.meta = meta == null ? new HashMap<String, String>() : new HashMap<String, String>(meta);
    }

    public String get(String key) {
        String v = meta.get(key);
        return v == null ? "" : v;
    }

    public Map<String, String> meta() {
        return new HashMap<String, String>(meta);
    }

    /** 复制一份并替换若干字段，用于凭证刷新后重建 */
    public ShareSession with(String key, String value) {
        Map<String, String> next = new HashMap<String, String>(meta);
        next.put(key, value);
        return new ShareSession(platform, shareId, title, rootId, next);
    }
}
