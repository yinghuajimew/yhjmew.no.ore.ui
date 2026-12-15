package yhjmew.no.ore.ui.download;

import yhjmew.no.ore.ui.MainActivity;
import yhjmew.no.ore.ui.R;




import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ListView;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * 版本选择对话框：搜索 + 列表 + 下载。
 *
 * <p>三条硬性约束（来自需求）：
 * <ul>
 *   <li>只显示正式版，测试版一律不列 —— SO 不支持测试版；</li>
 *   <li>最低 1.21，更低的版本没有对应特征码；</li>
 *   <li>镜像来自版本源给的 {@code link} 字段，可能是 OneDrive 中转、
 *       夸克 / UC / 光鸭 / 123 的分享，也可能是直链 —— 由 MirrorLink 统一识别。</li>
 * </ul>
 *
 * <p>点某个版本后先让用户选下载来源，再开下 —— 一个包 700MB+，误触代价太大。
 */
public final class VersionPickerDialog {

    /** 选好版本并要求下载 */
    public interface OnPickListener {
        void onDownloadRequested(VersionRepo.Entry entry);
    }

    private final Activity activity;
    private final OnPickListener listener;

    private ListView listView;
    private VersionAdapter adapter;
    /** 当前列表里的版本，适配器按需取 */
    private final List<VersionRepo.Entry> items = new ArrayList<VersionRepo.Entry>();
    /** 版本 -> 已下载字节数。render 时一次算好，buildRow 只查表 */
    private final java.util.Map<String, Long> diskSizes =
            new java.util.HashMap<String, Long>();
    private TextView tvStatus;
    private ProgressBar progress;
    private EditText etSearch;
    private String lastQuery = "";
    private AlertDialog dialogRef;

    /**
     * 上一次成功加载的版本列表。
     *
     * <p>版本库变动很慢，没必要每次打开对话框都重新拉一遍 —— 每次
     * 都要发两三个网络请求、等几秒，用户点「下载游戏」只是想选个版本。
     *
     * <p>进程内缓存：App 活着就一直用；杀掉重进会重新拉，
     * 顺手也就拿到了新版本。手动点「搜索」时不走缓存。
     */
    /** 本次 render 的结果要不要写进缓存（搜索时为 false） */
    private boolean cacheable = true;

    private static List<VersionRepo.Entry> cachedEntries;
    private static String cachedTitle;

    public VersionPickerDialog(Activity activity, OnPickListener listener) {
        this.activity = activity;
        this.listener = listener;
    }

    /**
     * 往主界面日志框打一行。
     *
     * <p>卡顿这类问题光看现象猜不准 —— 到底是网络、JSON 解析还是磁盘 IO，
     * 打完日志一眼就能看出是哪一段慢。
     */
    private void log(String msg) {
        if (activity instanceof MainActivity) {
            ((MainActivity) activity).printLog(msg);
        }
    }

    /** 上一次打日志的时间点，用来算耗时 */
    private long tMark;

    private void mark() {
        tMark = System.currentTimeMillis();
    }

    private void lap(String label) {
        long now = System.currentTimeMillis();
        log(label + " 耗时 " + (now - tMark) + "ms");
        tMark = now;
    }

    public void show() {
        float dp = activity.getResources().getDisplayMetrics().density;
        int pad = (int) (16 * dp);

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        // ---------- 搜索行 ----------
        LinearLayout searchRow = new LinearLayout(activity);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);

        etSearch = new EditText(activity);
        etSearch.setHint(activity.getString(R.string.hint_search_version));
        etSearch.setTextSize(14f);
        etSearch.setSingleLine(true);
        etSearch.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        searchRow.addView(etSearch);

        Button btnSearch = new Button(activity);
        btnSearch.setText(activity.getString(R.string.btn_search));
        btnSearch.setTextSize(13f);
        btnSearch.setBackground(activity.getResources().getDrawable(R.drawable.bg_black_border));
        btnSearch.setTextColor(Color.BLACK);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.leftMargin = (int) (8 * dp);
        btnSearch.setLayoutParams(bp);
        searchRow.addView(btnSearch);

        root.addView(searchRow);

        // ---------- 状态行 ----------
        tvStatus = new TextView(activity);
        tvStatus.setTextSize(12f);
        tvStatus.setTextColor(Color.parseColor("#666666"));
        int sp = (int) (6 * dp);
        tvStatus.setPadding(0, sp, 0, sp);
        root.addView(tvStatus);

        progress = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(true);
        progress.setVisibility(View.GONE);
        root.addView(progress);

        // ---------- 列表 ----------
        // 用 ListView 而不是 ScrollView+LinearLayout：
        // 后者会把所有行一次性建出来，25 个版本就是二十多个复杂视图
        // 全驻留在内存里，上下滑动时逐个 measure/layout，肉眼可见地卡。
        // ListView 只建屏幕上能看到的几行，滚动时回收复用。
        listView = new ListView(activity);
        LinearLayout.LayoutParams listParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        listView.setLayoutParams(listParams);
        listView.setDivider(null);
        listView.setCacheColorHint(Color.TRANSPARENT);
        adapter = new VersionAdapter();
        listView.setAdapter(adapter);
        root.addView(listView);

        // ---------- 底部：进入下载管理 ----------
        Button btnDownloads = new Button(activity);
        btnDownloads.setText(activity.getString(R.string.btn_open_download_page));
        btnDownloads.setTextSize(13f);
        btnDownloads.setBackground(activity.getResources().getDrawable(R.drawable.bg_black_border));
        btnDownloads.setTextColor(Color.BLACK);
        LinearLayout.LayoutParams dp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dp2.topMargin = (int) (10 * dp);
        btnDownloads.setLayoutParams(dp2);
        btnDownloads.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                // 收起版本列表再进下载页，避免两层对话框叠着
                dialogRef.dismiss();
                if (activity instanceof MainActivity) {
                    ((MainActivity) activity).showDownloadManager();
                } else {
                    new DownloadManagerDialog(activity).show();
                }
            }
        });
        root.addView(btnDownloads);

        final AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(activity.getString(R.string.title_pick_version))
                .setView(root)
                .setNegativeButton(activity.getString(R.string.btn_cancel), null)
                .create();
        dialogRef = dialog;
        dialog.show();

        btnSearch.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                doSearch(etSearch.getText().toString().trim());
            }
        });

        // 输入停顿 500ms 自动搜，省得每次点按钮
        etSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override
            public void afterTextChanged(Editable s) {
                final String q = s.toString().trim();
                etSearch.removeCallbacks(pendingSearch);
                etSearch.postDelayed(pendingSearch, 500);
            }
        });

        // 打开时先给个最新版本，省得用户面对空列表
        loadLatest();
    }

    private final Runnable pendingSearch = new Runnable() {
        @Override
        public void run() {
            String q = etSearch.getText().toString().trim();
            if (!q.equals(lastQuery)) {
                doSearch(q);
            }
        }
    };

    /**
     * 默认列表：先拿最新版，再拿它所属大版本的全部正式版。
     *
     * <p>原来只显示 /last_version 返回的那一条，用户看到孤零零一个 1.26.60.4，
     * 想装次新的版本就没辙了。改成拿最新版的大版本号（1.26）再去搜，
     * 把同一大版本下的正式版都列出来。
     *
     * <p>但 API 现在只有 1.21 能搜到（1.22~1.26 全返回「查询失败」），
     * 所以搜不到时至少保住最新那一条，不能什么都不显示。
     */
    private void loadLatest() {
        mark();
        log("版本列表：开始加载");
        // 有缓存就直接画，不发请求。
        // 用户点「下载游戏」通常只是想选个版本，没必要每次都等几秒。
        if (cachedEntries != null && !cachedEntries.isEmpty()) {
            log("版本列表：命中缓存（" + cachedEntries.size() + " 个版本）");
            render(cachedEntries, cachedTitle == null ? "" : cachedTitle);
            setLoading(false, "");
            return;
        }
        setLoading(true, activity.getString(R.string.msg_fetching_latest));
        VersionRepo.latestOfficial(new VersionRepo.Callback() {
            @Override
            public void onResult(final List<VersionRepo.Entry> latest, String error) {
                lap("latestOfficial 返回（网络）");
                if (error != null || latest.isEmpty()) {
                    // 失败原因必须记下来 —— 之前只显示「输入版本号搜索」，
                    // 用户完全不知道是网络挂了还是接口挂了
                    log("版本列表：latestOfficial 失败，error=" + error
                            + "，返回 " + (latest == null ? 0 : latest.size()) + " 条");
                    setLoading(false, "");
                    renderEmpty(activity.getString(R.string.msg_search_hint));
                    return;
                }

                final VersionRepo.Entry newest = latest.get(0);

                // 先把最新版本显示出来，别让用户盯着空列表等第二趟网络。
                // 这一步几乎立即完成（数据已在手），用户马上就能看到东西；
                // 之后 searchOfficial 回来再把完整列表补上。
                // 临时展示，不进缓存 —— 只有一条的列表不该被当成最终结果
                cacheable = false;
                render(latest, activity.getString(R.string.msg_latest_version_title));
                cacheable = true;

                // 1.26.60.4 -> 1.26
                String[] parts = newest.versionAll.split("\\.");
                final String major = parts.length >= 2 ? parts[0] + "." + parts[1] : newest.versionAll;

                VersionRepo.searchOfficial(major, true, new VersionRepo.Callback() {
                    @Override
                    public void onResult(List<VersionRepo.Entry> list, String err2) {
                        lap("searchOfficial 返回（网络）");
                        setLoading(false, "");

                        if (list == null || list.isEmpty()) {
                            // 这个大版本搜不到 —— 至少把最新那一条显示出来
                            // 临时展示，不进缓存 —— 只有一条的列表不该被当成最终结果
                cacheable = false;
                render(latest, activity.getString(R.string.msg_latest_version_title));
                cacheable = true;
                            return;
                        }

                        // 把最新那条并进去（防重复）
                        for (VersionRepo.Entry e : latest) {
                            boolean dup = false;
                            for (VersionRepo.Entry x : list) {
                                if (x.versionAll.equals(e.versionAll)) {
                                    dup = true;
                                    break;
                                }
                            }
                            if (!dup) {
                                list.add(e);
                            }
                        }
                        // 重新按版本倒序
                        java.util.Collections.sort(list, new java.util.Comparator<VersionRepo.Entry>() {
                            @Override
                            public int compare(VersionRepo.Entry a, VersionRepo.Entry b) {
                                long[] ka = a.key();
                                long[] kb = b.key();
                                for (int i = 0; i < 4; i++) {
                                    if (ka[i] != kb[i]) {
                                        return kb[i] > ka[i] ? 1 : -1;
                                    }
                                }
                                return 0;
                            }
                        });

                        render(list, activity.getString(R.string.msg_official_versions, major));
                    }
                });
            }
        });
    }

    private void doSearch(String query) {
        if (query.isEmpty()) {
            // 清空搜索框 = 回到默认列表，这时用缓存
            cacheable = true;
            loadLatest();
            return;
        }
        // 搜索结果的缓存没有意义，别污染默认列表
        cacheable = false;
        // 低于 1.21 直接拦掉，别浪费一次请求
        if (!isAtLeast1_21(query)) {
            renderEmpty(activity.getString(R.string.err_version_too_old,
                    VersionRepo.MIN_SUPPORTED_VERSION));
            return;
        }
        lastQuery = query;
        setLoading(true, activity.getString(R.string.msg_searching));

        // 先精确查，查不到再用模糊
        VersionRepo.searchOfficial(query, false, new VersionRepo.Callback() {
            @Override
            public void onResult(final List<VersionRepo.Entry> exact, String err1) {
                if (!exact.isEmpty()) {
                    setLoading(false, "");
                    render(exact, activity.getString(R.string.msg_search_result));
                    return;
                }
                // 模糊再来一次
                VersionRepo.searchOfficial(query, true, new VersionRepo.Callback() {
                    @Override
                    public void onResult(List<VersionRepo.Entry> fuzzy, String err2) {
                        setLoading(false, "");
                        if (fuzzy.isEmpty()) {
                            renderEmpty(activity.getString(R.string.msg_no_version_found, query));
                        } else {
                            render(fuzzy, activity.getString(R.string.msg_search_result));
                        }
                    }
                });
            }
        });
    }

    private static boolean isAtLeast1_21(String q) {
        String[] p = q.split("\\.");
        try {
            int major = Integer.parseInt(p[0].replaceAll("[^0-9]", ""));
            int minor = p.length > 1 ? Integer.parseInt(p[1].replaceAll("[^0-9]", "")) : 0;
            return major > 1 || (major == 1 && minor >= 21);
        } catch (Exception e) {
            return false;
        }
    }

    private void setLoading(final boolean loading, final String msg) {
        activity.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                progress.setVisibility(loading ? View.VISIBLE : View.GONE);
                tvStatus.setText(msg);
            }
        });
    }

    /**
     * 版本列表的适配器。
     *
     * <p>每行仍是 {@link #buildRow} 建出来的完整视图，但 ListView 只建
     * 屏幕上能看到的那些，滚出屏幕的会被回收。版本库二十多个版本时，
     * 相比「一次性建满」内存和布局开销差一个数量级。
     *
     * <p>没有做 ViewHolder 级别的复用：那一行有两级 LinearLayout 和
     * 五个 TextView，改成手动绑字段会让这段代码难读，而收益在
     * 25 行量级上并不明显 —— 真正的瓶颈是「全建出来」这件事本身。
     * 如果以后版本数上到几百，再换成 RecyclerView + ViewHolder。
     */
    private class VersionAdapter extends BaseAdapter {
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
            long t0 = System.currentTimeMillis();
            float dp = activity.getResources().getDisplayMetrics().density;
            View v = buildRow(items.get(position), dp);
            long cost = System.currentTimeMillis() - t0;
            // 只报慢的。一行正常应该 < 10ms，超过 50ms 说明有问题
            if (cost > 50) {
                log("版本列表：第 " + position + " 行构建耗时 " + cost + "ms");
            }
            return v;
        }
    }

    private void renderEmpty(final String msg) {
        activity.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                items.clear();
                if (adapter != null) {
                    adapter.notifyDataSetChanged();
                }
                tvStatus.setText(msg);
            }
        });
    }

    private void render(final List<VersionRepo.Entry> entries, final String title) {
        // 只有「默认列表」才进缓存 —— 搜索结果是一次性的，
        // 缓存它会让下次打开显示上次搜的东西。
        if (cacheable) {
            cachedEntries = new ArrayList<VersionRepo.Entry>(entries);
            cachedTitle = title;
        }
        // 先把列表画出来（此时磁盘状态还是空的，显示成「未下载」），
        // 再在后台线程扫目录、回填状态。
        //
        // 之前是在主线程上先把磁盘状态算完才刷界面 —— 目录里文件多时
        // 这一步就是几秒甚至更久，期间界面完全没反应，系统直接报 ANR。
        final List<VersionRepo.Entry> snapshot = new ArrayList<VersionRepo.Entry>(entries);
        activity.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                items.clear();
                items.addAll(snapshot);
                diskSizes.clear();
                mirrorCache.clear();
                if (adapter != null) {
                    adapter.notifyDataSetChanged();
                }
                tvStatus.setText(title + "  (" + snapshot.size() + ")");
                if (listView != null) {
                    listView.setSelection(0);
                }
                log("版本列表：已交给 ListView（" + snapshot.size() + " 行，磁盘状态稍后回填）");
            }
        });

        // 磁盘扫描放后台
        new Thread(new Runnable() {
            @Override
            public void run() {
                java.util.List<String> versions = new ArrayList<String>();
                for (VersionRepo.Entry e : snapshot) {
                    versions.add(e.versionAll);
                }
                long scanStart = System.currentTimeMillis();
                final java.util.Map<String, Long> onDisk =
                        GameDownloader.downloadedBytesBatch(activity, versions);
                log("版本列表：扫描磁盘耗时 "
                        + (System.currentTimeMillis() - scanStart) + "ms");
                activity.runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        diskSizes.putAll(onDisk);
                        if (adapter != null) {
                            adapter.notifyDataSetChanged();
                        }
                    }
                });
            }
        }).start();
    }

    /**
     * 一行一个版本，两行布局：
     * <pre>
     *   1.26.70.3                              734.63 MB
     *   夸克网盘 / UC网盘 · 64 位 (arm64-v8a)        未下载
     * </pre>
     *
     * <p>第一行是「我要哪个」——版本号和体积；第二行是「怎么下」——
     * 有哪些网盘镜像、什么架构、下没下过。两行分开是为了让同一页面里
     * 二十多个版本能快速纵向扫。
     */
    private View buildRow(final VersionRepo.Entry e, float dp) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.VERTICAL);
        int vp = (int) (10 * dp);
        row.setPadding(0, vp, 0, vp);

        // ---- 第一行：版本号 + 体积 ----
        LinearLayout line1 = new LinearLayout(activity);
        line1.setOrientation(LinearLayout.HORIZONTAL);
        line1.setGravity(Gravity.CENTER_VERTICAL);

        TextView tvVer = new TextView(activity);
        tvVer.setText(e.versionAll);
        tvVer.setTextSize(15f);
        tvVer.setTextColor(Color.BLACK);
        tvVer.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tvVer.setLayoutParams(vlp);
        line1.addView(tvVer);

        TextView tvSize = new TextView(activity);
        tvSize.setText(e.fileSize == null ? "" : e.fileSize);
        tvSize.setTextSize(11f);
        tvSize.setTextColor(Color.parseColor("#888888"));
        tvSize.setGravity(Gravity.END);
        line1.addView(tvSize);
        row.addView(line1);

        // ---- 第二行：网盘名 + 架构 / 下载状态 ----
        LinearLayout line2 = new LinearLayout(activity);
        line2.setOrientation(LinearLayout.HORIZONTAL);
        line2.setPadding(0, (int) (3 * dp), 0, 0);

        TextView tvMirror = new TextView(activity);
        String mirrors = mirrorNames(e);
        String arch = archLabel(e);
        String left = mirrors.isEmpty() ? arch
                : (arch.isEmpty() ? mirrors : mirrors + " · " + arch);
        tvMirror.setText(left);
        tvMirror.setTextSize(11f);
        tvMirror.setTextColor(Color.parseColor("#666666"));
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tvMirror.setLayoutParams(mlp);
        line2.addView(tvMirror);

        boolean running = GameDownloader.isRunning(e.versionAll);
        GameDownloader.Task task = GameDownloader.taskOf(e.versionAll);
        // 磁盘状态在 render() 时算好，这里只查表。
        // downloadedBytesBatch 返回的是「成品 + 各分段」的总字节：
        // 成品存在时就是成品大小，只有分段时是已下的部分。
        Long cachedSize = diskSizes.get(e.versionAll);
        long onDisk = cachedSize == null ? 0L : cachedSize.longValue();
        boolean downloaded = onDisk > 0
                && GameDownloader.targetFile(activity, e.versionAll).isFile();
        long partial = downloaded ? 0 : onDisk;

        TextView tvState = new TextView(activity);
        tvState.setTextSize(11f);
        tvState.setGravity(Gravity.END);
        if (running && task != null) {
            String pct = task.lastTotal > 0 ? task.percent() + "%  " : "";
            tvState.setText(activity.getString(R.string.log_downloading) + "  "
                    + pct + GameDownloader.fmt(task.lastDownloaded));
            tvState.setTextColor(Color.parseColor("#1565C0"));
        } else if (downloaded) {
            tvState.setText(activity.getString(R.string.msg_already_downloaded));
            tvState.setTextColor(Color.parseColor("#2E7D32"));
        } else if (partial > 0) {
            tvState.setText(activity.getString(R.string.msg_partial_downloaded)
                    + GameDownloader.fmt(partial));
            tvState.setTextColor(Color.parseColor("#EF6C00"));
        } else {
            tvState.setText(activity.getString(R.string.msg_not_downloaded));
            tvState.setTextColor(Color.parseColor("#999999"));
        }
        line2.addView(tvState);
        row.addView(line2);

        // 分隔线
        View line = new View(activity);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 1);
        lp.topMargin = (int) (10 * dp);
        line.setLayoutParams(lp);
        line.setBackgroundColor(Color.parseColor("#E0E0E0"));
        row.addView(line);

        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                // 不再弹「确认下载」。用户已经明确点了这个版本，
                // 再问一遍纯属多一步；真正需要选的是「用哪个网盘」，
                // 那一步由上层弹出。
                if (listener != null) {
                    listener.onDownloadRequested(e);
                }
                if (dialogRef != null && dialogRef.isShowing()) {
                    dialogRef.dismiss();
                }
            }
        });

        return row;
    }

    /**
     * 这个版本有哪些网盘镜像，用短标签拼起来。
     *
     * <p>用短名（夸克 / UC / 光鸭 / 123），不用「夸克网盘」这种全称 ——
     * 第二行本来就不宽，四个镜像全称会挤到换行。
     */
    /**
     * 版本 → 镜像短名（「123 / 夸克 / 中转」）。
     *
     * <p>每行都会调它，而 ListView 滚动时 getView 会被反复触发 ——
     * 每次都重新跑 MirrorLink.of()（解析 5 组 JSON、4 次正则匹配）
     * 纯属浪费。按 versionAll 缓存，算一次就够。
     */
    private final java.util.Map<String, String> mirrorCache =
            new java.util.HashMap<String, String>();

    private String mirrorNames(VersionRepo.Entry e) {
        String hit = mirrorCache.get(e.versionAll);
        if (hit != null) {
            return hit;
        }
        String computed = computeMirrorNames(e);
        mirrorCache.put(e.versionAll, computed);
        return computed;
    }

    private String computeMirrorNames(VersionRepo.Entry e) {
        java.util.List<MirrorLink> mirrors = MirrorLink.of(e);
        if (mirrors.isEmpty()) {
            return "";
        }
        java.util.LinkedHashSet<String> names = new java.util.LinkedHashSet<String>();
        for (MirrorLink m : mirrors) {
            switch (m.kind) {
                case CLOUD:
                    if (m.cloudLink != null) {
                        switch (m.cloudLink.platform) {
                            case QUARK:
                                names.add("夸克");
                                break;
                            case UC:
                                names.add("UC");
                                break;
                            case PAN123:
                                // 123 网盘已下线（下载他人文件要收费），
                                // 不再出现在可下载来源里
                                break;
                            case GUANGYA:
                                // 光鸭已下线（非会员网页端下载有大小限制）
                                break;
                            default:
                                names.add(m.displayName());
                                break;
                        }
                    }
                    break;
                case OPENLIST:
                    names.add("中转");
                    break;
                case DIRECT:
                    names.add("直链");
                    break;
                default:
                    break;
            }
        }
        StringBuilder sb = new StringBuilder();
        for (String n : names) {
            if (sb.length() > 0) {
                sb.append(" / ");
            }
            sb.append(n);
        }
        return sb.toString();
    }

    /**
     * 这个版本会下哪个架构。
     *
     * <p>默认 64 位（arm64-v8a）：现在在售的机器基本都是 64 位，
     * 32 位包只是给极老的设备兜底。只有 OneDrive 里没有 ARMv8 时才用 v7a。
     */
    private String archLabel(VersionRepo.Entry e) {
        if (e.links == null) {
            return "";
        }
        org.json.JSONObject od = e.links.optJSONObject("OneDrive");
        if (od == null) {
            return "";
        }
        if (!od.optString("ARMv8", "").isEmpty()) {
            return activity.getString(R.string.msg_arch_arm64);
        }
        return "32-bit (armv7)";
    }

    /**
     * 这个版本没有任何可用镜像时的提示。
     *
     * <p>以前这里说「应用内只能走 OneDrive，其余网盘需登录」—— 那是
     * 只接了 OneDrive 时的文案，现在四家网盘都接了，这句话会误导用户
     * 以为应用不支持其它网盘。
     */
    private void confirmDownload(final VersionRepo.Entry e) {
        // 只要有任何一条可用镜像（直链 / 网盘分享 / OpenList slug）就允许下
        if (MirrorLink.of(e).isEmpty()) {
            new AlertDialog.Builder(activity)
                    .setTitle(activity.getString(R.string.err_no_download_link))
                    .setMessage(activity.getString(R.string.err_no_mirror_hint))
                    .setPositiveButton(activity.getString(R.string.btn_ok), null)
                    .show();
            return;
        }

        // 磁盘状态在 render() 时一次算好，这里只查表 ——
        // 每行现算会触发上千次 stat，主线程扛不住
        Long cached = diskSizes.get(e.versionAll);
        long onDisk = cached == null ? -1L : cached.longValue();
        boolean downloaded = onDisk > 0
                && GameDownloader.targetFile(activity, e.versionAll).isFile();
        long partial = (onDisk > 0 && !downloaded) ? onDisk : 0;

        String msg;
        if (downloaded) {
            msg = activity.getString(R.string.msg_confirm_redownload, e.versionAll);
        } else if (partial > 0) {
            msg = activity.getString(R.string.msg_confirm_resume,
                    e.versionAll, GameDownloader.fmt(partial));
        } else {
            msg = activity.getString(R.string.msg_confirm_download, e.versionAll, e.fileSize);
        }

        new AlertDialog.Builder(activity)
                .setTitle(activity.getString(R.string.title_confirm_download))
                .setMessage(msg)
                .setPositiveButton(activity.getString(R.string.btn_download_now),
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int w) {
                                // 收起版本列表：接下来是下载页，两层对话框叠着没法操作
                                if (dialogRef != null && dialogRef.isShowing()) {
                                    dialogRef.dismiss();
                                }
                                if (listener != null) {
                                    listener.onDownloadRequested(e);
                                }
                            }
                        })
                .setNegativeButton(activity.getString(R.string.btn_cancel), null)
                .show();
    }
}
