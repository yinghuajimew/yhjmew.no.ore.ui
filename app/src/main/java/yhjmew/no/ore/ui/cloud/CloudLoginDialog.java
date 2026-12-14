package yhjmew.no.ore.ui.cloud;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;

/**
 * 登录入口。
 *
 * <p>真正的登录界面是 {@link CloudLoginActivity}（全屏 WebView）。这里只负责
 * 「启动它，并把结果拿回来」这件事。
 *
 * <p>最初登录界面就是做在这个类里（AlertDialog + WebView），实测界面一片
 * 空白 —— 对话框是 wrap_content，里面 {@code height=0 + weight=1} 的
 * WebView 拿不到高度。改成全屏 Activity 后正常，顺带也让多页跳转的
 * 登录流程好操作得多。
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
        // 加密存储不可用时先解释清楚，别让用户登完发现存不下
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

    /**
     * 从 onActivityResult 里取回 cookie。
     *
     * @return 成功时的 cookie；取消或失败返回 null
     */
    public static String cookieFrom(int requestCode, int resultCode, Intent data) {
        if (requestCode != REQUEST_LOGIN || resultCode != Activity.RESULT_OK || data == null) {
            return null;
        }
        String c = data.getStringExtra(CloudLoginActivity.EXTRA_RESULT_COOKIE);
        return c == null || c.isEmpty() ? null : c;
    }

    /** 退出登录：清本地凭证 + WebView 里的 cookie */
    public static void logout(Activity activity, CloudLink.Platform platform,
                              CredentialStore store) {
        if (store != null) {
            store.clear(platform);
        }
        String domain = CloudLoginActivity.cookieDomain(platform);
        if (domain == null) {
            return;
        }
        android.webkit.CookieManager cm = android.webkit.CookieManager.getInstance();
        String[] probes = {
                "https://" + domain,
                "https://www." + domain,
                "https://pan." + domain,
                "https://drive." + domain,
                "https://api." + domain,
                "https://passport." + domain,
        };
        for (String probe : probes) {
            String raw = cm.getCookie(probe);
            if (raw == null || raw.isEmpty()) {
                continue;
            }
            for (String pair : raw.split(";")) {
                int eq = pair.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                String name = pair.substring(0, eq).trim();
                cm.setCookie(probe, name + "=; Max-Age=0; Path=/");
            }
        }
        cm.flush();
    }
}
