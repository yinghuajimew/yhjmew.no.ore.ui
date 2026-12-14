package yhjmew.no.ore.ui.cloud;

/**
 * 网盘操作失败。
 *
 * <p>带一个 {@link Reason}，因为三种情况对用户的提示完全不同：
 * 提取码错要用户重输，链接失效要用户重新获取，需要登录要引导去登录页。
 * 统一成一个「下载失败」会让用户完全不知道下一步该做什么。
 */
public class CloudException extends Exception {

    public enum Reason {
        /** 提取码错误或缺失 */
        BAD_PASSCODE,
        /** 分享被取消、过期，或 shareId 不存在 */
        LINK_GONE,
        /** 该操作需要登录，但当前没有凭证 */
        LOGIN_REQUIRED,
        /** 已登录但凭证过期 */
        CREDENTIAL_EXPIRED,
        /** 被限流，稍后重试可能成功 */
        RATE_LIMITED,
        /** 网络层面失败 */
        NETWORK,
        /** 返回内容解析不了（网盘改版时最常见） */
        PROTOCOL_CHANGED,
        /** 其它 */
        UNKNOWN
    }

    public final Reason reason;
    /** 给用户看的中文说明 */
    public final String message;
    /** 原始响应片段，排查用；不进日志 */
    private final String detail;

    public CloudException(Reason reason, String message) {
        this(reason, message, null);
    }

    public CloudException(Reason reason, String message, String detail) {
        super(message + (detail == null ? "" : " (" + detail + ")"));
        this.reason = reason;
        this.message = message;
        this.detail = detail;
    }

    public String detail() {
        return detail;
    }

    /** 是否值得自动重试一次 */
    public boolean retryable() {
        return reason == Reason.RATE_LIMITED || reason == Reason.NETWORK;
    }
}
