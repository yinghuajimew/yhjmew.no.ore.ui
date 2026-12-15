package yhjmew.no.ore.ui.cloud;

import android.content.Context;

import java.util.ArrayList;
import java.util.List;

/**
 * 网盘分享的入口层。
 *
 * <p>职责边界：{@code VersionRepo} 在 download 包，不该直接依赖 cloud 包的
 * Provider 实现；cloud 包也不该知道版本源的存在。两边只依赖这一个入口。
 *
 * <p>为什么拆成「列出」和「取直链」两步：分享里可能有好几个候选文件
 * （见 {@link CloudFileFilter}），让用户看到并自己挑比替他猜更可靠 ——
 * 猜错了要下 700MB 才发现不对。另外「需要登录」是可以补救的失败，
 * 调用方拿到原因后能引导用户去登，而不是直接报错了事。
 */
public final class CloudMirrorResolver {

    private static CredentialStore store;

    private CloudMirrorResolver() {
    }

    /** 在 Application 或主 Activity 启动时调一次 */
    public static synchronized void init(Context context) {
        if (store == null && context != null) {
            store = new CredentialStore(context.getApplicationContext());
        }
    }

    public static synchronized CredentialStore store() {
        return store;
    }

    /** 按平台取对应 Provider */
    public static CloudProvider providerFor(CloudLink.Platform platform) {
        switch (platform) {
            case QUARK:
                return new QuarkProvider(store);
            case UC:
                return new UcProvider(store);
            case PAN123:
                // 123 网盘已下线：它下载别人分享的文件要收费，这个不接受。
                // 链接解析照旧保留（版本源里还有 123 的地址），
                // 但不再提供可用的下载实现 —— 上层会提示「暂不支持」。
                return null;
            case GUANGYA:
                // 光鸭已下线：网页端非会员下载有大小限制（实测大包直接回
                // code=254「网页端非会员下载文件大小超过限制」），
                // 要下载得开会员或用客户端。这个不接受，直接拿掉。
                return null;
            default:
                return null;
        }
    }

    /** 列出结果：要么拿到候选文件，要么拿到原因 */
    public static final class Listing {
        public final CloudLink link;
        public final ShareSession session;
        /** 已展开、已按优先级排序、已排除 .apks */
        public final List<CloudEntry> files;
        /** 失败原因；成功时为 null */
        public final String error;
        /** 失败原因归类，调用方可据此引导登录 */
        public final CloudException.Reason reason;
        /** 技术细节 */
        public final String detail;

        private Listing(CloudLink link, ShareSession session, List<CloudEntry> files,
                        String error, CloudException.Reason reason, String detail) {
            this.link = link;
            this.session = session;
            this.files = files;
            this.error = error;
            this.reason = reason;
            this.detail = detail;
        }

        public boolean ok() {
            return error == null && files != null && !files.isEmpty();
        }

        public boolean needsLogin() {
            return reason == CloudException.Reason.LOGIN_REQUIRED
                    || reason == CloudException.Reason.CREDENTIAL_EXPIRED;
        }
    }

    /**
     * 打开分享并展开目录。
     *
     * <p>列目录：夸克/UC/光鸭在游客身份下都能列，所以这一步通常不会因为
     * 没登录而失败；真正需要登录的是取直链。
     */
    public static Listing open(CloudLink link) {
        if (link == null) {
            return new Listing(null, null, null, "链接为空", CloudException.Reason.UNKNOWN, null);
        }
        final CloudProvider provider = providerFor(link.platform);
        if (provider == null) {
            return new Listing(link, null, null, "不支持的网盘", CloudException.Reason.UNKNOWN, null);
        }
        try {
            final ShareSession session = provider.openShare(link);
            CloudFileFlattener flattener = new CloudFileFlattener(
                    new CloudFileFlattener.Fetcher() {
                        @Override
                        public List<CloudEntry> list(String parentId) throws CloudException {
                            return provider.list(session, parentId);
                        }
                    });
            List<CloudEntry> files = flattener.flatten(session.rootId);
            if (files.isEmpty()) {
                return new Listing(link, session, files,
                        "分享里没有可处理的 APK（.apks 官方分包不支持）",
                        CloudException.Reason.UNKNOWN, null);
            }
            return new Listing(link, session, files, null, null, null);
        } catch (CloudException e) {
            return new Listing(link, null, null, e.message, e.reason, e.detail());
        } catch (Exception e) {
            return new Listing(link, null, null,
                    "内部错误：" + e.getClass().getSimpleName(),
                    CloudException.Reason.UNKNOWN,
                    e.getClass().getName() + " · " + e.getMessage());
        }
    }

    /** 取直链的结果 */
    public static final class Target {
        public final DownloadTarget target;
        public final String error;
        public final CloudException.Reason reason;
        /** 技术细节：HTTP 状态码、失败的那一步、服务端原始回复 */
        public final String detail;

        private Target(DownloadTarget t, String error, CloudException.Reason reason,
                       String detail) {
            this.target = t;
            this.error = error;
            this.reason = reason;
            this.detail = detail;
        }

        public boolean ok() {
            return target != null;
        }

        public boolean needsLogin() {
            return reason == CloudException.Reason.LOGIN_REQUIRED
                    || reason == CloudException.Reason.CREDENTIAL_EXPIRED;
        }
    }

    public static Target resolveTarget(ShareSession session, CloudEntry entry) {
        if (session == null || entry == null) {
            return new Target(null, "参数为空", CloudException.Reason.UNKNOWN, null);
        }
        CloudProvider provider = providerFor(session.platform);
        if (provider == null) {
            return new Target(null, "不支持的网盘", CloudException.Reason.UNKNOWN, null);
        }
        try {
            DownloadTarget t = provider.resolve(session, entry);
            return new Target(t, null, null, null);
        } catch (CloudException e) {
            return new Target(null, e.message, e.reason, e.detail());
        } catch (Exception e) {
            // 非 CloudException 的意外错误：把异常类型和栈顶带出去
            StringBuilder d = new StringBuilder(e.getClass().getName());
            StackTraceElement[] st = e.getStackTrace();
            if (st != null && st.length > 0) {
                d.append(" @ ").append(st[0]);
            }
            if (e.getMessage() != null) {
                d.append(" · ").append(e.getMessage());
            }
            return new Target(null, "内部错误：" + e.getClass().getSimpleName(),
                    CloudException.Reason.UNKNOWN, d.toString());
        }
    }

    /**
     * 一步到位：解析出第一条可下文件的直链。
     *
     * <p>给不需要让用户挑文件的地方用（比如版本源的镜像自动选择）。
     * 失败原因通过 {@link #lastError()} 取。
     */
    public static String resolve(CloudLink link) {
        Listing l = open(link);
        if (!l.ok()) {
            lastError = l.error;
            lastReason = l.reason;
            return null;
        }
        Target t = resolveTarget(l.session, l.files.get(0));
        if (!t.ok()) {
            lastError = t.error;
            lastReason = t.reason;
            return null;
        }
        lastError = null;
        lastReason = null;
        return t.target.url;
    }

    private static volatile String lastError;
    private static volatile CloudException.Reason lastReason;

    public static String lastError() {
        return lastError;
    }

    public static CloudException.Reason lastReason() {
        return lastReason;
    }

    /**
     * 某家是否已登录（供设置页显示）。
     *
     * <p>用 hasCredential 而不是 has：123 和光鸭的凭据在 localStorage 里，
     * cookie 可能是空的。只看 cookie 会把已登录显示成未登录。
     */
    public static boolean isLoggedIn(CloudLink.Platform platform) {
        return store != null && store.hasCredential(platform);
    }

    /** 未使用的占位，避免 IDE 提示 —— 列表为空时的兜底 */
    static List<CloudEntry> empty() {
        return new ArrayList<CloudEntry>();
    }
}
