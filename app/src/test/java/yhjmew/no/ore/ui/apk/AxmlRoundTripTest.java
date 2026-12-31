package yhjmew.no.ore.ui.apk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import com.reandroid.arsc.chunk.PackageBlock;
import com.reandroid.arsc.chunk.TableBlock;
import com.reandroid.arsc.chunk.xml.AndroidManifestBlock;
import com.reandroid.arsc.chunk.xml.ResXmlAttribute;
import com.reandroid.arsc.chunk.xml.ResXmlElement;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.Iterator;

/**
 * 验证 ARSCLib 能正确读写真实的 AndroidManifest.xml / resources.arsc。
 *
 * <p>ManifestPatcher 现在走的是这个库，所以这里测的是「库本身能不能用」：
 * 解析 → 改包名 → 写回 → 再解析，包名确实变了、其他东西没丢。
 *
 * <p>重点覆盖：<b>新包名比旧包名长</b>。原来的手工实现是原地替换字符串池，
 * 新包名一旦比旧包名长就直接报错（com.mojang.minecraftpe 只有 22 字符）。
 * 换这个库就是为了解掉这个限制。
 *
 * <p>测试数据是从本 App 自己打出来的 APK 里提出来的真实文件，不是手工
 * 拼的样例。这份 ARSC 的 type id 是 1..13、15（缺 14）—— 之前的
 * com.aliucord:axml 正是在这里 NPE 的，所以这个用例是有针对性的。
 */
public class AxmlRoundTripTest {

    private static final String OLD_PKG = "yhjmew.no.ore.ui";
    private static final String NEW_PKG = "com.example.very.long.package.name.for.testing";

    private static byte[] load(String name) throws Exception {
        try (InputStream in = AxmlRoundTripTest.class.getResourceAsStream("/" + name)) {
            assertNotNull("测试数据缺失: " + name, in);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    // ---------------------------------------------------------------- Manifest

    @Test
    public void manifestRoundTrip() throws Exception {
        byte[] original = load("manifest.bin");

        AndroidManifestBlock manifest = AndroidManifestBlock.load(new ByteArrayInputStream(original));
        assertEquals(OLD_PKG, manifest.getPackageName());

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        manifest.writeBytes(out);
        byte[] rewritten = out.toByteArray();

        AndroidManifestBlock again = AndroidManifestBlock.load(new ByteArrayInputStream(rewritten));
        assertEquals(OLD_PKG, again.getPackageName());
    }

    /** 关键用例：新包名比旧包名长 */
    @Test
    public void manifestLongerPackageName() throws Exception {
        byte[] original = load("manifest.bin");

        AndroidManifestBlock manifest = AndroidManifestBlock.load(new ByteArrayInputStream(original));
        assertEquals(OLD_PKG, manifest.getPackageName());

        manifest.setPackageName(NEW_PKG);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        manifest.writeBytes(out);
        byte[] rewritten = out.toByteArray();

        AndroidManifestBlock again = AndroidManifestBlock.load(new ByteArrayInputStream(rewritten));
        assertEquals(NEW_PKG, again.getPackageName());
    }

    /** 派生组件名也要能改（FileProvider 之类，属性值是「旧包名.xxx」） */
    @Test
    public void manifestDerivedNames() throws Exception {
        byte[] original = load("manifest.bin");

        AndroidManifestBlock manifest = AndroidManifestBlock.load(new ByteArrayInputStream(original));
        ResXmlElement root = manifest.getManifestElement();
        assertNotNull(root);

        int replaced = replaceInElement(root, OLD_PKG, NEW_PKG);
        assertTrue("应该有派生组件名被替换", replaced > 0);

        manifest.setPackageName(NEW_PKG);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        manifest.writeBytes(out);
        byte[] rewritten = out.toByteArray();

        AndroidManifestBlock again = AndroidManifestBlock.load(new ByteArrayInputStream(rewritten));
        assertEquals(NEW_PKG, again.getPackageName());
    }

    private static int replaceInElement(ResXmlElement element, String oldPkg, String newPkg) {
        int count = 0;
        Iterator<ResXmlAttribute> attrs = element.getAttributes();
        while (attrs.hasNext()) {
            ResXmlAttribute attr = attrs.next();
            String value = attr.getDataAsString();
            if (value == null || !value.startsWith(oldPkg + ".")) {
                continue;
            }
            attr.setDataAsString(newPkg + value.substring(oldPkg.length()));
            count++;
        }
        Iterator<ResXmlElement> children = element.getElements();
        while (children.hasNext()) {
            count += replaceInElement(children.next(), oldPkg, newPkg);
        }
        return count;
    }

    // -------------------------------------------------------------------- ARSC

    @Test
    public void arscRoundTrip() throws Exception {
        byte[] original = load("resources.arsc");

        TableBlock table = new TableBlock();
        table.readBytes(new ByteArrayInputStream(original));

        PackageBlock pkg = table.getPackages().next();
        assertEquals(OLD_PKG, pkg.getHeaderBlock().packageName().get());

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        table.writeBytes(out);
        byte[] rewritten = out.toByteArray();

        TableBlock again = new TableBlock();
        again.readBytes(new ByteArrayInputStream(rewritten));
        assertEquals(OLD_PKG, again.getPackages().next().getHeaderBlock().packageName().get());
    }

    /** 关键用例：ARSC 里的包名也能变长 */
    @Test
    public void arscLongerPackageName() throws Exception {
        byte[] original = load("resources.arsc");

        TableBlock table = new TableBlock();
        table.readBytes(new ByteArrayInputStream(original));

        PackageBlock pkg = table.getPackages().next();
        pkg.getHeaderBlock().packageName().set(NEW_PKG);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        table.writeBytes(out);
        byte[] rewritten = out.toByteArray();

        TableBlock again = new TableBlock();
        again.readBytes(new ByteArrayInputStream(rewritten));
        assertEquals(NEW_PKG, again.getPackages().next().getHeaderBlock().packageName().get());
    }
}
