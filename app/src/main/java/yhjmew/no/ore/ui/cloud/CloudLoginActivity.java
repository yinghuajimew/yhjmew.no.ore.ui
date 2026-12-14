package yhjmew.no.ore.ui.cloud;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

/**
 * 网盘登录页（全屏）。
 *
 * <p>为什么是全屏 Activity 而不是对话框：最初做成对话框，实测 WebView 高度
 * 被测量成 0，界面上一片空白 —— 对话框是 wrap_content，里面用
 * 「height=0 + weight=1」的 WebView 拿不到可用高度。全屏还顺带解决了
 * 另一个问题：登录过程要跳好几个页面（passport、扫码、验证码），
 * 在对话框里操作太局促。
 *
 * <p>登录方式：打开官网让用户正常登录，登录完点「已完成」，我们从
 * CookieManager 取 cookie。不逆向账号密码登录 —— 四家都有加密、验证码和
 * 设备指纹，逆向一遍的失效风险远高于收益。
 */
public final class CloudLoginActivity extends Activity {

    public static final String EXTRA_PLATFORM = "platform";
    public static final String EXTRA_RESULT_COOKIE = "cookie";

    private WebView web;
    private ProgressBar bar;
    private TextView tvHint;
    private CloudLink.Platform platform;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);

        String name = getIntent().getStringExtra(EXTRA_PLATFORM);
        try {
            platform = CloudLink.Platform.valueOf(name);
        } catch (Exception e) {
            finish();
            return;
        }

        if (CloudMirrorResolver.store() == null) {
            CloudMirrorResolver.init(this);
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);

        // ---- 顶栏 ----
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setBackgroundColor(Color.parseColor("#F7F7F7"));
        top.setPadding(dp(12), dp(10), dp(12), dp(10));

        TextView back = new TextView(this);
        back.setText("←");
        back.setTextSize(20f);
        back.setTextColor(Color.parseColor("#333333"));
        back.setPadding(dp(4), 0, dp(12), 0);
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setResult(RESULT_CANCELED);
                finish();
            }
        });
        top.addView(back);

        TextView title = new TextView(this);
        title.setText(platform.label + " 登录");
        title.setTextSize(16f);
        title.setTextColor(Color.parseColor("#111111"));
        title.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        title.setLayoutParams(tlp);
        top.addView(title);

        Button done = new Button(this);
        done.setText("已完成");
        top.addView(done);
        root.addView(top);

        // ---- 进度条 ----
        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setVisibility(View.GONE);
        root.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(3)));

        // ---- WebView：weight=1 撑满剩余空间（全屏 Activity 里这能正常工作）----
        web = new WebView(this);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        web.setLayoutParams(wlp);
        root.addView(web);

        // ---- 底部提示 ----
        tvHint = new TextView(this);
        tvHint.setText("登录完成后点右上角「已完成」");
        tvHint.setTextSize(12f);
        tvHint.setTextColor(Color.parseColor("#666666"));
        tvHint.setPadding(dp(14), dp(8), dp(14), dp(8));
        tvHint.setBackgroundColor(Color.parseColor("#F7F7F7"));
        root.addView(tvHint);

        setContentView(root);

        configureWebView();

        done.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finishWithCookie();
            }
        });

        web.loadUrl(loginUrl(platform));
    }

    @SuppressWarnings("SetJavaScriptEnabled")
    private void configureWebView() {
        WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        // 这几家官网都是 SPA，不放行 DOM storage 登录框都渲染不出来
        ws.setDomStorageEnabled(true);
        ws.setDatabaseEnabled(true);
        ws.setJavaScriptCanOpenWindowsAutomatically(true);
        ws.setSupportMultipleWindows(false);
        ws.setLoadWithOverviewMode(true);
        ws.setUseWideViewPort(true);
        ws.setBuiltInZoomControls(false);
        // 手机版页面更容易操作；桌面 UA 在手机上会显示成很窄的布局
        String ua = ws.getUserAgentString();
        ws.setUserAgentString(ua.replace("; wv", ""));

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            // 跳转 passport 登录域时如果禁第三方 cookie，会话会丢
            CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
        }
        CookieManager.getInstance().setAcceptCookie(true);

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, String url) {
                if (url == null) {
                    return false;
                }
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    return false;
                }
                // 网盘 App 的 scheme（quark://、uc:// 之类）交给系统，
                // 没装对应 App 就忽略，不要让 WebView 报错
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)));
                } catch (Exception ignore) {
                }
                return true;
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                bar.setVisibility(View.GONE);
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView v, int newProgress) {
                bar.setVisibility(newProgress >= 100 ? View.GONE : View.VISIBLE);
                bar.setProgress(newProgress);
            }
        });
    }

    private void finishWithCookie() {
        String cookie = collectCookie(cookieDomain(platform));
        if (cookie == null || cookie.isEmpty()) {
            tvHint.setText("没找到登录信息。请确认已经登录成功，再点「已完成」。");
            tvHint.setTextColor(Color.parseColor("#C0392B"));
            return;
        }
        CredentialStore store = CloudMirrorResolver.store();
        if (store != null) {
            store.save(platform, cookie);
        }
        Intent data = new Intent();
        data.putExtra(EXTRA_RESULT_COOKIE, cookie);
        setResult(RESULT_OK, data);
        finish();
    }

    @Override
    public void onBackPressed() {
        // 站内还能后退就先退页面，退到头再关 Activity
        if (web != null && web.canGoBack()) {
            web.goBack();
            return;
        }
        setResult(RESULT_CANCELED);
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        // WebView 必须显式销毁，否则持有 Activity 造成泄漏
        if (web != null) {
            try {
                ViewGroup parent = (ViewGroup) web.getParent();
                if (parent != null) {
                    parent.removeView(web);
                }
                web.stopLoading();
                web.loadUrl("about:blank");
                web.destroy();
            } catch (Exception ignore) {
            }
            web = null;
        }
        super.onDestroy();
    }

    // ---------------------------------------------------------------- 各家的域名

    static String loginUrl(CloudLink.Platform p) {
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
                return "about:blank";
        }
    }

    static String cookieDomain(CloudLink.Platform p) {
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

    /**
     * 取目标域的 cookie。
     *
     * <p>{@code getCookie(域名)} 返回的是「适用于该 URL 的 cookie」，可能混进
     * 第三方域（统计、CDN）。按名字去重再拼成一个 Cookie 头 —— 各家服务端
     * 认的就是这个格式，原样存、原样发最稳。
     */
    private String collectCookie(String domain) {
        if (domain == null) {
            return null;
        }
        CookieManager cm = CookieManager.getInstance();
        StringBuilder sb = new StringBuilder();
        java.util.Set<String> seen = new java.util.HashSet<String>();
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
                String p = pair.trim();
                int eq = p.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                String n = p.substring(0, eq).trim();
                if (n.isEmpty() || !seen.add(n)) {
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

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }
}
