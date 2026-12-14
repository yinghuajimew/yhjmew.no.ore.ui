package yhjmew.no.ore.ui.cloud;

import android.content.Context;

/**
 * 把「一条网盘分享链接」解析成可下载的直链。
 *
 * <p>这层存在的理由：{@code VersionRepo} 属于 download 包，不该直接依赖
 * cloud 包的 Provider 实现；cloud 包也不该知道版本源的存在。中间放一个
 * 静态入口，两边只依赖这一个类。
 *
 * <p>上下文（CredentialStore 需要 Context）通过 {@link #init} 注入一次。
 * 没初始化时游客解析仍可用，只是登录相关的会失败 —— 不让一个初始化遗漏
 * 把整条链路拖死。
 */
public final class CloudMirrorResolver {

    private static CredentialStore store;

    private CloudMirrorResolver() {
    }

    /** 在 Application 或主 Activity 启动时调一次即可 */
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
                return new Pan123Provider(store);
            case GUANGYA:
                return new GuangyaProvider(store);
            default:
                return null;
        }
    }

    /**
     * 解析出一条直链。失败返回 null，由调用方回落到下一条镜像。
     *
     * <p>为什么吞异常：镜像列表里通常有好几条，一条挂了应该继续试下一条。
     * 真正的错误信息由 {@link #lastError} 保留，全部失败后由上层统一提示。
     */
    public static String resolve(CloudLink link) {
        if (link == null) {
            lastError = "链接为空";
            return null;
        }
        CloudProvider provider = providerFor(link.platform);
        if (provider == null) {
            lastError = "不支持的网盘";
            return null;
        }
        try {
            final ShareSession session = provider.openShare(link);
            // 递归展开（分享可能是个文件夹），并排除 .apks 官方分包
            CloudFileFlattener flattener = new CloudFileFlattener(
                    new CloudFileFlattener.Fetcher() {
                        @Override
                        public java.util.List<CloudEntry> list(String parentId)
                                throws CloudException {
                            return provider.list(session, parentId);
                        }
                    });
            java.util.List<CloudEntry> files = flattener.flatten(session.rootId);
            if (files.isEmpty()) {
                lastError = "分享里没有可处理的 APK（.apks 官方分包不支持）";
                return null;
            }
            CloudEntry target = files.get(0);
            DownloadTarget t = provider.resolve(session, target);
            lastError = null;
            return t.url;
        } catch (CloudException e) {
            lastError = e.message;
            return null;
        } catch (Exception e) {
            lastError = e.getClass().getSimpleName() + ": " + e.getMessage();
            return null;
        }
    }

    private static volatile String lastError;

    /** 最近一次解析失败的原因，供上层拼提示 */
    public static String lastError() {
        return lastError;
    }
}
