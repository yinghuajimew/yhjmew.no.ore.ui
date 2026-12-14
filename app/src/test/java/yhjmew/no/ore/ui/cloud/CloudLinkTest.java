package yhjmew.no.ore.ui.cloud;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.junit.Test;

/**
 * 链接解析的单测。
 *
 * <p>这些用例都取自真实的分享格式。链接识别一旦出错，用户会看到
 * 「不支持的链接」，却完全不知道哪里不对 —— 所以这里覆盖得细一些。
 */
public class CloudLinkTest {

    // ------------------------------------------------------------- 夸克

    @Test
    public void quarkSimple() {
        CloudLink l = CloudLink.parse("https://pan.quark.cn/s/1a2b3c4d5e6f");
        assertNotNull(l);
        assertEquals(CloudLink.Platform.QUARK, l.platform);
        assertEquals("1a2b3c4d5e6f", l.shareId);
        assertNull(l.passcode);
    }

    @Test
    public void quarkWithQueryPasscode() {
        CloudLink l = CloudLink.parse("https://pan.quark.cn/s/abc123?pwd=x9k2");
        assertNotNull(l);
        assertEquals("abc123", l.shareId);
        assertEquals("x9k2", l.passcode);
    }

    @Test
    public void quarkWithMobileHost() {
        CloudLink l = CloudLink.parse("https://drive.quark.cn/s/deadbeef");
        assertNotNull(l);
        assertEquals(CloudLink.Platform.QUARK, l.platform);
        assertEquals("deadbeef", l.shareId);
    }

    /** 用户常整段粘贴，链接夹在中文里 */
    @Test
    public void quarkPastedWithChineseText() {
        String raw = "我用夸克网盘分享了「Minecraft 1.26.70」，点击链接即可保存。\n"
                + "链接：https://pan.quark.cn/s/abcdef123456 提取码：a1b2\n"
                + "复制这段内容后打开夸克网盘 App";
        CloudLink l = CloudLink.parse(raw);
        assertNotNull(l);
        assertEquals(CloudLink.Platform.QUARK, l.platform);
        assertEquals("abcdef123456", l.shareId);
        assertEquals("a1b2", l.passcode);
    }

    // ------------------------------------------------------------- UC

    @Test
    public void ucSimple() {
        CloudLink l = CloudLink.parse("https://drive.uc.cn/s/99887766");
        assertNotNull(l);
        assertEquals(CloudLink.Platform.UC, l.platform);
        assertEquals("99887766", l.shareId);
    }

    @Test
    public void ucWithPasscode() {
        CloudLink l = CloudLink.parse("https://drive.uc.cn/s/aa11bb22?pwd=cc33");
        assertNotNull(l);
        assertEquals("aa11bb22", l.shareId);
        assertEquals("cc33", l.passcode);
    }

    // ------------------------------------------------------------- 123

    @Test
    public void pan123Com() {
        CloudLink l = CloudLink.parse("https://www.123pan.com/s/abcd-efgh");
        assertNotNull(l);
        assertEquals(CloudLink.Platform.PAN123, l.platform);
        assertEquals("abcd-efgh", l.shareId);
    }

    @Test
    public void pan123Cn() {
        CloudLink l = CloudLink.parse("https://www.123pan.cn/s/xyz123");
        assertNotNull(l);
        assertEquals(CloudLink.Platform.PAN123, l.platform);
        assertEquals("xyz123", l.shareId);
    }

    @Test
    public void pan123SkQuery() {
        CloudLink l = CloudLink.parse("https://www.123pan.com/s/abc?sk=1234");
        assertNotNull(l);
        // sk 是提取码，路径里的才是 shareId
        assertEquals("abc", l.shareId);
        assertEquals("1234", l.passcode);
    }

    // ------------------------------------------------------------- 拒绝

    @Test
    public void rejectsUnknownHost() {
        assertNull(CloudLink.parse("https://example.com/s/abc"));
    }

    @Test
    public void rejectsNonSharePath() {
        assertNull(CloudLink.parse("https://pan.quark.cn/list"));
    }

    @Test
    public void rejectsPlainText() {
        assertNull(CloudLink.parse("这是一段没有链接的文字"));
    }

    @Test
    public void rejectsNull() {
        assertNull(CloudLink.parse(null));
    }

    @Test
    public void rejectsEmpty() {
        assertNull(CloudLink.parse("   "));
    }

    // ------------------------------------------------------------- 工具

    @Test
    public void extractsUrlFromNoisyText() {
        assertEquals("https://pan.quark.cn/s/abc",
                CloudLink.extractUrl("看这个 https://pan.quark.cn/s/abc 好不好"));
    }

    @Test
    public void trimsTrailingPunctuation() {
        assertEquals("https://pan.quark.cn/s/abc",
                CloudLink.extractUrl("https://pan.quark.cn/s/abc。"));
    }

    @Test
    public void parseHost() {
        assertEquals("pan.quark.cn",
                CloudLink.hostOf("https://pan.quark.cn/s/abc"));
        assertEquals("drive.uc.cn",
                CloudLink.hostOf("https://drive.uc.cn:443/s/abc"));
    }

    @Test
    public void parsePath() {
        assertEquals("/s/abc", CloudLink.pathOf("https://pan.quark.cn/s/abc?pwd=1"));
    }
}
