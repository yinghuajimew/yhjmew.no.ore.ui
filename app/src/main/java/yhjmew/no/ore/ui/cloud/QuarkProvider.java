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

    @Override
    /**
     * 取下载直链。
     *
     * <p><b>分享里的文件不能直接下。</b> 实测把 sharepage/detail 拿到的 fid
     * 直接丢给 file/download，返回：
     * <pre>
     *   {"status":404,"code":21001,"message":"file not found [xxx]"}
     * </pre>
     *
     * <p>正确流程是<b>先转存</b>——把分享里的文件复制到「我的网盘」，再对
     * 转存后的新 fid 调 file/download：
     * <pre>
     *   1. sharepage/save  {pwd_id, stoken, pdir_fid, to_pdir_fid,
     *                       fid_list, fid_token_list, scene:"link"}
     *      → task_id
     *   2. GET task?task_id=xxx  轮询直到 status==2
     *      → save_as.save_as_top_fids（转存后的新 fid）
     *   3. file/download  {fids:[新fid]}
     * </pre>
     *
     * <p>几个容易踩的点：
     * <ul>
     *   <li>{@code fid_token_list} 必须是目录接口给的 {@code share_fid_token}，
     *       和 fid 一一对应，漏了或错位都会被拒。</li>
     *   <li>{@code pdir_fid} 是分享里的源目录，{@code to_pdir_fid} 是目标目录
     *       （空串表示我的网盘根目录）。两个别搞混。</li>
     *   <li>转存是异步的，必须轮询任务状态，不能立刻拿新 fid 去下载。</li>
     * </ul>
     *
     * <p>副作用：每下载一次都会在用户网盘里留一份副本，空间会涨。
     * 这是夸克的设计，绕不过去 —— 除非用户自己定期清理。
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

        String fid = entry.id;

        // ---- 1) 分享文件先转存 ----
        if (entry.token != null && !entry.token.isEmpty()) {
            String savedFid = saveShare(session, entry, cookie);
            if (savedFid != null && !savedFid.isEmpty()) {
                fid = savedFid;
            }
        }

        // ---- 2) 对（可能的）新 fid 取直链 ----
        return requestDownload(session, fid, cookie);
    }

    /**
     * 把分享里的一个文件转存到我的网盘，返回转存后的新 fid。
     *
     * @return 新 fid；服务端没返回时返回 null（调用方回退用原 fid）
     */
    private String saveShare(ShareSession session, CloudEntry entry, String cookie)
            throws CloudException {
        JSONObject body = new JSONObject();
        try {
            body.put("pwd_id", session.shareId);
            body.put("stoken", session.get("stoken"));
            // 源目录：分享里的那个位置
            body.put("pdir_fid", entry.parentId == null ? "" : entry.parentId);
            // 目标目录：空串 = 我的网盘根目录
            body.put("to_pdir_fid", "");
            JSONArray fids = new JSONArray();
            fids.put(entry.id);
            body.put("fid_list", fids);
            JSONArray tokens = new JSONArray();
            tokens.put(entry.token);
            body.put("fid_token_list", tokens);
            body.put("scene", "link");
        } catch (Exception e) {
            throw new CloudException(CloudException.Reason.UNKNOWN, "构造转存请求失败");
        }

        JSONObject data = postForData("share/sharepage/save", body, cookie, session.platform);
        String taskId = data.optString("task_id", "");
        if (taskId.isEmpty()) {
            // 有些账号/场景会直接返回 save_as，不走异步
            JSONObject saveAs = data.optJSONObject("save_as");
            String direct = firstSavedFid(saveAs);
            if (direct != null) {
                return direct;
            }
            throw new CloudException(CloudException.Reason.PROTOCOL_CHANGED,
                    "转存没有返回任务 ID", CloudHttp.snippet(data.toString()));
        }

        JSONObject task = pollTask(taskId, cookie, session.platform);
        return firstSavedFid(task.optJSONObject("save_as"));
    }

    private static String firstSavedFid(JSONObject saveAs) {
        if (saveAs == null) {
            return null;
        }
        JSONArray arr = saveAs.optJSONArray("save_as_top_fids");
        if (arr == null || arr.length() == 0) {
            return null;
        }
        String v = arr.optString(0, "");
        return v.isEmpty() ? null : v;
    }

    /**
     * 轮询异步任务直到完成。
     *
     * <p>夸克的转存是异步的：save 只返回 task_id，真正的结果要再查一次。
     * status=2 表示完成，3/4 表示失败。最多等 20 次 × 500ms = 10 秒 ——
     * 实测小文件通常 1-2 秒就好，超过 10 秒基本是服务端卡住了。
     */
    private JSONObject pollTask(String taskId, String cookie, CloudLink.Platform platform)
            throws CloudException {
        for (int attempt = 0; attempt < 20; attempt++) {
            Map<String, String> q = new HashMap<String, String>();
            q.put("pr", product());
            q.put("fr", "pc");
            q.put("task_id", taskId);
            q.put("retry_index", String.valueOf(attempt));
            String url = CloudHttp.query(base() + "/1/clouddrive/task", q);

            JSONObject root = CloudHttp.json(CloudHttp.get(url, headers(cookie)));
            JSONObject data = unwrap(root, platform);

            int status = data.optInt("status", data.optInt("task_status", 0));
            if (status == 3 || status == 4) {
                throw new CloudException(CloudException.Reason.PROTOCOL_CHANGED,
                        "转存任务失败", data.optString("message", "status=" + status));
            }
            if (data.optLong("finished_at", 0) > 0 || status == 2) {
                return data;
            }
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new CloudException(CloudException.Reason.UNKNOWN, "转存被中断");
            }
        }
        throw new CloudException(CloudException.Reason.NETWORK,
                "转存超时（10 秒内没完成）。网盘繁忙时可能发生，稍后重试。");
    }

    /** 拿直链 */
    private DownloadTarget requestDownload(ShareSession session, String fid, String cookie)
            throws CloudException {
        JSONObject body = new JSONObject();
        try {
            JSONArray fids = new JSONArray();
            fids.put(fid);
            body.put("fids", fids);
        } catch (Exception e) {
            throw new CloudException(CloudException.Reason.UNKNOWN, "构造请求失败");
        }

        Map<String, String> extra = new HashMap<String, String>();
        extra.put("sys", "win32");
        extra.put("ve", quark() ? "3.23.2" : "1.6.1");

        JSONObject data = postForData("file/download", body, cookie, session.platform, extra);

        // data 可能是单个对象，也可能是数组
        JSONObject item = data;
        JSONArray arr = data.optJSONArray("data");
        if (arr != null && arr.length() > 0) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null && fid.equals(o.optString("fid", ""))) {
                    item = o;
                    break;
                }
            }
            if (item == data) {
                JSONObject first = arr.optJSONObject(0);
                if (first != null) {
                    item = first;
                }
            }
        }

        String direct = item.optString("download_url", "");
        if (direct.isEmpty()) {
            direct = item.optString("url", "");
        }
        if (direct.isEmpty()) {
            throw new CloudException(CloudException.Reason.PROTOCOL_CHANGED,
                    session.platform.label + " 没有返回可用下载链接",
                    CloudHttp.snippet(data.toString()));
        }

        Map<String, String> dlHeaders = new HashMap<String, String>();
        dlHeaders.put("User-Agent", userAgent());
        dlHeaders.put("Referer", origin() + "/");
        return new DownloadTarget(direct, 0, dlHeaders);
    }

    // ------------------------------------------------------------- 请求helper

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
        JSONObject data = root.optJSONObject("data");
        return data == null ? new JSONObject() : data;
    }
}
