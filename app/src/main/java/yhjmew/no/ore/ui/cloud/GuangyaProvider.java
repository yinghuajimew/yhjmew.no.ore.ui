package yhjmew.no.ore.ui.cloud;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 光鸭云盘。
 *
 * <p>实测流程（游客，2026-12）：
 * <pre>
 * POST /userres/v1/get_share_summary        {shareId}            → 标题/大小
 * POST /userres/v1/get_share_access_token   {shareId, code}      → accessToken
 * POST /userres/v1/get_share_page_files_list {accessToken, parentId, pageSize}
 * POST /userres/v1/get_share_download_url   {fileId, accessToken}
 * </pre>
 *
 * <p>三个坑，都是实测踩出来的：
 * <ul>
 *   <li>分享列表是 {@code get_share_page_files_list}，不是 {@code file/get_file_list}
 *       —— 后者是个人网盘用的，拿分享 token 去调会回 117「无效token」。</li>
 *   <li>请求头要带 {@code did}（随机 UUID 去连字符）、{@code dt: 4} 和
 *       {@code traceparent}。少了不会报错，只是 token 被判无效。</li>
 *   <li>取直链可能返回 {@code code=207「分享者未开启免登录下载」}——
 *       这是**分享者的设置**，不是我们出错。这种情况只能提示用户去网页登录。</li>
 * </ul>
 */
public final class GuangyaProvider implements CloudProvider {

    private static final String API = "https://api.guangyapan.com";
    private static final String WEB = "https://www.guangyapan.com";
    private static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36";

    private final CredentialStore credentials;
    /** 设备标识：每次运行随机生成，但要和取 token 时用的一致 */
    private final String deviceId = UUID.randomUUID().toString().replace("-", "");

    public GuangyaProvider(CredentialStore credentials) {
        this.credentials = credentials;
    }

    /**
     * 账号接口要的那套 X-* 设备头。
     *
     * <p>匿名接口只认 {@code did}/{@code dt}，但一旦带上账号
     * Authorization，光鸭还会校验这几个字段。少了就当成无效 token。
     *
     * <p>{@code X-Device-Sign} 看着是签名，但文析那边是**伪造**的：
     * {@code wdi10.<32位hex>xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx}。
     * 服务端并不验签，只要求格式对得上。这里照同样格式生成。
     */
    private void putAccountHeaders(Map<String, String> h) {
        h.put("X-Client-Id", "aMe-8VSlkrbQXpUR");
        h.put("X-Client-Version", "0.0.1");
        h.put("X-Device-Id", deviceId);
        h.put("X-Device-Model", "chrome%2F131.0.0.0");
        h.put("X-Device-Name", "PC-Chrome");
        h.put("X-Device-Sign", "wdi10." + deviceId
                + "xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx");
        h.put("X-Os-Version", "Win32");
        h.put("X-Platform-Version", "1");
        h.put("X-Protocol-Version", "301");
        h.put("X-Sdk-Version", "9.1.3");
    }

    private String cookie() {
        return credentials == null ? null : credentials.get(CloudLink.Platform.GUANGYA);
    }

    // ------------------------------------------------------------- openShare

    @Override
    public ShareSession openShare(CloudLink link) throws CloudException {
        JSONObject body = new JSONObject();
        try {
            body.put("shareId", link.shareId);
        } catch (Exception e) {
            throw new CloudException(CloudException.Reason.UNKNOWN, "构造请求失败");
        }

        JSONObject data = postData("/userres/v1/get_share_summary", body);

        int status = data.optInt("shareStatus", 1);
        if (status == 0) {
            throw new CloudException(CloudException.Reason.LINK_GONE, "光鸭分享已失效");
        }

        String title = data.optString("title", "");
        if (title.isEmpty()) {
            title = data.optString("shareName", "光鸭分享");
        }

        // 分享根目录的 parentId 是空串（不是 "0"）
        Map<String, String> meta = new HashMap<String, String>();
        meta.put("shareId", link.shareId);
        meta.put("passcode", link.passcode == null ? "" : link.passcode);
        meta.put("accessToken", fetchAccessToken(link));

        return new ShareSession(CloudLink.Platform.GUANGYA, link.shareId,
                title.isEmpty() ? "光鸭分享" : title, "", meta);
    }

    private String fetchAccessToken(CloudLink link) throws CloudException {
        JSONObject body = new JSONObject();
        try {
            body.put("shareId", link.shareId);
            body.put("code", link.passcode == null ? JSONObject.NULL : link.passcode);
        } catch (Exception e) {
            throw new CloudException(CloudException.Reason.UNKNOWN, "构造请求失败");
        }
        JSONObject data = postData("/userres/v1/get_share_access_token", body);
        String token = data.optString("accessToken", "");
        if (token.isEmpty()) {
            token = data.optString("access_token", "");
        }
        if (token.isEmpty()) {
            throw new CloudException(CloudException.Reason.BAD_PASSCODE,
                    link.passcode == null ? "光鸭分享需要提取码" : "提取码不正确");
        }
        return token;
    }

    // ------------------------------------------------------------- list

    @Override
    public List<CloudEntry> list(ShareSession session, String parentId) throws CloudException {
        List<CloudEntry> out = new ArrayList<CloudEntry>();
        java.util.Set<String> seen = new java.util.HashSet<String>();
        String cursor = null;
        String parent = parentId == null ? "" : parentId;

        for (int page = 0; page < 200; page++) {
            JSONObject body = new JSONObject();
            try {
                body.put("parentId", parent);
                body.put("pageSize", 100);
                body.put("orderBy", 0);
                body.put("sortType", 0);
                body.put("accessToken", session.get("accessToken"));
                if (cursor != null) {
                    body.put("cursor", cursor);
                }
            } catch (Exception e) {
                throw new CloudException(CloudException.Reason.UNKNOWN, "构造请求失败");
            }

            JSONObject data = postData("/userres/v1/get_share_page_files_list", body);
            JSONArray list = data.optJSONArray("list");
            if (list == null) {
                list = data.optJSONArray("items");
            }
            if (list == null || list.length() == 0) {
                break;
            }
            for (int i = 0; i < list.length(); i++) {
                JSONObject o = list.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                String id = o.optString("fileId", "");
                if (id.isEmpty() || !seen.add(id)) {
                    continue;
                }
                // fileType 8 = 文件；目录是别的值。实测 apk 是 fileType=8
                int fileType = o.optInt("fileType", 8);
                boolean dir = fileType != 8;
                out.add(new CloudEntry(
                        id,
                        o.optString("fileName", ""),
                        dir,
                        o.optLong("fileSize", -1),
                        String.valueOf(o.optLong("utime", 0))));
            }

            cursor = data.optString("cursor", "");
            if (cursor.isEmpty() || list.length() < 100) {
                break;
            }
        }
        return out;
    }

    // ------------------------------------------------------------- resolve

    @Override
    public DownloadTarget resolve(ShareSession session, CloudEntry entry) throws CloudException {
        if (entry.directory) {
            throw new CloudException(CloudException.Reason.UNKNOWN, "文件夹不能直接下载");
        }
        JSONObject body = new JSONObject();
        try {
            body.put("fileId", entry.id);
            body.put("accessToken", session.get("accessToken"));
        } catch (Exception e) {
            throw new CloudException(CloudException.Reason.UNKNOWN, "构造请求失败");
        }

        Map<String, String> h = headers();

        // 优先用账号的 Authorization。
        //
        // 分享 token（session 里的 accessToken）只在分享者开启
        // 「免登录下载」时有效；没开启的话服务端回 207，光有分享 token
        // 是绕不过去的 —— 必须要账号身份。
        //
        // 账号的 Authorization 是在网页登录时按请求头抓下来的，
        // 形如 "Bearer xxx"，所以这里不再自己拼前缀。
        String accountAuth = credentials == null
                ? null : credentials.getToken(CloudLink.Platform.GUANGYA);
        if (accountAuth != null && !accountAuth.isEmpty()) {
            h.put("Authorization", accountAuth);
            putAccountHeaders(h);
        } else {
            String ck = cookie();
            if (ck != null && !ck.isEmpty()) {
                h.put("Authorization", "Bearer " + ck);
            }
        }

        String text = CloudHttp.postJson(API + "/userres/v1/get_share_download_url",
                body.toString(), h);
        JSONObject root = CloudHttp.json(text);
        String code = root.optString("code", "0");

        if ("207".equals(code)) {
            // 分享者关掉了免登录下载。这是对方的设置，不是我们能绕的 ——
            // 除非有账号身份。
            boolean loggedIn = accountAuth != null && !accountAuth.isEmpty();
            if (loggedIn) {
                // 已经登录了还是 207：说明账号 token 用不对（可能是一次性的、
                // 或者需要配合别的头）。这属于协议问题，不再让用户去登录。
                throw new CloudException(CloudException.Reason.PROTOCOL_CHANGED,
                        "光鸭这个分享要求登录，已登录但服务端仍拒绝",
                        "服务端返回 code=207，附带的 Authorization 未被接受");
            }
            throw new CloudException(CloudException.Reason.LOGIN_REQUIRED,
                    "该光鸭分享未开启免登录下载，需要登录光鸭账号后才能下");
        }
        if (!"0".equals(code) && !"200".equals(code)) {
            throw new CloudException(CloudException.Reason.PROTOCOL_CHANGED,
                    root.optString("msg", "光鸭请求失败"), "code=" + code);
        }

        JSONObject data = root.optJSONObject("data");
        if (data == null) {
            throw new CloudException(CloudException.Reason.PROTOCOL_CHANGED, "光鸭没有返回下载信息");
        }

        String url = firstNonEmpty(data,
                "signedURL", "signedUrl", "downloadUrl", "download_url", "url", "cdnUrl");
        if (url.isEmpty()) {
            throw new CloudException(CloudException.Reason.PROTOCOL_CHANGED,
                    "光鸭未返回有效下载地址");
        }

        Map<String, String> dlHeaders = new HashMap<String, String>();
        dlHeaders.put("User-Agent", UA);
        dlHeaders.put("Referer", WEB + "/");
        return new DownloadTarget(url, 0, dlHeaders, session.platform);
    }

    private static String firstNonEmpty(JSONObject o, String... keys) {
        for (String k : keys) {
            String v = o.optString(k, "");
            if (!v.isEmpty()) {
                return v;
            }
        }
        return "";
    }

    // ------------------------------------------------------------- helper

    /**
     * 光鸭要求的请求头。
     *
     * <p>{@code did} 必须和取 token 时用的是同一个，否则会回 117「无效token」——
     * 这个错误很容易被误判成 token 过期。
     */
    private Map<String, String> headers() {
        Map<String, String> h = new HashMap<String, String>();
        h.put("Accept", "application/json, text/plain, */*");
        h.put("Content-Type", "application/json");
        h.put("User-Agent", UA);
        h.put("Origin", WEB);
        h.put("Referer", WEB + "/");
        h.put("did", deviceId);
        h.put("dt", "4");
        h.put("traceparent", "00-" + UUID.randomUUID().toString().replace("-", "")
                + "-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16) + "-01");
        return h;
    }

    private JSONObject postData(String path, JSONObject body) throws CloudException {
        String text = CloudHttp.postJson(API + path, body.toString(), headers());
        JSONObject root = CloudHttp.json(text);
        String code = root.optString("code", "0");
        if (!"0".equals(code) && !"200".equals(code)) {
            String msg = root.optString("msg", "");
            if ("117".equals(code)) {
                throw new CloudException(CloudException.Reason.CREDENTIAL_EXPIRED,
                        "光鸭分享凭据无效，请重新解析", "code=117");
            }
            throw new CloudException(CloudException.Reason.PROTOCOL_CHANGED,
                    msg.isEmpty() ? "光鸭请求失败" : msg, "code=" + code);
        }
        JSONObject data = root.optJSONObject("data");
        return data == null ? new JSONObject() : data;
    }
}
