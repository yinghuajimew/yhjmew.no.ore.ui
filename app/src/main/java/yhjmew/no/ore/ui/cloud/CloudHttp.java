package yhjmew.no.ore.ui.cloud;

import org.json.JSONObject;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 四家网盘共用的 HTTP 层。
 *
 * <p>把「发请求 → 判状态 → 解 JSON → 归一化错误」收在一处。
 *
 * <p>关于错误信息：<b>宁可长，也不要笼统。</b> 网盘接入的每一步都可能失败
 * （分享失效、提取码错、没登录、被限流、接口改版），只给一句「服务器返回
 * 错误」的话，用户和开发者都无从下手。所以这里把 HTTP 状态码、请求路径、
 * 服务端的原始 message 都带出去，并拼成一句能直接看出问题的话。
 */
final class CloudHttp {

    private static final MediaType JSON =
            MediaType.parse("application/json;charset=UTF-8");

    private static OkHttpClient client;

    static synchronized OkHttpClient client() {
        if (client == null) {
            client = new OkHttpClient.Builder()
                    .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
                    .followRedirects(true)
                    .followSslRedirects(true)
                    .build();
        }
        return client;
    }

    private CloudHttp() {
    }

    static String get(String url, Map<String, String> headers) throws CloudException {
        Request.Builder b = new Request.Builder().url(url).get();
        applyHeaders(b, headers);
        return execute(b.build(), url);
    }

    static String postJson(String url, String body, Map<String, String> headers)
            throws CloudException {
        Request.Builder b = new Request.Builder().url(url)
                .post(RequestBody.create(body, JSON));
        applyHeaders(b, headers);
        return execute(b.build(), url);
    }

    private static void applyHeaders(Request.Builder b, Map<String, String> headers) {
        if (headers == null) {
            return;
        }
        for (Map.Entry<String, String> e : headers.entrySet()) {
            if (e.getValue() != null) {
                b.header(e.getKey(), e.getValue());
            }
        }
    }

    private static String execute(Request request, String url) throws CloudException {
        Response response = null;
        try {
            response = client().newCall(request).execute();
            int code = response.code();
            ResponseBody body = response.body();
            String text = body == null ? "" : body.string();

            if (code == 429) {
                throw new CloudException(CloudException.Reason.RATE_LIMITED,
                        "请求太频繁被限流（HTTP 429）。稍等一会儿再试。",
                        pathOf(url));
            }
            if (code == 401 || code == 403) {
                // 401/403 有两种可能：没登录，或登录态过期。
                // 两者都引导去登录，但要说清楚是哪一步失败的。
                throw new CloudException(CloudException.Reason.CREDENTIAL_EXPIRED,
                        "登录状态无效或已过期（HTTP " + code + "）",
                        pathOf(url) + " · " + snippet(text));
            }
            if (!response.isSuccessful()) {
                // ★ 这里以前只写「服务器返回错误」，把 detail 丢了 ——
                //   用户截图里那句「无法下载 / 服务器返回错误」就是这么来的，
                //   完全没法排查。现在把状态码、路径、服务端原始回复都带上。
                throw new CloudException(CloudException.Reason.NETWORK,
                        "服务器返回 HTTP " + code + "（" + pathOf(url) + "）",
                        snippet(text));
            }
            return text;
        } catch (IOException e) {
            String kind = e.getClass().getSimpleName();
            String msg = e.getMessage() == null ? "" : e.getMessage();
            throw new CloudException(CloudException.Reason.NETWORK,
                    "网络请求失败：" + kind,
                    pathOf(url) + (msg.isEmpty() ? "" : " · " + msg));
        } finally {
            if (response != null) {
                response.close();
            }
        }
    }

    static JSONObject json(String text) throws CloudException {
        try {
            return new JSONObject(text);
        } catch (Exception e) {
            // 返回的不是 JSON：多半是网盘改了接口，或者被网关拦成 HTML 错误页
            throw new CloudException(CloudException.Reason.PROTOCOL_CHANGED,
                    "服务器返回的不是 JSON（可能接口已改版）",
                    snippet(text));
        }
    }

    /** 只取路径，不带查询串 —— 报错里完整 URL 太长且有敏感参数 */
    static String pathOf(String url) {
        if (url == null) {
            return "";
        }
        try {
            java.net.URI u = java.net.URI.create(url);
            String host = u.getHost();
            String path = u.getPath();
            if (host == null) {
                return url.length() > 60 ? url.substring(0, 60) : url;
            }
            return host + (path == null ? "" : path);
        } catch (Exception e) {
            return url.length() > 60 ? url.substring(0, 60) : url;
        }
    }

    /** 取一串短文本用于报错，不泄露完整响应 */
    static String snippet(String text) {
        if (text == null) {
            return "";
        }
        String t = text.trim().replace('\n', ' ').replace('\r', ' ');
        while (t.contains("  ")) {
            t = t.replace("  ", " ");
        }
        return t.length() <= 200 ? t : t.substring(0, 200) + "…";
    }

    /** 构造查询串，值为 null 的跳过 */
    static String query(String base, Map<String, String> params) {
        if (params == null || params.isEmpty()) {
            return base;
        }
        StringBuilder sb = new StringBuilder(base);
        char sep = base.indexOf('?') >= 0 ? '&' : '?';
        for (Map.Entry<String, String> e : params.entrySet()) {
            if (e.getValue() == null) {
                continue;
            }
            sb.append(sep).append(urlEncode(e.getKey()))
                    .append('=').append(urlEncode(e.getValue()));
            sep = '&';
        }
        return sb.toString();
    }

    static String urlEncode(String s) {
        try {
            return java.net.URLEncoder.encode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    static String queryParam(String url, String key) {
        int q = url.indexOf('?');
        if (q < 0) {
            return null;
        }
        String query = url.substring(q + 1);
        int hash = query.indexOf('#');
        if (hash >= 0) {
            query = query.substring(0, hash);
        }
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            if (!pair.substring(0, eq).equals(key)) {
                continue;
            }
            String v = pair.substring(eq + 1);
            try {
                return java.net.URLDecoder.decode(v, "UTF-8");
            } catch (Exception e) {
                return v;
            }
        }
        return null;
    }

    static Map<String, String> headersOf(String cookie, String ua, String origin) {
        Map<String, String> h = new HashMap<String, String>();
        if (cookie != null && !cookie.isEmpty()) {
            h.put("Cookie", cookie);
        }
        h.put("User-Agent", ua);
        if (origin != null) {
            h.put("Origin", origin);
            h.put("Referer", origin + "/");
        }
        h.put("Content-Type", "application/json;charset=UTF-8");
        h.put("Accept", "application/json, text/plain, */*");
        return h;
    }
}
