package yhjmew.no.ore.ui.cloud;

import java.util.List;

/**
 * 一家网盘的协议适配。
 *
 * <p>三家（夸克 / UC / 123）的流程都是同一形状：
 * <ol>
 *   <li>用分享 ID 和提取码换一个「会话」——里面通常带一个短期凭证（stoken 之类）</li>
 *   <li>按目录列文件</li>
 *   <li>对选中的文件取直链</li>
 * </ol>
 *
 * <p>所以接口按这三步定义，方法抛 {@link CloudException} 来表达业务失败
 * （提取码错、链接失效、需要登录），而不是返回 null —— 调用方必须区分
 * 「失败」和「空结果」，两者对用户的提示完全不同。
 */
public interface CloudProvider {

    /** 打开分享。失败抛 CloudException。 */
    ShareSession openShare(CloudLink link) throws CloudException;

    /** 列目录。{@code parentId} 为 null 或空表示根目录。 */
    List<CloudEntry> list(ShareSession session, String parentId) throws CloudException;

    /**
     * 取直链。
     *
     * <p>返回的 URL 有时效（通常几小时），也可能被限速。调用方需要在下载
     * 失败时重新调一次本方法，而不是让用户重新粘贴链接。
     */
    DownloadTarget resolve(ShareSession session, CloudEntry entry) throws CloudException;
}
