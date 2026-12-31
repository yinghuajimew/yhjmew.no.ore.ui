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
import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;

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
        manifest.refreshFull();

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
        manifest.refreshFull();

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        manifest.writeBytes(out);
        byte[] rewritten = out.toByteArray();

        AndroidManifestBlock again = AndroidManifestBlock.load(new ByteArrayInputStream(rewritten));
        assertEquals(NEW_PKG, again.getPackageName());
    }

    @SuppressWarnings("unchecked")
    private static int replaceInElement(ResXmlElement element, String oldPkg, String newPkg) {
        int count = 0;
        Iterator<ResXmlAttribute> attrs = (Iterator<ResXmlAttribute>) element.recursiveAttributes();
        while (attrs.hasNext()) {
            ResXmlAttribute attr = attrs.next();
            // 与 ManifestPatcher.replaceInElement 保持一致：跳过 <manifest package>
            if ("package".equals(attr.getName())) {
                continue;
            }
            // 与 ManifestPatcher.replaceInElement 保持一致：跳过组件类名
            if (isClassNameAttribute(attr)) {
                continue;
            }
            String value = attr.getValueAsString();
            if (value == null || !value.startsWith(oldPkg + ".")) {
                continue;
            }
            attr.setValueAsString(newPkg + value.substring(oldPkg.length()));
            count++;
        }
        return count;
    }

    private static final Set<String> CLASS_NAME_TAGS = new HashSet<>(Arrays.asList(
            "application", "activity", "activity-alias", "service", "receiver",
            "provider", "instrumentation"));

    private static final Set<String> CLASS_NAME_ATTRS = new HashSet<>(Arrays.asList(
            "targetActivity", "backupAgent", "manageSpaceActivity",
            "parentActivityName", "appComponentFactory", "zygotePreloadName"));

    private static boolean isClassNameAttribute(ResXmlAttribute attr) {
        String attrName = attr.getName();
        if (attrName == null) {
            return false;
        }
        if (CLASS_NAME_ATTRS.contains(attrName)) {
            return true;
        }
        if (!"name".equals(attrName)) {
            return false;
        }
        ResXmlElement parent = attr.getParentElement();
        return parent != null && CLASS_NAME_TAGS.contains(parent.getName());
    }


    /**
     * 回归：新包名以「旧包名.」开头时，package 属性不能改两次。
     *
     * <p>共存模式的新包名就是这样取的（com.mojang.minecraftpe →
     * com.mojang.minecraftpe.ghjjklyui）。setPackageName 先改过一遍，
     * 紧接着的派生名替换又匹配到「旧包名.」前缀，于是变成
     * com.mojang.minecraftpe.ghjjklyui.ghjjklyui —— 和资源表对不上，
     * MT 读不出应用信息。
     */
    @Test
    public void manifestNestedPackageNameNotReplacedTwice() throws Exception {
        byte[] original = load("manifest.bin");

        AndroidManifestBlock manifest = AndroidManifestBlock.load(new ByteArrayInputStream(original));
        String nested = OLD_PKG + ".ghjjklyui";

        manifest.setPackageName(nested);
        ResXmlElement root = manifest.getManifestElement();
        assertNotNull(root);
        replaceInElement(root, OLD_PKG, nested);
        manifest.refreshFull();

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        manifest.writeBytes(out);
        byte[] rewritten = out.toByteArray();

        AndroidManifestBlock again = AndroidManifestBlock.load(new ByteArrayInputStream(rewritten));
        assertEquals("package 属性被替换了两次", nested, again.getPackageName());
    }

    /**
     * 同上的反例：replaceInElement 必须跳过 package 属性，
     * 否则 setPackageName 之后它还会再被匹配一次。
     */
    @Test
    public void replaceInElementSkipsPackageAttribute() throws Exception {
        byte[] original = load("manifest.bin");

        AndroidManifestBlock manifest = AndroidManifestBlock.load(new ByteArrayInputStream(original));
        String nested = OLD_PKG + ".ghjjklyui";
        manifest.setPackageName(nested);

        ResXmlElement root = manifest.getManifestElement();
        assertNotNull(root);
        int replaced = replaceInElement(root, OLD_PKG, nested);
        assertTrue("派生名应该仍被替换（不止 package 一个）", replaced > 0);

        manifest.refreshFull();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        manifest.writeBytes(out);
        byte[] rewritten = out.toByteArray();

        AndroidManifestBlock again = AndroidManifestBlock.load(new ByteArrayInputStream(rewritten));
        assertEquals(nested, again.getPackageName());
    }

    /**
     * 组件类名（{@code <activity android:name>} 之类）不能跟着包名改。
     *
     * <p>它们指向 dex 里的真实类。全局替换会让
     * {@code com.mojang.minecraftpe.wyuhgshsw.MainActivity} 变成
     * {@code com.mojang.minecraftpe.ghjjklyui.wyuhgshsw.MainActivity} ——
     * 这个类并不存在。
     */
    @SuppressWarnings("unchecked")
    @Test
    public void manifestClassNameNotReplaced() throws Exception {
        byte[] original = load("manifest.bin");

        AndroidManifestBlock manifest = AndroidManifestBlock.load(new ByteArrayInputStream(original));
        String nested = OLD_PKG + ".ghjjklyui";
        manifest.setPackageName(nested);

        ResXmlElement root = manifest.getManifestElement();
        assertNotNull(root);
        replaceInElement(root, OLD_PKG, nested);
        manifest.refreshFull();

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        manifest.writeBytes(out);
        byte[] rewritten = out.toByteArray();

        AndroidManifestBlock again = AndroidManifestBlock.load(new ByteArrayInputStream(rewritten));
        ResXmlElement againRoot = again.getManifestElement();
        assertNotNull(againRoot);

        int checked = 0;
        Iterator<ResXmlAttribute> attrs = (Iterator<ResXmlAttribute>) againRoot.recursiveAttributes();
        while (attrs.hasNext()) {
            ResXmlAttribute attr = attrs.next();
            if (!isClassNameAttribute(attr)) {
                continue;
            }
            String value = attr.getValueAsString();
            if (value == null || !value.startsWith(OLD_PKG + ".")) {
                continue;
            }
            checked++;
            assertTrue("组件类名被改坏了: " + value, !value.startsWith(nested + "."));
            assertTrue("组件类名应该保持原样: " + value, value.startsWith(OLD_PKG + "."));
        }
        assertTrue("测试数据里应该有组件类名", checked > 0);
    }

    /**
     * 标识符（authorities、权限名）仍然要跟着包名改 ——
     * 它们本来就是从包名派生出来的。
     */
    @SuppressWarnings("unchecked")
    @Test
    public void manifestIdentifiersStillReplaced() throws Exception {
        byte[] original = load("manifest.bin");

        AndroidManifestBlock manifest = AndroidManifestBlock.load(new ByteArrayInputStream(original));
        String nested = OLD_PKG + ".ghjjklyui";
        manifest.setPackageName(nested);

        ResXmlElement root = manifest.getManifestElement();
        assertNotNull(root);
        replaceInElement(root, OLD_PKG, nested);
        manifest.refreshFull();

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        manifest.writeBytes(out);
        byte[] rewritten = out.toByteArray();

        AndroidManifestBlock again = AndroidManifestBlock.load(new ByteArrayInputStream(rewritten));
        ResXmlElement againRoot = again.getManifestElement();
        assertNotNull(againRoot);

        boolean sawAuthority = false;
        boolean sawPermission = false;
        Iterator<ResXmlAttribute> attrs = (Iterator<ResXmlAttribute>) againRoot.recursiveAttributes();
        while (attrs.hasNext()) {
            ResXmlAttribute attr = attrs.next();
            if (isClassNameAttribute(attr)) {
                continue;
            }
            String value = attr.getValueAsString();
            if (value == null) {
                continue;
            }
            if ("authorities".equals(attr.getName()) && value.startsWith(nested)) {
                sawAuthority = true;
            }
            if ("name".equals(attr.getName()) && value.startsWith(nested)
                    && value.endsWith("DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")) {
                sawPermission = true;
            }
        }
        assertTrue("FileProvider 的 authorities 应该跟着包名改", sawAuthority);
        assertTrue("权限名应该跟着包名改", sawPermission);
    }

    // -------------------------------------------------------------------- ARSC

    @Test
    public void arscRoundTrip() throws Exception {
        byte[] original = load("resources.arsc");

        TableBlock table = new TableBlock();
        table.readBytes(new ByteArrayInputStream(original));

        PackageBlock pkg = table.getPackages().next();
        assertEquals(OLD_PKG, pkg.getName());

        byte[] rewritten = table.getBytes();

        TableBlock again = new TableBlock();
        again.readBytes(new ByteArrayInputStream(rewritten));
        assertEquals(OLD_PKG, again.getPackages().next().getName());
    }

    /** 关键用例：ARSC 里的包名也能变长 */
    @Test
    public void arscLongerPackageName() throws Exception {
        byte[] original = load("resources.arsc");

        TableBlock table = new TableBlock();
        table.readBytes(new ByteArrayInputStream(original));

        PackageBlock pkg = table.getPackages().next();
        pkg.setName(NEW_PKG);

        byte[] rewritten = table.getBytes();

        TableBlock again = new TableBlock();
        again.readBytes(new ByteArrayInputStream(rewritten));
        assertEquals(NEW_PKG, again.getPackages().next().getName());
    }
}
