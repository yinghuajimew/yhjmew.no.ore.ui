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
 *   <li><b>UC</b>：{@code drive.uc.cn/}，这个直接就是网盘。</li>
 * </ul>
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
            default:
                return new String[0];
        }
    }

    static String cookieDomain(CloudLink.Platform p) {
        switch (p) {
            case QUARK:
                return "quark.cn";
            case UC:
                return "uc.cn";
            default:
                return null;
        }
    }
}
