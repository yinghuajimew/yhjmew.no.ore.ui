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
 * 三家网盘共用的 HTTP 层。
 *
 * <p>把「发请求 → 判状态 → 解 JSON → 归一化错误」收在一处。各 Provider
 * 只关心自己的路径和参数，不用重复处理超时、重定向和错误码。
 *
 * <p>关于错误归一化：三家的响应格式不同（夸克看 status==200，123 看 code==0），
 * 但错误语义是相通的。这里统一映射成 {@link CloudException.Reason}，
 * 上层才能给出准确的提示（提取码错 vs 链接失效 vs 需要登录）。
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
                    // 网盘常有多级跳转（分享短链 → 真实域名），但不要无限跟
                    .followRedirects(true)
                    .followSslRedirects(true)
                    .build();
        }
        return client;
    }

    private CloudHttp() {
    }

    /** 一次 GET，返回响应体字符串 */
    static String get(String url, Map<String, String> headers) throws CloudException {
        Request.Builder b = new Request.Builder().url(url).get();
        applyHeaders(b, headers);
        return execute(b.build());
    }

    /** 一次 POST JSON，返回响应体字符串 */
    static String postJson(String url, String body, Map<String, String> headers)
            throws CloudException {
        Request.Builder b = new Request.Builder().url(url)
                .post(RequestBody.create(body, JSON));
        applyHeaders(b, headers);
        return execute(b.build());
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

    private static String execute(Request request) throws CloudException {
        Response response = null;
        try {
            response = client().newCall(request).execute();
            int code = response.code();
            if (code == 429) {
                throw new CloudException(CloudException.Reason.RATE_LIMITED,
                        "请求太频繁，请稍后再试", "HTTP 429");
            }
            if (code == 401 || code == 403) {
                throw new CloudException(CloudException.Reason.CREDENTIAL_EXPIRED,
                        "登录状态已失效，请重新登录", "HTTP " + code);
            }
            ResponseBody body = response.body();
            String text = body == null ? "" : body.string();
            if (!response.isSuccessful()) {
                throw new CloudException(CloudException.Reason.NETWORK,
                        "服务器返回错误", "HTTP " + code + " " + snippet(text));
            }
            return text;
        } catch (IOException e) {
            throw new CloudException(CloudException.Reason.NETWORK,
                    "网络连接失败", e.getClass().getSimpleName());
        } finally {
            if (response != null) {
                response.close();
            }
        }
    }

    /** 解析 JSON；解析不了说明网盘改版了或返回了 HTML 错误页 */
    static JSONObject json(String text) throws CloudException {
        try {
            return new JSONObject(text);
        } catch (Exception e) {
            throw new CloudException(CloudException.Reason.PROTOCOL_CHANGED,
                    "无法解析服务器响应", snippet(text));
        }
    }

    /** 取一串短文本用于报错，不泄露完整响应 */
    static String snippet(String text) {
        if (text == null) {
            return "";
        }
        String t = text.trim().replace('\n', ' ');
        return t.length() <= 120 ? t : t.substring(0, 120) + "…";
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

    /** 从链接里取 query 参数 */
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
            String k = pair.substring(0, eq);
            if (!k.equals(key)) {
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

    /** 常用 UA，各家略有差异，由 Provider 覆盖 */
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
