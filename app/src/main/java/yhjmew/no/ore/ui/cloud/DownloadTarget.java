package yhjmew.no.ore.ui.cloud;

/**
 * 解析出来的下载目标。
 *
 * <p>{@code url} 是有时效的直链，通常几小时。{@code expiresAt} 为 0 表示
 * 网盘没告诉我们，那就只能等下载失败时重新解析。
 *
 * <p>{@code headers} 里是下载时必须带的请求头。夸克这类会校验 Referer 和 UA，
 * 少了会被 403 —— 这些头不能靠猜，必须由 Provider 按当时的响应给出。
 */
public final class DownloadTarget {

    public final String url;
    public final long expiresAt;
    private final java.util.Map<String, String> headers;

    public DownloadTarget(String url, long expiresAt, java.util.Map<String, String> headers) {
        this.url = url;
        this.expiresAt = expiresAt;
        this.headers = headers == null
                ? new java.util.HashMap<String, String>()
                : new java.util.HashMap<String, String>(headers);
    }

    public java.util.Map<String, String> headers() {
        return new java.util.HashMap<String, String>(headers);
    }

    public boolean expired() {
        return expiresAt > 0 && System.currentTimeMillis() >= expiresAt;
    }
}
