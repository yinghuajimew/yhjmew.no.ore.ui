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
import android.webkit.ValueCallback;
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
 * <p>实测踩出来的几个关键点：
 *
 * <p><b>1. 登录地址不是首页。</b>光鸭根域名是「下载 APP」推广页，123 的
 * www 域名是官网宣传页，夸克不带 {@code ?fr=pc&platform=pc} 也不进文件列表。
 * 正确地址见 {@link CloudLoginTargets}。
 *
 * <p><b>2. 必须桌面 UA，而且只改 UA 不够，还要改 viewport。</b>
 * 网站按 &lt;meta viewport&gt; 决定布局；UA 是桌面但 viewport 还是
 * {@code width=device-width} 时页面会挤成一条。注入脚本把主文档撑成
 * {@code width=1280}，SPA 换标签时靠 MutationObserver 重新生效。
 *
 * <p><b>3. 登录态不止 cookie。</b>123 存 {@code authorToken}、光鸭存
 * {@code credentials_...} 在 **localStorage** 里，只取 cookie 对这两家
 * 完全没用。所以点「已完成」时要同时读 cookie 和 localStorage。
 *
 * <p><b>4. 夸克的登录态是两个特定 cookie。</b>必须同时有 {@code __pus} 和
 * {@code __puus}，缺一个就是没登上。拿到空 cookie 却提示成功，用户会
 * 困惑「明明登录了为什么下载还是不行」—— 所以这里要校验。
 */
public final class CloudLoginActivity extends Activity {

    public static final String EXTRA_PLATFORM = "platform";
    public static final String EXTRA_RESULT_COOKIE = "cookie";
    /** localStorage 里的登录凭据（123 / 光鸭） */
    public static final String EXTRA_RESULT_TOKEN = "token";

    /**
     * 把主文档的 viewport 撑成桌面宽度。
     *
     * <p>只对顶层文档生效：嵌套的登录 / 验证码 iframe 应沿用父页尺寸，
     * 强改会把它撑破。
     */
    /**
     * 把 {@code navigator.userAgentData.mobile} 改成 false。
     *
     * <p>现代浏览器判断设备优先看 Client Hints，而不是 UA 字符串。
     * Android WebView 的 userAgentData 永远报告 mobile=true，
     * 于是光鸭这类站点直接给移动版 —— 只有「下载APP」，
     * 没有扫码、没有密码登录。
     *
     * <p>只改 UA 字符串不够，必须把这个对象也覆盖掉。
     * maxTouchPoints 一并归零：桌面浏览器通常没有触摸点。
     */
    /** 从页面抓到、存在原生侧、不受导航影响的凭据 */
    private volatile String hookedToken;

    /** 从页面请求头里看到的自定义鉴权字段（只有名字和长度，不含值） */
    private volatile String seenAuthHeaders;

    /**
     * 页面里的 hook 抓到 token 后直接调进来。
     *
     * <p>为什么要有这一层：光鸭的登录过程中页面会跳转
     * （www -> account -> www），而 {@code window.__oreuiTokens}
     * 是挂在 window 上的，一跳转就没了。之前只在点「已完成」时去读
     * window，读到的一直是空的。
     *
     * <p>现在 hook 一抓到就立刻扔进原生字段，跳转多少次都不丢。
     */
    private final class TokenSink {
        @android.webkit.JavascriptInterface
        public void put(String json) {
            if (json == null || json.isEmpty() || "{}".equals(json)) {
                return;
            }
            hookedToken = json;
        }

        @android.webkit.JavascriptInterface
        public void note(String what) {
            android.util.Log.i("CloudLogin", "hook: " + what);
        }
    }

    /**
     * 截获登录接口返回的 token。
     *
     * <p>光鸭登录成功后 localStorage 是空的，cookie 里也只有指纹类短值
     * （deviceid / xl_fp_rt / smidV2 / thumbcache）—— 凭据既不在
     * localStorage 也不在可读 cookie 里。
     *
     * <p>换一个更可靠的位置：它登录时一定会向 account.guangyapan.com
     * 发请求，响应里带着 accessToken / refreshToken（文析的接口登录
     * 拿到的就是这两个字段）。这里 hook fetch 和 XMLHttpRequest，
     * 把响应里形如 xxxToken 的长字符串存进 window.__oreuiTokens。
     *
     * <p>比猜存储位置稳：不管它把 token 存哪、存不存，我们拿的是
     * 服务端返回的原始值。
     */
    private static final String TOKEN_HOOK_SCRIPT =
            "(function(){if(window.__oreuiTokenHook)return;window.__oreuiTokenHook=true;window.__oreuiTokens=window.__oreuiTokens||{};function grab(text){  if(!text||text.length<20||text.length>200000)return;  if(text.indexOf(\"oken\")<0)return;  var o;try{o=JSON.parse(text);}catch(e){return;}  var walk=function(v){    if(!v||typeof v!==\"object\")return;    for(var k in v){      if(!Object.prototype.hasOwnProperty.call(v,k))continue;      var val=v[k];      if(typeof val===\"string\"&&val.length>=16&&         /(access|refresh|token|session|auth)/i.test(k)){        window.__oreuiTokens[k]=val;      }else if(val&&typeof val===\"object\"){walk(val);}    }  };  walk(o);  try{if(window.OreUICapture&&window.OreUICapture.put){window.OreUICapture.put(JSON.stringify(window.__oreuiTokens||{}));}}catch(e){}}try{  var of=window.fetch;  if(of){window.fetch=function(){    var args=arguments;    return of.apply(this,args).then(function(r){      try{var c=r.clone();c.text().then(grab);}catch(e){}      return r;    });  };}}catch(e){}try{  var op=XMLHttpRequest.prototype.open;  var os=XMLHttpRequest.prototype.send;  XMLHttpRequest.prototype.open=function(){    this.__oreuiUrl=arguments[1]||\"\";return op.apply(this,arguments);  };  XMLHttpRequest.prototype.send=function(){    var x=this;    x.addEventListener(\"load\",function(){      try{if(x.responseType===\"\"||x.responseType===\"text\"){grab(x.responseText);}}catch(e){}    });    return os.apply(this,arguments);  };}catch(e){}})();";

    private static final String DESKTOP_HINTS_SCRIPT =
            "(function(){"
                    + "try{"
                    + "  var fake={"
                    + "    brands:[{brand:'Chromium',version:'131'},"
                    + "            {brand:'Google Chrome',version:'131'},"
                    + "            {brand:'Not_A Brand',version:'24'}],"
                    + "    mobile:false,"
                    + "    platform:'Windows',"
                    + "    getHighEntropyValues:function(){"
                    + "      return Promise.resolve({platform:'Windows',"
                    + "        platformVersion:'10.0.0',architecture:'x86',"
                    + "        bitness:'64',model:'',mobile:false,"
                    + "        uaFullVersion:'131.0.0.0'});"
                    + "    },"
                    + "    toJSON:function(){return {brands:this.brands,mobile:false,"
                    + "      platform:'Windows'};}"
                    + "  };"
                    + "  try{Object.defineProperty(navigator,'userAgentData',"
                    + "        {get:function(){return fake;},configurable:true});}catch(e1){}"
                    + "  try{Object.defineProperty(navigator,'maxTouchPoints',"
                    + "        {get:function(){return 0;},configurable:true});}catch(e2){}"
                    + "}catch(e){}"
                    + "})();";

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
                    + "try{new MutationObserver(apply).observe(document.head||document.documentElement,"
                    + "  {childList:true,subtree:true});}catch(e){}"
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

        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setVisibility(View.GONE);
        root.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(3)));

        // 全屏 Activity 里 height=0 + weight=1 能正常拿到高度；
        // 之前做成对话框时这里会被测量成 0，界面一片空白。
        web = new WebView(this);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        web.setLayoutParams(wlp);
        root.addView(web);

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
                finishWithCredential();
            }
        });

        // 除了 UA 字符串，还要补上 Client Hints。
        //
        // 光鸭（以及越来越多站点）判断设备时看的是
        // navigator.userAgentData.mobile，而不是 UA 字符串 ——
        // WebView 默认不带这些头，站点就按「移动端」渲染，
        // 于是只能看到「下载APP」，登录入口根本不出现。
        // 光鸭（以及越来越多站点）判断设备看的是
        // navigator.userAgentData.mobile，而不是 UA 字符串。
        // WebView 的 navigator.userAgentData 永远是移动端，站点就按
        // 移动版渲染 —— 于是只看到「下载APP」，登录入口根本不出现。
        //
        web.loadUrl(CloudLoginTargets.url(platform));
    }

    /** 页面加载失败时在底部提示条上说明原因 */
    private void showLoadError(final String reason) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                bar.setVisibility(android.view.View.GONE);
                if (tvHint != null) {
                    tvHint.setText("页面加载失败：" + reason
                            + "\n检查网络后点右上角刷新，或直接重试。");
                    tvHint.setTextColor(android.graphics.Color.parseColor("#C0392B"));
                }
            }
        });
    }

    @SuppressWarnings("SetJavaScriptEnabled")
    private void configureWebView() {
        WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        // hook 抓到 token 后直接回传原生侧。页面跳转不会丢。
        // 只暴露两个写入方法，没有任何读取 API 暴露给页面脚本。
        try {
            web.addJavascriptInterface(new TokenSink(), "OreUICapture");
        } catch (Exception e) {
            android.util.Log.w("CloudLogin", "addJavascriptInterface failed", e);
        }
        ws.setDomStorageEnabled(true);
        ws.setDatabaseEnabled(true);
        ws.setJavaScriptCanOpenWindowsAutomatically(true);
        // 允许 window.open。光鸭的「用户协议」是个 <a target=_blank>，
        // 勾选框旁边的文案点开会走 window.open —— 关掉多窗口后
        // 这次点击就被吞了，表现就是「协议点不动、所以永远登不进去」。
        // 新窗口统一在当前 WebView 里打开（见 WebChromeClient）。
        ws.setSupportMultipleWindows(true);
        ws.setJavaScriptCanOpenWindowsAutomatically(true);

        // ★ 桌面 UA（夸克要带 QuarkPC 标识，见 CloudLoginTargets）
        ws.setUserAgentString(CloudLoginTargets.userAgent(platform));

        ws.setUseWideViewPort(true);
        ws.setLoadWithOverviewMode(true);

        // 必须允许缩放：登录页是按桌面 UA + width=1280 渲染的，整个页面
        // 被压进手机屏幕，扫码框和输入框都小得点不中。
        // setBuiltInZoomControls(false) 会连双指缩放一起关掉 ——
        // 它关的是「缩放能力」，不只是那个 +- 按钮。
        ws.setSupportZoom(true);
        ws.setBuiltInZoomControls(true);
        // 只保留双指缩放，不要屏幕上那个丑 +- 控件
        ws.setDisplayZoomControls(false);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            // 登录链里有 http 跳转（UC 的 su.uc.cn），https 页面跳过去要放行
            ws.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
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
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)));
                } catch (Exception ignore) {
                }
                return true;
            }

            @Override
            public void onPageStarted(WebView v, String url, android.graphics.Bitmap favicon) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
                    // 必须早于页面的 SPA 脚本判断设备，否则改晚了没用
                    v.evaluateJavascript(DESKTOP_HINTS_SCRIPT, null);
                    // hook 更要早 —— 登录请求可能在页面刚加载时就发出去
                    v.evaluateJavascript(TOKEN_HOOK_SCRIPT, null);
                    v.evaluateJavascript(VIEWPORT_SCRIPT, null);
                }
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                bar.setVisibility(View.GONE);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
                    v.evaluateJavascript(VIEWPORT_SCRIPT, null);
                    // 打一次实际 UA 和视口宽度。排查「明明设了桌面 UA
                    // 却还是移动版」时，能立刻看出是哪一层没生效。
                    v.evaluateJavascript(
                            "(function(){return 'ua='+navigator.userAgent"
                                    + "+' w='+window.innerWidth"
                                    + "+' dpr='+window.devicePixelRatio;})()", value -> {
                                android.util.Log.i("CloudLogin", "page: " + value);
                                // 也显示在底部提示条上：用户没法看 logcat，
                                // 但截图能看到，排查时省一轮往返
                                  // 只在光鸭上显示：它的移动 / 桌面两套页面差别
                                  // 太大，排查「进了营销页」时需要知道实际
                                  // UA 和视口宽度
                                  if (tvHint != null && value != null
                                          && platform == CloudLink.Platform.GUANGYA) {
                                      tvHint.setText("页面环境：" + value);
                                  }
                            });
                }
            }

            /**
             * 主资源加载失败时给个明确提示。
             *
             * <p>之前什么都不显示，页面白着，用户只能猜是网卡了还是登录页
             * 挂了。子资源失败（图片、埋点）不提示 —— 那些不影响登录。
             */
            /**
             * 偷看页面发出的请求头。
             *
             * <p>光鸭的 token 既不在 localStorage、也不在可读 cookie 里
             * （cookie 明细全是 70 字节以内的指纹值），JS 层 hook fetch
             * 也没抓到。那它一定是在请求头里 —— 关注 Authorization /
             * X-Token 之类的字段，打出来就知道真实名字。
             */
            @Override
            public android.webkit.WebResourceResponse shouldInterceptRequest(
                    WebView v, android.webkit.WebResourceRequest req) {
                try {
                    String host = req.getUrl().getHost();
                    if (host != null && host.contains("guangyapan")) {
                        java.util.Map<String, String> h = req.getRequestHeaders();
                        StringBuilder sb = new StringBuilder();
                        for (java.util.Map.Entry<String, String> e : h.entrySet()) {
                            String k = e.getKey();
                            String val = String.valueOf(e.getValue());
                            // 只记名字和长度，不记值
                            if (k.startsWith("Authorization") || k.startsWith("X-")
                                    || k.toLowerCase().contains("token")
                                    || k.toLowerCase().contains("auth")
                                    || k.startsWith("Cookie")) {
                                sb.append(k).append("(").append(val.length()).append(") ");
                            }
                        }
                        if (sb.length() > 0) {
                            seenAuthHeaders = host + " " + sb;
                        }
                        // ★ 真正的收获：把 Authorization 的值存下来。
                        // 光鸭登录后调 api 时带的是
                        //   Authorization: <819 字符>
                        // 它既不在 localStorage、也不在可读 cookie 里，
                        // JS 层 hook 也被 axios 的默认 headers 绕过了 ——
                        // 只有请求头这条路能拿到。
                        for (java.util.Map.Entry<String, String> e : h.entrySet()) {
                            if (e.getKey() != null
                                    && e.getKey().equalsIgnoreCase("Authorization")) {
                                String val = String.valueOf(e.getValue());
                                if (val != null && val.length() > 16) {
                                    hookedToken = val;
                                }
                            }
                        }
                    }
                } catch (Exception ignore) {
                }
                return null;
            }

            @Override
            public void onReceivedError(WebView v, android.webkit.WebResourceRequest req,
                                        android.webkit.WebResourceError err) {
                if (req != null && req.isForMainFrame()) {
                    showLoadError(String.valueOf(err.getDescription()));
                }
            }

            @SuppressWarnings("deprecation")
            @Override
            public void onReceivedError(WebView v, int errorCode, String description,
                                        String failingUrl) {
                // 只有老 API 会走到这里，且只有主文档失败才提示
                if (failingUrl != null && failingUrl.equals(v.getUrl())) {
                    showLoadError(description);
                }
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView v, int newProgress) {
                bar.setVisibility(newProgress >= 100 ? View.GONE : View.VISIBLE);
                bar.setProgress(newProgress);
                if (newProgress > 50 && newProgress < 100
                        && Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
                    v.evaluateJavascript(VIEWPORT_SCRIPT, null);
                }
            }

            /**
             * 页面里的 window.open（比如「用户协议」链接）在当前 WebView 打开，
             * 不另起窗口 —— 另起窗口的话用户会跑到一个没有「已完成」按钮的
             * 页面上，回不来。
             */
            @Override
            public boolean onCreateWindow(WebView view, boolean isDialog,
                                          boolean isUserGesture, android.os.Message resultMsg) {
                if (resultMsg == null) {
                    return false;
                }
                WebView popup = new WebView(view.getContext());
                popup.getSettings().setJavaScriptEnabled(true);
                // popup 必须沿用同一个桌面 UA —— 默认构造的 WebView 是
                // 系统默认（移动端）UA，光鸭一看到移动 UA 就渲染成
                // 「下载APP」的营销页，登录框根本不出来
                popup.getSettings().setUserAgentString(
                        CloudLoginTargets.userAgent(platform));
                popup.setWebViewClient(new WebViewClient() {
                    @Override
                    public boolean shouldOverrideUrlLoading(WebView v, String url) {
                        if (url == null) {
                            return false;
                        }
                        // 把弹窗要去的地址交给主 WebView
                        web.loadUrl(url);
                        return true;
                    }
                });
                ((WebView.WebViewTransport) resultMsg.obj).setWebView(popup);
                resultMsg.sendToTarget();
                return true;
            }
        });
    }

    /**
     * 收尾：读 cookie（+ localStorage），校验通过再返回。
     *
     * <p>校验这一步很重要。之前不校验，用户在推广页上点「已完成」也会提示
     * 「已登录」，然后下载照样失败 —— 用户完全不知道该怪谁。现在缺什么
     * 就直说缺什么。
     */
    private void finishWithCredential() {
        // 先把 WebView 的 cookie 落盘，再读。
        // CookieManager 的内存态和磁盘态是分开的，不 flush 可能读到旧值。
        try {
            android.webkit.CookieManager.getInstance().flush();
        } catch (Exception ignore) {
        }

        final String cookie = collectCookie(platform);
        String token = collectLocalStorage(platform);
        if (token == null || token.isEmpty()) {
            // localStorage 里没有 —— 光鸭就是这种情况（实测完全为空）。
            // 退回用 hook 抓到的 token。
            token = collectHookedToken();
        }

        if (!looksLoggedIn(platform, cookie, token)) {
            String missing = missingHint(platform);
            // 把实际拿到的 cookie 名字列出来 —— 用户据此能看出到底缺哪个，
            // 也方便我们判断是「没登上」还是「取错了」
            String got = cookieNames(platform);
            String why = got.isEmpty() ? "\n当前没有读到任何 cookie。"
                    : "\n已读到：" + got;
            // 光鸭这类走 localStorage 的，还要把实际有的 key 列出来 ——
            // 「没读到」可能是没登录，也可能是站点换了 key 名
            String ls = CloudLoginTargets.usesLocalStorage(platform)
                    ? "\nlocalStorage：" + listLocalStorageKeys()
                    : "";
            tvHint.setText("没检测到有效的登录状态。" + missing + why + ls
                    + "\ncookie 明细：" + cookieDetail(platform)
                    + "\nhook：" + (hookedToken == null
                        ? "没抓到任何 token"
                        : hookedToken)
                    + "\n请求头：" + (seenAuthHeaders == null
                        ? "没看到任何鉴权头"
                        : seenAuthHeaders));
            tvHint.setTextColor(Color.parseColor("#C0392B"));
            return;
        }

        // 存之前先自检一次：拿这串 cookie 真的发一个请求。
        // 只校验「有没有 __puus」不够 —— 有也可能是过期的或者域不对。
        // 自检失败就直接告诉用户，而不是存下来然后下载时才 401。
        if (cookie != null && !cookie.isEmpty()) {
            String probeError = selfCheck(platform, cookie);
            if (probeError != null) {
                String why = probeError.isEmpty()
                        ? "Cookie 拿到了，但用它请求网盘仍然被拒。"
                        : "Cookie 拿到了，但用它请求网盘失败了：" + probeError;
                tvHint.setText(why + "\n已读到：" + cookieNames(platform)
                        + "\n" + cookieByDomain(platform));
                tvHint.setTextColor(Color.parseColor("#C0392B"));
                return;
            }
        }

        CredentialStore store = CloudMirrorResolver.store();
        if (store != null) {
            if (cookie != null && !cookie.isEmpty()) {
                store.save(platform, cookie);
            }
            if (token != null && !token.isEmpty()) {
                store.saveToken(platform, token);
            }
        }

        Intent data = new Intent();
        if (cookie != null) {
            data.putExtra(EXTRA_RESULT_COOKIE, cookie);
        }
        if (token != null) {
            data.putExtra(EXTRA_RESULT_TOKEN, token);
        }
        setResult(RESULT_OK, data);
        finish();
    }

    private String missingHint(CloudLink.Platform p) {
        switch (p) {
            case QUARK:
            case UC:
                return "需要 Cookie 里同时有 __pus 和 __puus。请在页面上完成登录，"
                        + "看到文件列表后再点「已完成」。";
            case GUANGYA:
                return "需要拿到登录 token。请在页面上扫码或输入账号登录，"
                        + "看到自己的文件列表后再点「已完成」。";
            default:
                return "";
        }
    }

    /**
     * 登录态是否齐全。
     *
     * <p>夸克 / UC 看两个 cookie；光鸭看 token
     * （它既不用 localStorage 也不写可读 cookie，token 靠 hook 登录响应拿到）。
     */
    static boolean looksLoggedIn(CloudLink.Platform p, String cookie, String token) {
        switch (p) {
            case QUARK:
            case UC:
                return hasCookie(cookie, "__pus") && hasCookie(cookie, "__puus");
            case GUANGYA:
                return token != null && !token.isEmpty();
            default:
                return cookie != null && !cookie.isEmpty();
        }
    }

    private static boolean hasCookie(String cookie, String name) {
        if (cookie == null || cookie.isEmpty()) {
            return false;
        }
        for (String pair : cookie.split(";")) {
            String t = pair.trim();
            int eq = t.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            if (t.substring(0, eq).trim().equals(name)) {
                return eq + 1 < t.length();
            }
        }
        return false;
    }

    /**
     * 用刚拿到的 cookie 发一个轻量请求，确认它真的有效。
     *
     * <p>只看「有没有 __puus」不够：值可能是过期的、可能是别的账号的、
     * 也可能域不对导致服务端不认。真发一次才靠谱。
     *
     * <p>用的是「获取用户信息」接口 —— 它需要登录态但不需要分享 ID，
     * 最适合做这个校验。
     *
     * @return null 表示通过；否则返回错误描述
     */
    private String selfCheck(CloudLink.Platform p, String cookie) {
        try {
            String url;
            switch (p) {
                case QUARK:
                    // 必须用 member，不能用 config —— config 是站点配置接口，
                    // 不带 cookie 也返回 200，拿它做自检等于没检，
                    // 结果是无效 cookie 被存下来、下载时才 401。
                    url = "https://drive-pc.quark.cn/1/clouddrive/member"
                            + "?pr=ucpro&fr=pc&fetch_subscribe=true&_ch=home";
                    break;
                case UC:
                    url = "https://pc-api.uc.cn/1/clouddrive/member"
                            + "?pr=UCBrowser&fr=pc&fetch_subscribe=true&_ch=home";
                    break;
                default:
                    // 123 / 光鸭走 localStorage token，这里没有通用轻量接口
                    return null;
            }
            java.util.Map<String, String> h = new java.util.HashMap<String, String>();
            h.put("Cookie", cookie);
            h.put("User-Agent", CloudLoginTargets.userAgent(p));
            h.put("Referer", CloudLoginTargets.url(p));
            String text = CloudHttp.get(url, h);
            org.json.JSONObject o = new org.json.JSONObject(text);
            int status = o.optInt("status", 0);
            int code = o.optInt("code", 0);
            if (status == 401 || code == 31001) {
                return "服务端不认这串 Cookie（HTTP 401）";
            }
            if (status != 200 && code != 0) {
                return "status=" + status + " code=" + code;
            }
            return null;
        } catch (Exception e) {
            return e.getMessage();
        }
    }

    /**
     * 逐域列出读到了什么。
     *
     * <p>夸克的 {@code __puus} 可能只挂在某一个域上。只列总名单看不出
     * 它是从哪来的、别的域有没有覆盖掉它。
     */
    private String cookieByDomain(CloudLink.Platform p) {
        android.webkit.CookieManager cm = android.webkit.CookieManager.getInstance();
        StringBuilder sb = new StringBuilder();
        for (String probe : CloudLoginTargets.cookieProbes(p)) {
            String raw = cm.getCookie(probe);
            String host = probe.replace("https://", "");
            if (raw == null || raw.isEmpty()) {
                sb.append(host).append("(空) ");
                continue;
            }
            int count = 0;
            StringBuilder names = new StringBuilder();
            for (String pair : raw.split(";")) {
                if (pair.indexOf('=') > 0) {
                    if (count > 0) {
                        names.append(",");
                    }
                    names.append(pair.substring(0, pair.indexOf('=')).trim());
                    count++;
                }
            }
            sb.append(host).append("[").append(names).append("] ");
        }
        return sb.toString();
    }

    /** 把各探针域上读到的 cookie 名字去重列出，用于诊断 */
    private String cookieNames(CloudLink.Platform p) {
        android.webkit.CookieManager cm = android.webkit.CookieManager.getInstance();
        java.util.LinkedHashSet<String> names = new java.util.LinkedHashSet<String>();
        for (String probe : CloudLoginTargets.cookieProbes(p)) {
            String raw = cm.getCookie(probe);
            if (raw == null || raw.isEmpty()) {
                continue;
            }
            for (String pair : raw.split(";")) {
                int eq = pair.indexOf('=');
                if (eq > 0) {
                    names.add(pair.substring(0, eq).trim());
                }
            }
        }
        StringBuilder sb = new StringBuilder();
        for (String n : names) {
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(n);
        }
        return sb.toString();
    }

    /** 取目标域的 cookie，按名字去重后拼成一个 Cookie 头 */
    /**
     * 列出所有 cookie 的名字和值长度，按域名分组。
     *
     * <p>登录 token 通常是个长字符串，而指纹 / 缓存类 cookie 都很短。
     * 光看名字猜不出哪个是 token 时，值长度是最快的筛选依据。
     */
    private String cookieDetail(CloudLink.Platform p) {
        android.webkit.CookieManager cm = android.webkit.CookieManager.getInstance();
        StringBuilder sb = new StringBuilder();
        for (String probe : CloudLoginTargets.cookieProbes(p)) {
            String raw;
            try {
                raw = cm.getCookie(probe);
            } catch (Exception e) {
                continue;
            }
            if (raw == null || raw.isEmpty()) {
                continue;
            }
            String host = probe.replace("https://", "");
            sb.append("\n[").append(host).append("] ");
            boolean first = true;
            for (String pair : raw.split(";")) {
                String t = pair.trim();
                int eq = t.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                String n = t.substring(0, eq).trim();
                int vlen = t.length() - eq - 1;
                if (!first) {
                    sb.append(", ");
                }
                sb.append(n).append("(").append(vlen).append(")");
                first = false;
            }
        }
        return sb.toString();
    }

    private String collectCookie(CloudLink.Platform p) {
        CookieManager cm = CookieManager.getInstance();
        StringBuilder sb = new StringBuilder();
        java.util.Set<String> seen = new java.util.HashSet<String>();
        // 探针按「域名从具体到宽泛」排过序，先读到的优先。
        // 同名 cookie 可能同时存在于 pan.quark.cn 和 .quark.cn 上，
        // 值不一定相同；具体域的那份才是登录时写下的。
        for (String probe : CloudLoginTargets.cookieProbes(p)) {
            String raw = cm.getCookie(probe);
            if (raw == null || raw.isEmpty()) {
                continue;
            }
            for (String pair : raw.split(";")) {
                String s = pair.trim();
                int eq = s.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                String n = s.substring(0, eq).trim();
                if (n.isEmpty() || !seen.add(n)) {
                    continue;
                }
                if (sb.length() > 0) {
                    sb.append("; ");
                }
                sb.append(s);
            }
        }
        return sb.toString();
    }

    /**
     * 读 localStorage 里的登录凭据。
     *
     * <p>123 和光鸭把 token 放在这里，cookie 里没有。值可能是纯 token，
     * 也可能是一段 JSON —— 原样存下来，由 Provider 自己解析。
     */
    /**
     * 列出 localStorage 里所有的 key 和值长度（不打印值本身）。
     *
     * <p>站点改 key 名、或者把凭据拆成几个字段存时，光看「没读到」
     * 无法判断是没登录还是取错了 key —— 把实际有的列出来就一目了然。
     */
    private String listLocalStorageKeys() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.KITKAT) {
            return "";
        }
        final Object lock = new Object();
        final String[] out = new String[1];
        final boolean[] done = new boolean[1];
        web.evaluateJavascript(
                "(function(){try{"
                        + "var a=[];"
                        + "for(var i=0;i<localStorage.length;i++){"
                        + "  var k=localStorage.key(i);"
                        + "  var v=localStorage.getItem(k)||'';"
                        + "  a.push(k+'('+(v.length>0?'有值':'空')+')');"
                        + "}"
                        + "return a.join(', ');"
                        + "}catch(e){return 'ERR:'+e;}})()",
                value -> {
                    out[0] = unquote(value);
                    synchronized (lock) {
                        done[0] = true;
                        lock.notifyAll();
                    }
                });
        synchronized (lock) {
            long deadline = System.currentTimeMillis() + 2000;
            while (!done[0]) {
                long left = deadline - System.currentTimeMillis();
                if (left <= 0) {
                    break;
                }
                try {
                    lock.wait(left);
                } catch (InterruptedException e) {
                    break;
                }
            }
        }
        String v = out[0];
        return v == null ? "" : v;
    }

    /**
     * 读 hook 抓到的 token（见 TOKEN_HOOK_SCRIPT）。
     *
     * <p>返回 JSON 字符串，形如 {"accessToken":"...","refreshToken":"..."}，
     * 由 Provider 自己挑字段。
     */
    private String collectHookedToken() {
        // 优先用原生侧存下来的 —— 页面跳转不会丢
        String native_ = hookedToken;
        if (native_ != null && !native_.isEmpty() && !"{}".equals(native_)) {
            return native_;
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.KITKAT) {
            return null;
        }
        final Object lock = new Object();
        final String[] out = new String[1];
        final boolean[] done = new boolean[1];
        web.evaluateJavascript(
                "(function(){try{return JSON.stringify(window.__oreuiTokens||{});}"
                        + "catch(e){return '{}';}})()",
                value -> {
                    out[0] = unquote(value);
                    synchronized (lock) {
                        done[0] = true;
                        lock.notifyAll();
                    }
                });
        synchronized (lock) {
            long deadline = System.currentTimeMillis() + 2000;
            while (!done[0]) {
                long left = deadline - System.currentTimeMillis();
                if (left <= 0) {
                    break;
                }
                try {
                    lock.wait(left);
                } catch (InterruptedException e) {
                    break;
                }
            }
        }
        String v = out[0];
        if (v == null || v.isEmpty() || "null".equals(v) || "{}".equals(v)) {
            return null;
        }
        return v;
    }

    private String collectLocalStorage(CloudLink.Platform p) {
        final String key = CloudLoginTargets.localStorageKey(p);
        if (key == null) {
            return null;
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.KITKAT) {
            return null;
        }
        // evaluateJavascript 是异步的；这里同步等一小会儿。
        // 不会卡界面 —— 只在用户点「已完成」时走一次，且是最多 2 秒的等待。
        final Object lock = new Object();
        final String[] out = new String[1];
        final boolean[] done = new boolean[1];
        web.evaluateJavascript(
                "(function(){try{return localStorage.getItem('" + key + "')||'';}catch(e){return '';}})()",
                new ValueCallback<String>() {
                    @Override
                    public void onReceiveValue(String value) {
                        out[0] = unquote(value);
                        synchronized (lock) {
                            done[0] = true;
                            lock.notifyAll();
                        }
                    }
                });
        synchronized (lock) {
            long deadline = System.currentTimeMillis() + 2000;
            while (!done[0]) {
                long left = deadline - System.currentTimeMillis();
                if (left <= 0) {
                    break;
                }
                try {
                    lock.wait(left);
                } catch (InterruptedException e) {
                    break;
                }
            }
        }
        String v = out[0];
        if (v == null || v.isEmpty() || "null".equals(v) || "undefined".equals(v)) {
            return null;
        }
        return v;
    }

    /**
     * evaluateJavascript 回传的是 JSON 编码过的字符串。
     *
     * <p>纯 token 会变成 {@code "abc"}（带引号），字符串里的引号和反斜杠
     * 也会被转义。这里按 JSON 字符串规则还原，而不是简单去掉首尾引号 ——
     * token 本身是 base64 或 JSON 时会踩坑。
     */
    static String unquote(String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        String s = raw.trim();
        if ("null".equals(s)) {
            return null;
        }
        if (s.length() < 2 || s.charAt(0) != '"') {
            return s;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i < s.length() - 1; i++) {
            char c = s.charAt(i);
            if (c != '\\') {
                sb.append(c);
                continue;
            }
            i++;
            if (i >= s.length() - 1) {
                break;
            }
            char e = s.charAt(i);
            switch (e) {
                case 'n':
                    sb.append('\n');
                    break;
                case 't':
                    sb.append('\t');
                    break;
                case 'r':
                    sb.append('\r');
                    break;
                case 'b':
                    sb.append('\b');
                    break;
                case 'f':
                    sb.append('\f');
                    break;
                case 'u':
                    if (i + 4 < s.length()) {
                        try {
                            sb.append((char) Integer.parseInt(s.substring(i + 1, i + 5), 16));
                            i += 4;
                        } catch (Exception ignore) {
                        }
                    }
                    break;
                default:
                    sb.append(e);
                    break;
            }
        }
        return sb.toString();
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

    /** 兼容旧调用：别的类可能还在用 cookieDomain */
    static String cookieDomain(CloudLink.Platform p) {
        return CloudLoginTargets.cookieDomain(p);
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }
}
