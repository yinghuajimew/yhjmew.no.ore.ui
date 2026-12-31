package yhjmew.no.ore.ui.apk;

import yhjmew.no.ore.ui.R;

import android.content.Context;

import pxb.android.arsc.ArscParser;
import pxb.android.arsc.ArscWriter;
import pxb.android.arsc.Pkg;
import pxb.android.axml.Axml;
import pxb.android.axml.AxmlReader;
import pxb.android.axml.AxmlWriter;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 修改 APK 里的包名：AndroidManifest.xml（二进制 XML）和 resources.arsc。
 *
 * <p>走的是 {@code com.aliucord:axml}：把二进制解析成 DOM，改完再整个写回。
 * 之前是自己手工解析 chunk、字符串池，并且只能在原地替换字符串 —— 那条路
 * 要求新包名不能比旧包名长（{@code com.mojang.minecraftpe} 22 个字符封顶）。
 * 现在重写整个文件，没有这个限制。
 */
public class ManifestPatcher {

    private Context context;

    public ManifestPatcher(Context context) {
        this.context = context;
    }

    /**
     * 把二进制 AndroidManifest.xml 里的包名换成新的。
     *
     * <p>不止替换 {@code <manifest package="...">}，还要替换几个由包名派生
     * 出来的组件名 —— 它们写在属性值里，形式是 {@code 旧包名.xxx}。
     */
    public byte[] patchBinaryManifest(byte[] manifestData, String oldPkg, String newPkg) throws Exception {
        if (manifestData == null || manifestData.length < 8) {
            throw new Exception(context.getString(R.string.err_parse_manifest_empty));
        }

        Map<String, String> replacements = buildReplacements(oldPkg, newPkg);

        Axml axml = new Axml();
        try {
            new AxmlReader(manifestData).accept(axml);
        } catch (Exception e) {
            throw new Exception(context.getString(R.string.err_parse_manifest_invalid)
                    + e.getMessage(), e);
        }

        int replacedCount = 0;
        for (Axml.Node node : axml.firsts) {
            replacedCount += patchNode(node, replacements);
        }

        if (replacedCount == 0) {
            throw new Exception(context.getString(R.string.err_parse_manifest_nopkg)
                    + context.getString(R.string.err_parse_looking_for) + oldPkg
                    + context.getString(R.string.fmt_derived_strings)
                    + context.getString(R.string.err_why_apk_pkg));
        }

        try {
            AxmlWriter writer = new AxmlWriter();
            axml.accept(writer);
            return writer.toByteArray();
        } catch (Exception e) {
            throw new Exception(context.getString(R.string.err_parse_manifest_write)
                    + e.getMessage(), e);
        }
    }

    /**
     * 把 resources.arsc 里记录包名的字段换成新的。
     *
     * <p>包名只出现在表头的 package chunk 里（固定 128 个 UTF-16 字符的槽位），
     * 原来就是在那个槽位原地写 —— 同样是长度受限的。这里让 ArscWriter 整体
     * 重写，长度不再受限。
     */
    public byte[] patchResourcesArsc(byte[] arscData, String oldPkg, String newPkg) throws Exception {
        if (arscData == null || arscData.length < 8) {
            throw new Exception(context.getString(R.string.err_parse_arsc_empty));
        }

        List<Pkg> pkgs;
        try {
            pkgs = new ArscParser(arscData).parse();
        } catch (Exception e) {
            throw new Exception(context.getString(R.string.err_parse_arsc_invalid)
                    + e.getMessage(), e);
        }

        boolean found = false;
        for (Pkg pkg : pkgs) {
            if (oldPkg.equals(pkg.name)) {
                pkg.name = newPkg;
                found = true;
            }
        }

        if (!found) {
            throw new Exception(context.getString(R.string.err_parse_arsc_pkg_missing) + oldPkg
                    + context.getString(R.string.fmt_package_chunk)
                    + context.getString(R.string.err_why_arsc_pkg));
        }

        try {
            return new ArscWriter(pkgs).toByteArray();
        } catch (Exception e) {
            throw new Exception(context.getString(R.string.err_parse_arsc_write)
                    + e.getMessage(), e);
        }
    }

    /**
     * 包名本身 + 几个由它派生的组件名。
     *
     * <p>这些是写死在 Manifest 属性值里的，形式都是「旧包名.后缀」。
     * 旧实现是精确匹配整个字符串，所以得一个个列出来。
     */
    private Map<String, String> buildReplacements(String oldPkg, String newPkg) {
        Map<String, String> replacements = new LinkedHashMap<>();
        replacements.put(oldPkg, newPkg);
        replacements.put(oldPkg + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
                newPkg + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION");
        replacements.put(oldPkg + ".fileprovider", newPkg + ".fileprovider");
        replacements.put(oldPkg + ".firebaseinitprovider", newPkg + ".firebaseinitprovider");
        replacements.put(oldPkg + ".androidx-startup", newPkg + ".androidx-startup");
        return replacements;
    }

    /** 递归遍历节点，替换属性值里的包名。返回替换了几个。 */
    private int patchNode(Axml.Node node, Map<String, String> replacements) {
        int count = 0;
        for (Axml.Node.Attr attr : node.attrs) {
            if (!(attr.value instanceof String)) {
                continue;
            }
            String newValue = replacements.get((String) attr.value);
            if (newValue != null) {
                attr.value = newValue;
                count++;
            }
        }
        if (node.children != null) {
            for (Axml.Node child : node.children) {
                count += patchNode(child, replacements);
            }
        }
        return count;
    }
}
