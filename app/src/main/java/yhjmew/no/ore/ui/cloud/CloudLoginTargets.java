package yhjmew.no.ore.ui.cloud;

/**
 * 各家的登录入口配置。
 *
 * <p>这些 URL 不是「首页」那么简单，实测有讲究（对照文析助手的 WebLoginTarget）：
 *
 * <ul>
 *   <li><b>夸克</b>：{@code pan.quark.cn/?fr=pc&platform=pc}。光带域名会落到
 *       介绍页；带这两个参数才进网页版文件列表，那里才有登录入口。
 *       UA 里还要带 {@code QuarkPC/6.0.8.649} —— 它据此判定为桌面客户端。</li>
 *   <li><b>123 网盘</b>：{@code yun.123pan.cn}，不是 {@code www.123pan.com}。
 *       后者是官网宣传页（截图里那一大屏介绍），前者才是网盘本体。</li>
 *   <li><b>光鸭</b>：{@code www.guangyapan.com/#/oauth/login}。必须带 hash 路由，
 *       根域名打开是「下载 APP」的推广页。</li>
 *   <li><b>UC</b>：{@code drive.uc.cn/}，这个直接就是网盘。</li>
 * </ul>
 *
 * <p>另一个关键差别：<b>123 和光鸭的登录态在 localStorage 里，不是 cookie。</b>
 * 123 存 {@code authorToken}，光鸭存 {@code credentials_aMe-8VSlkrbQXpUR}。
 * 只取 cookie 对这两家没用，必须把 localStorage 也读出来。
 */
final class CloudLoginTargets {

    private CloudLoginTargets() {
    }

    /** 打开哪个地址 */
    static String url(CloudLink.Platform p) {
        switch (p) {
            case QUARK:
                return "https://pan.quark.cn/?fr=pc&platform=pc";
            case UC:
                return "https://drive.uc.cn/";
            case PAN123:
                return "https://yun.123pan.cn/";
            case GUANGYA:
                // 主站首页，不是 #/oauth/login。
                // 首页才有完整登录框：扫码 / 密码 / 验证码三种都在，
                // 而 #/oauth/login 是 OAuth 回调页，进去只能填手机号验证码，
                // 而且「同意用户协议」那个勾选框点不动（它依赖首页的
                // 上下文），结果就是永远登不进去。
                return "https://www.guangyapan.com/";
            default:
                return "about:blank";
        }
    }

    /**
     * WebView 的 UA。
     *
     * <p>夸克要求 UA 里带 {@code QuarkPC/...}。不带的话它认为这是普通浏览器，
     * 会引导去下载客户端，网页版功能也受限制。
     */
    static String userAgent(CloudLink.Platform p) {
        String desktop = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                + "AppleWebKit/537.36 (KHTML, like Gecko) ";
        switch (p) {
            case QUARK:
                return desktop + "Chrome/130.0.0.0 Safari/537.36 QuarkPC/6.0.8.649";
            case UC:
                return desktop + "Chrome/120.0.0.0 Safari/537.36";
            case PAN123:
                return desktop + "Chrome/127.0.0.0 Safari/537.36";
            case GUANGYA:
                // 光鸭的前端会同时看 UA 和视口宽度。UA 保持标准桌面串；
                // 视口宽度靠 VIEWPORT_SCRIPT 覆盖（见 CloudLoginActivity）。
                return desktop + "Chrome/131.0.0.0 Safari/537.36";
            default:
                return desktop + "Chrome/130.0.0.0 Safari/537.36";
        }
    }

    /** 取 cookie 时探的域名 */
    static String[] cookieProbes(CloudLink.Platform p) {
        switch (p) {
            case QUARK:
                return new String[]{
                        "https://pan.quark.cn",
                        "https://drive-pc.quark.cn",
                        "https://drive.quark.cn",
                        "https://quark.cn",
                };
            case UC:
                return new String[]{
                        "https://drive.uc.cn",
                        "https://pc-api.uc.cn",
                        "https://uc.cn",
                };
            case PAN123:
                return new String[]{
                        "https://yun.123pan.cn",
                        "https://www.123pan.com",
                        "https://123pan.com",
                };
            case GUANGYA:
                return new String[]{
                        "https://www.guangyapan.com",
                        "https://api.guangyapan.com",
                        "https://account.guangyapan.com",
                        "https://guangyapan.com",
                };
            default:
                return new String[0];
        }
    }

    /** localStorage 的 key；null 表示这家只看 cookie */
    static String localStorageKey(CloudLink.Platform p) {
        switch (p) {
            case PAN123:
                return "authorToken";
            case GUANGYA:
                return "credentials_aMe-8VSlkrbQXpUR";
            default:
                return null;
        }
    }

    /**
     * 该家的登录态是不是主要靠 localStorage。
     *
     * <p>123 和光鸭是。它们用 Bearer token 而不是 cookie，所以判定
     * 「有没有登录」要看 localStorage 有没有值。
     */
    static boolean usesLocalStorage(CloudLink.Platform p) {
        return localStorageKey(p) != null;
    }

    static String cookieDomain(CloudLink.Platform p) {
        switch (p) {
            case QUARK:
                return "quark.cn";
            case UC:
                return "uc.cn";
            case PAN123:
                return "123pan.cn";
            case GUANGYA:
                return "guangyapan.com";
            default:
                return null;
        }
    }
}
