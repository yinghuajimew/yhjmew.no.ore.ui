package yhjmew.no.ore.ui.cloud;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.graphics.Color;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * 从网盘分享里挑文件并下载。
 *
 * <p>列表每一项两行，这是用户明确要求的样子：
 * <pre>
 *   Minecraft PE 1.26.70.3 v8a.apk        734.63 MB
 *   夸克网盘 · 64 位 (arm64-v8a)                     未下载
 * </pre>
 * 第一行是文件名和体积 —— 决定「是不是我要的那个」主要看这两项；
 * 第二行是来源网盘和架构 —— 决定「下哪个」。两行分开是为了让同一版本
 * 的多个候选一眼能比较，而不用横向扫一长串。
 *
 * <p>登录是这一步的卡点：四家取直链都需要登录态。所以流程做成
 * 「先列（游客可列）→ 选文件 → 取直链（可能要登录）→ 提示去登录」，
 * 而不是一开始就要求登录 —— 用户能先看到里面有什么再决定值不值得登。
 */
public final class CloudShareDialog {

    private final Activity activity;
    private final CloudLink link;
    private final OnDownload onDownload;
    private final OnNeedLogin onNeedLogin;

    public interface OnDownload {
        void onDownload(ShareItem item);
    }

    /** 需要登录时回调，由调用方启动登录页并在成功后重开本对话框 */
    public interface OnNeedLogin {
        void onNeedLogin(CloudLink.Platform platform, CloudLink shareLink);
    }

    /** 选中要下载的东西 */
    public static final class ShareItem {
        public final ShareSession session;
        public final CloudEntry entry;
        /** 来源网盘名，用于显示 */
        public final String providerLabel;

        ShareItem(ShareSession session, CloudEntry entry, String providerLabel) {
            this.session = session;
            this.entry = entry;
            this.providerLabel = providerLabel;
        }
    }

    public CloudShareDialog(Activity activity, CloudLink link, OnDownload onDownload) {
        this(activity, link, onDownload, null);
    }

    public CloudShareDialog(Activity activity, CloudLink link, OnDownload onDownload,
                            OnNeedLogin onNeedLogin) {
        this.activity = activity;
        this.link = link;
        this.onDownload = onDownload;
        this.onNeedLogin = onNeedLogin;
    }

    /** 开始解析并弹窗 */
    public void show() {
        final AlertDialog loading = new AlertDialog.Builder(activity)
                .setTitle(link.platform.label)
                .setMessage("正在解析分享…")
                .setCancelable(false)
                .create();
        loading.show();

        new Thread(new Runnable() {
            @Override
            public void run() {
                final CloudMirrorResolver.Listing listing = CloudMirrorResolver.open(link);
                activity.runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            loading.dismiss();
                        } catch (Exception ignore) {
                        }
                        if (listing.ok()) {
                            showList(listing);
                        } else if (listing.needsLogin()) {
                            promptLogin(listing.error);
                        } else {
                            showError("解析失败", listing.error, listing.detail);
                        }
                    }
                });
            }
        }).start();
    }

    private void showList(final CloudMirrorResolver.Listing listing) {
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(12);
        root.setPadding(pad, pad, pad, pad);

        TextView head = new TextView(activity);
        head.setText(listing.session.title + "\n共 " + listing.files.size() + " 个可选文件");
        head.setTextSize(12f);
        head.setTextColor(Color.parseColor("#666666"));
        head.setPadding(0, 0, 0, dp(8));
        root.addView(head);

        ListView list = new ListView(activity);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(320));
        list.setLayoutParams(lp);
        list.setDividerHeight(1);
        list.setAdapter(new FileAdapter(listing.files, listing.link.platform.label));
        root.addView(list);

        final AlertDialog dialog = new AlertDialog.Builder(activity)
                .setView(root)
                .setNegativeButton("取消", null)
                .create();

        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                CloudEntry e = listing.files.get(position);
                dialog.dismiss();
                confirmAndDownload(listing, e);
            }
        });

        dialog.show();
    }

    /** 选中文件 → 取直链 → 失败时按原因给出下一步 */
    private void confirmAndDownload(final CloudMirrorResolver.Listing listing,
                                    final CloudEntry entry) {
        final AlertDialog loading = new AlertDialog.Builder(activity)
                .setMessage("正在获取下载地址…")
                .setCancelable(false)
                .create();
        loading.show();

        new Thread(new Runnable() {
            @Override
            public void run() {
                final CloudMirrorResolver.Target t =
                        CloudMirrorResolver.resolveTarget(listing.session, entry);
                activity.runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            loading.dismiss();
                        } catch (Exception ignore) {
                        }
                        if (t.ok()) {
                            if (onDownload != null) {
                                onDownload.onDownload(new ShareItem(
                                        listing.session, entry, listing.link.platform.label));
                            }
                            return;
                        }
                        if (t.needsLogin()) {
                            promptLogin(t.error);
                        } else {
                            showError("无法下载", t.error, t.detail);
                        }
                    }
                });
            }
        }).start();
    }

    /**
     * 报错，并给出技术细节。
     *
     * <p>「服务器返回错误」这种提示对排查毫无帮助。这里的细节包含
     * 失败的那一步（打开分享 / 列目录 / 取直链）、HTTP 状态码和服务端
     * 的原始 message。
     */
    private void showError(String title, String summary, final String detail) {
        String msg = summary == null ? "" : summary;
        AlertDialog.Builder b = new AlertDialog.Builder(activity)
                .setTitle(title)
                .setMessage(msg)
                .setPositiveButton("知道了", null);
        if (detail != null && !detail.isEmpty()) {
            b.setNeutralButton("技术细节", new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface d, int which) {
                    showDetail(detail);
                }
            });
        }
        b.show();
    }

    private void showDetail(final String detail) {
        new AlertDialog.Builder(activity)
                .setTitle("技术细节")
                .setMessage(detail)
                .setPositiveButton("知道了", null)
                .setNeutralButton("复制", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        android.content.ClipboardManager cm =
                                (android.content.ClipboardManager)
                                        activity.getSystemService(
                                                android.content.Context.CLIPBOARD_SERVICE);
                        if (cm != null) {
                            cm.setPrimaryClip(android.content.ClipData
                                    .newPlainText("error", detail));
                        }
                    }
                })
                .show();
    }

    /**
     * 引导登录。
     *
     * <p>这里不自动弹出 WebView：用户可能是误触，直接拉一个登录页占满屏幕
     * 很唐突。先解释为什么需要登录，再让他自己点。
     */
    private void promptLogin(final String reason) {
        final CloudLink.Platform platform = link.platform;
        String msg = (reason == null || reason.isEmpty() ? "需要登录后才能下载" : reason)
                + "\n\n" + platform.label + " 的下载地址要求登录态。"
                + "登录信息只保存在本机的加密存储里，不会上传到任何地方。";
        AlertDialog.Builder b = new AlertDialog.Builder(activity)
                .setTitle("需要登录" + platform.label)
                .setMessage(msg)
                .setPositiveButton("去登录", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        startLogin(platform);
                    }
                })
                .setNegativeButton("取消", null);
        // 以前这个弹窗没有细节入口，用户只能看到笼统的「需要登录」，
        // 连原始错误码都看不到，完全没法排查。
        if (reason != null && !reason.isEmpty()) {
            b.setNeutralButton("技术细节", new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface d, int which) {
                    showDetail(reason);
                }
            });
        }
        b.show();
    }

    /**
     * 引导去登录。
     *
     * <p>登录页是独立 Activity（{@link CloudLoginActivity}），它返回的结果只会
     * 送到 startActivityForResult 的调用方。这里没法自己收，所以交给
     * 构造时传进来的 onNeedLogin 回调，由调用方启动登录并在成功后重来一次。
     */
    private void startLogin(CloudLink.Platform platform) {
        if (onNeedLogin != null) {
            onNeedLogin.onNeedLogin(platform, link);
        }
    }

    // ---------------------------------------------------------------- 列表

    private class FileAdapter extends BaseAdapter {
        private final List<CloudEntry> items;
        private final String platformLabel;

        FileAdapter(List<CloudEntry> items, String platformLabel) {
            this.items = items == null ? new ArrayList<CloudEntry>() : items;
            this.platformLabel = platformLabel;
        }

        @Override
        public int getCount() {
            return items.size();
        }

        @Override
        public Object getItem(int position) {
            return items.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(dp(4), dp(10), dp(4), dp(10));

            CloudEntry e = items.get(position);

            // ---- 第一行：文件名 + 体积 ----
            LinearLayout line1 = new LinearLayout(activity);
            line1.setOrientation(LinearLayout.HORIZONTAL);

            TextView name = new TextView(activity);
            name.setText(e.name);
            name.setTextSize(13.5f);
            name.setTextColor(Color.parseColor("#111111"));
            name.setTypeface(null, Typeface.BOLD);
            LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            name.setLayoutParams(nlp);
            line1.addView(name);

            TextView size = new TextView(activity);
            size.setText(e.displaySize());
            size.setTextSize(12f);
            size.setTextColor(Color.parseColor("#444444"));
            size.setGravity(Gravity.END);
            line1.addView(size);
            row.addView(line1);

            // ---- 第二行：网盘名 + 架构 ----
            LinearLayout line2 = new LinearLayout(activity);
            line2.setOrientation(LinearLayout.HORIZONTAL);
            line2.setPadding(0, dp(3), 0, 0);

            TextView meta = new TextView(activity);
            meta.setText(platformLabel + " · " + archLabel(e));
            meta.setTextSize(11.5f);
            meta.setTextColor(Color.parseColor("#888888"));
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            meta.setLayoutParams(mlp);
            line2.addView(meta);

            TextView state = new TextView(activity);
            state.setText("未下载");
            state.setTextSize(11.5f);
            state.setTextColor(Color.parseColor("#888888"));
            state.setGravity(Gravity.END);
            line2.addView(state);
            row.addView(line2);

            return row;
        }
    }

    /**
     * 从文件名推断架构。
     *
     * <p>上游的命名里 v7 / v8a 是可辨认的（v7 = armeabi-v7a，v8a = arm64-v8a）。
     * 认不出来就显示「未知」，不猜 —— 猜错会让用户下错包。
     */
    static String archLabel(CloudEntry e) {
        String n = e.name == null ? "" : e.name.toLowerCase(java.util.Locale.US);
        if (n.contains("v8a") || n.contains("arm64")) {
            return "64 位 (arm64-v8a)";
        }
        if (n.contains("v7a") || n.contains("v7") || n.contains("arm")) {
            return "32 位 (armeabi-v7a)";
        }
        return "架构未知";
    }

    private int dp(int v) {
        return (int) (v * activity.getResources().getDisplayMetrics().density);
    }
}
