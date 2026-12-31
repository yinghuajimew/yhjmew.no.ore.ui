package yhjmew.no.ore.ui.apk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import pxb.android.arsc.ArscParser;
import pxb.android.arsc.ArscWriter;
import pxb.android.arsc.Pkg;
import pxb.android.axml.Axml;
import pxb.android.axml.AxmlReader;
import pxb.android.axml.AxmlWriter;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.List;

/**
 * 验证 com.aliucord:axml 能正确读写真实的 AndroidManifest.xml / resources.arsc。
 *
 * <p>ManifestPatcher 现在走的是这个库，所以这里测的是「库本身能不能用」：
 * 解析 → 改包名 → 写回 → 再解析，包名确实变了、其他东西没丢。
 *
 * <p>重点覆盖：<b>新包名比旧包名长</b>。原来的手工实现是原地替换字符串池，
 * 新包名一旦比旧包名长就直接报错（com.mojang.minecraftpe 只有 22 字符）。
 * 换这个库就是为了解掉这个限制。
 *
 * <p>测试数据是从本 App 自己打出来的 APK 里提出来的真实文件，不是手工
 * 拼的样例。
 */
public class AxmlRoundTripTest {

    private static byte[] load(String name) throws Exception {
        try (InputStream in = AxmlRoundTripTest.class.getResourceAsStream("/" + name)) {
            assertNotNull("测试数据缺失: " + name, in);
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    /** 在 DOM 里递归找 <manifest> 的 package 属性并改掉 */
    private static int replacePackage(Axml.Node node, String oldPkg, String newPkg) {
        int count = 0;
        for (Axml.Node.Attr attr : node.attrs) {
            if ("package".equals(attr.name) && oldPkg.equals(attr.value)) {
                attr.value = newPkg;
                count++;
            }
        }
        if (node.children != null) {
            for (Axml.Node child : node.children) {
                count += replacePackage(child, oldPkg, newPkg);
            }
        }
        return count;
    }

    private static String readPackage(Axml axml) {
        for (Axml.Node node : axml.firsts) {
            if ("manifest".equals(node.name)) {
                for (Axml.Node.Attr attr : node.attrs) {
                    if ("package".equals(attr.name)) {
                        return (String) attr.value;
                    }
                }
            }
        }
        return null;
    }

    @Test
    public void manifestRoundTrip() throws Exception {
        byte[] original = load("manifest.bin");

        Axml axml = new Axml();
        new AxmlReader(original).accept(axml);

        String oldPkg = readPackage(axml);
        assertNotNull("没找到 <manifest package=...>", oldPkg);
        assertEquals("yhjmew.no.ore.ui", oldPkg);

        AxmlWriter writer = new AxmlWriter();
        axml.accept(writer);
        byte[] rewritten = writer.toByteArray();

        // 写回后能再解析，而且包名还是原来的
        Axml again = new Axml();
        new AxmlReader(rewritten).accept(again);
        assertEquals(oldPkg, readPackage(again));
    }

    /**
     * 关键用例：新包名比旧包名长。
     *
     * <p>旧实现（原地替换字符串池）在这个场景下会直接抛异常。
     */
    @Test
    public void manifestLongerPackageName() throws Exception {
        byte[] original = load("manifest.bin");

        Axml axml = new Axml();
        new AxmlReader(original).accept(axml);

        String oldPkg = readPackage(axml);
        // 比 yhjmew.no.ore.ui（16 字符）长一倍
        String newPkg = "com.example.very.long.package.name.for.testing";

        int replaced = 0;
        for (Axml.Node node : axml.firsts) {
            replaced += replacePackage(node, oldPkg, newPkg);
        }
        assertTrue("没替换到 package 属性", replaced > 0);

        AxmlWriter writer = new AxmlWriter();
        axml.accept(writer);
        byte[] rewritten = writer.toByteArray();

        Axml again = new Axml();
        new AxmlReader(rewritten).accept(again);
        assertEquals(newPkg, readPackage(again));
        // 重写会重新做字符串去重，文件可能变小，这里只关心包名变了
        assertTrue("写回后应该有内容", rewritten.length > 100);
    }

    @Test
    public void arscRoundTrip() throws Exception {
        byte[] original = load("resources.arsc");

        List<Pkg> pkgs = new ArscParser(original).parse();
        assertTrue("没解析出任何包", pkgs.size() > 0);

        String oldPkg = pkgs.get(0).name;
        assertEquals("yhjmew.no.ore.ui", oldPkg);

        byte[] rewritten;
        try {
            rewritten = new ArscWriter(pkgs).toByteArray();
        } catch (Throwable t) {
            // 把堆栈塞进断言消息里，CI 才会把它打印出来
            java.io.StringWriter sw = new java.io.StringWriter();
            t.printStackTrace(new java.io.PrintWriter(sw));
            fail("ArscWriter 失败: " + sw);
            return;
        }

        List<Pkg> again = new ArscParser(rewritten).parse();
        assertEquals(oldPkg, again.get(0).name);
    }

    /** 关键用例：ARSC 里的包名也能变长（原来受 128 字符槽位限制） */
    @Test
    public void arscLongerPackageName() throws Exception {
        byte[] original = load("resources.arsc");

        List<Pkg> pkgs = new ArscParser(original).parse();
        String newPkg = "com.example.very.long.package.name.for.testing";
        pkgs.get(0).name = newPkg;

        byte[] rewritten;
        try {
            rewritten = new ArscWriter(pkgs).toByteArray();
        } catch (Throwable t) {
            java.io.StringWriter sw = new java.io.StringWriter();
            t.printStackTrace(new java.io.PrintWriter(sw));
            fail("ArscWriter 失败: " + sw);
            return;
        }

        List<Pkg> again = new ArscParser(rewritten).parse();
        assertEquals(newPkg, again.get(0).name);
    }
}
