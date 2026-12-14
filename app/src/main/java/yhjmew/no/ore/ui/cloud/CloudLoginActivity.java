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
 * 网盘登录页（全屏 WebView，桌面模式）。
 *
 * <p>两个实测踩出来的关键点：
 *
 * <p><b>1. 必须用桌面 UA。</b>用手机 UA 打开 quark.cn / guangyapan.com，
 * 返回的是「立即下载 App」的推广页，根本没有登录入口。这几家的手机端
 * 都引导去装 App，网页登录只在桌面版提供。UA 取自文析助手的桌面身份池
 * （Windows + Chrome），它们验证过这个身份能正常出登录框。
 *
 * <p><b>2. 只改 UA 不够，还要改 viewport。</b>网站会看 &lt;meta viewport&gt;
 * 决定按手机还是桌面布局渲染。UA 是桌面但 viewport 还是
 * {@code width=device-width} 时，页面会挤成一条。所以注入脚本把主文档
 * 的 viewport 改成 {@code width=1280}，SPA 替换标签时也要能重新生效。
 *
 * <p>另外 UC 的登录跳转链里有 {@code http://su.uc.cn/...} 这样的明文地址，
 * Android 9+ 默认拒绝（ERR_CLEARTEXT_NOT_PERMITTED），需要在 Manifest 里
 * 为这些域名单独放行，而不是全局开 usesCleartextTraffic。
 */
public final class CloudLoginActivity extends Activity {

    public static final String EXTRA_PLATFORM = "platform";
    public static final String EXTRA_RESULT_COOKIE = "cookie";

    /**
     * 桌面 UA。
     *
     * <p>取自文析助手的 DesktopBrowserUa 池（Windows 10 + Chrome 153）。
     * 不用手机 UA 的原因见类注释 —— 手机端全是「下载 App」的推广页。
     */
    static final String DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                    + "AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/153.0.0.0 Safari/537.36";

    /**
     * 把主文档的 viewport 撑成桌面宽度。
     *
     * <p>只对顶层文档生效：嵌套的登录 / 验证码 iframe 应该沿用父页给的尺寸，
     * 强改会把它撑破。
     *
     * <p>用 MutationObserver 而不是只执行一次：这几家都是 SPA，
     * 路由切换时会把 viewport 标签整个替换掉。
     */
    private static final String VIEWPORT_SCRIPT =
            "(function(){"
                    + "if(window.top!==window)return;"
                    + "if(window.__oreuiDesktopViewport)return;"
                    + "window.__oreuiDesktopViewport=true;"
                    + "var apply=function(){"
                    + "  if(!document.head)return;"
                    + "  var tags=document.head.querySelectorAll('meta[name=viewport]');"
                    + "  if(!tags.length){"
                    + "    var m=document.createElement('meta');"
                    + "    m.name='viewport';document.head.appendChild(m);tags=[m];"
                    + "  }"
                    + "  for(var i=0;i<tags.length;i++){"
                    + "    tags[i].setAttribute('content',"
                    + "      'width=1280,minimum-scale=0.1,maximum-scale=8,user-scalable=yes');"
                    + "  }"
                    + "};"
                    + "apply();"
                    + "try{"
                    + "  new MutationObserver(apply).observe(document.head||document.documentElement,"
                    + "    {childList:true,subtree:true});"
                    + "}catch(e){}"
                    + "document.addEventListener('DOMContentLoaded',apply);"
                    + "})();";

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

        // ---- WebView ----
        // 全屏 Activity 里 height=0 + weight=1 能正常拿到高度；
        // 之前做成对话框时这里会被测量成 0，界面一片空白。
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
        ws.setDomStorageEnabled(true);
        ws.setDatabaseEnabled(true);
        ws.setJavaScriptCanOpenWindowsAutomatically(true);
        ws.setSupportMultipleWindows(false);

        // ★ 桌面 UA —— 手机 UA 打开这几家只会得到「下载 App」的推广页
        ws.setUserAgentString(DESKTOP_UA);

        // 桌面模式：允许缩放到桌面宽度，而不是按设备宽度排版
        ws.setUseWideViewPort(true);
        ws.setLoadWithOverviewMode(true);
        ws.setBuiltInZoomControls(false);
        ws.setDisplayZoomControls(false);

        // 混合内容：这几家的登录跳转里有 http 页（UC 的 su.uc.cn），
        // 页面本身是 https 但会跳到 http，必须放行 MIXED_CONTENT_ALWAYS_ALLOW
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            ws.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
            // 跳 passport 登录域时如果禁第三方 cookie，会话会丢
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
            public void onPageStarted(WebView v, String url, android.graphics.Bitmap favicon) {
                // 每次导航都重新注入：SPA 路由切换会丢掉之前注入的脚本
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
                    v.evaluateJavascript(VIEWPORT_SCRIPT, null);
                }
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                bar.setVisibility(View.GONE);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
                    v.evaluateJavascript(VIEWPORT_SCRIPT, null);
                }
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView v, int newProgress) {
                bar.setVisibility(newProgress >= 100 ? View.GONE : View.VISIBLE);
                bar.setProgress(newProgress);
                // 页面加载过程中可能被 SPA 重排，多注入几次
                if (newProgress > 50 && newProgress < 100
                        && Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
                    v.evaluateJavascript(VIEWPORT_SCRIPT, null);
                }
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
        if (web != null && web.canGoBack()) {
            web.goBack();
            return;
        }
        setResult(RESULT_CANCELED);
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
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
     * <p>{@code getCookie(域名)} 返回「适用于该 URL 的 cookie」，可能混进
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
