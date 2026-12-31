package yhjmew.no.ore.ui.apk;


import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.util.Log;

import androidx.annotation.NonNull;

import com.android.tools.build.apkzlib.zfile.ZFiles;
import com.android.tools.build.apkzlib.zip.AlignmentRules;
import com.android.tools.build.apkzlib.zip.StoredEntry;
import com.android.tools.build.apkzlib.zip.ZFile;
import com.android.tools.build.apkzlib.zip.ZFileOptions;
import com.android.tools.smali.dexlib2.Opcode;
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile;
import com.android.tools.smali.dexlib2.iface.ClassDef;
import com.android.tools.smali.dexlib2.iface.DexFile;
import com.android.tools.smali.dexlib2.iface.ExceptionHandler;
import com.android.tools.smali.dexlib2.iface.Method;
import com.android.tools.smali.dexlib2.iface.MethodImplementation;
import com.android.tools.smali.dexlib2.iface.TryBlock;
import com.android.tools.smali.dexlib2.iface.debug.DebugItem;
import com.android.tools.smali.dexlib2.iface.instruction.Instruction;
import com.android.tools.smali.dexlib2.immutable.ImmutableExceptionHandler;
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod;
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodImplementation;
import com.android.tools.smali.dexlib2.immutable.ImmutableTryBlock;
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction35c;
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference;
import com.android.tools.smali.dexlib2.rewriter.DexRewriter;
import com.android.tools.smali.dexlib2.rewriter.MethodRewriter;
import com.android.tools.smali.dexlib2.rewriter.Rewriter;
import com.android.tools.smali.dexlib2.rewriter.RewriterModule;
import com.android.tools.smali.dexlib2.rewriter.Rewriters;
import com.android.tools.smali.dexlib2.writer.io.MemoryDataStore;
import com.android.tools.smali.dexlib2.writer.pool.DexPool;
import com.google.common.io.ByteStreams;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import yhjmew.no.ore.ui.R;
import yhjmew.no.ore.ui.utils.DexUtils;
import yhjmew.no.ore.ui.utils.FileUtils;
import yhjmew.no.ore.ui.utils.LogUtil;


public class ApkProcessor {

    private static final int SO_TYPE_WITH_PRELOADER = 0;
    private static final int SO_TYPE_STANDALONE = 1;
    private static final String PREF_SO = "SoConfig";

    private final Context context;
    private final ManifestPatcher manifestPatcher;
    private final ProgressCallback progressCallback;

    private int currentSoType;


    public interface ProgressCallback {
        void onProgressUpdate(int current, int max);

        void setIndeterminate(boolean isIndeterminate);
    }

    public ApkProcessor(Context context, ProgressCallback callback) {
        this.context = context;
        this.manifestPatcher = new ManifestPatcher(context);
        this.progressCallback = callback;

        this.currentSoType =
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ? SO_TYPE_STANDALONE : SO_TYPE_WITH_PRELOADER;
    }


    /**
     * 保存 SO 配置
     */
    public void saveSoConfig() {
        SharedPreferences prefs = context.getSharedPreferences(PREF_SO, Context.MODE_PRIVATE);
        SharedPreferences.Editor editor = prefs.edit();
        editor.putInt("so_type", currentSoType);
        editor.apply();
    }

    /**
     * 获取 SO 显示名称
     */
    public String getSoDisplayName(int type) {
        if (type == SO_TYPE_WITH_PRELOADER) {
            return context.getString(R.string.msg_so_preloader);
        } else if (type == SO_TYPE_STANDALONE) {
            return context.getString(R.string.msg_so_standalone);
        }
        return context.getString(R.string.err_so_unknown);
    }

    /**
     * 处理 APK（主入口）
     */
    @SuppressWarnings("ResultOfMethodCallIgnored")
    public void processApk(Uri uri, boolean isCloneMode, String oldPkg, String targetPkg, String originalFileName, String originalDirectory) throws Exception {
        progressCallback.setIndeterminate(true);

        File cacheDir = context.getExternalCacheDir();
        if (cacheDir == null) cacheDir = context.getCacheDir();

        final File tempApk = new File(cacheDir, "source_temp.apk");
        final File signedApk = new File(cacheDir, "signed_temp.apk");

        try {
            if (isCloneMode) {
                LogUtil.i(context.getString(R.string.log_mode_clone));
                LogUtil.i(context.getString(R.string.log_current_pkg_plain) + oldPkg);
                LogUtil.i(context.getString(R.string.log_target_pkg) + targetPkg);
            } else {
                LogUtil.i(context.getString(R.string.log_mode_normal));
                LogUtil.i(context.getString(R.string.log_current_pkg) + oldPkg);
            }

            LogUtil.i(context.getString(R.string.log_use_signature) + SignatureManager.getInstance()
                    .getSignDisplayName(SignatureManager.getInstance().getCurrentSignType()));

            LogUtil.i(context.getString(R.string.log_copying_temp));
            FileUtils.copyUriToFile(context, uri, tempApk);

            LogUtil.i(context.getString(R.string.log_start_repack));

            injectFileIntoApk(tempApk, oldPkg, targetPkg, isCloneMode);

            LogUtil.i(context.getString(R.string.log_signing));
            progressCallback.setIndeterminate(true);
            SignatureManager.getInstance().signApk(tempApk, signedApk);

            String newFileName =
                    originalFileName.replace(".apk", isCloneMode ? "_Clone_Signed.apk" : "_Signed.apk");

            File finalOutputFile = new File(originalDirectory, newFileName);

            if (finalOutputFile.getParentFile() == null || !finalOutputFile.getParentFile()
                    .exists() || !finalOutputFile.getParentFile().canWrite()) {
                LogUtil.i(context.getString(R.string.log_warn_fallback_dir));
                finalOutputFile =
                        new File(Environment.getExternalStorageDirectory() + "/Download", newFileName);
            }

            LogUtil.i(context.getString(R.string.log_exporting));
            FileUtils.copyFileWithChannel(signedApk, finalOutputFile);

            tempApk.delete();
            signedApk.delete();

            progressCallback.onProgressUpdate(100, 100);
            progressCallback.setIndeterminate(false);

            if (isCloneMode) {
                LogUtil.i(context.getString(R.string.log_clone_done));
                LogUtil.i(context.getString(R.string.log_pkg_changed_from) + oldPkg + context.getString(R.string.log_pkg_changed_to) + targetPkg + "]");
            } else {
                LogUtil.i(context.getString(R.string.log_normal_done));
            }

            LogUtil.i(context.getString(R.string.log_saved_to) + finalOutputFile.getAbsolutePath());

        } finally {
            if (tempApk.exists()) tempApk.delete();
            if (signedApk.exists()) signedApk.delete();
        }
    }


    /**
     * 打开 APK 时用的 ZFile 配置。
     *
     * <p>APK 里的 resources.arsc 必须 STORED（不压缩）且 4 字节对齐 ——
     * targetSdk >= 30 的包被压缩会直接装不上：
     *   INSTALL_PARSE_FAILED_RESOURCES_ARSC_COMPRESSED
     *
     * <p>apkzlib 默认只给 .so 做页对齐（4096），.arsc 没有规则。这里补一条
     * 4 字节对齐。至于「不压缩」，是在 apk.add(name, is, false) 那一步指定的
     * （第三个参数是 mayCompress）。
     */
    private ZFileOptions buildZFileOptions() {
        ZFileOptions options = new ZFileOptions();
        options.setAlignmentRule(AlignmentRules.compose(
                options.getAlignmentRule(),
                AlignmentRules.constantForSuffix(".arsc", 4)));
        return options;
    }

    private void injectFileIntoApk(File sourceFile, String oldPkg, String targetPkg, boolean needClone) throws Exception {
        try (ZFile apk = ZFiles.apk(sourceFile, buildZFileOptions())) {
            HashSet<String> existingDexNames = new HashSet<>();
            Set<String> staleInjectedDexNames = new HashSet<>();
            Set<StoredEntry> entries = apk.entries();

            for (StoredEntry entry : entries) {
                String name = entry.getCentralDirectoryHeader().getName();
                if (!DexUtils.isDexFile(name)) continue;
                existingDexNames.add(name);
                if (DexUtils.isInjectedDex(entry)) staleInjectedDexNames.add(name);
            }

            boolean isRepack = !staleInjectedDexNames.isEmpty();

            int injectDexIndex = 1;
            String injectDexName = "classes.dex";
            while (existingDexNames.contains(injectDexName) && !staleInjectedDexNames.contains(injectDexName)) {
                injectDexIndex++;
                injectDexName = "classes" + injectDexIndex + ".dex";
            }

            if (isRepack) {
                LogUtil.i(context.getString(R.string.log_repack_detected) + staleInjectedDexNames.size() + context.getString(R.string.fmt_unit_pieces));
            }
            LogUtil.i(context.getString(R.string.log_dex_existing) + existingDexNames.size() + context.getString(R.string.fmt_unit_pieces));
            LogUtil.i(context.getString(R.string.log_dex_assign));
            LogUtil.i("  inject_classes.dex → " + injectDexName);

            int currentEntry = 0;
            int totalEntries = entries.size();

            boolean manifestPatched = false;
            boolean arscPatched = false;

            for (StoredEntry entry : entries) {
                currentEntry++;

                if (currentEntry % 50 == 0)
                    progressCallback.onProgressUpdate(currentEntry, totalEntries);

                String name = entry.getCentralDirectoryHeader().getName();

                if (DexUtils.isDexFile(name)) {
                    if (DexUtils.isMainActivityDex(entry)) {
                        boolean injected = false;
                        MemoryDataStore dataStore = new MemoryDataStore();
                        try {
                            injected = processDex(entry, dataStore);
                        } catch (Exception e) {
                            // 失败必须中止：injected 保持 false 时下面不会把 dex
                            // 写回 apk，产出的包就缺 classes.dex —— 装上去必崩，
                            // 而且用户完全不知道是哪一步出的问题。
                            LogUtil.i(context.getString(R.string.log_dex_failed)
                                    + name + "): " + Log.getStackTraceString(e));
                            throw new Exception(context.getString(R.string.err_dex_process)
                                    + name + "\n" + e.getMessage(), e);
                        }
                        if (injected && dataStore.getSize() != 0) {
                            try (InputStream is = dataStore.readAt(0)) {
                                apk.add(name, is);
                            }
                        }
                    }
                }

                if (needClone) {
                    // TODO: 2026/12/13 重复代码精简
                    if ("AndroidManifest.xml".equals(name)) {
                        LogUtil.i(entry.getCentralDirectoryHeader().getName());
                        try (InputStream is = entry.open()) {
                            LogUtil.i(context.getString(R.string.log_modifying_manifest));
                            byte[] originalBytes = ByteStreams.toByteArray(is);

                            byte[] patchedBytes =
                                    manifestPatcher.patchBinaryManifest(originalBytes, oldPkg, targetPkg);
                            try (ByteArrayInputStream pis = new ByteArrayInputStream(patchedBytes)) {
                                apk.add(name, pis, false);
                            }
                            manifestPatched = true;
                        }
                        continue;
                    }
                    if ("resources.arsc".equals(name)) {
                        try (InputStream is = entry.open()) {
                            LogUtil.i(context.getString(R.string.log_modifying_arsc));
                            byte[] originalBytes = ByteStreams.toByteArray(is);
                            byte[] patchedBytes =
                                    manifestPatcher.patchResourcesArsc(originalBytes, oldPkg, targetPkg);
                            try (ByteArrayInputStream pis = new ByteArrayInputStream(patchedBytes)) {
                                // 第三个参数是 mayCompress —— 传 false 以 STORED 存。
                                // targetSdk >= 30 的包，resources.arsc 被压缩会直接装不上：
                                //   INSTALL_PARSE_FAILED_RESOURCES_ARSC_COMPRESSED
                                apk.add(name, pis, false);
                            }
                            arscPatched = true;
                        }
                    }
                }
            }

            if (needClone) {
                if (!manifestPatched) {
                    throw new Exception(context.getString(R.string.err_clone_no_manifest) + context.getString(R.string.err_parse_total_entries) + totalEntries + "\n" + context.getString(R.string.err_why_apk_structure));
                }
                if (!arscPatched) {
                    throw new Exception(context.getString(R.string.err_clone_no_arsc) + context.getString(R.string.err_parse_total_entries) + totalEntries + "\n" + context.getString(R.string.err_why_split_apk));
                }
            }
            LogUtil.i(context.getString(R.string.log_injecting_components));
            String soAssetName;
            if (currentSoType == SO_TYPE_WITH_PRELOADER) {
                try (InputStream is = context.getAssets().open("libpreloader.so")) {
                    apk.add("lib/arm64-v8a/libpreloader.so", is);
                }
                soAssetName = "libForceCloseOreUI_with_preloader.so";
                LogUtil.i(context.getString(R.string.log_inject_preloader));
            } else {
                soAssetName = "libForceCloseOreUI_standalone.so";
                LogUtil.i(context.getString(R.string.log_inject_standalone));
            }

            try (InputStream so = context.getAssets()
                    .open(soAssetName);
                 InputStream yinghuaji = context.getAssets().open("yinghuaji");
                 InputStream dex = context.getAssets().open("inject_classes.dex")) {
                apk.add("lib/arm64-v8a/libForceCloseOreUI.so", so);
                apk.add("yinghuaji", yinghuaji);
                apk.add(injectDexName, dex);
            }
            apk.update();
            progressCallback.onProgressUpdate(totalEntries, totalEntries);
        }
    }


    private boolean processDex(StoredEntry entry, MemoryDataStore rewrittenDexDataStore) throws IOException {
        boolean isTargetDex = false;
        try (BufferedInputStream in = new BufferedInputStream(entry.open())) {
            DexBackedDexFile dexFile = DexBackedDexFile.fromInputStream(null, in);

            for (ClassDef cd : dexFile.getClasses()) {
                if (cd.getType().equals("Lcom/mojang/minecraftpe/MainActivity;")) {
                    isTargetDex = true;
                    break;
                }
            }
            if (!isTargetDex) return false;

            LogUtil.i(context.getString(R.string.log_mc_in) + entry.getCentralDirectoryHeader()
                    .getName() + context.getString(R.string.log_mainactivity_found));

            DexRewriter rewriter = new DexRewriter(new RewriterModule() {
                @NonNull
                @Override
                public Rewriter<Method> getMethodRewriter(@NonNull Rewriters rewriters) {
                    return new MethodRewriter(rewriters) {
                        @NonNull
                        @Override
                        public Method rewrite(@NonNull Method method) {
                            if (!method.getDefiningClass()
                                    .equals("Lcom/mojang/minecraftpe/MainActivity;") || !method.getName()
                                    .equals("onCreate"))
                                return super.rewrite(method);

                            MethodImplementation origImpl = method.getImplementation();
                            if (origImpl != null) {
                                List<Instruction> instructions = new ArrayList<>();
                                for (Instruction instr : origImpl.getInstructions()) {
                                    instructions.add(instr);
                                }
                                if (DexUtils.alreadyInjectedLoadLibrary(instructions)) {
                                    LogUtil.i(context.getString(R.string.log_repack_skip_inject));
                                    return method;
                                }

                                int regCount = origImpl.getRegisterCount();
                                int paramRegs = 1;
                                for (CharSequence type : method.getParameterTypes()) {
                                    paramRegs +=
                                            "J".equals(type.toString()) || "D".equals(type.toString()) ? 2 : 1;
                                }
                                int p0Reg = regCount - paramRegs;

                                ImmutableMethodReference methodRef =
                                        new ImmutableMethodReference("Lcom/mojang/minecraftpe/SoLoader;", "loadLibrary", Collections.singletonList("Landroid/content/Context;"), "V");

                                final int CODE_UNIT_SHIFT = 3;

                                Instruction newInstr =
                                        new ImmutableInstruction35c(Opcode.INVOKE_STATIC, 1, p0Reg, 0, 0, 0, 0, methodRef);

                                instructions.add(0, newInstr);

                                List<TryBlock<? extends ExceptionHandler>> newTryBlocks =
                                        new ArrayList<>();

                                for (TryBlock<? extends ExceptionHandler> tryBlock : origImpl.getTryBlocks()) {
                                    List<ExceptionHandler> newHandlers = new ArrayList<>();

                                    for (ExceptionHandler handler : tryBlock.getExceptionHandlers()) {
                                        newHandlers.add(new ImmutableExceptionHandler(handler.getExceptionType(), handler.getHandlerCodeAddress() + CODE_UNIT_SHIFT));
                                    }

                                    newTryBlocks.add(new ImmutableTryBlock(tryBlock.getStartCodeAddress() + CODE_UNIT_SHIFT, tryBlock.getCodeUnitCount(), newHandlers));
                                }

                                List<DebugItem> emptyDebugItems = new ArrayList<>();

                                MethodImplementation newImpl =
                                        new ImmutableMethodImplementation(regCount, instructions, newTryBlocks, emptyDebugItems);

                                return new ImmutableMethod(method.getDefiningClass(), method.getName(), method.getParameters(), method.getReturnType(), method.getAccessFlags(), method.getAnnotations(), method.getHiddenApiRestrictions(), newImpl);
                            }
                            return super.rewrite(method);
                        }
                    };
                }
            });

            DexFile rewrittenDex = rewriter.getDexFileRewriter().rewrite(dexFile);

            DexPool.writeTo(rewrittenDexDataStore, rewrittenDex);
        }
        return true;
    }


    // Getters and Setters
    public int getCurrentSoType() {
        return currentSoType;
    }

    public void setCurrentSoType(int currentSoType) {
        this.currentSoType = currentSoType;
    }
}