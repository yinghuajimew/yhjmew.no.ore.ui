package yhjmew.no.ore.ui.cloud;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 123 网盘。
 *
 * <p>和夸克/UC 有个关键差别：**分享文件不能直接下**。123 的分享下载流程是
 * 「登录 → 把文件转存到自己网盘 → 再从自己网盘下」，中间要轮询转存任务。
 * 所以这里的 {@link #resolve} 在没登录时直接抛 {@link CloudException.Reason#LOGIN_REQUIRED}，
 * 而不是拿一个注定 403 的链接给下载器。
 *
 * <p>列目录不需要登录，所以游客仍能浏览、看到文件列表和大小。
 *
 * <p>接口：
 * <pre>
 * GET  yun.123pan.cn/b/api/share/get   {shareKey, SharePwd, ParentFileId, Page}
 * POST yun.123pan.cn/api/file/download_info  (需要登录态)
 * </pre>
 */
public final class Pan123Provider implements CloudProvider {

    private static final String SHARE_HOST = "https://yun.123pan.cn";
    private static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36";

    private final CredentialStore credentials;

    public Pan123Provider(CredentialStore credentials) {
        this.credentials = credentials;
    }

    private String cookie() {
        return credentials == null ? null : credentials.get(CloudLink.Platform.PAN123);
    }

    @Override
    public ShareSession openShare(CloudLink link) throws CloudException {
        // 先拉第一页，既能验证提取码，也能拿到标题
        JSONObject data = shareFiles(link.shareId,
                link.passcode == null ? "" : link.passcode, "0", 1);

        if (data.optBoolean("Expired", false)) {
            throw new CloudException(CloudException.Reason.LINK_GONE, "123 分享已失效");
        }

        Map<String, String> meta = new HashMap<String, String>();
        meta.put("shareKey", link.shareId);
        meta.put("passcode", link.passcode == null ? "" : link.passcode);

        String title = data.optString("ShareName", "");
        return new ShareSession(CloudLink.Platform.PAN123, link.shareId,
                title.isEmpty() ? "123 网盘分享" : title, "0", meta);
    }

    @Override
    public List<CloudEntry> list(ShareSession session, String parentId) throws CloudException {
        List<CloudEntry> out = new ArrayList<CloudEntry>();
        java.util.Set<String> seen = new java.util.HashSet<String>();
        String parent = parentId == null || parentId.isEmpty() ? "0" : parentId;

        for (int page = 1; page <= 50; page++) {
            JSONObject data = shareFiles(session.shareId, session.get("passcode"), parent, page);
            JSONArray arr = data.optJSONArray("InfoList");
            if (arr == null || arr.length() == 0) {
                break;
            }
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                String id = o.optString("FileId", "");
                if (id.isEmpty() || !seen.add(id)) {
                    continue;
                }
                out.add(new CloudEntry(
                        id,
                        o.optString("FileName", ""),
                        o.optInt("Type", 0) == 1,
                        o.optLong("Size", -1),
                        o.optString("UpdateAt", "")));
            }
            if (arr.length() < 100) {
                break;
            }
            // 分页之间留点间隔：123 对连续请求有冷却
            try {
                Thread.sleep(300);
            } catch (InterruptedException ignore) {
                break;
            }
        }
        return out;
    }

    @Override
    public DownloadTarget resolve(ShareSession session, CloudEntry entry) throws CloudException {
        if (entry.directory) {
            throw new CloudException(CloudException.Reason.UNKNOWN, "文件夹不能直接下载");
        }
        String ck = cookie();
        if (ck == null || ck.isEmpty()) {
            // 123 的分享文件必须先转存到自己网盘才能下，没有账号做不到
            throw new CloudException(CloudException.Reason.LOGIN_REQUIRED,
                    "123 网盘需要登录后才能下载（分享文件要先转存）");
        }

        // 转存 + 取直链的完整流程依赖登录态与转存任务轮询。
        // 这里先给出明确失败，等登录链路打通后再补 —— 比返回一个注定
        // 403 的链接让下载器反复重试要好。
        throw new CloudException(CloudException.Reason.LOGIN_REQUIRED,
                "123 网盘的分享下载尚未接通（需转存流程）");
    }

    // ------------------------------------------------------------- helper

    /** 拉一页分享列表 */
    private JSONObject shareFiles(String shareKey, String password, String parent, int page)
            throws CloudException {
        Map<String, String> q = new HashMap<String, String>();
        q.put("limit", "100");
        q.put("next", "0");
        q.put("orderBy", "file_name");
        q.put("orderDirection", "asc");
        q.put("shareKey", shareKey);
        q.put("ParentFileId", parent);
        q.put("Page", String.valueOf(page));
        if (password != null && !password.isEmpty()) {
            q.put("SharePwd", password);
        }

        String url = CloudHttp.query(SHARE_HOST + "/b/api/share/get", q);
        Map<String, String> h = new HashMap<String, String>();
        h.put("User-Agent", UA);
        String ck = cookie();
        if (ck != null && !ck.isEmpty()) {
            h.put("Cookie", ck);
        }

        JSONObject root = CloudHttp.json(CloudHttp.get(url, h));
        int code = root.optInt("code", -1);
        if (code != 0 && code != 200) {
            String msg = root.optString("message", "");
            if (msg.contains("密码") || msg.contains("提取码") || code == 5113) {
                throw new CloudException(CloudException.Reason.BAD_PASSCODE,
                        msg.isEmpty() ? "提取码不正确" : msg);
            }
            throw new CloudException(CloudException.Reason.PROTOCOL_CHANGED,
                    msg.isEmpty() ? "123 请求失败" : msg, "code=" + code);
        }
        JSONObject data = root.optJSONObject("data");
        return data == null ? new JSONObject() : data;
    }
}
