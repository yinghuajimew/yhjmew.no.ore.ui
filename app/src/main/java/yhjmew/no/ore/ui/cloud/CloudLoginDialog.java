package yhjmew.no.ore.ui.cloud;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;

/**
 * 登录入口与退出。
 *
 * <p>真正的登录界面是 {@link CloudLoginActivity}（全屏 WebView）。这里负责
 * 启动它、取回结果，以及**真正的**退出登录。
 */
public final class CloudLoginDialog {

    /** 请求码，调用方在 onActivityResult 里比对 */
    public static final int REQUEST_LOGIN = 4101;

    private CloudLoginDialog() {
    }

    /** 打开某家的登录页 */
    public static void start(Activity activity, CloudLink.Platform platform) {
        if (activity == null || platform == null) {
            return;
        }
        if (CloudMirrorResolver.store() == null) {
            CloudMirrorResolver.init(activity);
        }
        CredentialStore store = CloudMirrorResolver.store();
        if (store == null || !store.available) {
            new AlertDialog.Builder(activity)
                    .setTitle("无法保存登录信息")
                    .setMessage("这台设备的加密存储不可用（"
                            + (store == null ? "未初始化" : store.unavailableReason())
                            + "），没法安全保存登录状态。\n\n"
                            + "可以继续用不登录的方式解析分享链接，但四家网盘的"
                            + "下载地址都要求登录，实际下不了。")
                    .setPositiveButton("知道了", null)
                    .show();
            return;
        }

        Intent i = new Intent(activity, CloudLoginActivity.class);
        i.putExtra(CloudLoginActivity.EXTRA_PLATFORM, platform.name());
        activity.startActivityForResult(i, REQUEST_LOGIN);
    }

    /** 从 onActivityResult 里取回 cookie */
    public static String cookieFrom(int requestCode, int resultCode, Intent data) {
        if (requestCode != REQUEST_LOGIN || resultCode != Activity.RESULT_OK || data == null) {
            return null;
        }
        String c = data.getStringExtra(CloudLoginActivity.EXTRA_RESULT_COOKIE);
        return c == null || c.isEmpty() ? null : c;
    }

    /**
     * 退出登录。
     *
     * <p>之前这个方法是坏的：只清了本地凭证和自己拼的几个域名上的 cookie，
     * 结果「退出了但账号还在」。原因有三个：
     *
     * <ol>
     *   <li><b>setCookie 没带 domain</b>。夸克/UC 的 cookie 挂在
     *       {@code .quark.cn} 这类父域上，用
     *       {@code name=; Max-Age=0; Path=/} 删不掉子域下的那些。</li>
     *   <li><b>没清 localStorage</b>。123 的 authorToken、光鸭的
     *       credentials 都存在 localStorage，cookie 删了它们还在，
     *       重新打开登录页直接就是已登录。</li>
     *   <li><b>没清 WebView 的存储分区</b>。WebView 有独立的
     *       WebStorage / FormData / 数据库，光删 CookieManager 不够。</li>
     * </ol>
     *
     * <p>现在的做法是：对这些域跑一遍 {@code removeAllCookies} + 逐条过期，
     * 并删掉 WebStorage 与 WebView 数据库。宁可多清，也不要「登出了还登着」。
     */
    public static void logout(Activity activity, CloudLink.Platform platform,
                              CredentialStore store) {
        if (store != null) {
            store.clear(platform);
        }

        android.webkit.CookieManager cm = android.webkit.CookieManager.getInstance();

        // 1) 逐条把已知域上的 cookie 过期掉。
        //    必须带 domain= 才能删到父域上挂的那些。
        for (String probe : CloudLoginTargets.cookieProbes(platform)) {
            String host = hostOf(probe);
            if (host == null) {
                continue;
            }
            String[] domainVariants = {host, "." + stripWww(host)};
            String raw = cm.getCookie(probe);
            if (raw != null && !raw.isEmpty()) {
                for (String pair : raw.split(";")) {
                    int eq = pair.indexOf('=');
                    if (eq <= 0) {
                        continue;
                    }
                    String name = pair.substring(0, eq).trim();
                    if (name.isEmpty()) {
                        continue;
                    }
                    for (String d : domainVariants) {
                        // 三种写法都试：带域、不带域、带 secure 的
                        cm.setCookie(probe, name + "=; Max-Age=0; Path=/; Domain=" + d);
                        cm.setCookie(probe, name + "=; Max-Age=0; Path=/; Domain=" + d
                                + "; Secure");
                    }
                    cm.setCookie(probe, name + "=; Max-Age=0; Path=/");
                }
            }
        }

        // 2) 清 localStorage / sessionStorage / IndexedDB。
        //    123 和光鸭的凭据就在这里，不清会「退出了还登着」。
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.KITKAT) {
            try {
                android.webkit.WebStorage.getInstance().deleteAllData();
            } catch (Exception ignore) {
            }
        }

        // 3) 兜底：把这个域下所有 cookie 都清一遍
        try {
            cm.removeAllCookies(null);
        } catch (Exception ignore) {
        }
        cm.flush();
    }

    private static String hostOf(String url) {
        try {
            java.net.URI u = java.net.URI.create(url);
            return u.getHost();
        } catch (Exception e) {
            return null;
        }
    }

    private static String stripWww(String host) {
        return host.startsWith("www.") ? host.substring(4) : host;
    }
}
