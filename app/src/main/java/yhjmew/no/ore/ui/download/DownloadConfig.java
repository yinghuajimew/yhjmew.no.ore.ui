package yhjmew.no.ore.ui.download;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 下载并发的读写。
 *
 * <p>拆成两个独立的值，因为它们回答的是不同的问题：
 * <ul>
 *   <li>{@link #getThreads} —— 单个文件切几段并发拉。网盘 CDN 对单连接限速
 *       很凶，靠并发叠加才跑得动，所以网盘要给得多；OpenList 那条链路本来
 *       就不限速，段多了反而握手开销更大。</li>
 *   <li>{@link #getMaxTasks} —— 同时下几个文件。这个受内存和磁盘 IO 限制，
 *       跟切几段无关。</li>
 * </ul>
 *
 * <p>取值参考了文析助手（AGPL，仅参考数值不参考代码）：它单文件默认 64 段、
 * 夸克/UC 甚至给到 512，同时下载 3 个。512 对 Android 太激进 —— 那是一个
 * 很可能触发 OOM 和文件句柄耗尽的数字，所以这里上限压到 128。
 */
public final class DownloadConfig {

    private static final String PREFS = "DownloadConfig";

    private static final String KEY_THREADS = "threads";            // OpenList / 通用
    private static final String KEY_CLOUD_THREADS = "cloud_threads"; // 网盘直链
    private static final String KEY_MAX_TASKS = "max_tasks";

    /**
     * 通用链路默认 8 段。
     *
     * <p>OpenList / 普通直链不像网盘那样按连接限速，但也没有理由只开 4 ——
     * 实测 8 段比 4 段快，再多收益就平了。上限放到 64，让愿意调的人有空间。
     */
    public static final int DEFAULT_THREADS = 8;
    public static final int MIN_THREADS = 1;
    public static final int MAX_THREADS = 64;

    /**
     * 网盘直链默认 128 段。
     *
     * <p>夸克/UC 的 CDN 对**单个连接**限速到 5MB/s 左右，堆并发是唯一
     * 有效的办法 —— 文析助手对夸克直链默认直接给 512 连接，实测能到
     * 20MB/s 以上。用户实测 512 并发在真机上也不崩，所以分片数不设上限，
     * 给个 128 当默认，想更快自己往上调。
     */
    public static final int DEFAULT_CLOUD_THREADS = 128;
    public static final int MIN_CLOUD_THREADS = 1;
    /**
     * 网盘分片数没有上限。
     *
     * <p>之前写死 128，但用户点「自定义」输入 256 却被悄悄改成 128，
     * 那就是「自定义」了个寂寞。上限该由设备自己决定 —— 线程开太多
     * 会 OOM、会耗尽文件句柄，用户自然会把数字调回来。
     */
    public static final int NO_CLOUD_THREADS_LIMIT = 0;

    /** 通用链路的预设档位（设置界面用） */
    public static final int[] PRESETS = {8, 16, 32, 64};

    /** 网盘链路的预设档位 */
    public static final int[] CLOUD_PRESETS = {128, 256, 512, 768, 1024};

    /** 同时下载的文件数 */
    public static final int DEFAULT_MAX_TASKS = 4;
    public static final int MIN_MAX_TASKS = 1;
    public static final int MAX_MAX_TASKS = 12;

    /** 同时下载数量的预设档位 */
    public static final int[] TASK_PRESETS = {1, 2, 4, 6, 8, 12};

    private DownloadConfig() {
    }

    // ---------------------------------------------------------------- 通用链路

    public static int getThreads(Context ctx) {
        return clampThreads(prefs(ctx).getInt(KEY_THREADS, DEFAULT_THREADS));
    }

    public static void setThreads(Context ctx, int threads) {
        prefs(ctx).edit().putInt(KEY_THREADS, clampThreads(threads)).apply();
    }

    public static int clampThreads(int v) {
        return v < MIN_THREADS ? MIN_THREADS : (v > MAX_THREADS ? MAX_THREADS : v);
    }

    /** @deprecated 用 {@link #clampThreads}；保留旧名以免大面积改调用方 */
    @Deprecated
    public static int clamp(int v) {
        return clampThreads(v);
    }

    // ---------------------------------------------------------------- 网盘直链

    public static int getCloudThreads(Context ctx) {
        return clampCloudThreads(prefs(ctx).getInt(KEY_CLOUD_THREADS, DEFAULT_CLOUD_THREADS));
    }

    public static void setCloudThreads(Context ctx, int threads) {
        prefs(ctx).edit().putInt(KEY_CLOUD_THREADS, clampCloudThreads(threads)).apply();
    }

    /**
     * 只保留下限。
     *
     * <p>下限 1 是必须的：0 或负数会让分段逻辑算出 0 段，直接卡死。
     * 上限不设 —— 用户输多少就是多少。
     */
    public static int clampCloudThreads(int v) {
        return v < MIN_CLOUD_THREADS ? MIN_CLOUD_THREADS : v;
    }

    // ---------------------------------------------------------------- 并发任务数

    public static int getMaxTasks(Context ctx) {
        return clampMaxTasks(prefs(ctx).getInt(KEY_MAX_TASKS, DEFAULT_MAX_TASKS));
    }

    public static void setMaxTasks(Context ctx, int n) {
        prefs(ctx).edit().putInt(KEY_MAX_TASKS, clampMaxTasks(n)).apply();
    }

    public static int clampMaxTasks(int v) {
        if (v < MIN_MAX_TASKS) {
            return MIN_MAX_TASKS;
        }
        return v > MAX_MAX_TASKS ? MAX_MAX_TASKS : v;
    }

    /** 界面上显示成 "32" */
    public static String label(int threads) {
        return String.valueOf(threads);
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
