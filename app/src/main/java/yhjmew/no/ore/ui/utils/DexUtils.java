package yhjmew.no.ore.ui.utils;


import com.android.tools.build.apkzlib.zip.StoredEntry;
import com.android.tools.smali.dexlib2.iface.instruction.Instruction;
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction;
import com.android.tools.smali.dexlib2.iface.reference.MethodReference;
import com.android.tools.smali.dexlib2.iface.reference.Reference;

import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.List;

public class DexUtils {
    private static final String INJECTED_DEX_MARKER = "Ldev/yejdhi/loader/";
    private static final String MAINACTIVITY_DEX_MAKER = "Lcom/mojang/minecraftpe/MainActivity;";

    public static boolean isMainActivityDex(StoredEntry entry) {
        return isTargetDex(entry, MAINACTIVITY_DEX_MAKER);
    }

    public static boolean isInjectedDex(StoredEntry entry) {
        return isTargetDex(entry, INJECTED_DEX_MARKER);
    }

    /**
     * Android note: The Android platform default is always UTF-8.
     *
     * @see Charset#defaultCharset()
     */
    public static boolean isTargetDex(StoredEntry entry, String targetClassName) {
        byte[] targetClassNameBytes = targetClassName.getBytes();
        try (InputStream is = entry.open()) {
            int matched = 0;
            int b;
            while ((b = is.read()) != -1) {
                if ((byte) b == targetClassNameBytes[matched]) {
                    matched++;
                    if (matched == targetClassNameBytes.length) return true;
                } else {
                    matched = b == targetClassNameBytes[0] ? 1 : 0;
                }
            }
            return false;
        } catch (Exception ignored) {
            return false;
        }
    }


    public static boolean isDexFile(String name) {
        return name.startsWith("classes") && name.endsWith(".dex");
    }

    /**
     * 检查 onCreate 的指令里是否已经存在 {@code SoLoader.loadLibrary(Context)}。
     *
     * <p>只看引用名，不校验寄存器：我们插入的那条是方法开头第一条指令，
     * 而游戏本体（第 0 版）没有这个类的调用，命中即视为已注入。
     */
    public static boolean alreadyInjectedLoadLibrary(List<Instruction> instructions) {
        for (Instruction instr : instructions) {
            if (!(instr instanceof ReferenceInstruction)) continue;
            Reference ref = ((ReferenceInstruction) instr).getReference();
            if (!(ref instanceof MethodReference)) continue;
            MethodReference mr = (MethodReference) ref;
            if ("Lcom/mojang/minecraftpe/SoLoader;".equals(mr.getDefiningClass()) && "loadLibrary".equals(mr.getName()))
                return true;
        }
        return false;
    }
}
