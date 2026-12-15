package yhjmew.no.ore.ui.cloud;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 网盘分享链接的识别与拆解。
 *
 * <p>支持四家：夸克、UC、123、光鸭。链接形态差别不大，都是
 * {@code https://<域名>/s/<shareId>}，提取码有时在 {@code ?pwd=xxxx}，
 * 有时是用户另外粘贴的四位字母数字。
 *
 * <p>为什么单独一个类：链接识别要在「用户粘贴」那一刻就完成，产物是一个
 * 结构化对象。放到各自的 Provider 里会让每个 Provider 都要重复解析一遍，
 * 而且短链重定向需要网络请求，不适合放在 Provider 的构造函数里。
 */
public final class CloudLink {

    /**
     * 平台枚举。
     *
     * <p>{@link #PAN123} 保留是有意的：版本源的 link 里仍然混着 123 的分享
     * 地址，解析时必须能认出来（认出来之后直接跳过，不让它成为一个
     * 点了必然失败的下载来源）。它已经不在登录列表和下载来源里了。
     */
    public enum Platform {
        QUARK("夸克网盘"),
        UC("UC 网盘"),
        /** 已下线：下载他人分享的文件要收费 */
        PAN123("123 网盘"),
        /** 已下线：网页端非会员下载有大小限制 */
        GUANGYA("光鸭云盘");

        public final String label;

        Platform(String label) {
            this.label = label;
        }
    }

    public final Platform platform;
    /** 分享 ID，各家的叫法不同：夸克/UC 是个 32 位十六进制串，123 是 6 位左右 */
    public final String shareId;
    /** 提取码，可能为 null */
    public final String passcode;
    /** 原始链接，回调时用来显示 */
    public final String url;

    private CloudLink(Platform platform, String shareId, String passcode, String url) {
        this.platform = platform;
        this.shareId = shareId;
        this.passcode = passcode;
        this.url = url;
    }

    // ---------------------------------------------------------------- 识别

    // 夸克：https://pan.quark.cn/s/xxxxxxxx
    private static final Pattern QUARK_PATH =
            Pattern.compile("/s/([A-Za-z0-9]+)");
    // UC：https://drive.uc.cn/s/xxxxxxxx
    private static final Pattern UC_PATH =
            Pattern.compile("/s/([A-Za-z0-9]+)");
    // 123：https://www.123pan.com/s/xxxx-xxxx   或   /s/xxxxx
    private static final Pattern PAN123_PATH =
            Pattern.compile("/(?:s|123pan)/([A-Za-z0-9_-]+)");
    // 光鸭：https://www.guangyapan.com/s/1977543973513842718_aetomuS_zVounLE5
    private static final Pattern GUANGYA_PATH =
            Pattern.compile("/s/([A-Za-z0-9_]+)");

    // 提取码：?pwd=abcd / ?passcode=abcd / 123 网盘的 ?sk=1234
    private static final Pattern CODE_QUERY =
            Pattern.compile("[?&](?:pwd|pass|passcode|password|sk)=([A-Za-z0-9]{1,12})",
                    Pattern.CASE_INSENSITIVE);
    /** 用户常把「提取码：abcd」一起粘进来 */
    private static final Pattern CODE_TEXT =
            Pattern.compile("(?:提取码|访问码|密码)\\s*[:：]\\s*([A-Za-z0-9]{4})");

    /**
     * 从用户粘贴的整段文字里拆出链接。
     *
     * <p>用户往往会把「复制这段内容后打开 App…链接: https://… 提取码: abcd」
     * 整段粘过来，所以这里不是只认 URL，而是先在文本里找链接。
     *
     * @return 解析结果；认不出平台或没有 shareId 时返回 null
     */
    public static CloudLink parse(String raw) {
        if (raw == null) {
            return null;
        }
        String text = raw.trim();
        if (text.isEmpty()) {
            return null;
        }

        String url = extractUrl(text);
        if (url == null) {
            return null;
        }

        String host = hostOf(url);
        if (host == null) {
            return null;
        }

        Platform platform;
        Pattern pathPattern;
        String normalized = host.toLowerCase();
        if (normalized.equals("quark.cn") || normalized.endsWith(".quark.cn")) {
            platform = Platform.QUARK;
            pathPattern = QUARK_PATH;
        } else if (normalized.equals("uc.cn") || normalized.endsWith(".uc.cn")) {
            platform = Platform.UC;
            pathPattern = UC_PATH;
        } else if (normalized.equals("123pan.com") || normalized.endsWith(".123pan.com")
                || normalized.equals("123pan.cn") || normalized.endsWith(".123pan.cn")) {
            platform = Platform.PAN123;
            pathPattern = PAN123_PATH;
        } else if (normalized.equals("guangyapan.com") || normalized.endsWith(".guangyapan.com")) {
            platform = Platform.GUANGYA;
            pathPattern = GUANGYA_PATH;
        } else {
            return null;
        }

        Matcher m = pathPattern.matcher(pathOf(url));
        if (!m.find()) {
            return null;
        }
        String shareId = m.group(1);

        return new CloudLink(platform, shareId, extractPasscode(text, url), url);
    }

    /** 只在链接本身里找提取码，不含「提取码：」这种中文写法 */
    public static String passcodeOfUrl(String url) {
        Matcher m = CODE_QUERY.matcher(url);
        return m.find() ? m.group(1) : null;
    }

    private static String extractPasscode(String text, String url) {
        String fromUrl = passcodeOfUrl(url);
        if (fromUrl != null) {
            return fromUrl;
        }
        Matcher m = CODE_TEXT.matcher(text);
        return m.find() ? m.group(1) : null;
    }

    // ---------------------------------------------------------------- URL 小工具

    /**
     * 从一段文字里揪出第一个 http(s) 链接。
     *
     * <p>不用 java.net.URL：它对中文标点、空格的处理很容易把尾巴一起吞进去，
     * 而用户粘的内容里通常紧跟着「提取码」之类的中文。
     */
    static String extractUrl(String text) {
        int start = indexOfScheme(text);
        if (start < 0) {
            return null;
        }
        int end = start;
        while (end < text.length()) {
            char c = text.charAt(end);
            if (c == ' ' || c == '\n' || c == '\r' || c == '\t' || c == '　') {
                break;
            }
            // 中文标点通常是用户描述的一部分，链接在这里结束
            if (c > 0x4E00 || c == '，' || c == '。' || c == '：') {
                break;
            }
            end++;
        }
        String url = text.substring(start, end);
        // 结尾常见的标点去掉
        while (url.length() > 0 && "，。、；：！？)）】」'".indexOf(url.charAt(url.length() - 1)) >= 0) {
            url = url.substring(0, url.length() - 1);
        }
        return url.isEmpty() ? null : url;
    }

    private static int indexOfScheme(String text) {
        int a = text.indexOf("https://");
        int b = text.indexOf("http://");
        if (a < 0) {
            return b;
        }
        if (b < 0) {
            return a;
        }
        return Math.min(a, b);
    }

    /** 取 host，去掉端口和用户信息 */
    static String hostOf(String url) {
        int schemeEnd = url.indexOf("://");
        if (schemeEnd < 0) {
            return null;
        }
        int start = schemeEnd + 3;
        int end = start;
        while (end < url.length()) {
            char c = url.charAt(end);
            if (c == '/' || c == '?' || c == '#' || c == ':') {
                break;
            }
            end++;
        }
        if (end <= start) {
            return null;
        }
        return url.substring(start, end);
    }

    /** 取 path（不含 query 和 fragment） */
    static String pathOf(String url) {
        int schemeEnd = url.indexOf("://");
        if (schemeEnd < 0) {
            return url;
        }
        int start = url.indexOf('/', schemeEnd + 3);
        if (start < 0) {
            return "/";
        }
        int end = start;
        while (end < url.length()) {
            char c = url.charAt(end);
            if (c == '?' || c == '#') {
                break;
            }
            end++;
        }
        return url.substring(start, end);
    }
}
