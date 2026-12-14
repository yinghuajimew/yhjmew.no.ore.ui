package yhjmew.no.ore.ui.cloud;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.graphics.Color;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 网盘登录：用系统 WebView 打开官网，登录完成后取 cookie。
 *
 * <p>为什么不自己做账号密码登录：四家的登录流程都有加密、验证码、
 * 设备指纹，逆向一遍的成本和失效风险都高得离谱，而且一旦流程改了用户
 * 就完全没法登。走官网正常登录，我们只取结果，稳定得多。
 *
 * <p>几个实现要点：
 * <ul>
 *   <li>用 {@link CookieManager} 而不是拦截请求 —— 官网可能走 XHR
 *       拿不到 document，但 cookie 是浏览器层的东西，一定能看到。</li>
 *   <li>只取目标域名的 cookie。WebView 里可能同时有第三方域的 cookie
 *       （统计、CDN），全打包发出去既没用也是隐私问题。</li>
 *   <li>需要 {@code domStorageEnabled}：这几家的官网都是 SPA，
 *       不放行 localStorage 连登录框都渲染不出来。</li>
 *   <li>第三方 cookie 要放行，否则跳转登录域（passport）时会丢会话。</li>
 * </ul>
 */
public final class CloudLoginDialog {

    /** 各家登录页与需要取 cookie 的域名 */
    private static String loginUrl(CloudLink.Platform p) {
        switch (p) {
            case QUARK:
                return "https://pan.quark.cn/";
            case UC:
                return "https://drive.uc.cn/";
            case PAN123:
                return "https://www.123pan.com/";
            case GUANGYA:
                return "https://www.guangyapan.com/";
            default:
                return null;
        }
    }

    /** 该平台的 cookie 归属域（取 cookie 时按后缀匹配） */
    private static String cookieDomain(CloudLink.Platform p) {
        switch (p) {
            case QUARK:
                return "quark.cn";
            case UC:
                return "uc.cn";
            case PAN123:
                return "123pan.com";
            case GUANGYA:
                return "guangyapan.com";
            default:
                return null;
        }
    }

    public interface OnCookie {
        /** cookie 为空表示用户取消或没登成功 */
        void onCookie(String cookie);
    }

    private final Activity activity;
    private final CloudLink.Platform platform;
    private final CredentialStore store;
    private final OnCookie callback;

    public CloudLoginDialog(Activity activity, CloudLink.Platform platform,
                            CredentialStore store, OnCookie callback) {
        this.activity = activity;
        this.platform = platform;
        this.store = store;
        this.callback = callback;
    }

    @SuppressLint("SetJavaScriptEnabled")
    public void show() {
        final String url = loginUrl(platform);
        final String domain = cookieDomain(platform);
        if (url == null || domain == null) {
            callback.onCookie(null);
            return;
        }
        if (store == null || !store.available) {
            new AlertDialog.Builder(activity)
                    .setTitle("无法保存登录信息")
                    .setMessage("这台设备的加密存储不可用（"
                            + (store == null ? "未初始化" : store.unavailableReason())
                            + "），无法安全保存登录状态。\n\n"
                            + "可以继续用不登录的方式解析分享链接，但部分网盘会拒绝下载。")
                    .setPositiveButton("知道了", null)
                    .show();
            callback.onCookie(null);
            return;
        }

        // ---- 布局：WebView 占满，底部一条操作栏 ----
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);

        final WebView web = new WebView(activity);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        web.setLayoutParams(wlp);

        WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        // 这几家官网都是 SPA，不放行 DOM storage 登录框都不显示
        ws.setDomStorageEnabled(true);
        ws.setDatabaseEnabled(true);
        // 跳转登录域时如果禁第三方 cookie，会话会丢
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
        }
        CookieManager.getInstance().setAcceptCookie(true);
        // 手机版官网更容易操作；桌面 UA 在手机上会显示为很窄的布局
        ws.setUserAgentString(ws.getUserAgentString());
        ws.setLoadWithOverviewMode(true);
        ws.setUseWideViewPort(true);

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, String u) {
                // 站内跳转自己处理；外部 App 的 scheme 交给系统
                if (u.startsWith("http://") || u.startsWith("https://")) {
                    return false;
                }
                try {
                    activity.startActivity(new android.content.Intent(
                            android.content.Intent.ACTION_VIEW, android.net.Uri.parse(u)));
                } catch (Exception ignore) {
                }
                return true;
            }
        });
        web.setWebChromeClient(new WebChromeClient());

        LinearLayout bar = new LinearLayout(activity);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(dp(12), dp(8), dp(12), dp(8));

        TextView hint = new TextView(activity);
        hint.setText("登录完成后点右侧按钮");
        hint.setTextSize(12f);
        hint.setTextColor(Color.parseColor("#666666"));
        hint.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        hint.setLayoutParams(hlp);
        bar.addView(hint);

        Button done = new Button(activity);
        done.setText("已完成");
        bar.addView(done);

        root.addView(web);
        root.addView(bar);

        final AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(platform.label + " 登录")
                .setView(root)
                .setNegativeButton("取消", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        callback.onCookie(null);
                    }
                })
                .create();

        done.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String cookie = collectCookie(domain);
                if (cookie == null || cookie.isEmpty()) {
                    hint.setText("没找到登录信息，请确认已经登录");
                    hint.setTextColor(Color.parseColor("#C0392B"));
                    return;
                }
                store.save(platform, cookie);
                dialog.dismiss();
                callback.onCookie(cookie);
            }
        });

        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface d) {
                // WebView 必须显式销毁，否则会一直持有 Activity 造成泄漏
                try {
                    ((ViewGroup) web.getParent()).removeView(web);
                    web.stopLoading();
                    web.loadUrl("about:blank");
                    web.destroy();
                } catch (Exception ignore) {
                }
            }
        });

        dialog.show();
        web.loadUrl(url);
    }

    /**
     * 取目标域的 cookie。
     *
     * <p>{@code getCookie(域名)} 返回的是「适用于该 URL 的 cookie」，
     * 可能混进第三方域（统计、CDN）。这里再按域名过滤一遍，
     * 只保留真正属于该网盘的。用一个浏览器口径的 Cookie 头字符串
     * 而不是拆成 map —— 各家服务端认的就是这个格式，原样存原样发最稳。
     */
    private String collectCookie(String domain) {
        CookieManager cm = CookieManager.getInstance();
        StringBuilder sb = new StringBuilder();
        String[] probes = {
                "https://" + domain,
                "https://www." + domain,
                "https://pan." + domain,
                "https://drive." + domain,
                "https://api." + domain,
        };
        java.util.Set<String> seen = new java.util.HashSet<String>();
        for (String probe : probes) {
            String raw = cm.getCookie(probe);
            if (raw == null || raw.isEmpty()) {
                continue;
            }
            for (String pair : raw.split(";")) {
                String p = pair.trim();
                int eq = p.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                String name = p.substring(0, eq).trim();
                if (name.isEmpty() || !seen.add(name)) {
                    continue;
                }
                if (sb.length() > 0) {
                    sb.append("; ");
                }
                sb.append(p);
            }
        }
        return sb.toString();
    }

    /** 清掉某家的登录状态：本地凭证 + WebView 里的 cookie */
    public static void logout(Activity activity, CloudLink.Platform platform,
                              CredentialStore store) {
        if (store != null) {
            store.clear(platform);
        }
        String domain = cookieDomain(platform);
        if (domain == null) {
            return;
        }
        CookieManager cm = CookieManager.getInstance();
        String[] probes = {
                "https://" + domain,
                "https://www." + domain,
                "https://pan." + domain,
                "https://drive." + domain,
                "https://api." + domain,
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

    private int dp(int v) {
        return (int) (v * activity.getResources().getDisplayMetrics().density);
    }
}
