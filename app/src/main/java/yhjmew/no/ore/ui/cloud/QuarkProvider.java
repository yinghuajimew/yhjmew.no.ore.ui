package yhjmew.no.ore.ui.cloud;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import yhjmew.no.ore.ui.download.DownloadConfig;

/**
 * 夸克网盘。UC 网盘继承本类，只覆写域名和 UA 等少量差异。
 *
 * <p>三步走：
 * <pre>
 * POST /1/clouddrive/share/sharepage/token    {pwd_id, passcode}   → stoken
 * GET  /1/clouddrive/share/sharepage/detail   {pwd_id, stoken, pdir_fid, ver=2}
 * POST /1/clouddrive/file/download            {fids:[fid]}         → download_url
 * </pre>
 *
 * <p>响应统一带 {@code status} 字段，200 为成功；{@code code} 里是业务错误码。
 * 提取码错误时 status 不是 200 且 message 含「密码」字样 —— 这个判断依赖
 * 服务端文案，所以额外用 code 兜底，两者都不认识时才归为协议变更。
 */
public class QuarkProvider implements CloudProvider {

    // ---- UC 覆写这些 ----
    protected String base() {
        return "https://drive-pc.quark.cn";
    }

    protected String origin() {
        return "https://pan.quark.cn";
    }

    protected String product() {
        return "ucpro";
    }

    protected String userAgent() {
        return "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                + "(KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36 quark-cloud-drive/2.5.20";
    }

    /** 列表接口在两家不一样 */
    protected String listPath() {
        return "share/sharepage/detail";
    }

    protected boolean quark() {
        return true;
    }

    protected final CredentialStore credentials;

    public QuarkProvider(CredentialStore credentials) {
        this.credentials = credentials;
    }

    protected String cookieFor(CloudLink.Platform p) {
        return credentials == null ? null : credentials.get(p);
    }

    // ------------------------------------------------------------- openShare

    @Override
    public ShareSession openShare(CloudLink link) throws CloudException {
        String cookie = cookieFor(link.platform);
        JSONObject body = new JSONObject();
        try {
            body.put("pwd_id", link.shareId);
            body.put("passcode", link.passcode == null ? "" : link.passcode);
            if (quark()) {
                body.put("support_visit_limit_private_share", true);
            } else {
                body.put("share_for_transfer", true);
            }
        } catch (Exception e) {
            throw new CloudException(CloudException.Reason.UNKNOWN, "构造请求失败");
        }

        JSONObject data = postForData("share/sharepage/token", body, cookie, link.platform);

        Map<String, String> meta = new HashMap<String, String>();
        meta.put("shareId", link.shareId);
        meta.put("stoken", data.optString("stoken", ""));
        meta.put("passcode", link.passcode == null ? "" : link.passcode);

        String stoken = meta.get("stoken");
        if (stoken == null || stoken.isEmpty()) {
            // 没有 stoken 就列不了目录。提取码错时通常走到这里。
            throw new CloudException(CloudException.Reason.BAD_PASSCODE,
                    link.passcode == null ? "该分享需要提取码" : "提取码不正确");
        }

        String title = data.optString("title", "");
        String rootId = data.optString("first_fid", "");
        return new ShareSession(link.platform, link.shareId,
                title.isEmpty() ? link.platform.label : title, rootId, meta);
    }

    // ------------------------------------------------------------- list

    @Override
    public List<CloudEntry> list(ShareSession session, String parentId) throws CloudException {
        String cookie = cookieFor(session.platform);
        List<CloudEntry> out = new ArrayList<CloudEntry>();
        java.util.Set<String> seen = new java.util.HashSet<String>();
        int pageSize = quark() ? 100 : 50;

        for (int page = 1; page <= 100; page++) {
            Map<String, String> q = new HashMap<String, String>();
            q.put("pr", product());
            q.put("fr", "pc");
            q.put("pwd_id", session.shareId);
            q.put("stoken", session.get("stoken"));
            q.put("pdir_fid", parentId == null || parentId.isEmpty()
                    ? session.rootId : parentId);
            q.put("_page", String.valueOf(page));
            q.put("_size", String.valueOf(pageSize));
            q.put("_fetch_total", "1");
            q.put("_sort", quark() ? "file_type:asc,file_name:asc" : "");
            if (quark()) {
                q.put("ver", "2");
            } else {
                q.put("entry", "ft");
                q.put("fetch_file_list", "1");
                q.put("_fetch_task", "1");
                q.put("_fetch_share", "1");
            }

            String url = CloudHttp.query(
                    base() + "/1/clouddrive/" + listPath(), q);
            String text = CloudHttp.get(url, headers(cookie));
            JSONObject root = CloudHttp.json(text);
            JSONObject data = unwrap(root, session.platform);

            JSONArray list = data.optJSONArray("list");
            if (list == null) {
                break;
            }
            for (int i = 0; i < list.length(); i++) {
                JSONObject o = list.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                String fid = o.optString("fid", "");
                if (fid.isEmpty() || !seen.add(fid)) {
                    continue;
                }
                boolean dir = o.optInt("file", 1) == 0 || o.optInt("dir", 0) == 1;
                out.add(new CloudEntry(
                        fid,
                        o.optString("file_name", o.optString("name", "")),
                        dir,
                        o.optLong("size", -1),
                        o.optString("updated_at", ""),
                        // 转存时必须带；实测这个字段就在 detail 的返回里
                        o.optString("share_fid_token", ""),
                        o.optString("pdir_fid", "")));
            }

            // total 实测是 null（不是数字），optInt 会返回 0。
            // 用它判断分页会让第一页就 break，只拿到一页。
            // 改成看本页是否装满：没装满就说明到底了。
            if (list.length() < pageSize) {
                break;
            }
        }
        return out;
    }

    // ------------------------------------------------------------- resolve

    /**
     * 取下载直链。
     *
     * <p>走过两条弯路的记录，避免以后又退回错误实现：
     *
     * <p><b>错误一</b>：直接把分享目录的 fid 丢给 {@code file/download}，
     * 返回 {@code {"status":404,"code":21001,"message":"file not found"}} ——
     * 分享里的文件不在我的网盘里，那个 fid 在个人空间查不到。
     *
     * <p><b>错误二</b>：改成先 {@code sharepage/save} 转存再下载。
     * 转存确实可行，但会占用户网盘空间，容量满了就返回
     * {@code code=32003 容量超限}，一个 700MB 的包都下不了。
     *
     * <p><b>正确做法</b>：{@code file/download} 支持直接下分享文件，只是要
     * 带上分享凭证，参数和个人网盘下载完全不同：
     * <pre>
     *   file/download?sys=win32&amp;ve=6.9.7.761
     *   {
     *     "fids":         [file.id],
     *     "fids_token":   [share_fid_token],   ← 不是 fid_token_list
     *     "pwd_id":       shareId,
     *     "stoken":       stoken,
     *     "speedup_session": "",
     *     "token":        ""
     *   }
     * </pre>
     *
     * <p>三个细节都对上才成功：
     * <ul>
     *   <li>UA 必须是 {@code QuarkPC/6.9.7.761 QuarkCloudDrivePC/6.9.7.761
     *       quark-cloud-drive/2.5.40} 这一串。普通浏览器 UA 会被拒。</li>
     *   <li>{@code ve} 要写 {@code 6.9.7.761}，不是列表接口用的 3.23.2。</li>
     *   <li>参数名是 {@code fids_token}（数组），和转存用的
     *       {@code fid_token_list} 不是同一个。</li>
     * </ul>
     *
     * <p>这条路不消耗网盘空间，也就不会撞 32003。
     */
    @Override
    public DownloadTarget resolve(ShareSession session, CloudEntry entry) throws CloudException {
        if (entry.directory) {
            throw new CloudException(CloudException.Reason.UNKNOWN, "文件夹不能直接下载");
        }
        String cookie = cookieFor(session.platform);
        if (cookie == null || cookie.isEmpty()) {
            throw new CloudException(CloudException.Reason.LOGIN_REQUIRED,
                    "取下载地址需要登录" + session.platform.label);
        }
        if (entry.token == null || entry.token.isEmpty()) {
            throw new CloudException(CloudException.Reason.PROTOCOL_CHANGED,
                    "分享文件缺少凭据（share_fid_token），请重新打开分享");
        }

        Map<String, String> q = new HashMap<String, String>();
        q.put("pr", product());
        q.put("fr", "pc");
        q.put("sys", "win32");
        // 下载接口要的版本号，和列表接口的 ve=3.23.2 不是一回事
        q.put("ve", quark() ? "6.9.7.761" : "1.8.8");
        String url = CloudHttp.query(base() + "/1/clouddrive/file/download", q);

        JSONObject body = new JSONObject();
        try {
            JSONArray fids = new JSONArray();
            fids.put(entry.id);
            body.put("fids", fids);

            // 分享下载的关键：把分享凭据和文件 token 一起带上
            JSONArray tokens = new JSONArray();
            tokens.put(entry.token);
            body.put("fids_token", tokens);
            body.put("pwd_id", session.shareId);
            body.put("stoken", session.get("stoken"));
            if (quark()) {
                body.put("speedup_session", "");
                body.put("token", "");
            }
        } catch (Exception e) {
            throw new CloudException(CloudException.Reason.UNKNOWN, "构造请求失败");
        }

        // 先试游客（不带 cookie），失败再带账号重试。
        //
        // 夸克的设计：游客能用 stoken 下小文件，超过 50MB 才要求登录。
        // 但实测游客请求返回的是 401 / 「pc web guest only allows single
        // image」—— APK 一律要登录。
        //
        // ★ 这里必须 try/catch：CloudHttp 遇到 401 是直接抛异常的，
        //   不 catch 的话游客那一步的 401 会冒泡到界面，用户看到
        //   「登录状态无效或已过期」却不知道那是游客请求的错误，
        //   账号重试的代码一行都不会执行。这个 bug 让之前每次
        //   重登都显示 401，跟登录状态完全无关。
        String text = null;
        try {
            text = CloudHttp.postJson(url, body.toString(), shareHeaders(null));
            JSONObject probe = CloudHttp.json(text);
            int probeCode = probe.optInt("code", 0);
            int probeStatus = probe.optInt("status", 0);
            boolean usable = probeCode == 0 && probeStatus == 200 && !isEmptyData(probe);
            if (!usable) {
                text = null;
            }
        } catch (CloudException guestFailed) {
            // 游客被拒是预期内的，不是错误 —— 带着账号再试一次
            text = null;
        }
        if (text == null) {
            if (cookie == null || cookie.isEmpty()) {
                throw new CloudException(CloudException.Reason.LOGIN_REQUIRED,
                        "取下载地址需要登录" + session.platform.label);
            }
            text = CloudHttp.postJson(url, body.toString(), shareHeaders(cookie));
        }
        JSONObject root = CloudHttp.json(text);

        int code = root.optInt("code", 0);
        int status = root.optInt("status", 0);

        // 分享凭证失效：让用户重新打开分享
        if (code == 14001 || code == 41020) {
            throw new CloudException(CloudException.Reason.LINK_GONE,
                    "分享下载凭证已失效，请重新打开分享", "code=" + code);
        }
        // 未登录 / 需要登录
        if (code == 23018 || code == 31001 || status == 401) {
            throw new CloudException(CloudException.Reason.LOGIN_REQUIRED,
                    "取下载地址需要登录" + session.platform.label, "code=" + code);
        }
        // 容量超限 —— 这版实现不转存，理论上不该再出现，但留着说清楚
        if (code == 32003) {
            throw new CloudException(CloudException.Reason.RATE_LIMITED,
                    "夸克提示容量超限。本版本走免转存下载，理论上不需要空间；"
                            + "如仍出现，请清理网盘后重试。", "code=32003");
        }
        // 文件不存在：分享被取消或文件被删
        if (code == 21001 || status == 404) {
            throw new CloudException(CloudException.Reason.LINK_GONE,
                    "文件已不存在（分享可能被取消或文件被删）", "code=" + code);
        }

        JSONObject checked = unwrap(root, session.platform);

        // data 可能是数组，也可能是单个对象 —— 服务端两种都出现过。
        // 按数组硬解会在第二种情况下报「没有返回直链数据」，
        // 而实际响应里明明有 download_url。
        JSONObject item = null;
        JSONArray arr = checked.optJSONArray("data");
        if (arr != null && arr.length() > 0) {
            item = arr.optJSONObject(0);
        }
        if (item == null) {
            item = checked.optJSONObject("data");
        }
        // unwrap 有时已经把 data.S 提成 checked 本身
        if (item == null && checked.has("download_url")) {
            item = checked;
        }
        if (item == null) {
            throw new CloudException(CloudException.Reason.PROTOCOL_CHANGED,
                    "下载接口没有返回直链数据",
                    "响应：" + CloudHttp.snippet(root.toString()));
        }

        // 返回的 fid 必须是我们请求的那个 —— 对不上说明服务端给错了文件
        String gotFid = item.optString("fid", "");
        if (!gotFid.isEmpty() && !gotFid.equals(entry.id)) {
            throw new CloudException(CloudException.Reason.PROTOCOL_CHANGED,
                    "返回的文件和所选不一致，请刷新列表重试",
                    "want=" + entry.id + " got=" + gotFid);
        }

        String direct = item.optString("download_url", "");
        if (direct.isEmpty()) {
            direct = item.optString("url", "");
        }
        if (direct.isEmpty()) {
            // 字段名可能又变了。列出实际拿到的字段名，别只给一句
            // 「没有返回可用下载链接」—— 那对排查毫无帮助。
            StringBuilder keys = new StringBuilder();
            java.util.Iterator<String> it = item.keys();
            while (it.hasNext()) {
                if (keys.length() > 0) {
                    keys.append(", ");
                }
                keys.append(it.next());
            }
            throw new CloudException(CloudException.Reason.PROTOCOL_CHANGED,
                    session.platform.label + " 没有返回可用下载链接",
                    "返回字段：" + keys + "\n原始响应："
                            + CloudHttp.snippet(item.toString()));
        }

        // 直链必须落在网盘自己的域下，防止被转到别处
        java.net.URI uri = null;
        try {
            uri = java.net.URI.create(direct);
        } catch (Exception ignore) {
        }
        String domain = quark() ? "quark.cn" : "uc.cn";
        if (uri == null || uri.getHost() == null
                || !(uri.getHost().equals(domain) || uri.getHost().endsWith("." + domain))) {
            throw new CloudException(CloudException.Reason.PROTOCOL_CHANGED,
                    "下载地址不在预期域名下，已拒绝", CloudHttp.pathOf(direct));
        }

        Map<String, String> dlHeaders = new HashMap<String, String>();
        dlHeaders.put("User-Agent", downloadUa());
        dlHeaders.put("Referer", origin() + "/");
        if (cookie != null && !cookie.isEmpty()) {
            dlHeaders.put("Cookie", cookie);
        }
        return new DownloadTarget(direct, 0, dlHeaders, session.platform);
    }

    /**
     * 分享下载专用 UA。
     *
     * <p>实测这一长串是必须的：只写 {@code Chrome/xxx} 或
     * {@code quark-cloud-drive/2.5.20} 都会被拒，服务端要看到
     * {@code QuarkPC} + {@code QuarkCloudDrivePC} + {@code quark-cloud-drive}
     * 三个标识同时存在。
     */
    protected String downloadUa() {
        if (quark()) {
            return "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                    + "AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/130.0.0.0 Safari/537.36 "
                    + "QuarkPC/6.9.7.761 QuarkCloudDrivePC/6.9.7.761 "
                    + "quark-cloud-drive/2.5.40";
        }
        return "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                + "AppleWebKit/537.36 (KHTML, like Gecko) "
                + "uc-cloud-drive/1.8.8 Chrome/100.0.4896.160 "
                + "Electron/18.3.5.16-b62cf9c50d Safari/537.36 "
                + "Channel/ucpan_other_ch";
    }

    /**
     * 响应里没有可用的数据。
     *
     * <p>服务端有时返回 HTTP 200 + {@code {}} 或 {@code data:null}，
     * 这不算成功 —— 拿不到直链。得当成「这条路不行」，换账号重试。
     */
    private static boolean isEmptyData(JSONObject root) {
        JSONObject data = root.optJSONObject("data");
        if (data == null) {
            JSONArray arr = root.optJSONArray("data");
            return arr == null || arr.length() == 0;
        }
        JSONArray inner = data.optJSONArray("data");
        return inner == null || inner.length() == 0;
    }

    /** 分享下载请求的头（Origin/Referer 用官网，不用 API 域） */
    protected Map<String, String> shareHeaders(String cookie) {
        Map<String, String> h = new HashMap<String, String>();
        if (cookie != null && !cookie.isEmpty()) {
            h.put("Cookie", cookie);
        }
        h.put("User-Agent", downloadUa());
        h.put("Origin", origin());
        h.put("Referer", origin() + "/");
        h.put("Content-Type", "application/json;charset=UTF-8");
        h.put("Accept", "application/json, text/plain, */*");
        if (!quark()) {
            h.put("Sec-Ch-Ua",
                    "\"Not=A?Brand\";v=\"99\", \"Chromium\";v=\"100\", "
                            + "\"Google Chrome\";v=\"100\"");
        }
        return h;
    }
    /** 列表 / 转存这类普通请求的头 */
    protected Map<String, String> headers(String cookie) {
        return CloudHttp.headersOf(cookie, userAgent(), origin());
    }

    /** POST 并取出 data 对象 */
    private JSONObject postForData(String path, JSONObject body, String cookie,
                                   CloudLink.Platform platform) throws CloudException {
        return postForData(path, body, cookie, platform, null);
    }

    private JSONObject postForData(String path, JSONObject body, String cookie,
                                   CloudLink.Platform platform,
                                   Map<String, String> extra) throws CloudException {
        Map<String, String> q = new HashMap<String, String>();
        q.put("pr", product());
        q.put("fr", "pc");
        if (extra != null) {
            q.putAll(extra);
        }
        String url = CloudHttp.query(base() + "/1/clouddrive/" + path, q);
        String text = CloudHttp.postJson(url, body.toString(), headers(cookie));
        return unwrap(CloudHttp.json(text), platform);
    }

    /**
     * 校验 status 并取出 data。
     *
     * <p>夸克/UC 的成功判定是 {@code status == 200}。
     */
    protected JSONObject unwrap(JSONObject root, CloudLink.Platform platform)
            throws CloudException {
        int status = root.optInt("status", root.optInt("code") == 0 ? 200 : -1);
        if (status != 200) {
            String msg = root.optString("message", "");
            int code = root.optInt("code", 0);

            // 提取码相关：服务端文案 + 已知错误码
            if (msg.contains("密码") || msg.contains("提取码") || code == 41004
                    || code == 41005) {
                throw new CloudException(CloudException.Reason.BAD_PASSCODE,
                        msg.isEmpty() ? "提取码不正确" : msg);
            }
            if (code == 41006 || msg.contains("取消") || msg.contains("不存在")
                    || msg.contains("失效")) {
                throw new CloudException(CloudException.Reason.LINK_GONE,
                        msg.isEmpty() ? "分享已失效" : msg);
            }
            if (code == 31001 || msg.contains("登录") || msg.contains("未授权")) {
                // 实测：取直链时游客拿到的是
                //   {"status":401,"code":31001,"message":"require login [share missing]"}
                // 列目录不需要登录，只有 file/download 这一步要求。
                throw new CloudException(CloudException.Reason.LOGIN_REQUIRED,
                        "取下载地址需要登录" + platform.label);
            }
            throw new CloudException(CloudException.Reason.PROTOCOL_CHANGED,
                    msg.isEmpty() ? platform.label + " 请求失败" : msg,
                    "status=" + status + " code=" + code);
        }
            // data 有两种形态：对象（列目录等）和数组（取直链）。
            // 之前只取 optJSONObject，遇到数组就返回空对象，
            // 于是明明 status=200 且带着 download_url，却被判成
            // 「没有返回有效的直链」。
            JSONObject data = root.optJSONObject("data");
            if (data != null) {
                return data;
            }
            JSONArray arr = root.optJSONArray("data");
            if (arr != null) {
                // 包一层保持返回类型一致，调用方再用 optJSONArray("data") 取
                JSONObject wrapped = new JSONObject();
                try {
                    wrapped.put("data", arr);
                } catch (Exception e) {
                    throw new CloudException(CloudException.Reason.UNKNOWN, "解析响应失败");
                }
                return wrapped;
            }
            return new JSONObject();
        }
}
