package yhjmew.no.ore.ui.cloud;

/**
 * UC 网盘。
 *
 * <p>和夸克是同一套 {@code /1/clouddrive/} 接口，只是域名、UA 和几个参数
 * 值不同。所以只覆写差异部分 —— 复制一份出来会立刻产生两处要同步维护的
 * 相同逻辑，改一处忘一处就是线上故障。
 */
public final class UcProvider extends QuarkProvider {

    public UcProvider(CredentialStore credentials) {
        super(credentials);
    }

    @Override
    protected String base() {
        return "https://pc-api.uc.cn";
    }

    @Override
    protected String origin() {
        return "https://drive.uc.cn";
    }

    @Override
    protected String product() {
        return "UCBrowser";
    }

    @Override
    protected String userAgent() {
        return "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                + "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";
    }

    @Override
    protected boolean quark() {
        return false;
    }

    /** UC 的分享列表走 transfer_share，路径不同 */
    @Override
    protected String listPath() {
        return "transfer_share/detail";
    }

    @Override
    protected String cookieFor(CloudLink.Platform p) {
        return credentials == null ? null : credentials.get(CloudLink.Platform.UC);
    }
}
