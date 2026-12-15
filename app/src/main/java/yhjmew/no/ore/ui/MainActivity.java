package yhjmew.no.ore.ui;

import yhjmew.no.ore.ui.apk.ApkProcessor;
import yhjmew.no.ore.ui.apk.PackageDetector;
import yhjmew.no.ore.ui.apk.SignatureManager;
import yhjmew.no.ore.ui.download.DownloadConfig;
import yhjmew.no.ore.ui.download.MirrorLink;
import yhjmew.no.ore.ui.download.DownloadManagerDialog;
import yhjmew.no.ore.ui.download.VersionPickerDialog;
import yhjmew.no.ore.ui.download.VersionRepo;
import yhjmew.no.ore.ui.ui.DisclaimerDialog;
import yhjmew.no.ore.ui.update.UpdateManager;
import yhjmew.no.ore.ui.utils.LanguageUtils;
import yhjmew.no.ore.ui.utils.Utils;





import android.Manifest;
import android.annotation.SuppressLint;
import android.app.ProgressDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.util.Log;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import yhjmew.no.ore.ui.databinding.ActivityMainBinding;

// TODO: 2026/12/13 深色模式支持 
@SuppressLint("SetTextI18n")
public class MainActivity extends AppCompatActivity {
    private static final int REQUEST_CODE_PERMISSION_STORAGE = 100;
    private static final int REQUEST_CODE_PERMISSION_ALL_FILES = 101;
    private static final int REQUEST_CODE_SELECT_APK = 102;
    private static final int REQUEST_CODE_SELECT_SIGN_FILE = 103;

    /** 正在等哪一家的登录结果；登录页回来后据此刷新设置界面 */
    private yhjmew.no.ore.ui.cloud.CloudLink.Platform pendingLoginPlatform;

    /** 因需要登录而中断的分享；登录成功后重开它 */
    private yhjmew.no.ore.ui.cloud.CloudLink pendingShareLink;

    private static final int PICK_MODE_NONE = 0;
    private static final int PICK_MODE_NORMAL = 1;
    private static final int PICK_MODE_CLONE = 2;

    /**
     * 通知栏「继续」失败时带上它，让应用自己打开下载页
     */
    public static final String EXTRA_OPEN_DOWNLOADS = "yhjmew.no.ore.ui.OPEN_DOWNLOADS";

    private static final String DEFAULT_PKG_NAME = "com.mojang.minecraftpe";
    private static final int SO_PKG_MAX_LENGTH = 34;

    private int currentPickMode = PICK_MODE_NONE;

    private String originalFileName = "minecraft.apk";
    private String originalDirectory =
            Environment.getExternalStorageDirectory().getAbsolutePath() + "/Download";

    private String currentDetectedPackageName = DEFAULT_PKG_NAME;
    private int currentCloneMaxLength = DEFAULT_PKG_NAME.length();

    /**
     * 设置弹窗里「自定义签名」按钮的刷新器；弹窗关掉后置空
     */
    private Runnable refreshCustomSignLabel;

    private SignatureManager signatureManager;
    private PackageDetector packageDetector;
    private ApkProcessor apkProcessor;
    private UpdateManager updateManager;
    private ProgressDialog downloadProgressDialog;
    private File pendingInstallApk = null;

    private ActivityMainBinding binding;


    @Override
    protected void onCreate(Bundle savedInstanceState) {
        // 深色模式要在 super.onCreate 之前定下来，否则会先按旧模式
        // 画一帧再切过去 —— 夜里那一帧白底就是「闪光弹」的来源。
        yhjmew.no.ore.ui.utils.AppTheme.apply(this);
        super.onCreate(savedInstanceState);
        binding = ActivityMainBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        // 网盘凭证存储需要 Context，在这里初始化一次。
        // 加密存储不可用时不应影响主流程 —— 只是登录功能不可用。
        yhjmew.no.ore.ui.cloud.CloudMirrorResolver.init(this);

        // 网盘来源只在中文界面显示。英文界面里夸克 / UC 用不上，
        // 把它们从下载来源列表里过滤掉。
        yhjmew.no.ore.ui.download.MirrorLink.setCloudEnabled(
                yhjmew.no.ore.ui.utils.AppLocale.isChinese(this));

        signatureManager = new SignatureManager(this);
        packageDetector = new PackageDetector(this);
        apkProcessor =
                new ApkProcessor(this, signatureManager, new ApkProcessor.ProgressCallback() {
                    @Override
                    public void onProgressUpdate(final int current, final int max) {
                        runOnUiThread(() -> updateProgressSafe(current, max));
                    }

                    @Override
                    public void onLog(final String message) {
                        runOnUiThread(() -> printLog(message));
                    }

                    @Override
                    public void setIndeterminate(final boolean isIndeterminate) {
                        runOnUiThread(() -> setIndeterminateModeSafe(isIndeterminate));
                    }
                });

        binding.btnSelectMc.setOnClickListener(v -> startWithDisclaimer(PICK_MODE_NORMAL));

        binding.btnMakeClone.setOnClickListener(v -> startWithDisclaimer(PICK_MODE_CLONE));

        binding.btnDownloadGame.setOnClickListener(v -> showVersionPicker());

        // 每次启动清空日志文件：那个文件是给排查现场用的，
        // 跨启动累积几千行只会让真正相关的那段越来越难找。
        truncateLogFile();

        printLog(getString(R.string.log_app_started));
        printLog(getString(R.string.log_current_signature) + signatureManager.getSignDisplayName(signatureManager.getCurrentSignType()));
        printLog(getString(R.string.log_current_so_type) + apkProcessor.getSoDisplayName(apkProcessor.getCurrentSoType()));

        // updateManager 是懒加载的（第一次 checkForUpdates 时才建），
        // 这里要主动确保它存在，否则 NPE。
        ensureUpdateManager();

        // 清掉过时的安装包（比当前版本旧的）。
        // 下好待装的那份会留下 —— 用户点一下就能装，不用重下。
        updateManager.cleanupOldApks(currentAppVersion());

        // 检查自动更新设置
        SharedPreferences prefs =
                getSharedPreferences("UpdateConfig", MODE_PRIVATE);
        boolean autoUpdateEnabled = prefs.getBoolean("auto_update_enabled", true);

        if (autoUpdateEnabled) {
            printLog(getString(R.string.log_update_checking));
            checkForUpdates(false);
        } else {
            printLog(getString(R.string.msg_auto_update_off_hint));
        }

        // 有下载好还没装的包，主动提示一次
        showPendingInstallHintIfAny();
    }

    /**
     * 确保 UpdateManager 已创建（它是懒加载的，多处要用）
     */
    private void ensureUpdateManager() {
        if (updateManager == null) {
            updateManager = new UpdateManager(this);
        }
    }

    /**
     * 当前应用的 versionName，用作「哪些下载包已经过时」的判断依据
     */
    private String currentAppVersion() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "0.0.0";
        }
    }

    /**
     * 如果上次下载的更新包还在，提示用户可以直接装，不用重新下载。
     *
     * <p>对应「我们没推送更新，但他点一下就能装已下载的版本」这种情况：
     * 用户点了稍后安装、或者从安装界面返回，包还在私有目录里。
     */
    private void showPendingInstallHintIfAny() {
        ensureUpdateManager();
        final List<File> pending = updateManager.findPendingApks();
        if (pending.isEmpty()) {
            return;
        }
        final File apk = pending.get(0);
        final String ver = UpdateManager.versionOfApk(apk);

        // 已经装上的就别再提示了
        if (!UpdateManager.isNewerVersionStatic(currentAppVersion(), ver)) {
            printLog(getString(R.string.log_pending_apk_same) + ver);
            return;
        }

        printLog(getString(R.string.log_pending_apk_found) + ver);
        runOnUiThread(() -> new android.app.AlertDialog.Builder(MainActivity.this)
                .setTitle(getString(R.string.title_pending_install))
                .setMessage(getString(R.string.msg_pending_install, ver))
                .setPositiveButton(getString(R.string.btn_install_now),
                        (d, w) -> updateManager.installApk(apk))
                .setNegativeButton(getString(R.string.btn_install_later), null)
                .show());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        openDownloadsIfAsked(intent);
    }

    /**
     * 通知栏真的把用户丢回来时，直接把下载页开着
     */
    private void openDownloadsIfAsked(Intent intent) {
        if (intent == null || !intent.getBooleanExtra(EXTRA_OPEN_DOWNLOADS, false)) {
            return;
        }
        intent.removeExtra(EXTRA_OPEN_DOWNLOADS);
        showDownloadManager();
    }

    /**
     * 打开下载管理页（主页和版本列表都能进来）
     */
    public void showDownloadManager() {
        new DownloadManagerDialog(this).show();
    }

    @Override
    protected void onResume() {
        super.onResume();

        openDownloadsIfAsked(getIntent());

        if (pendingInstallApk != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (getPackageManager().canRequestPackageInstalls()) {
                printLog(getString(R.string.log_install_perm_ok));
                if (updateManager != null) {
                    updateManager.installApk(pendingInstallApk);
                }
                pendingInstallApk = null;
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, final Intent data) {
        super.onActivityResult(requestCode, resultCode, data);

        if (requestCode == REQUEST_CODE_PERMISSION_ALL_FILES) {
            if (Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()) {
                printLog(getString(R.string.msg_perm_granted_retry));
            }
            return;
        }

        if (requestCode == yhjmew.no.ore.ui.cloud.CloudLoginDialog.REQUEST_LOGIN) {
            final String cookie = yhjmew.no.ore.ui.cloud.CloudLoginDialog
                    .cookieFrom(requestCode, resultCode, data);
            if (cookie != null && pendingLoginPlatform != null) {
                printLog(getString(R.string.log_cloud_logged_in,
                        pendingLoginPlatform.label));
                // 把登录拿到的 cookie 名字打到日志。夸克取直链要求
                // __pus 和 __puus 都在，缺了就能一眼看出是取漏了还是没登上。
                printLog("Cookie: " + cookieNamesOf(cookie));
                if (pendingShareLink != null) {
                    // 是下载途中被登录拦下的：重开那个分享，这次能拿到直链。
                    // 不自动替他选文件 —— 列表里可能有多个候选，让他自己确认。
                    final yhjmew.no.ore.ui.cloud.CloudLink reopen = pendingShareLink;
                    pendingShareLink = null;
                    new yhjmew.no.ore.ui.cloud.CloudShareDialog(this, reopen,
                            item -> downloadPickedCloudItem(item), this::onCloudNeedLogin)
                            .show();
                } else {
                    // 从设置页进来的：刷新状态让「未登录 → 已登录」立刻反映出来
                    showSettingsDialog();
                }
            }
            pendingShareLink = null;
            pendingLoginPlatform = null;
            return;
        }

        if (requestCode == REQUEST_CODE_SELECT_SIGN_FILE && resultCode == RESULT_OK) {
            if (data != null && data.getData() != null) {
                Uri signUri = data.getData();
                String fileName = getFileNameFromUri(signUri);

                String lower = fileName == null ? "" : fileName.toLowerCase(Locale.getDefault());
                if (!lower.endsWith(".bks")) {
                    // 只提示名字是干嘛的，别一句话把人劝回去 —— 用户可能选的是
                    // .keystore / 无后缀的密钥库，下面还有别名密码那一步兜底
                    printLog(getString(R.string.err_sign_need_bks) + fileName);
                    if (!lower.endsWith(".keystore") && !lower.endsWith(".jks")
                            && !lower.endsWith(".p12") && !lower.endsWith(".pfx")) {
                        return;
                    }
                }

                printLog(getString(R.string.log_sign_file_selected) + fileName);

                String realPath = resolveSignFilePath(signUri);

                if (realPath != null) {
                    File f = new File(realPath);
                    if (f.exists()) {
                        signatureManager.setCustomSignFilePath(realPath);
                        printLog(getString(R.string.log_sign_file_path) + realPath);
                    } else {
                        try {
                            String cachedPath = signatureManager.copySignFileToCache(signUri);
                            signatureManager.setCustomSignFilePath(cachedPath);
                            printLog(getString(R.string.log_sign_file_cached) + cachedPath);
                        } catch (Exception e) {
                            printLog(getString(R.string.err_cache_sign_failed) + Log.getStackTraceString(e));
                            return;
                        }
                    }
                } else {
                    try {
                        String cachedPath = signatureManager.copySignFileToCache(signUri);
                        signatureManager.setCustomSignFilePath(cachedPath);
                        printLog(getString(R.string.log_sign_file_cached) + cachedPath);
                    } catch (Exception e) {
                        printLog(getString(R.string.err_cache_sign_failed) + Log.getStackTraceString(e));
                        return;
                    }
                }

                // 选完文件：立刻设为当前签名，并弹出别名/密码那一步。
                // 原来这里只弹对话框、没 setCurrentSignType，
                // 用户以为已经切过去了，其实签名类型还是旧的。
                signatureManager.setCurrentSignType(SignatureManager.SIGN_TYPE_CUSTOM);
                signatureManager.saveSignConfig();
                printLog(getString(R.string.log_switched_to)
                        + signatureManager.getSignDisplayName(
                        signatureManager.getCurrentSignType()));

                // 设置弹窗可能还开着（用户是在弹窗里点的按钮），
                // 这时把按钮文案换成新文件名，否则会一直显示旧的那个
                if (refreshCustomSignLabel != null) {
                    refreshCustomSignLabel.run();
                }
                showCustomSignInputDialog(signatureManager.getCustomSignFilePath());
            }
            return;
        }

        if (requestCode == REQUEST_CODE_SELECT_APK && resultCode == RESULT_OK) {
            if (data != null && data.getData() != null) {
                final Uri apkUri = data.getData();
                resolveOriginalFileInfo(apkUri);
                prepareAndProcess(apkUri, currentPickMode);
                currentPickMode = PICK_MODE_NONE;
            }
        }
    }

    /**
     * 统一入口：拿到 APK 的 Uri 后做「读包名 → 选择处理方式」。
     *
     * <p>从文件选择器选完走这里；从下载列表直接点某个包也走这里，
     * 两条路复用同一套逻辑，避免行为分叉。
     */
    private void prepareAndProcess(final Uri apkUri, final int pickMode) {
        String detectedPkg = null;
        try {
            detectedPkg = packageDetector.detectPackageNameFromApkUri(apkUri);
        } catch (Exception e) {
            printLog(getString(R.string.err_read_pkg_failed) + Log.getStackTraceString(e));
        }

        if (detectedPkg != null && !detectedPkg.isEmpty()) {
            currentDetectedPackageName = detectedPkg;
        } else {
            currentDetectedPackageName = DEFAULT_PKG_NAME;
        }

        currentCloneMaxLength = Math.min(currentDetectedPackageName.length(), SO_PKG_MAX_LENGTH);

        printLog(getString(R.string.log_selected_files) + originalFileName);
        printLog(getString(R.string.log_pkg_detected) + currentDetectedPackageName);
        printLog(getString(R.string.msg_clone_max_len) + currentCloneMaxLength);

        if (pickMode == PICK_MODE_NORMAL) {
            printLog(getString(R.string.log_ready_normal));
            processApkInBackground(apkUri, false,
                    currentDetectedPackageName, currentDetectedPackageName);
        } else if (pickMode == PICK_MODE_CLONE) {
            if (detectedPkg == null || detectedPkg.isEmpty()) {
                printLog(getString(R.string.err_read_apk_pkg));
            } else {
                printLog(getString(R.string.msg_ask_continue_pkg));
                showCloneConfigDialog(apkUri);
            }
        } else {
            printLog(getString(R.string.err_mode_unknown));
        }
    }

    /**
     * 按指定模式开始处理一个已经在本机的文件。
     *
     * <p>下载页选完模式后直接走这里，会先确认存储权限再动包。
     */
    public void startProcessingFile(final File apkFile, final boolean cloneMode) {
        if (apkFile == null || !apkFile.exists()) {
            showToast(getString(R.string.err_apk_missing));
            return;
        }

        // 从下载页点「处理」也是一键打包，同样要先过免责说明
        DisclaimerDialog.showIfNeeded(this, () -> {
            if (!checkAndRequestPermissions()) {
                return;
            }
            final Uri uri = Uri.fromFile(apkFile);
            resolveOriginalFileInfo(uri);
            prepareAndProcess(uri, cloneMode ? PICK_MODE_CLONE : PICK_MODE_NORMAL);
        });
    }

    private String getFileNameFromUri(Uri uri) {
        String name = "sign_file";
        Cursor cursor = getContentResolver().query(uri, null, null, null, null);
        if (cursor != null && cursor.moveToFirst()) {
            int nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
            if (nameIndex != -1) {
                name = cursor.getString(nameIndex);
            }
            cursor.close();
        }
        return name;
    }

    private void resolveOriginalFileInfo(Uri uri) {
        // file:// 走不了 ContentResolver.query，先从路径直接取文件名
        if ("file".equals(uri.getScheme())) {
            String p = uri.getPath();
            if (p != null) {
                File f = new File(p);
                if (f.getName() != null && f.getName().length() > 0) {
                    originalFileName = f.getName();
                }
                if (f.getParent() != null) {
                    originalDirectory = f.getParent();
                }
            }
        } else {
            Cursor cursor = getContentResolver().query(uri, null, null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                int nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (nameIndex != -1) {
                    originalFileName = cursor.getString(nameIndex);
                }
                cursor.close();
            }
        }

        String path = uri.getPath();
        if (path != null) {
            if (path.contains("/document/primary:")) {
                String relativePath = path.replace("/document/primary:", "");
                File realFile = new File(Environment.getExternalStorageDirectory(), relativePath);
                if (realFile.getParent() != null) {
                    originalDirectory = realFile.getParent();
                }
            } else if (path.contains("/storage/emulated/0/")) {
                int index = path.indexOf("/storage/emulated/0/");
                File realFile = new File(path.substring(index));
                if (realFile.getParent() != null) {
                    originalDirectory = realFile.getParent();
                }
            }
        }
    }

    /**
     * 处理入口：免责说明 → 权限 → 选文件。
     *
     * <p>顺序是刻意的。说明放最前面，用户还没进入任何流程，
     * 这时候取消成本最低；反过来先让他选完几百 MB 的包再弹免责，
     * 他只会不耐烦地点确定。
     */
    private void startWithDisclaimer(final int pickMode) {
        DisclaimerDialog.showIfNeeded(this, () -> {
            if (!checkAndRequestPermissions()) {
                return;
            }
            currentPickMode = pickMode;
            openFilePicker();
        });
    }

    /**
     * 给下载页用的权限预检：没权限就拉起授权页，返回 false。
     *
     * <p>下载页选完模式后要先确认这一步，再关掉自己 ——
     * 否则关完才发现没权限，用户得重头再点一遍。
     */


    public boolean checkAndRequestPermissions() {
        if (Build.VERSION.SDK_INT >= 30) {
            if (!Environment.isExternalStorageManager()) {
                printLog(getString(R.string.msg_need_all_files));
                try {
                    Intent intent =
                            new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
                    intent.setData(Uri.parse("package:" + getPackageName()));
                    startActivityForResult(intent, REQUEST_CODE_PERMISSION_ALL_FILES);
                } catch (Exception e) {
                    Intent intent = new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION);
                    startActivityForResult(intent, REQUEST_CODE_PERMISSION_ALL_FILES);
                }
                return false;
            }
            return true;
        } else {
            if (ActivityCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                printLog(getString(R.string.msg_need_storage));
                ActivityCompat.requestPermissions(this, new String[]{
                        Manifest.permission.READ_EXTERNAL_STORAGE,
                        Manifest.permission.WRITE_EXTERNAL_STORAGE
                }, REQUEST_CODE_PERMISSION_STORAGE);
                return false;
            }
            return true;
        }
    }

    private void openFilePicker() {
        if (currentPickMode == PICK_MODE_NORMAL) {
            printLog(getString(R.string.log_normal_open_fm));
        } else if (currentPickMode == PICK_MODE_CLONE) {
            printLog(getString(R.string.log_clone_open_fm));
        } else {
            printLog(getString(R.string.log_opening_fm));
        }

        Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
        intent.setType("application/vnd.android.package-archive");
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        try {
            startActivityForResult(intent, REQUEST_CODE_SELECT_APK);
        } catch (Exception e) {
            printLog(getString(R.string.err_open_fm_failed) + Log.getStackTraceString(e));
        }
    }
    private void showVersionPicker() {
        // 下载要写到公共 Download 目录，先把权限要了。
        // 用户在设置里点「允许」回来之后 onActivityResult 会走到，
        // 那时再点一次「下载游戏」就行；这里不强求一次到位。
        checkAndRequestPermissions();

        new VersionPickerDialog(this, entry -> {
            java.util.List<MirrorLink> mirrors = MirrorLink.of(entry);
            if (mirrors.isEmpty()) {
                printLog(getString(R.string.err_no_download_link));
                return;
            }
            // 有多条镜像时先让用户选 —— 各家速度差很多，而且网盘下载要登录，
            // 用户可能只登了其中一家。不替他猜。
            if (mirrors.size() > 1) {
                pickMirrorThenDownload(entry, mirrors);
            } else {
                downloadFromMirror(entry, mirrors.get(0));
            }
        }).show();
    }

    /** 列出可用的下载途径，选一个再下 */
    private void pickMirrorThenDownload(final VersionRepo.Entry entry,
                                        final java.util.List<MirrorLink> mirrors) {
        final String[] labels = new String[mirrors.size()];
        for (int i = 0; i < mirrors.size(); i++) {
            MirrorLink m = mirrors.get(i);
            String tag;
            switch (m.kind) {
                case CLOUD:
                    tag = getString(R.string.mirror_kind_cloud);
                    break;
                case OPENLIST:
                    tag = getString(R.string.mirror_kind_openlist);
                    break;
                case DIRECT:
                    tag = getString(R.string.mirror_kind_direct);
                    break;
                default:
                    tag = "";
                    break;
            }
            // 名字本身已经说明是网盘时就不再缀「· 网盘」——
            //「UC 网盘 · 网盘」这种读起来很蠢
            String name = m.displayName();
            boolean redundant = name.contains("网盘") || name.contains("云盘")
                    || name.contains("OneDrive");
            labels[i] = (tag.isEmpty() || redundant) ? name : name + "  ·  " + tag;
        }

        new android.app.AlertDialog.Builder(this)
                .setTitle(getString(R.string.title_pick_mirror, entry.versionAll))
                .setItems(labels, (d, which) -> downloadFromMirror(entry, mirrors.get(which)))
                .setNegativeButton(getString(R.string.btn_cancel), null)
                .show();
    }

    /** 用指定的镜像解析并下载 */
    private void downloadFromMirror(final VersionRepo.Entry entry, final MirrorLink mirror) {
        if (mirror.kind == MirrorLink.Kind.CLOUD) {
            // 网盘分享：走文件选择界面。用户能先看到里面有哪些文件
            // （.apks 之类的不可用项已经在展开阶段排除了），比自动选第一个可靠。
            openCloudShare(mirror.cloudLink);
            return;
        }

        // 直链 / OpenList：沿用原有流程
        printLog(getString(R.string.msg_searching) + entry.versionAll);
        new Thread(() -> {
            try {
                final String direct;
                if (mirror.kind == MirrorLink.Kind.DIRECT) {
                    direct = mirror.value;
                } else {
                    direct = VersionRepo.resolveDirectLink(mirror.value);
                }
                runOnUiThread(() -> {
                    // 先弹出下载页再开始，否则 refresh() 时 list 还是 null
                    new DownloadManagerDialog(MainActivity.this)
                            .showAndDownload(entry.versionAll, direct,
                                    entry.estimatedTotalBytes());
                });
            } catch (Exception e) {
                runOnUiThread(() -> showErrorDialog(getString(R.string.err_no_download_link),
                        String.valueOf(e.getMessage())));
            }
        }).start();
    }

    /** 打开网盘分享的文件选择界面 */
    private void openCloudShare(yhjmew.no.ore.ui.cloud.CloudLink link) {
        new yhjmew.no.ore.ui.cloud.CloudShareDialog(this, link,
                item -> downloadPickedCloudItem(item),
                this::onCloudNeedLogin).show();
    }

    /** 用户在网盘分享里选好了文件 → 取直链 → 下载 */
    private void downloadPickedCloudItem(
            final yhjmew.no.ore.ui.cloud.CloudShareDialog.ShareItem item) {
        printLog(getString(R.string.msg_searching) + item.entry.name);
        new Thread(() -> {
            final yhjmew.no.ore.ui.cloud.CloudMirrorResolver.Target t =
                    yhjmew.no.ore.ui.cloud.CloudMirrorResolver.resolveTarget(
                            item.session, item.entry);
            runOnUiThread(() -> {
                if (!t.ok()) {
                    // 带细节：只显示「服务器返回错误」的话用户没法排查，
                    // 也看不出是哪一步（打开分享 / 列目录 / 取直链）失败的
                    String summary = t.needsLogin()
                            ? getString(R.string.err_cloud_need_login)
                            : getString(R.string.err_cannot_download);
                    showCloudError(summary + "：" + t.error, t.detail);
                    return;
                }
                startCloudDownload(item, t.target);
            });
        }).start();
    }

    /** 下载途中发现需要登录：记住分享，登录成功后重开 */
    private void onCloudNeedLogin(yhjmew.no.ore.ui.cloud.CloudLink.Platform platform,
                                  yhjmew.no.ore.ui.cloud.CloudLink shareLink) {
        pendingShareLink = shareLink;
        pendingLoginPlatform = platform;
        yhjmew.no.ore.ui.cloud.CloudLoginDialog.start(this, platform);
    }

    /** 网盘直链下载：用 CloudDownloader（分片数走网盘那一档设置） */
    /**
     * 网盘直链下载。
     *
     * <p>用自定义对话框而不是 ProgressDialog，因为需要三个按钮
     * （暂停 / 取消 / 后台）和实时写入主界面日志 —— 出问题时用户能
     * 直接在日志框里看到是哪一步失败的，不用去翻弹窗。
     */
    private void startCloudDownload(final yhjmew.no.ore.ui.cloud.CloudShareDialog.ShareItem item,
                                    final yhjmew.no.ore.ui.cloud.DownloadTarget target) {
        final yhjmew.no.ore.ui.cloud.CloudDownloader[] holder =
                new yhjmew.no.ore.ui.cloud.CloudDownloader[1];

        final android.widget.TextView tvTitle = new android.widget.TextView(this);
        tvTitle.setText(item.entry.name);
        tvTitle.setTextSize(15f);
        tvTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        tvTitle.setPadding(0, 0, 0, (int) (8 * getResources().getDisplayMetrics().density));

        final android.widget.TextView tvState = new android.widget.TextView(this);
        tvState.setText(getString(R.string.msg_downloading));
        tvState.setTextSize(12f);
        tvState.setTextColor(android.graphics.Color.parseColor("#666666"));

        final android.widget.ProgressBar pb = new android.widget.ProgressBar(
                this, null, android.R.attr.progressBarStyleHorizontal);
        pb.setMax(100);
        pb.setProgress(0);

        android.widget.LinearLayout box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        int pad = (int) (18 * getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad, pad, pad);
        box.addView(tvTitle);
        box.addView(pb);
        box.addView(tvState);

        final android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(this)
                .setView(box)
                .setCancelable(false)
                .setPositiveButton(getString(R.string.btn_pause), null)
                .setNeutralButton(getString(R.string.btn_background), null)
                .setNegativeButton(getString(R.string.btn_cancel_download), null)
                .create();

        dialog.show();

        // 暂停 / 继续：同一个按钮来回切
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(new View.OnClickListener() {
                    private boolean isPaused;

                    @Override
                    public void onClick(View v) {
                        yhjmew.no.ore.ui.cloud.CloudDownloader dl = holder[0];
                        if (dl == null) {
                            return;
                        }
                        isPaused = !isPaused;
                        if (isPaused) {
                            dl.pause();
                            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
                                    .setText(getString(R.string.btn_resume));
                            tvState.setText(getString(R.string.msg_download_paused));
                            printLog(getString(R.string.msg_download_paused_detail,
                                    item.entry.name));
                        } else {
                            dl.resume();
                            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
                                    .setText(getString(R.string.btn_pause));
                            tvState.setText(getString(R.string.msg_downloading));
                            printLog(getString(R.string.msg_download_resumed,
                                    item.entry.name));
                        }
                    }
                });

        // 后台：关掉对话框但继续下
        dialog.getButton(android.app.AlertDialog.BUTTON_NEUTRAL)
                .setOnClickListener(v -> {
                    dialog.dismiss();
                    printLog(getString(R.string.msg_download_background, item.entry.name));
                });

        // 取消：真的停掉
        dialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE)
                .setOnClickListener(v -> {
                    if (holder[0] != null) {
                        holder[0].cancel();
                    }
                    dialog.dismiss();
                    printLog(getString(R.string.msg_download_cancelled, item.entry.name));
                });

        printLog(getString(R.string.msg_searching) + item.entry.name);

        new android.os.Handler(android.os.Looper.getMainLooper());
        new Thread(() -> {
            try {
                holder[0] = new yhjmew.no.ore.ui.cloud.CloudDownloader(this,
                        new yhjmew.no.ore.ui.cloud.CloudDownloader.Callback() {
                            @Override
                            public void onProgress(final long downloaded, final long total) {
                                if (total <= 0) {
                                    return;
                                }
                                final int pct = (int) (downloaded * 100 / total);
                                runOnUiThread(() -> {
                                    pb.setProgress(pct);
                                    tvState.setText(pct + "%  "
                                            + fmtBytes(downloaded) + " / " + fmtBytes(total));
                                });
                            }

                            @Override
                            public void onDone(final java.io.File file) {
                                runOnUiThread(() -> {
                                    try {
                                        dialog.dismiss();
                                    } catch (Exception ignore) {
                                    }
                                    printLog(getString(R.string.log_download_ok)
                                            + file.getAbsolutePath());
                                });
                            }

                            @Override
                            public void onError(final String message) {
                                runOnUiThread(() -> {
                                    try {
                                        dialog.dismiss();
                                    } catch (Exception ignore) {
                                    }
                                    // 同时写日志和弹窗：日志常驻可翻，
                                    // 弹窗保证用户不会漏看
                                    printLog(getString(R.string.err_download_failed) + message);
                                    showCloudError(getString(R.string.err_download_failed), message);
                                });
                            }

                            @Override
                            public void onLog(final String message) {
                                runOnUiThread(() -> printLog(message));
                            }

                            @Override
                            public void onCancelled() {
                                runOnUiThread(() -> {
                                    try {
                                        dialog.dismiss();
                                    } catch (Exception ignore) {
                                    }
                                    // 取消不是错误：不弹报错框，只打一条日志。
                                    // 半成品文件已经在 CloudDownloader 里删掉了。
                                    printLog(getString(R.string.msg_download_cancelled,
                                            item.entry.name));
                                });
                            }
                        }, null);
                holder[0].download(item.entry, target, 0);
            } catch (Exception e) {
                final String msg = String.valueOf(e.getMessage());
                runOnUiThread(() -> {
                    try {
                        dialog.dismiss();
                    } catch (Exception ignore) {
                    }
                    printLog(getString(R.string.err_download_failed) + msg);
                    showCloudError(getString(R.string.err_download_failed), msg);
                });
            }
        }).start();
    }

    /** 人类可读的体积 */
    private String fmtBytes(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024 * 1024) {
            return String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0);
        }
        if (bytes < 1024L * 1024 * 1024) {
            return String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024));
        }
        return String.format(java.util.Locale.US, "%.2f GB",
                bytes / (1024.0 * 1024 * 1024));
    }

    /**
     * 一个「标题 + 说明 + 档位选择器」的分组。
     *
     * <p>设置页有三组同类选项，抽出来避免把同一套按钮代码写三遍。
     */
    private void addPickerSection(android.widget.LinearLayout container, float density,
                                  String title, String hint,
                                  int[] presets, int min, int max, int current,
                                  final yhjmew.no.ore.ui.download.ThreadPicker.OnPick onPick) {
        android.widget.TextView tvTitle = new android.widget.TextView(this);
        tvTitle.setText(title);
        tvTitle.setTextSize(16f);
        tvTitle.setTextColor(androidx.core.content.ContextCompat.getColor(this, R.color.on_surface));
        tvTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        tvTitle.setPadding(0, (int) (10 * density), 0, (int) (4 * density));
        container.addView(tvTitle);

        android.widget.TextView tvHint = new android.widget.TextView(this);
        tvHint.setText(hint);
        tvHint.setTextSize(11f);
        tvHint.setTextColor(androidx.core.content.ContextCompat.getColor(this, R.color.text_secondary));
        tvHint.setPadding(0, 0, 0, (int) (8 * density));
        container.addView(tvHint);

        new yhjmew.no.ore.ui.download.ThreadPicker(
                this, container, presets, min, max, current, onPick);
    }

    private void showSettingsDialog() {
        final float density = getResources().getDisplayMetrics().density;
        int pad = (int) (20 * density);

        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        android.widget.LinearLayout container = new android.widget.LinearLayout(this);
        container.setOrientation(android.widget.LinearLayout.VERTICAL);
        container.setPadding(pad, pad, pad, pad);
        scroll.addView(container);

        // ---------- 签名 ----------
        android.widget.TextView tvSignTitle = new android.widget.TextView(this);
        tvSignTitle.setText(getString(R.string.title_signature_file_selection));
        tvSignTitle.setTextSize(16f);
        tvSignTitle.setTextColor(androidx.core.content.ContextCompat.getColor(this, R.color.on_surface));
        tvSignTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        tvSignTitle.setPadding(0, 0, 0, (int) (8 * density));
        container.addView(tvSignTitle);

        // 前两项是单选（都是内置签名，选完就生效）；
        // 「自定义」是**按钮**，点下去立刻弹文件选择器。
        // 原来三项都是单选，选了自定义还得再点一次「确定」才会跳 ——
        // 用户点了没反应，就以为功能坏了。
        final android.widget.RadioGroup signGroup = new android.widget.RadioGroup(this);
        String[] signNames = new String[]{
                getString(R.string.btn_sign_mt_default),
                getString(R.string.btn_sign_zihao_il)
        };
        for (int i = 0; i < signNames.length; i++) {
            android.widget.RadioButton rb = new android.widget.RadioButton(this);
            rb.setText(signNames[i]);
            rb.setId(i);
            signGroup.addView(rb);
        }
        container.addView(signGroup);

        // 自定义签名：显示当前选中的 .bks 路径（没有就显示提示文案）
        final android.widget.TextView tvCustomSign = new android.widget.TextView(this);
        tvCustomSign.setTextSize(13f);
        tvCustomSign.setGravity(android.view.Gravity.CENTER);
        tvCustomSign.setPadding((int) (10 * density), (int) (8 * density),
                (int) (10 * density), (int) (8 * density));
        tvCustomSign.setBackgroundResource(R.drawable.bg_black_border);
        android.widget.LinearLayout.LayoutParams signBtnLp =
                new android.widget.LinearLayout.LayoutParams(
                        android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                        android.widget.LinearLayout.LayoutParams.WRAP_CONTENT);
        signBtnLp.topMargin = (int) (6 * density);
        tvCustomSign.setLayoutParams(signBtnLp);
        container.addView(tvCustomSign);

        final Runnable refreshCustomSignLabel = () -> {
            String path = signatureManager.getCustomSignFilePath();
            boolean has = path != null && path.length() > 0;
            boolean active = signatureManager.getCurrentSignType()
                    == SignatureManager.SIGN_TYPE_CUSTOM;
            tvCustomSign.setText(has
                    ? getString(active
                    ? R.string.btn_sign_custom_current
                    : R.string.btn_sign_custom_switch, absName(path))
                    : getString(R.string.btn_sign_custom_pick));
            // 选中态点一下是「换一个文件」，没选中是「切过去」，
            // 所以两种状态的文案必须不一样，否则用户不知道点下去会发生什么
            if (active && has) {
                // 当前生效：黑底白字，和线程预设的选中态一致
                tvCustomSign.setBackgroundColor(
                        androidx.core.content.ContextCompat.getColor(this, R.color.on_surface));
                tvCustomSign.setTextColor(android.graphics.Color.WHITE);
            } else {
                tvCustomSign.setBackgroundResource(R.drawable.bg_black_border);
                tvCustomSign.setTextColor(androidx.core.content.ContextCompat.getColor(this, R.color.on_surface));
            }
        };

        tvCustomSign.setOnClickListener(v -> {
            String path = signatureManager.getCustomSignFilePath();
            boolean has = path != null && path.length() > 0;
            boolean active = signatureManager.getCurrentSignType()
                    == SignatureManager.SIGN_TYPE_CUSTOM;

            if (has && !active) {
                // 选过文件但还没切过去：切过去，不用再挑一遍
                signatureManager.setCurrentSignType(SignatureManager.SIGN_TYPE_CUSTOM);
                signatureManager.saveSignConfig();
                signGroup.clearCheck();
                refreshCustomSignLabel.run();
                printLog(getString(R.string.log_switched_to)
                        + signatureManager.getSignDisplayName(
                        signatureManager.getCurrentSignType()));
                return;
            }

            // 两种情况都去选文件：
            //  - 还没选过（has == false）
            //  - 正在用自定义签名（has && active）→ 用户是想换一个 bks
            openSignFilePicker();
        });
        tvCustomSign.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                // 长按总是重新选文件：没选中时也能直接换，不必先切过去
                openSignFilePicker();
                return true;
            }
        });

        if (signatureManager.getCurrentSignType() < 2) {
            signGroup.check(signatureManager.getCurrentSignType());
        }
        refreshCustomSignLabel.run();

        // ---------- 分隔线 ----------
        View divider = new View(this);
        android.widget.LinearLayout.LayoutParams dp = new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT, 1);
        dp.topMargin = (int) (8 * density);
        dp.bottomMargin = (int) (14 * density);
        divider.setLayoutParams(dp);
        divider.setBackgroundColor(androidx.core.content.ContextCompat.getColor(this, R.color.divider));
        container.addView(divider);

        // ---------- SO ----------
        android.widget.TextView tvSoTitle = new android.widget.TextView(this);
        tvSoTitle.setText(getString(R.string.title_so_selection));
        tvSoTitle.setTextSize(16f);
        tvSoTitle.setTextColor(androidx.core.content.ContextCompat.getColor(this, R.color.on_surface));
        tvSoTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        tvSoTitle.setPadding(0, 0, 0, (int) (8 * density));
        container.addView(tvSoTitle);

        final android.widget.RadioGroup soGroup = new android.widget.RadioGroup(this);

        android.widget.RadioButton rbStandalone = new android.widget.RadioButton(this);
        rbStandalone.setText(getString(R.string.msg_so_standalone_desc));
        rbStandalone.setId(1);                     // SO_TYPE_STANDALONE
        soGroup.addView(rbStandalone);

        android.widget.RadioButton rbWithPreloader = new android.widget.RadioButton(this);
        rbWithPreloader.setText(getString(R.string.msg_so_preloader_desc));
        rbWithPreloader.setId(0);                  // SO_TYPE_WITH_PRELOADER
        soGroup.addView(rbWithPreloader);

        soGroup.check(apkProcessor.getCurrentSoType());
        container.addView(soGroup);

        // ---------- 下载线程数 ----------
        View threadsDivider = new View(this);
        android.widget.LinearLayout.LayoutParams tdp = new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT, 1);
        tdp.topMargin = (int) (8 * density);
        tdp.bottomMargin = (int) (14 * density);
        threadsDivider.setLayoutParams(tdp);
        threadsDivider.setBackgroundColor(androidx.core.content.ContextCompat.getColor(this, R.color.divider));
        container.addView(threadsDivider);

        // ---------- 下载并发 ----------
        // 三个独立选项，各自一个 ThreadPicker：
        //   1. 通用分片数  —— OpenList / 直链那种不限速链路，4 段足够
        //   2. 网盘分片数  —— 夸克/UC/光鸭等，单连接限速严重，默认 32
        //   3. 同时下载数  —— 受内存和磁盘 IO 限制，默认 3
        // 原来是一个值管所有，网盘下载被 4 段卡死，跑不满带宽。

        addPickerSection(container, density,
                getString(R.string.title_download_threads),
                getString(R.string.msg_download_threads_hint),
                DownloadConfig.PRESETS,
                DownloadConfig.MIN_THREADS, DownloadConfig.MAX_THREADS,
                DownloadConfig.getThreads(this),
                value -> DownloadConfig.setThreads(MainActivity.this, value));

        // 网盘相关功能只在中文下显示：夸克 / UC 都是国内服务，
        // 英文界面的用户用不上，摆在设置里只是噪音。
        boolean chineseUi = yhjmew.no.ore.ui.utils.AppLocale.isChinese(this);
        if (chineseUi) {
            addPickerSection(container, density,
                    getString(R.string.title_cloud_threads),
                    getString(R.string.msg_cloud_threads_hint),
                    DownloadConfig.CLOUD_PRESETS,
                    DownloadConfig.MIN_CLOUD_THREADS,
                    yhjmew.no.ore.ui.download.ThreadPicker.UNLIMITED,
                    DownloadConfig.getCloudThreads(this),
                    value -> DownloadConfig.setCloudThreads(MainActivity.this, value));
        }

        addPickerSection(container, density,
                getString(R.string.title_max_tasks),
                getString(R.string.msg_max_tasks_hint),
                DownloadConfig.TASK_PRESETS,
                DownloadConfig.MIN_MAX_TASKS, DownloadConfig.MAX_MAX_TASKS,
                DownloadConfig.getMaxTasks(this),
                value -> DownloadConfig.setMaxTasks(MainActivity.this, value));

        if (chineseUi) {
            // ---------- 网盘账号 ----------
            // 四家的直链都要求登录态（实测：夸克/UC 回 31001，光鸭看分享者设置，
            // 123 必须先转存）。所以这里给出登录/登出入口，并显示当前状态。
            View loginDivider = new View(this);
            android.widget.LinearLayout.LayoutParams ldp =
                    new android.widget.LinearLayout.LayoutParams(
                            android.widget.LinearLayout.LayoutParams.MATCH_PARENT, 1);
            ldp.topMargin = (int) (12 * density);
            ldp.bottomMargin = (int) (8 * density);
            loginDivider.setLayoutParams(ldp);
            loginDivider.setBackgroundColor(androidx.core.content.ContextCompat.getColor(this, R.color.divider));
            container.addView(loginDivider);

            android.widget.TextView tvLoginTitle = new android.widget.TextView(this);
            tvLoginTitle.setText(getString(R.string.title_cloud_accounts));
            tvLoginTitle.setTextSize(16f);
            tvLoginTitle.setTextColor(androidx.core.content.ContextCompat.getColor(this, R.color.on_surface));
            tvLoginTitle.setTypeface(null, android.graphics.Typeface.BOLD);
            tvLoginTitle.setPadding(0, 0, 0, (int) (4 * density));
            container.addView(tvLoginTitle);

            android.widget.TextView tvLoginHint = new android.widget.TextView(this);
            tvLoginHint.setText(getString(R.string.msg_cloud_accounts_hint));
            tvLoginHint.setTextSize(11f);
            tvLoginHint.setTextColor(androidx.core.content.ContextCompat.getColor(this, R.color.text_secondary));
            tvLoginHint.setPadding(0, 0, 0, (int) (8 * density));
            container.addView(tvLoginHint);

            for (final yhjmew.no.ore.ui.cloud.CloudLink.Platform p
                    : new yhjmew.no.ore.ui.cloud.CloudLink.Platform[]{
                            yhjmew.no.ore.ui.cloud.CloudLink.Platform.QUARK,
                            yhjmew.no.ore.ui.cloud.CloudLink.Platform.UC}) {

                final boolean logged =
                        yhjmew.no.ore.ui.cloud.CloudMirrorResolver.isLoggedIn(p);
                final android.widget.TextView[] valueView = new android.widget.TextView[1];

                container.addView(buildSettingRow(
                        p.label,
                        logged ? getString(R.string.msg_cloud_logged_in)
                                : getString(R.string.msg_cloud_not_logged_in),
                        valueView,
                        v -> {
                            if (logged) {
                                // 已登录：点了就是退出。用弹窗确认，避免误触后
                                // 要重新走一遍登录流程。
                                new android.app.AlertDialog.Builder(MainActivity.this)
                                        .setTitle(getString(R.string.title_cloud_logout, p.label))
                                        .setMessage(getString(R.string.msg_cloud_logout_confirm))
                                        .setPositiveButton(getString(R.string.btn_cloud_logout),
                                                (d, w) -> {
                                                    yhjmew.no.ore.ui.cloud.CloudLoginDialog.logout(
                                                            MainActivity.this, p,
                                                            yhjmew.no.ore.ui.cloud.CloudMirrorResolver.store());
                                                    printLog(getString(R.string.log_cloud_logged_out, p.label));
                                                    showSettingsDialog();
                                                })
                                        .setNegativeButton(getString(R.string.btn_cancel), null)
                                        .show();
                            } else {
                                // 全屏 WebView 登录页，结果在 onActivityResult 里回到
                                // pendingLoginPlatform
                                pendingLoginPlatform = p;
                                yhjmew.no.ore.ui.cloud.CloudLoginDialog.start(MainActivity.this, p);
                            }
                        }));
            }
        }
        // ---------- 免责说明 ----------
        View discDivider = new View(this);
        android.widget.LinearLayout.LayoutParams ddp = new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT, 1);
        ddp.topMargin = (int) (8 * density);
        ddp.bottomMargin = (int) (6 * density);
        discDivider.setLayoutParams(ddp);
        discDivider.setBackgroundColor(androidx.core.content.ContextCompat.getColor(this, R.color.divider));
        container.addView(discDivider);

        // ---------- 外观 ----------
        container.addView(buildSettingRow(
                getString(R.string.title_theme),
                getString(yhjmew.no.ore.ui.utils.AppTheme.modeLabelRes(
                        yhjmew.no.ore.ui.utils.AppTheme.getMode(this))),
                null,
                v -> {
                    final int[] modes = {
                            yhjmew.no.ore.ui.utils.AppTheme.MODE_SYSTEM,
                            yhjmew.no.ore.ui.utils.AppTheme.MODE_LIGHT,
                            yhjmew.no.ore.ui.utils.AppTheme.MODE_DARK,
                    };
                    String[] labels = new String[modes.length];
                    int checked = 0;
                    int current = yhjmew.no.ore.ui.utils.AppTheme.getMode(this);
                    for (int i = 0; i < modes.length; i++) {
                        labels[i] = getString(
                                yhjmew.no.ore.ui.utils.AppTheme.modeLabelRes(modes[i]));
                        if (modes[i] == current) {
                            checked = i;
                        }
                    }
                    new android.app.AlertDialog.Builder(MainActivity.this)
                            .setTitle(getString(R.string.title_theme))
                            .setSingleChoiceItems(labels, checked, (dlg, which) -> {
                                dlg.dismiss();
                                yhjmew.no.ore.ui.utils.AppTheme.setMode(
                                        MainActivity.this, modes[which]);
                                // 立刻应用。setDefaultNightMode 会触发各 Activity
                                // 重建，不需要自己 recreate()。
                                yhjmew.no.ore.ui.utils.AppTheme.apply(MainActivity.this);
                            })
                            .setNegativeButton(getString(R.string.btn_cancel), null)
                            .show();
                }));

        // 点一下重新看一遍说明。这个入口让"我明明点过不再显示，但想再看"有地方去，
        // 也方便出问题时向别人展示这份提示。
        container.addView(buildSettingRow(
                getString(R.string.title_disclaimer_reset),
                DisclaimerDialog.isAccepted(this)
                        ? getString(R.string.msg_never_show_short)
                        : getString(R.string.msg_always_show_short),
                null,
                v -> DisclaimerDialog.show(MainActivity.this, new Runnable() {
                    @Override
                    public void run() {
                        printLog(getString(R.string.msg_disclaimer_reset_done));
                    }
                })));

        final android.app.AlertDialog settingsDialog = new android.app.AlertDialog.Builder(this)
                .setTitle(getString(R.string.btn_settings))
                .setView(scroll)
                .setPositiveButton(getString(R.string.btn_done), (dialog, which) -> {
                    // ---- 签名 ----
                    // 自定义那一项已经是按钮了，点它就即时生效；
                    // 这里只处理两个内置签名。选中「自定义」时 signGroup 是空的，
                    // getCheckedRadioButtonId() 返回 -1，什么都不做即可。
                    int selectedSign = signGroup.getCheckedRadioButtonId();
                    if (selectedSign >= 0) {
                        signatureManager.setCurrentSignType(selectedSign);
                        printLog(getString(R.string.log_switched_to)
                                + signatureManager.getSignDisplayName(
                                signatureManager.getCurrentSignType()));
                    }
                    signatureManager.saveSignConfig();

                    // ---- SO ----
                    int selectedSo = soGroup.getCheckedRadioButtonId();
                    apkProcessor.setCurrentSoType(selectedSo);
                    apkProcessor.saveSoConfig();
                    printLog(getString(R.string.log_switched_to)
                            + apkProcessor.getSoDisplayName(apkProcessor.getCurrentSoType()));

                    // 下载并发三项已经在设置界面里即时生效（ThreadPicker 的
                    // 回调里直接写进 DownloadConfig），「完成」按钮这里不用再读一遍。
                })
                .create();

        // 选完签名文件回到 onActivityResult 时，弹窗已经关了，
        // 但用户马上会再打开设置 —— 让刷新器跟着弹窗一起失效，
        // 避免往已经 detach 的 View 上写字。
        settingsDialog.setOnDismissListener(dialog -> this.refreshCustomSignLabel = null);

        this.refreshCustomSignLabel = refreshCustomSignLabel;
        settingsDialog.show();
    }

    /**
     * 让用户自己挑一个 .bks 签名文件。
     *
     * <p>原来写的是 {@code setType("application/octet-stream")} —— 很多机型
     * （尤其是 Android 11+ 的 DocumentsUI）对具体 MIME 会把文件全过滤掉，
     * 表现就是点了没反应、或者打开一个空列表。
     * .bks 本身没有注册 MIME，系统只能猜，猜不出来就干脆一条都不显示。
     *
     * <p>所以改成通配类型，再把 .bks / .keystore 这些常见类型放进 EXTRA_MIME_TYPES
     * 让它们排在前面；选完仍然校验后缀，避免用户误选。
     */
    private void openSignFilePicker() {
        printLog(getString(R.string.log_opening_sign_picker));

        Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        // */* 是必须的：只给具体 MIME 时，没匹配到类型的文件会被整个列表过滤掉
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                "application/octet-stream",
                "application/x-bks",
                "application/ks",
                "application/x-keystore",
                "application/pkcs12",
                "application/x-pkcs12"
        });

        try {
            startActivityForResult(intent, REQUEST_CODE_SELECT_SIGN_FILE);
        } catch (android.content.ActivityNotFoundException e) {
            // 有些精简 ROM 没有 DocumentsUI，退到 ACTION_OPEN_DOCUMENT（SAF）
            try {
                Intent saf = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                saf.addCategory(Intent.CATEGORY_OPENABLE);
                saf.setType("*/*");
                startActivityForResult(saf, REQUEST_CODE_SELECT_SIGN_FILE);
            } catch (Exception e2) {
                printLog(getString(R.string.err_open_fm_failed) + Log.getStackTraceString(e2));
            }
        } catch (Exception e) {
            printLog(getString(R.string.err_open_fm_failed) + Log.getStackTraceString(e));
        }
    }

    private void showCustomSignInputDialog(String prefillPath) {
        android.widget.LinearLayout container = new android.widget.LinearLayout(this);
        container.setOrientation(android.widget.LinearLayout.VERTICAL);
        int padding = (int) (20 * getResources().getDisplayMetrics().density);
        container.setPadding(padding, padding, padding, padding);

        android.widget.TextView tvHint = new android.widget.TextView(this);
        tvHint.setText(getString(R.string.msg_ask_sign_detail));
        tvHint.setTextColor(android.graphics.Color.parseColor("#333333"));
        tvHint.setTextSize(14f);
        tvHint.setPadding(0, 0, 0, 20);
        container.addView(tvHint);

        final android.widget.EditText editPath = new android.widget.EditText(this);
        editPath.setHint(getString(R.string.hint_sign_path));
        editPath.setSingleLine(true);
        if (prefillPath != null && !prefillPath.isEmpty()) {
            editPath.setText(prefillPath);
        } else if (signatureManager.getCustomSignFilePath() != null && !signatureManager.getCustomSignFilePath()
                .isEmpty()) {
            editPath.setText(signatureManager.getCustomSignFilePath());
        }
        container.addView(editPath);

        final android.widget.EditText editAlias = new android.widget.EditText(this);
        editAlias.setHint(getString(R.string.hint_alias));
        editAlias.setText(signatureManager.getCustomSignAlias());
        editAlias.setSingleLine(true);
        container.addView(editAlias);

        final android.widget.EditText editKeystorePassword = new android.widget.EditText(this);
        editKeystorePassword.setHint(getString(R.string.hint_keystore_password));
        editKeystorePassword.setText(signatureManager.getCustomSignKeystorePassword());
        editKeystorePassword.setSingleLine(true);
        container.addView(editKeystorePassword);

        final android.widget.EditText editKeyPassword = new android.widget.EditText(this);
        editKeyPassword.setHint(getString(R.string.hint_alias_password));
        editKeyPassword.setText(signatureManager.getCustomSignKeyPassword());
        editKeyPassword.setSingleLine(true);
        container.addView(editKeyPassword);

        final android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(this)
                .setTitle(getString(R.string.title_custom_signature))
                .setView(container)
                .setPositiveButton(getString(R.string.btn_ok), null)
                .setNegativeButton(getString(R.string.btn_cancel), null)
                .create();

        dialog.show();

        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    String path = editPath.getText().toString().trim();
                    String alias = editAlias.getText().toString().trim();
                    String keystorePassword = editKeystorePassword.getText().toString().trim();
                    String keyPassword = editKeyPassword.getText().toString().trim();

                    if (path.isEmpty()) {
                        printLog(getString(R.string.err_sign_path_empty));
                        return;
                    }

                    if (!path.toLowerCase(Locale.getDefault()).endsWith(".bks")) {
                        printLog(getString(R.string.err_sign_need_bks) + path);
                        return;
                    }

                    File signFile = new File(path);
                    if (!signFile.exists()) {
                        printLog(getString(R.string.err_sign_file_missing) + path);
                        return;
                    }

                    if (alias.isEmpty()) {
                        alias = "android";
                    }
                    if (keystorePassword.isEmpty()) {
                        keystorePassword = "android";
                    }
                    if (keyPassword.isEmpty()) {
                        keyPassword = keystorePassword;
                    }

                    signatureManager.setCustomSignFilePath(path);
                    signatureManager.setCustomSignAlias(alias);
                    signatureManager.setCustomSignKeystorePassword(keystorePassword);
                    signatureManager.setCustomSignKeyPassword(keyPassword);
                    signatureManager.setCurrentSignType(SignatureManager.SIGN_TYPE_CUSTOM);

                    signatureManager.saveSignConfig();
                    printLog(getString(R.string.msg_custom_sign_saved));
                    printLog(getString(R.string.log_path) + signatureManager.getCustomSignFilePath());
                    printLog(getString(R.string.hint_alias_colon) + signatureManager.getCustomSignAlias());
                    printLog(getString(R.string.log_current_signature) + signatureManager.getSignDisplayName(signatureManager.getCurrentSignType()));

                    dialog.dismiss();
                });
    }

    private void showCloneConfigDialog(final Uri apkUri) {
        final String sourcePkg = currentDetectedPackageName;
        final int maxLength = currentCloneMaxLength;

        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        int padding = (int) (20 * getResources().getDisplayMetrics().density);
        container.setPadding(padding, padding, padding, padding);

        TextView tvHint = new android.widget.TextView(this);
        tvHint.setText(getString(R.string.log_pkg_detected_nl) + sourcePkg
                + getString(R.string.msg_ask_enter_pkg)
                + getString(R.string.msg_max_length) + maxLength
                + getString(R.string.msg_auto_handles));
        tvHint.setTextColor(android.graphics.Color.parseColor("#333333"));
        tvHint.setTextSize(14f);
        tvHint.setPadding(0, 0, 0, 30);
        container.addView(tvHint);

        final android.widget.TextView tvCounter = new android.widget.TextView(this);
        tvCounter.setTextSize(13f);
        tvCounter.setPadding(0, 0, 0, 10);
        container.addView(tvCounter);

        final android.widget.EditText editText = new android.widget.EditText(this);
        editText.setSingleLine(true);
        editText.setText(sourcePkg);
        editText.setSelection(sourcePkg.length());
        container.addView(editText);

        int initialLen = sourcePkg.length();
        tvCounter.setText(getString(R.string.msg_word_count) + initialLen + " / " + maxLength);
        if (initialLen > maxLength) {
            tvCounter.setTextColor(android.graphics.Color.RED);
        } else {
            tvCounter.setTextColor(android.graphics.Color.parseColor("#4CAF50"));
        }

        editText.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                int len = s.length();
                tvCounter.setText(getString(R.string.msg_word_count) + len + " / " + maxLength);
                if (len > maxLength) {
                    tvCounter.setTextColor(android.graphics.Color.RED);
                } else {
                    tvCounter.setTextColor(android.graphics.Color.parseColor("#4CAF50"));
                }
            }

            @Override
            public void afterTextChanged(android.text.Editable s) {
            }
        });

        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(getString(R.string.title_configure_clone_pkg))
                .setView(container)
                .setPositiveButton(getString(R.string.btn_start), null)
                .setNegativeButton(getString(R.string.btn_cancel), null)
                .create();

        dialog.show();

        dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    String newPkg = editText.getText().toString().trim();

                    if (newPkg.isEmpty()) {
                        printLog(getString(R.string.err_pkg_empty));
                        return;
                    }

                    if (newPkg.length() > maxLength) {
                        printLog(getString(R.string.err_pkg_too_long) + maxLength + getString(R.string.fmt_characters));
                        return;
                    }

                    if (!Utils.isValidPackageName(newPkg)) {
                        printLog(getString(R.string.err_pkg_illegal));
                        return;
                    }

                    if (sourcePkg.equals(newPkg)) {
                        printLog(getString(R.string.err_clone_pkg_same));
                        return;
                    }

                    printLog(getString(R.string.log_current_pkg) + sourcePkg);
                    printLog(getString(R.string.log_target_clone_pkg) + newPkg);
                    dialog.dismiss();
                    processApkInBackground(apkUri, true, sourcePkg, newPkg);
                });
    }

    private void processApkInBackground(final Uri uri, final boolean isCloneMode, final String oldPkg, final String targetPkg) {
        new Thread(() -> {
            try {
                apkProcessor.processApk(uri, isCloneMode, oldPkg, targetPkg, originalFileName, originalDirectory);
            } catch (final Exception e) {
                runOnUiThread(() -> {
                    setIndeterminateModeSafe(false);

                    String msg = e.getMessage();
                    if (msg == null || msg.isEmpty()) {
                        msg = e.getClass().getSimpleName();
                    }

                    printLog(getString(R.string.err_generic) + msg);

                    Throwable cause = e.getCause();
                    if (cause != null) {
                        String causeMsg = cause.getMessage();
                        if (causeMsg != null && !causeMsg.isEmpty() && !causeMsg.equals(msg)) {
                            printLog(getString(R.string.err_root_cause) + causeMsg);
                        }
                        Throwable rootCause = cause.getCause();
                        if (rootCause != null) {
                            String rootMsg = rootCause.getMessage();
                            if (rootMsg != null && !rootMsg.isEmpty()
                                    && !rootMsg.equals(msg) && !rootMsg.equals(causeMsg)) {
                                printLog(getString(R.string.err_deep_reason) + rootMsg);
                            }
                        }
                    }

                    StackTraceElement[] stack = e.getStackTrace();
                    if (stack.length > 0) {
                        StringBuilder sb = new StringBuilder();
                        for (int i = 0; i < stack.length; i++) {
                            sb.append("  at ").append(stack[i].getClassName())
                                    .append(".").append(stack[i].getMethodName())
                                    .append("(").append(stack[i].getFileName())
                                    .append(":").append(stack[i].getLineNumber())
                                    .append(")\n");
                        }
                        printLog(getString(R.string.err_stack_top) + sb);
                    }
                });
            }
        }).start();
    }

    /**
     * 语言选择行：嵌在对话框中，点击展开成下拉列表。
     *
     * <p>原本是独立的滑出抽屉，但语言属于低频设置，单独占一个主按钮太浪费
     * 右上角的空间，所以收进关于页。展开用点击切换，不弹二级对话框，
     * 免得「对话框套对话框」在低版本上返回键行为混乱。
     *
     * @param closeHost 关闭外层对话框（选完语言要关掉它再重建界面）
     */
    /**
     * 通用「设置行」：左边标题，右边当前值，整行可点。
     *
     * <p>关于页里原来有三种风格：系统 CheckBox（自带深色方块）、
     * 满宽黑框按钮、以及语言那种左右布局。摆在一起很杂乱。
     * 现在统一成这一种：一眼扫下来是"设置项列表"，而不是一堆控件。
     *
     * @param outValue 回传右侧那个 TextView，方便调用方点了之后更新显示值
     */
    /**
     * 路径末段，界面上只显示文件名就够了
     */
    private static String absName(String path) {
        if (path == null) {
            return "";
        }
        int i = path.lastIndexOf('/');
        return i >= 0 && i + 1 < path.length() ? path.substring(i + 1) : path;
    }


    private View buildSettingRow(String title, String value,
                                 android.widget.TextView[] outValue,
                                 View.OnClickListener onClick) {
        float density = getResources().getDisplayMetrics().density;
        int vPad = (int) (12 * density);

        android.widget.LinearLayout row = new android.widget.LinearLayout(this);
        row.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.setPadding(0, vPad, 0, vPad);
        row.setBackgroundColor(android.graphics.Color.TRANSPARENT);

        android.widget.TextView tvTitle = new android.widget.TextView(this);
        tvTitle.setText(title);
        tvTitle.setTextSize(15f);
        tvTitle.setTextColor(androidx.core.content.ContextCompat.getColor(this, R.color.on_surface));
        tvTitle.setLayoutParams(new android.widget.LinearLayout.LayoutParams(
                0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(tvTitle);

        android.widget.TextView tvValue = new android.widget.TextView(this);
        tvValue.setText(value + "  ▾");
        tvValue.setTextSize(14f);
        tvValue.setTextColor(android.graphics.Color.parseColor("#666666"));
        row.addView(tvValue);

        if (outValue != null && outValue.length > 0) {
            outValue[0] = tvValue;
        }
        if (onClick != null) {
            row.setOnClickListener(onClick);
        }
        return row;
    }

    /**
     * 「动作行」：看起来和设置行一样，但右侧没有箭头，因为点它是执行而不是选值。
     */
    private View buildActionRow(String title, View.OnClickListener onClick) {
        float density = getResources().getDisplayMetrics().density;
        int vPad = (int) (12 * density);

        android.widget.LinearLayout row = new android.widget.LinearLayout(this);
        row.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.setPadding(0, vPad, 0, vPad);

        android.widget.TextView tvTitle = new android.widget.TextView(this);
        tvTitle.setText(title);
        tvTitle.setTextSize(15f);
        tvTitle.setTextColor(androidx.core.content.ContextCompat.getColor(this, R.color.on_surface));
        tvTitle.setLayoutParams(new android.widget.LinearLayout.LayoutParams(
                0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(tvTitle);

        android.widget.TextView tvArrow = new android.widget.TextView(this);
        tvArrow.setText("›");
        tvArrow.setTextSize(18f);
        tvArrow.setTextColor(android.graphics.Color.parseColor("#999999"));
        row.addView(tvArrow);

        if (onClick != null) {
            row.setOnClickListener(onClick);
        }
        return row;
    }

    /**
     * 更新方式选择：仅提醒 / 自动下载。
     *
     * <p>原来只有一个「启用自动更新」复选框，语义是二元的：勾上就自动下，
     * 不勾就完全不提示 —— 中间那种"告诉我有新版本但别自己下"没法表达。
     * 现在给两个明确选项。
     */
    private void showUpdatePolicyDialog(final android.widget.TextView tvValue) {
        final boolean autoUpdate = getSharedPreferences("UpdateConfig", MODE_PRIVATE)
                .getBoolean("auto_update_enabled", true);

        final String[] options = {
                getString(R.string.msg_update_auto),
                getString(R.string.msg_update_notify_only)
        };
        final String[] descs = {
                getString(R.string.msg_update_auto_desc),
                getString(R.string.msg_update_notify_desc)
        };
        final boolean[] values = {true, false};

        int checked = autoUpdate ? 0 : 1;

        new android.app.AlertDialog.Builder(this)
                .setTitle(getString(R.string.title_update_policy))
                .setSingleChoiceItems(options, checked,
                        new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface dialog, int which) {
                                boolean auto = values[which];
                                getSharedPreferences("UpdateConfig", MODE_PRIVATE)
                                        .edit()
                                        .putBoolean("auto_update_enabled", auto)
                                        .apply();
                                if (tvValue != null) {
                                    tvValue.setText(options[which] + "  ▾");
                                }
                                printLog(getString(auto
                                        ? R.string.log_auto_update_on
                                        : R.string.log_auto_update_off));
                                dialog.dismiss();
                            }
                        })
                .setNegativeButton(getString(R.string.btn_cancel), null)
                .setMessage(descs[checked])
                .show();
    }
/*
    private View buildLanguageRow(final Runnable closeHost) {
        final float density = getResources().getDisplayMetrics().density;
        final boolean[] expanded = {false};

        final android.widget.LinearLayout wrap = new android.widget.LinearLayout(this);
        wrap.setOrientation(android.widget.LinearLayout.VERTICAL);

        // 触发这一行：左边标题，右边当前语言
        final android.widget.LinearLayout header = new android.widget.LinearLayout(this);
        header.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        header.setGravity(android.view.Gravity.CENTER_VERTICAL);
        int hp = (int) (4 * density);
        header.setPadding(0, hp, 0, hp);

        android.widget.TextView tvTitle = new android.widget.TextView(this);
        tvTitle.setText(getString(R.string.title_language));
        tvTitle.setTextSize(15f);
        tvTitle.setTextColor(androidx.core.content.ContextCompat.getColor(this, R.color.on_surface));
        tvTitle.setLayoutParams(new android.widget.LinearLayout.LayoutParams(
                0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        header.addView(tvTitle);

        final int current = AppLocale.getMode(this);

        final android.widget.TextView tvValue = new android.widget.TextView(this);
        tvValue.setText(getString(AppLocale.modeLabelRes(current)) + "  ▾");
        tvValue.setTextSize(14f);
        tvValue.setTextColor(android.graphics.Color.parseColor("#666666"));
        header.addView(tvValue);

        wrap.addView(header);

        // 展开区
        final android.widget.LinearLayout options = new android.widget.LinearLayout(this);
        options.setOrientation(android.widget.LinearLayout.VERTICAL);
        options.setVisibility(View.GONE);

        final int[] modes = {
                AppLocale.MODE_SYSTEM,
                AppLocale.MODE_ZH_CN,
                AppLocale.MODE_ZH_TW,
                AppLocale.MODE_ZH_HK,
                AppLocale.MODE_EN
        };

        // 跟随系统时把系统实际给的 Locale 显示出来，方便排查"为什么是这句语言"
        String sysHint = current == AppLocale.MODE_SYSTEM
                ? " (" + Locale.getDefault() + ")"
                : "";

        for (int i = 0; i < modes.length; i++) {
            final int mode = modes[i];

            final android.widget.TextView row = new android.widget.TextView(this);
            String label = getString(AppLocale.modeLabelRes(mode));
            if (mode == AppLocale.MODE_SYSTEM) {
                label += sysHint;
            }
            row.setText(label);
            row.setTextSize(14f);
            int rp = (int) (8 * density);
            row.setPadding((int) (12 * density), rp, rp, rp);
            row.setTextColor(androidx.core.content.ContextCompat.getColor(this, R.color.on_surface));
            row.setBackgroundColor(mode == current
                    ? android.graphics.Color.parseColor("#F0F0F0")
                    : android.graphics.Color.TRANSPARENT);
            row.setTypeface(null, mode == current
                    ? android.graphics.Typeface.BOLD
                    : android.graphics.Typeface.NORMAL);

            row.setOnClickListener(v -> {
                if (mode == AppLocale.getMode(MainActivity.this)) {
                    options.setVisibility(View.GONE);
                    expanded[0] = false;
                    return;
                }
                AppLocale.setMode(MainActivity.this, mode);
                if (closeHost != null) {
                    closeHost.run();
                }
                AppLocale.apply(MainActivity.this);
                yhjmew.no.ore.ui.download.MirrorLink.setCloudEnabled(
                        yhjmew.no.ore.ui.utils.AppLocale.isChinese(MainActivity.this));
                try {
                    recreate();
                } catch (Throwable t) {
                    Intent restart = new Intent(MainActivity.this, MainActivity.class);
                    restart.setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP
                            | Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(restart);
                    finish();
                }
            });
            options.addView(row);
        }

        wrap.addView(options);

        header.setOnClickListener(v -> {
            expanded[0] = !expanded[0];
            options.setVisibility(expanded[0] ? View.VISIBLE : View.GONE);
            tvValue.setText(getString(AppLocale.modeLabelRes(current))
                    + (expanded[0] ? "  ▴" : "  ▾"));
        });

        return wrap;
    }*/

    private void showAboutDialog() {
        LinearLayout container = new android.widget.LinearLayout(this);
        container.setOrientation(android.widget.LinearLayout.VERTICAL);
        int padding = (int) (20 * getResources().getDisplayMetrics().density);
        container.setPadding(padding, padding, padding, padding);

        // 主要内容
        android.widget.TextView messageView = new android.widget.TextView(this);
        messageView.setTextSize(15f);
        messageView.setTextColor(androidx.core.content.ContextCompat.getColor(this, R.color.on_surface));
        messageView.setTextIsSelectable(true);

        String htmlContent = getString(R.string.msg_about_title) +
                getString(R.string.msg_about_purpose) +
                getString(R.string.msg_about_support) +
                getString(R.string.msg_about_signature) +
                getString(R.string.msg_about_qq) +
                getString(R.string.msg_about_qq_link) +
                getString(R.string.msg_about_telegram) +
                getString(R.string.msg_about_telegram_link);

        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
            messageView.setText(android.text.Html.fromHtml(htmlContent, android.text.Html.FROM_HTML_MODE_LEGACY));
        } else {
            messageView.setText(android.text.Html.fromHtml(htmlContent));
        }

        messageView.setMovementMethod(android.text.method.LinkMovementMethod.getInstance());
        container.addView(messageView);

        // 分隔线
        View divider = new View(this);
        divider.setLayoutParams(new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                2
        ));
        divider.setBackgroundColor(androidx.core.content.ContextCompat.getColor(this, R.color.divider));
        android.widget.LinearLayout.LayoutParams dividerParams =
                (android.widget.LinearLayout.LayoutParams) divider.getLayoutParams();
        dividerParams.topMargin = (int) (15 * getResources().getDisplayMetrics().density);
        dividerParams.bottomMargin = (int) (15 * getResources().getDisplayMetrics().density);
        divider.setLayoutParams(dividerParams);
        container.addView(divider);

        // ---------- 更新设置区 ----------
        // 原来这里是一个系统 CheckBox + 一个满宽黑框按钮 + 一个语言行，
        // 三种风格混在一起，视觉上很跳。现在统一成「设置行」：
        // 左边标题、右边当前值、点击展开，与下面的语言行完全一致。

        final android.content.SharedPreferences prefs =
                getSharedPreferences("UpdateConfig", MODE_PRIVATE);
        final boolean autoUpdateEnabled = prefs.getBoolean("auto_update_enabled", true);

        // 更新方式：仅提醒 / 自动下载
        final android.widget.TextView[] tvPolicyValue = new android.widget.TextView[1];
        container.addView(buildSettingRow(
                getString(R.string.title_update_policy),
                getString(autoUpdateEnabled
                        ? R.string.msg_update_auto
                        : R.string.msg_update_notify_only),
                tvPolicyValue,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        showUpdatePolicyDialog(tvPolicyValue[0]);
                    }
                }));

        // 检查更新：与语言行一样是「点一下做事」，不占满宽
        container.addView(buildActionRow(
                getString(R.string.msg_update_check_now),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        printLog(getString(R.string.log_update_checking_manual));
                        checkForUpdates(true);
                    }
                }));

        final android.app.AlertDialog[] dialogRef = new android.app.AlertDialog[1];

        // 语言：低频设置，收在关于页里，点一下展开成列表
   /*     android.widget.LinearLayout langRow = (android.widget.LinearLayout) buildLanguageRow(
                new Runnable() {
                    @Override
                    public void run() {
                        if (dialogRef[0] != null && dialogRef[0].isShowing()) {
                            dialogRef[0].dismiss();
                        }
                    }
                });
        container.addView(langRow);
*/
        // 包一层 ScrollView：展开语言列表 + 小屏大字时内容会超高
        android.widget.ScrollView aboutScroll = new android.widget.ScrollView(this);
        aboutScroll.addView(container);

        final android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(this)
                .setTitle(getString(R.string.btn_about))
                .setView(aboutScroll)
                .setPositiveButton(getString(R.string.btn_ok), null)
                .create();

        dialogRef[0] = dialog;
        dialog.show();
    }

    private String resolveSignFilePath(Uri uri) {
        String path = uri.getPath();
        if (path != null) {
            if (path.contains("/document/primary:")) {
                String relativePath = path.replace("/document/primary:", "");
                return Environment.getExternalStorageDirectory()
                        .getAbsolutePath() + "/" + relativePath;
            } else if (path.contains("/storage/emulated/0/")) {
                int index = path.indexOf("/storage/emulated/0/");
                return path.substring(index);
            }
        }
        return null;
    }

    private void updateProgressSafe(int progress, int max) {
        binding.progressBar.setMax(max);
        binding.progressBar.setProgress(progress);
        if (max > 0) {
            int percent = (int) (((float) progress / (float) max) * 100f);
            binding.tvProgressPercent.setText(percent + "%");
        }
    }

    private void setIndeterminateModeSafe(boolean isIndeterminate) {
        binding.progressBar.setIndeterminate(isIndeterminate);
        if (isIndeterminate) {
            binding.tvProgressPercent.setText(getString(R.string.log_reading));
        }
    }

    public void printLog(String msg) {
        String time = new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date());
        String logLine = "[" + time + "] " + msg + "\n";
        binding.tvLogOutput.append(logLine);
        // binding.scrollViewLog.post(() -> binding.scrollViewLog.fullScroll(ScrollView.FOCUS_DOWN));
        binding.scrollViewLog.post(() -> binding.scrollViewLog.smoothScrollTo(0, binding.scrollViewLog.getChildAt(0)
                .getBottom()));
        appendLogFile(logLine);
    }

    /** 日志文件写入器：单线程串行，不堵主线程 */
    private java.util.concurrent.ExecutorService logWriter;
    private final Object logWriteLock = new Object();

    /**
     * 把一行日志追加到下载目录下的 log.txt。
     *
     * <p>为什么要落盘：界面卡死 / ANR 时日志框根本翻不动，用户也没法把
     * 那一屏抄出来。写到文件里，哪怕界面动不了，也能用文件管理器打开看。
     *
     * <p>两个约束：
     * <ul>
     *   <li><b>必须异步</b> —— 写文件是 IO，在 printLog 里同步做只会让
     *       卡顿更严重（而 printLog 正被频繁调用）。</li>
     *   <li><b>不能无限涨</b> —— 超过 256KB 就只留后半段重写。</li>
     * </ul>
     */
    private void appendLogFile(final String line) {
        if (logWriter == null) {
            synchronized (logWriteLock) {
                if (logWriter == null) {
                    logWriter = java.util.concurrent.Executors.newSingleThreadExecutor();
                }
            }
        }
        try {
            logWriter.submit(() -> appendLogFileSync(line));
        } catch (Exception ignore) {
        }
    }

    /**
     * 清空日志文件。
     *
     * <p>App 启动时调一次。日志文件的意义是「这次运行出了什么」，
     * 保留历史反而让用户翻不到当前那段。
     *
     * <p>放后台线程 —— 主线程上做文件 IO 不划算，而且这时候正忙着
     * 初始化界面。清空失败（文件不存在、没权限）都不影响使用。
     */
    private void truncateLogFile() {
        if (logWriter == null) {
            synchronized (logWriteLock) {
                if (logWriter == null) {
                    logWriter = java.util.concurrent.Executors.newSingleThreadExecutor();
                }
            }
        }
        try {
            logWriter.submit(() -> {
                synchronized (logWriteLock) {
                    try {
                        java.io.File dir = yhjmew.no.ore.ui.download.GameDownloader.dir(this);
                        java.io.File f = new java.io.File(dir, "log.txt");
                        if (f.isFile()) {
                            new java.io.FileOutputStream(f).close();
                        }
                    } catch (Exception ignore) {
                    }
                }
            });
        } catch (Exception ignore) {
        }
    }

    private void appendLogFileSync(String line) {
        synchronized (logWriteLock) {
            try {
                java.io.File dir = yhjmew.no.ore.ui.download.GameDownloader.dir(this);
                if (!dir.exists()) {
                    dir.mkdirs();
                }
                java.io.File f = new java.io.File(dir, "log.txt");
                // 超过 256KB 截掉前半段，避免文件无限涨
                if (f.isFile() && f.length() > 256 * 1024) {
                    byte[] all = readFileBytes(f);
                    int keep = 128 * 1024;
                    if (all.length > keep) {
                        byte[] tail = new byte[keep];
                        System.arraycopy(all, all.length - keep, tail, 0, keep);
                        java.io.FileOutputStream fo = new java.io.FileOutputStream(f);
                        try {
                            fo.write(tail);
                        } finally {
                            fo.close();
                        }
                    }
                }
                java.io.FileOutputStream out = new java.io.FileOutputStream(f, true);
                try {
                    out.write(line.getBytes("UTF-8"));
                    out.flush();
                } finally {
                    out.close();
                }
            } catch (Exception ignore) {
                // 日志写不出去不该影响主流程
            }
        }
    }

    private static byte[] readFileBytes(java.io.File f) {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        java.io.FileInputStream in = null;
        try {
            in = new java.io.FileInputStream(f);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        } catch (Exception e) {
            return new byte[0];
        } finally {
            try {
                if (in != null) {
                    in.close();
                }
            } catch (Exception ignore) {
            }
        }
    }

    private void showUpdateDialog(final String newVersion, final List<UpdateManager.DownloadSource> sources, final String changelog, final boolean forceUpdate) {
        android.widget.LinearLayout container = new android.widget.LinearLayout(this);
        container.setOrientation(android.widget.LinearLayout.VERTICAL);
        int padding = (int) (20 * getResources().getDisplayMetrics().density);
        container.setPadding(padding, padding, padding, padding);

        android.widget.TextView tvVersion = new android.widget.TextView(this);
        tvVersion.setText(getString(R.string.title_new_version_found) + newVersion);
        tvVersion.setTextSize(16f);
        tvVersion.setTextColor(androidx.core.content.ContextCompat.getColor(this, R.color.on_surface));
        tvVersion.setPadding(0, 0, 0, 15);
        container.addView(tvVersion);

        // 显示跳过状态
        if (isVersionSkipped(newVersion)) {
            android.widget.TextView tvSkipped = new android.widget.TextView(this);
            tvSkipped.setText(getString(R.string.log_version_skipped_before));
            tvSkipped.setTextSize(13f);
            tvSkipped.setTextColor(android.graphics.Color.parseColor("#FF9800"));
            tvSkipped.setPadding(0, 0, 0, 10);
            container.addView(tvSkipped);
        }

        // 强制更新标签
        if (forceUpdate) {
            android.widget.TextView tvForce = new android.widget.TextView(this);
            tvForce.setText(getString(R.string.msg_force_update_tag));
            tvForce.setTextSize(14f);
            tvForce.setTextColor(android.graphics.Color.parseColor("#FF5722"));
            tvForce.setPadding(0, 0, 0, 10);
            container.addView(tvForce);
        }

        android.widget.TextView tvChangelog = new android.widget.TextView(this);
        tvChangelog.setText(getString(R.string.msg_update_content) + changelog);
        tvChangelog.setTextSize(14f);
        tvChangelog.setTextColor(android.graphics.Color.parseColor("#666666"));
        tvChangelog.setPadding(0, 0, 0, 20);
        container.addView(tvChangelog);

        android.widget.TextView tvSourceInfo = new android.widget.TextView(this);
        tvSourceInfo.setText(getString(R.string.log_total_sources) + sources.size() + getString(R.string.fmt_sources_available));
        tvSourceInfo.setTextSize(13f);
        tvSourceInfo.setTextColor(android.graphics.Color.parseColor("#999999"));
        container.addView(tvSourceInfo);

        android.app.AlertDialog.Builder builder = new android.app.AlertDialog.Builder(this)
                .setTitle(getString(R.string.title_new_version_available))
                .setView(container)
                .setPositiveButton(getString(R.string.btn_download_now), new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        clearSkippedVersion();  // 清除跳过记录
                        printLog(getString(R.string.log_smart_download_start));
                        if (updateManager != null) {
                            updateManager.smartDownload(sources, "update_" + newVersion + ".apk");
                        }
                    }
                });

        if (forceUpdate) {
            builder.setCancelable(false);
        } else {
            builder.setNegativeButton(getString(R.string.btn_remind_later_alt), null);
            builder.setNeutralButton(getString(R.string.btn_skip_version), new android.content.DialogInterface.OnClickListener() {
                @Override
                public void onClick(android.content.DialogInterface dialog, int which) {
                    skipVersion(newVersion);
                }
            });
            builder.setCancelable(true);
        }

        builder.show();
    }

    /**
     * 检查更新
     *
     * @param isManual 是否为手动检查
     */
    private void checkForUpdates(final boolean isManual) {
        ensureUpdateManager();

        updateManager.checkUpdate(new UpdateManager.UpdateCallback() {
            @Override
            public void onUpdateAvailable(String newVersion, List<UpdateManager.DownloadSource> sources, String changelog, boolean forceUpdate, boolean isManualCheck) {
                // 自动检查时，检查是否跳过了此版本
                if (!isManualCheck && !forceUpdate && isVersionSkipped(newVersion)) {
                    printLog(getString(R.string.log_version_skipped) + newVersion + getString(R.string.msg_auto_check));
                    return;
                }

                // 手动检查或未跳过，显示更新对话框
                if (isManualCheck && isVersionSkipped(newVersion)) {
                    printLog(getString(R.string.log_show_skipped) + newVersion);
                }

                showUpdateDialog(newVersion, sources, changelog, forceUpdate);
            }

            @Override
            public void onNoUpdate() {
                if (isManual) {
                    // 手动检查时，显示提示
                    showToast(getString(R.string.log_is_latest));
                }
                printLog(getString(R.string.log_is_latest));
            }

            @Override
            public void onCheckError(String error) {
                if (isManual) {
                    // 手动检查时，显示错误提示
                    showToast(getString(R.string.err_update_check_failed) + error);
                }
                printLog(getString(R.string.err_update_check_failed) + error);
            }

            @Override
            public void onDownloadProgress(int progress, int max) {
                updateDownloadProgress(progress, max);
            }

            @Override
            public void onDownloadComplete(File apkFile) {
                dismissDownloadProgress();
                showInstallDialog(apkFile);
            }

            @Override
            public void onDownloadError(String error) {
                dismissDownloadProgress();
                showErrorDialog(getString(R.string.err_update_failed), error);
            }

            @Override
            public void onLog(String message) {
                printLog(message);
            }

            @Override
            public void onForceUpdate(String newVersion, String currentVersion, String minVersion, List<UpdateManager.DownloadSource> sources, String changelog) {
                showForceUpdateDialog(newVersion, currentVersion, minVersion, sources, changelog);
            }
        }, isManual);  // ← 传递检查类型
    }

    private void showDownloadProgress() {
        downloadProgressDialog = new ProgressDialog(this);
        downloadProgressDialog.setTitle(getString(R.string.log_downloading));
        downloadProgressDialog.setMessage(getString(R.string.log_ready_download));
        downloadProgressDialog.setProgressStyle(android.app.ProgressDialog.STYLE_HORIZONTAL);
        downloadProgressDialog.setCancelable(false);
        downloadProgressDialog.setMax(100);
        downloadProgressDialog.show();
    }

    private void updateDownloadProgress(int progress, int max) {
        if (downloadProgressDialog != null && downloadProgressDialog.isShowing()) {
            downloadProgressDialog.setMax(max);
            downloadProgressDialog.setProgress(progress);

            int percent = max > 0 ? (int) ((progress * 100.0f) / max) : 0;
            downloadProgressDialog.setMessage(getString(R.string.log_downloaded) + percent + "% (" +
                    formatFileSize(progress) + " / " + formatFileSize(max) + ")");
        }
    }

    private void dismissDownloadProgress() {
        if (downloadProgressDialog != null && downloadProgressDialog.isShowing()) {
            downloadProgressDialog.dismiss();
        }
    }

    private void showInstallDialog(final File apkFile) {
        // Android 8.0+ 先检查权限
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (!getPackageManager().canRequestPackageInstalls()) {
                // 没有权限，先弹出引导对话框
                new android.app.AlertDialog.Builder(this)
                        .setTitle(getString(R.string.err_need_install_perm))
                        .setMessage(getString(R.string.msg_need_unknown_source))
                        .setPositiveButton(getString(R.string.btn_to_authorize), (dialog, which) -> {
                            pendingInstallApk = apkFile; // 记录待安装文件
                            Intent intent =
                                    new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES);
                            intent.setData(Uri.parse("package:" + getPackageName()));
                            startActivity(intent);
                        })
                        .setNegativeButton(getString(R.string.btn_cancel), null)
                        .show();
                return;
            }
        }

        // 有权限，直接显示安装对话框
        new AlertDialog.Builder(this)
                .setTitle(getString(R.string.log_download_done))
                .setMessage(getString(R.string.msg_ask_install))
                .setPositiveButton(getString(R.string.btn_install_now), (dialog, which) -> {
                    if (updateManager != null) {
                        updateManager.installApk(apkFile);
                    }
                })
                .setNegativeButton(getString(R.string.btn_install_later), null)
                .setCancelable(false)
                .show();
    }

    /** 从 Cookie 头里提取名字列表，只用于日志（不含值） */
    private static String cookieNamesOf(String cookie) {
        if (cookie == null || cookie.isEmpty()) {
            return "(空)";
        }
        StringBuilder sb = new StringBuilder();
        for (String pair : cookie.split(";")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(pair.substring(0, eq).trim());
        }
        return sb.length() == 0 ? "(空)" : sb.toString();
    }

    private void showErrorDialog(String title, String message) {
        new android.app.AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton(getString(R.string.btn_ok), null)
                .show();
    }

    /**
     * 带技术细节的错误对话框。
     *
     * <p>网盘接入的失败原因分很多层（HTTP 状态码、服务端 message、哪一步
     * 失败的），只给一句「服务器返回错误」用户无从下手，也没法反馈给我们。
     * 这里把细节放在第二个对话框里，并提供「复制」按钮 —— 用户能直接
     * 粘给我们看。
     */
    private void showCloudError(String summary, final String detail) {
        String msg = (detail == null || detail.isEmpty()) ? summary : summary;
        new android.app.AlertDialog.Builder(this)
                .setTitle(getString(R.string.err_cannot_download))
                .setMessage(msg)
                .setPositiveButton(getString(R.string.btn_ok), null)
                .setNeutralButton(getString(R.string.btn_error_details),
                        (d, w) -> showCloudErrorDetail(summary, detail))
                .show();
    }

    private void showCloudErrorDetail(String summary, final String detail) {
        String text = summary + "\n\n" + getString(R.string.msg_error_technical) + "\n"
                + (detail == null || detail.isEmpty()
                ? getString(R.string.msg_error_no_detail) : detail);
        new android.app.AlertDialog.Builder(this)
                .setTitle(getString(R.string.title_error_details))
                .setMessage(text)
                .setPositiveButton(getString(R.string.btn_ok), null)
                .setNeutralButton(getString(R.string.btn_copy),
                        (d, w) -> {
                            android.content.ClipboardManager cm =
                                    (android.content.ClipboardManager)
                                            getSystemService(CLIPBOARD_SERVICE);
                            if (cm != null) {
                                cm.setPrimaryClip(android.content.ClipData
                                        .newPlainText("error", text));
                                printLog(getString(R.string.log_error_copied));
                            }
                        })
                .show();
    }

    private String formatFileSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format("%.2f KB", bytes / 1024.0);
        return String.format("%.2f MB", bytes / (1024.0 * 1024.0));
    }

    /**
     * 检查是否跳过了某个版本
     */
    private boolean isVersionSkipped(String version) {
        SharedPreferences prefs =
                getSharedPreferences("UpdateConfig", MODE_PRIVATE);
        String skippedVersion = prefs.getString("skipped_version", "");
        return version.equals(skippedVersion);
    }

    /**
     * 跳过某个版本
     */
    private void skipVersion(String version) {
        android.content.SharedPreferences prefs =
                getSharedPreferences("UpdateConfig", MODE_PRIVATE);
        android.content.SharedPreferences.Editor editor = prefs.edit();
        editor.putString("skipped_version", version);
        editor.apply();
        printLog(getString(R.string.log_skipped_version) + version);
    }

    /**
     * 清除跳过的版本记录
     */
    private void clearSkippedVersion() {
        android.content.SharedPreferences prefs =
                getSharedPreferences("UpdateConfig", MODE_PRIVATE);
        android.content.SharedPreferences.Editor editor = prefs.edit();
        editor.remove("skipped_version");
        editor.apply();
    }

    private void showForceUpdateDialog(final String newVersion, final String currentVersion, final String minVersion, final List<
            UpdateManager.DownloadSource> sources, final String changelog) {
        android.widget.LinearLayout container = new android.widget.LinearLayout(this);
        container.setOrientation(android.widget.LinearLayout.VERTICAL);
        int padding = (int) (20 * getResources().getDisplayMetrics().density);
        container.setPadding(padding, padding, padding, padding);

        android.widget.TextView tvTitle = new android.widget.TextView(this);
        tvTitle.setText(getString(R.string.title_must_update));
        tvTitle.setTextSize(18f);
        tvTitle.setTextColor(android.graphics.Color.parseColor("#FF5722"));
        tvTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        tvTitle.setPadding(0, 0, 0, 15);
        container.addView(tvTitle);

        android.widget.TextView tvMessage = new android.widget.TextView(this);
        tvMessage.setText(getString(R.string.msg_too_old) +
                getString(R.string.fmt_current_version) + currentVersion + "\n" +
                getString(R.string.fmt_min_version) + minVersion + "\n" +
                getString(R.string.fmt_latest_version) + newVersion + "\n\n" +
                getString(R.string.msg_update_content) + changelog);
        tvMessage.setTextSize(14f);
        tvMessage.setTextColor(android.graphics.Color.parseColor("#333333"));
        container.addView(tvMessage);

        new android.app.AlertDialog.Builder(this)
                .setView(container)
                .setPositiveButton(getString(R.string.btn_update_now), (dialog, which) -> {
                    printLog(getString(R.string.log_force_update_start));
                    if (updateManager != null) {
                        updateManager.smartDownload(sources, "update_" + newVersion + ".apk");
                    }
                })
                .setCancelable(false)
                .show();
    }

    /**
     * 显示 Toast 提示
     */
    private void showToast(final String message) {
        runOnUiThread(() -> Toast.makeText(this, message, Toast.LENGTH_SHORT)
                .show());
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(Menu.NONE, 1, Menu.NONE, getString(R.string.btn_about));
        menu.add(Menu.NONE, 2, Menu.NONE, getString(R.string.btn_settings));
        menu.add(Menu.NONE, 3, Menu.NONE, getString(R.string.title_language));
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        int id = item.getItemId();
        switch (id) {
            case 1:
                showAboutDialog();
                return true;
            case 2:
                showSettingsDialog();
                return true;
            case 3:
                LanguageUtils.showLanguageDialog(this);
                return true;
            default:
                return super.onOptionsItemSelected(item);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        binding = null;

    }
}
