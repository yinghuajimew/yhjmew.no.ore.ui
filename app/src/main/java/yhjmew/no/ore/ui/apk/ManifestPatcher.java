package yhjmew.no.ore.ui.apk;

import yhjmew.no.ore.ui.R;

import android.content.Context;

import com.reandroid.arsc.chunk.TableBlock;
import com.reandroid.arsc.chunk.PackageBlock;
import com.reandroid.arsc.chunk.xml.AndroidManifestBlock;
import com.reandroid.arsc.chunk.xml.ResXmlAttribute;
import com.reandroid.arsc.chunk.xml.ResXmlElement;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Iterator;

/**
 * 修改 APK 里的包名：AndroidManifest.xml（二进制 XML）和 resources.arsc。
 *
 * <p>走的是 {@code io.github.reandroid:ARSCLib}：把二进制结构解析出来，改完
 * 再整体写回。之前是自己手工解析 chunk + 原地替换字符串池 —— 那条路要求新
 * 包名不能比旧包名长（{@code com.mojang.minecraftpe} 22 个字符封顶）。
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
     * 出来的组件名 —— 它们写在属性值里，形式是 {@code 旧包名.xxx}。漏掉这些
     * 的话 FileProvider 之类的组件会找不到类。
     */
    public byte[] patchBinaryManifest(byte[] manifestData, String oldPkg, String newPkg) throws Exception {
        if (manifestData == null || manifestData.length < 8) {
            throw new Exception(context.getString(R.string.err_parse_manifest_empty));
        }

        AndroidManifestBlock manifest;
        try {
            manifest = AndroidManifestBlock.load(new ByteArrayInputStream(manifestData));
        } catch (Exception e) {
            throw new Exception(context.getString(R.string.err_parse_manifest_invalid)
                    + e.getMessage(), e);
        }

        int replacedCount = 0;

        // 1) <manifest package="...">
        String currentPkg = manifest.getPackageName();
        if (oldPkg.equals(currentPkg)) {
            manifest.setPackageName(newPkg);
            replacedCount++;
        }

        // 2) 派生出来的组件名（属性值形式是「旧包名.xxx」）
        ResXmlElement root = manifest.getManifestElement();
        if (root != null) {
            replacedCount += replaceInElement(root, oldPkg, newPkg);
        }

        if (replacedCount == 0) {
            throw new Exception(context.getString(R.string.err_parse_manifest_nopkg)
                    + context.getString(R.string.err_parse_looking_for) + oldPkg
                    + context.getString(R.string.fmt_derived_strings)
                    + context.getString(R.string.err_why_apk_pkg));
        }

        // 改完属性必须 refreshFull() 同步内部状态 —— 否则写出的数据是坏的，
        // 再解析会报 "Unexpected chunk Unknown type=0x0063"。
        manifest.refreshFull();

        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            manifest.writeBytes(out);
            return out.toByteArray();
        } catch (Exception e) {
            throw new Exception(context.getString(R.string.err_parse_manifest_write)
                    + e.getMessage(), e);
        }
    }

    /**
     * 把 resources.arsc 里记录包名的字段换成新的。
     *
     * <p>包名在 package chunk 的头部（固定 256 字节的槽位）。ARSCLib 会整体
     * 重写资源表，长度不再受限。
     */
    public byte[] patchResourcesArsc(byte[] arscData, String oldPkg, String newPkg) throws Exception {
        if (arscData == null || arscData.length < 8) {
            throw new Exception(context.getString(R.string.err_parse_arsc_empty));
        }

        TableBlock table;
        try {
            table = new TableBlock();
            table.readBytes(new ByteArrayInputStream(arscData));
        } catch (Exception e) {
            throw new Exception(context.getString(R.string.err_parse_arsc_invalid)
                    + e.getMessage(), e);
        }

        boolean found = false;
        try {
            Iterator<PackageBlock> packages = table.getPackages();
            while (packages.hasNext()) {
                PackageBlock pkg = packages.next();
                if (oldPkg.equals(pkg.getName())) {
                    pkg.setName(newPkg);
                    found = true;
                }
            }
        } catch (Exception e) {
            throw new Exception(context.getString(R.string.err_parse_arsc_invalid)
                    + e.getMessage(), e);
        }

        if (!found) {
            throw new Exception(context.getString(R.string.err_parse_arsc_pkg_missing) + oldPkg
                    + context.getString(R.string.fmt_package_chunk)
                    + context.getString(R.string.err_why_arsc_pkg));
        }

        // 和 Manifest 一样：改完名字要同步内部状态再写出
        table.refreshFull();

        try {
            return table.getBytes();
        } catch (Exception e) {
            throw new Exception(context.getString(R.string.err_parse_arsc_write)
                    + e.getMessage(), e);
        }
    }

    /**
     * 把属性值里的「旧包名.xxx」换成「新包名.xxx」。
     *
     * <p>recursiveAttributes() 已经把整棵树的属性都列出来了，不用自己递归。
     */
    @SuppressWarnings("unchecked")
    private int replaceInElement(ResXmlElement element, String oldPkg, String newPkg) {
        int count = 0;
        Iterator<ResXmlAttribute> attrs = (Iterator<ResXmlAttribute>) element.recursiveAttributes();
        while (attrs.hasNext()) {
            ResXmlAttribute attr = attrs.next();
            // 跳过 <manifest package>：它已经由 setPackageName 改过了。
            // 不跳过的话，新包名本身就以「旧包名.」开头（如
            // com.mojang.minecraftpe.ghjjklyui），会被再替换一次，变成
            // com.mojang.minecraftpe.ghjjklyui.ghjjklyui —— 和资源表对不上。
            if ("package".equals(attr.getName())) {
                continue;
            }
            String value = attr.getValueAsString();
            if (value == null || !value.startsWith(oldPkg + ".")) {
                continue;
            }
            String replaced = newPkg + value.substring(oldPkg.length());
            attr.setValueAsString(replaced);
            count++;
        }
        return count;
    }
}
