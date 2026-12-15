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
    /**
     * 设备标识。
     *
     * <p>要跨运行保持一致 —— 账号接口会校验它和 token 是否同源。
     * 存在 CredentialStore 里，第一次生成后一直复用。
     */
    private final String deviceId;

    public GuangyaProvider(CredentialStore credentials) {
        this.credentials = credentials;
        String id = credentials == null ? null : credentials.getDeviceId();
        if (id == null || id.isEmpty()) {
            id = UUID.randomUUID().toString().replace("-", "");
        }
        this.deviceId = id;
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
            // 分享者没开「免登录下载」。
            //
            // ★ 光鸭没有「用账号 token 直接下载分享」这种路径 —— 实测
            //   把账号 Authorization 一起带上，服务端照样回 207。
            //   官方（也是文析的做法）只认这一条：先转存到自己网盘，
            //   再从自己网盘取直链。
            if (accountAuth == null || accountAuth.isEmpty()) {
                throw new CloudException(CloudException.Reason.LOGIN_REQUIRED,
                        "该光鸭分享未开启免登录下载，需要登录光鸭账号后才能下");
            }
            return transferThenResolve(session, entry, h);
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

    /**
     * 转存到自己网盘，再取直链。
     *
     * <p>分享者没开免登录下载时，这是唯一可行的路。流程（照文析）：
     * <pre>
     * POST /userres/v1/file/create_dir     {parentId:"", dirName}  → 临时文件夹
     * POST /userres/v1/restore_share       {accessToken, fileIds, parentId}
     * POST /userres/v1/get_task_status     {taskId}                → 轮询到完成
     * POST /userres/v1/file/get_file_list  {parentId, page}        → 找到转存后的文件
     * POST /userres/v1/get_res_download_url {fileId}               → 直链
     * POST /userres/v1/file/delete_file    {fileIds:[临时文件夹]}  → 清理
     * </pre>
     *
     * <p>临时文件夹用随机名，下载完（无论成败）都删掉 —— 不能把用户的
     * 网盘当成缓冲区留下垃圾。
     */
    private DownloadTarget transferThenResolve(ShareSession session, CloudEntry entry,
                                               Map<String, String> accountHeaders)
            throws CloudException {
        String tempName = "oreui_" + UUID.randomUUID().toString().replace("-", "");
        String folderId = null;
        try {
            // 1) 建临时文件夹
            folderId = createTempFolder(tempName, accountHeaders);

            // 2) 转存
            JSONObject restore = new JSONObject();
            try {
                restore.put("accessToken", session.get("accessToken"));
                restore.put("parentId", folderId);
                restore.put("fileIds", new JSONArray().put(entry.id));
            } catch (Exception e) {
                throw new CloudException(CloudException.Reason.UNKNOWN, "构造请求失败");
            }
            JSONObject r = postAccount("/userres/v1/restore_share", restore, accountHeaders);
            waitTask(r.optJSONObject("data"), accountHeaders);

            // 3) 在临时文件夹里找到转存后的文件
            String newId = findInFolder(folderId, entry.name, accountHeaders);
            if (newId == null) {
                throw new CloudException(CloudException.Reason.PROTOCOL_CHANGED,
                        "光鸭转存后没找到文件，可能转存失败");
            }

            // 4) 取直链
            JSONObject q = new JSONObject();
            try {
                q.put("fileId", newId);
            } catch (Exception e) {
                throw new CloudException(CloudException.Reason.UNKNOWN, "构造请求失败");
            }
            JSONObject resp = postAccount("/userres/v1/get_res_download_url", q, accountHeaders);
            JSONObject data = resp.optJSONObject("data");
            if (data == null) {
                throw new CloudException(CloudException.Reason.PROTOCOL_CHANGED,
                        "光鸭转存后没有返回下载信息");
            }
            String url = firstNonEmpty(data,
                    "signedURL", "signedUrl", "downloadUrl", "download_url", "url", "cdnUrl");
            if (url.isEmpty()) {
                throw new CloudException(CloudException.Reason.PROTOCOL_CHANGED,
                        "光鸭转存后未返回有效下载地址");
            }
            Map<String, String> dlHeaders = new HashMap<String, String>();
            dlHeaders.put("User-Agent", UA);
            dlHeaders.put("Referer", WEB + "/");
            return new DownloadTarget(url, 0, dlHeaders, session.platform);
        } finally {
            // 清理临时文件夹 —— 不管成功失败都不能在用户网盘里留垃圾。
            // 这里失败不影响下载结果，所以只吞掉异常。
            if (folderId != null) {
                try {
                    JSONObject del = new JSONObject();
                    del.put("fileIds", new JSONArray().put(folderId));
                    JSONObject dr = postAccount("/userres/v1/file/delete_file",
                            del, accountHeaders);
                    waitTask(dr.optJSONObject("data"), accountHeaders);
                } catch (Exception ignore) {
                }
            }
        }
    }

    /** 在个人网盘根目录建一个临时文件夹，返回它的 id */
    private String createTempFolder(String name, Map<String, String> accountHeaders)
            throws CloudException {
        JSONObject body = new JSONObject();
        try {
            body.put("parentId", "");
            body.put("dirName", name);
            body.put("failIfNameExist", false);
        } catch (Exception e) {
            throw new CloudException(CloudException.Reason.UNKNOWN, "构造请求失败");
        }
        JSONObject root = postAccount("/userres/v1/file/create_dir", body, accountHeaders);
        JSONObject data = root.optJSONObject("data");
        if (data == null) {
            throw new CloudException(CloudException.Reason.PROTOCOL_CHANGED,
                    "光鸭创建临时文件夹失败", "data 为空");
        }
        waitTask(data, accountHeaders);
        String id = firstNonEmpty(data, "fileId", "id");
        if (id.isEmpty()) {
            throw new CloudException(CloudException.Reason.PROTOCOL_CHANGED,
                    "光鸭创建临时文件夹失败", "没有返回 fileId");
        }
        return id;
    }

    /** 轮询任务到结束（create_dir / restore_share / delete_file 都可能返回 taskId） */
    private void waitTask(JSONObject data, Map<String, String> accountHeaders)
            throws CloudException {
        if (data == null) {
            return;
        }
        String taskId = data.optString("taskId", "");
        if (taskId.isEmpty()) {
            taskId = data.optString("task_id", "");
        }
        if (taskId.isEmpty()) {
            return;
        }
        for (int attempt = 0; attempt < 40; attempt++) {
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new CloudException(CloudException.Reason.UNKNOWN, "已取消");
            }
            JSONObject body = new JSONObject();
            try {
                body.put("taskId", taskId);
            } catch (Exception e) {
                throw new CloudException(CloudException.Reason.UNKNOWN, "构造请求失败");
            }
            JSONObject resp = postAccount("/userres/v1/get_task_status", body, accountHeaders);
            JSONObject d = resp.optJSONObject("data");
            if (d == null) {
                continue;
            }
            int status = d.optInt("status", -1);
            JSONObject detail = d.optJSONObject("detail");
            if (status == 2) {
                if (detail != null && detail.optInt("code", 0) != 0) {
                    throw new CloudException(CloudException.Reason.PROTOCOL_CHANGED,
                            detail.optString("msg", "光鸭文件操作失败"));
                }
                return;
            }
            if (status == 3) {
                throw new CloudException(CloudException.Reason.PROTOCOL_CHANGED,
                        detail == null ? "光鸭文件操作失败"
                                : detail.optString("msg", "光鸭文件操作失败"));
            }
        }
        throw new CloudException(CloudException.Reason.UNKNOWN,
                "光鸭转存超时，请稍后重试");
    }

    /** 在指定文件夹里按文件名找文件 id */
    private String findInFolder(String folderId, String name,
                                Map<String, String> accountHeaders) throws CloudException {
        for (int page = 0; page < 5; page++) {
            JSONObject body = new JSONObject();
            try {
                body.put("parentId", folderId);
                body.put("pageSize", 100);
                body.put("orderBy", 0);
                body.put("sortType", 0);
                body.put("page", page);
            } catch (Exception e) {
                throw new CloudException(CloudException.Reason.UNKNOWN, "构造请求失败");
            }
            JSONObject root = postAccount("/userres/v1/file/get_file_list", body, accountHeaders);
            JSONObject data = root.optJSONObject("data");
            if (data == null) {
                return null;
            }
            JSONArray list = data.optJSONArray("list");
            if (list == null) {
                list = data.optJSONArray("items");
            }
            if (list == null) {
                list = data.optJSONArray("files");
            }
            if (list == null) {
                return null;
            }
            for (int i = 0; i < list.length(); i++) {
                JSONObject item = list.optJSONObject(i);
                if (item == null) {
                    continue;
                }
                String n = firstNonEmpty(item, "fileName", "name", "file_name");
                if (name.equals(n)) {
                    return firstNonEmpty(item, "fileId", "id");
                }
            }
            if (list.length() < 100) {
                break;
            }
        }
        return null;
    }

    /** 带账号身份 POST，返回解析后的 JSON */
    private JSONObject postAccount(String path, JSONObject body,
                                   Map<String, String> accountHeaders) throws CloudException {
        String text = CloudHttp.postJson(API + path, body.toString(), accountHeaders);
        JSONObject root = CloudHttp.json(text);
        String code = root.optString("code", "0");
        if (!"0".equals(code) && !"200".equals(code)) {
            throw new CloudException(CloudException.Reason.PROTOCOL_CHANGED,
                    root.optString("msg", "光鸭请求失败"),
                    path + " code=" + code + " " + CloudHttp.snippet(text));
        }
        return root;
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
