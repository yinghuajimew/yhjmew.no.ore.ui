package yhjmew.no.ore.ui.download;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

import yhjmew.no.ore.ui.cloud.CloudLink;

/**
 * 版本源 {@code link} 字段的解析。
 *
 * <p>上游的 {@code link} 是个按网盘分组的对象，形如：
 * <pre>
 * {
 *   "OneDrive": { "ARMv8": "https://bbk.endyun.ltd/s/1-26-60-4v8", "ARMv7": "..." },
 *   "夸克":     { "ARMv8": "https://pan.quark.cn/s/xxxx", "ARMv7": "..." },
 *   "123":      { "ARMv8": "https://www.123pan.com/s/xxxx", "ARMv7": "..." }
 * }
 * </pre>
 *
 * <p>原来的实现只看 {@code OneDrive}，并且一律当成 OpenList 的 slug 处理。
 * 上游一旦把其他网盘的链接放进同一个字段，那些源在 App 里就完全不可用 ——
 * 用户看到的只是「该版本没有 OneDrive 镜像」。
 *
 * <p>这里不做网盘名白名单：键名会变（"123" / "123网盘" / "123Pan"…），
 * 但**值一定是链接**，按链接本身判断平台才可靠。
 */
public final class MirrorLink {

    /** 这个链接该怎么下载 */
    public enum Kind {
        /** OpenList 的 slug，要再问一次 /api/get_link 换直链 */
        OPENLIST,
        /** 夸克 / UC / 123 的分享链接，走 cloud 包自己解析 */
        CLOUD,
        /** 已经在 links 里给了最终直链 */
        DIRECT
    }

    public final Kind kind;
    /** OPENLIST 时是 slug；CLOUD 时是原始分享链接；DIRECT 时是直链 */
    public final String value;
    /** 来自哪个网盘分组，用于给用户显示 */
    public final String providerName;
    /** CLOUD 时非 null */
    public final CloudLink cloudLink;

    private MirrorLink(Kind kind, String value, String providerName, CloudLink cloudLink) {
        this.kind = kind;
        this.value = value;
        this.providerName = providerName;
        this.cloudLink = cloudLink;
    }

    /** 能用来提示用户的名字，比如「夸克网盘」「OneDrive」 */
    /**
     * 界面上显示的名字。
     *
     * <p>优先用版本源给的**原始键名**，而不是平台的通用名。
     *
     * <p>原因：同一个网盘可以出现多条。上游的 link 里就有
     * {@code 夸克网盘} 和 {@code 夸克网盘(原OneDrive_365)} 两组，
     * 都解析成 CloudLink.Platform.QUARK 的话，界面上会并排出现两个
     * 一模一样的「夸克网盘」，用户完全不知道该点哪个。
     *
     * <p>原始键名自带来历（「原OneDrive_365」说明这是从 OneDrive 迁过去的
     * 那份），对用户是有用的信息，不该丢。
     */
    public String displayName() {
        if (providerName != null && !providerName.isEmpty()) {
            return providerName;
        }
        if (cloudLink != null) {
            return cloudLink.platform.label;
        }
        return "镜像";
    }

    /**
     * 列出一个版本所有可用的下载途径，按优先级排好。
     *
     * <p>顺序：直接给的直链 > 网盘分享（自己解析）> OpenList slug（要二次请求）。
     * 直链最省事；网盘分享次之；slug 要再发一次请求，最慢。
     *
     * @return 永不为 null，可能为空
     */
    /**
     * 是否显示网盘来源（夸克 / UC）。
     *
     * <p>中文界面才显示；英文界面里这些国内网盘用不上，一律过滤掉。
     * 由 {@code MainActivity} 在语言切换/启动时设置。
     */
    private static volatile boolean cloudEnabled = true;

    public static void setCloudEnabled(boolean enabled) {
        cloudEnabled = enabled;
    }

    public static List<MirrorLink> of(VersionRepo.Entry entry) {
        List<MirrorLink> out = new ArrayList<MirrorLink>();
        if (entry == null || entry.links == null) {
            return out;
        }

        // 先挑 64 位，没有再用 32 位 —— 与原来一致
        List<String> urls = new ArrayList<String>();
        List<String> names = new ArrayList<String>();
        java.util.Iterator<String> keys = entry.links.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            JSONObject group = entry.links.optJSONObject(key);
            if (group == null) {
                continue;
            }
            String url = group.optString("ARMv8", "");
            if (url.isEmpty()) {
                url = group.optString("ARMv7", "");
            }
            if (url.isEmpty()) {
                continue;
            }
            urls.add(url);
            names.add(key);
        }

        List<MirrorLink> openList = new ArrayList<MirrorLink>();
        for (int i = 0; i < urls.size(); i++) {
            String url = urls.get(i);
            String name = names.get(i);

            CloudLink cloud = CloudLink.parse(url);
            if (cloud != null) {
                // 123 / 光鸭都已下线：
                //   123  —— 下载别人分享的文件要收费
                //   光鸭 —— 网页端非会员下载有大小限制（code=254）
                // 版本源里仍然有它们的地址，这里直接跳过 ——
                // 否则用户会看到一个点进去必然失败的来源。
                if (!cloudEnabled
                        || cloud.platform == CloudLink.Platform.PAN123
                        || cloud.platform == CloudLink.Platform.GUANGYA) {
                    continue;
                }
                out.add(new MirrorLink(Kind.CLOUD, url, name, cloud));
                continue;
            }
            if (looksLikeDirect(url)) {
                out.add(new MirrorLink(Kind.DIRECT, url, name, null));
                continue;
            }
            // 其余当 OpenList slug：形如 /s/1-26-60-4v8
            int idx = url.indexOf("/s/");
            if (idx >= 0 && idx + 3 < url.length()) {
                openList.add(new MirrorLink(Kind.OPENLIST, url.substring(idx + 3), name, null));
            }
        }

        // OpenList 那种中转链路放最后：它要先过一层服务器解析，
        // 比网盘直链慢，也更容易挂。网盘镜像排前面。
        out.addAll(openList);
        return out;
    }

    /**
     * 判断是不是已经是可下载的直链。
     *
     * <p>只认明确的文件扩展名，避免把 OpenList 的分享页当成直链。
     * 这个判断会随上游数据变化，所以 {@link Kind#DIRECT} 失败时要能回落。
     */
    static boolean looksLikeDirect(String url) {
        if (url == null) {
            return false;
        }
        String lower = url.toLowerCase();
        int q = lower.indexOf('?');
        if (q >= 0) {
            lower = lower.substring(0, q);
        }
        // .apks 是 Google Play 的官方分包格式，不是可改写的单体 APK，
        // 走到下载器也只会产出一个装不上的包。这里直接不认。
        if (lower.endsWith(".apks")) {
            return false;
        }
        return lower.endsWith(".apk") || lower.endsWith(".zip")
                || lower.endsWith(".bin") || lower.endsWith(".7z");
    }
}
