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
import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;

/**
 * 修改 APK 里的包名：AndroidManifest.xml（二进制 XML）和 resources.arsc。
 *
 * <p>走的是 {@code io.github.reandroid:ARSCLib}：把二进制结构解析出来，改完
 * 再整体写回。之前是自己手工解析 chunk + 原地替换字符串池 —— 那条路要求新
 * 包名不能比旧包名长（{@code com.mojang.minecraftpe} 22 个字符封顶）。
 * 现在重写整个文件，没有这个限制。
 */
public class ManifestPatcher {

    /**
     * 这些元素上的 {@code android:name} 是组件类名（指向 dex 里的真实类）。
     *
     * <p>不能跟着包名一起改 —— 改了就成了不存在的类。
     */
    private static final Set<String> CLASS_NAME_TAGS = new HashSet<>(Arrays.asList(
            "application", "activity", "activity-alias", "service", "receiver",
            "provider", "instrumentation"));

    /**
     * 属性名本身就是类名的（跟所在元素无关）。
     */
    private static final Set<String> CLASS_NAME_ATTRS = new HashSet<>(Arrays.asList(
            "targetActivity", "backupAgent", "manageSpaceActivity",
            "parentActivityName", "appComponentFactory", "zygotePreloadName"));

    private Context context;

    public ManifestPatcher(Context context) {
        this.context = context;
    }

    /**
     * 把二进制 AndroidManifest.xml 里的包名换成新的。
     *
     * <p>不止替换 {@code <manifest package="...">}，还要替换由包名派生出来
     * 的「标识符」—— 它们写在属性值里，形式是 {@code 旧包名.xxx}，比如
     * FileProvider 的 {@code android:authorities}、{@code <permission>} 的
     * {@code android:name}。
     *
     * <p>但组件类名（{@code <activity android:name>} 之类）不能动 —— 它们
     * 指向 dex 里的真实类，改了就成了不存在的类。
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
            // 跳过组件类名（activity / service / receiver / provider 的
            // android:name 等）。这些值指向 dex 里的真实类，改了就成了
            // 不存在的类（例如 com.mojang.minecraftpe.wyuhgshsw.MainActivity
            // 被改成 com.mojang.minecraftpe.ghjjklyui.wyuhgshsw.MainActivity）。
            // 只有 authorities、权限名这类「标识符」才该跟着包名走。
            if (isClassNameAttribute(attr)) {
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

    /**
     * 这个属性是不是「组件类名」。
     *
     * <p>判断分两种：
     * <ul>
     *   <li>属性名本身固定是类名（{@code android:targetActivity} 之类）；</li>
     *   <li>{@code android:name}，且所属元素是组件 —— 这时候 {@code name}
     *       就是类名。</li>
     * </ul>
     *
     * <p>注意 {@code <permission android:name>}、{@code <uses-permission>}
     * 的 name 是权限标识符，不是类名，不在跳过之列。
     */
    private boolean isClassNameAttribute(ResXmlAttribute attr) {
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
}
