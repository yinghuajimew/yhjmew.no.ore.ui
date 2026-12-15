package yhjmew.no.ore.ui.cloud;

import android.content.Context;
import android.os.Environment;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import yhjmew.no.ore.ui.download.DownloadConfig;
import yhjmew.no.ore.ui.download.SegmentIo;

/**
 * 把网盘直链下载到本地。
 *
 * <p>复用 {@link SegmentIo} 的分片引擎（和游戏包下载、App 更新同一套），
 * 分片数取 {@link DownloadConfig#getCloudThreads} —— 网盘 CDN 单连接限速
 * 很凶，默认 32 段，跟通用链路的 4 段分开配。
 *
 * <p>两条和普通下载不同的规则：
 * <ul>
 *   <li>直链会过期。下载过程中收到 403 时，重新向网盘要一次直链再续传，
 *       而不是让用户从头开始。</li>
 *   <li>直链通常需要 Referer / UA，这些由 {@link DownloadTarget} 带过来，
 *       不能自己猜。</li>
 * </ul>
 */
public final class CloudDownloader {

    public interface Callback {
        void onProgress(long downloaded, long total);
        void onDone(File file);
        void onError(String message);
        void onLog(String message);
        /** 用户主动取消。不是错误，调用方不要弹报错框。 */
        void onCancelled();
    }

    /**
     * 正在进行的网盘下载，按文件名索引。
     *
     * <p>下载列表（DownloadManagerDialog）靠这张表把网盘任务也列出来，
     * 用户点「后台」之后还能回去继续下。
     *
     * <p>为何不复用 GameDownloader 那张表：那边的 Task 语义是「游戏版本
     * 整包」（versionAll / segments / expectedTotal），网盘这边是「分享里
     * 的单个文件」。硬塞会让两边都难维护。
     */
    private static final java.util.Map<String, CloudDownloader> ACTIVE =
            java.util.Collections.synchronizedMap(
                    new java.util.LinkedHashMap<String, CloudDownloader>());

    /** 供下载列表读取的进行中任务快照 */
    public static java.util.Map<String, CloudDownloader> active() {
        synchronized (ACTIVE) {
            return new java.util.LinkedHashMap<String, CloudDownloader>(ACTIVE);
        }
    }

    public static CloudDownloader find(String name) {
        return ACTIVE.get(name);
    }

    /** 把任务从活动表里摘掉（删除时用，让列表立刻不再显示它） */
    public static void removeFromActive(String name) {
        if (name != null) {
            ACTIVE.remove(name);
        }
    }

    private String taskName;
    private volatile long lastDownloaded;
    private volatile long lastTotal;
    private volatile boolean finished;

    public String taskName() {
        return taskName;
    }

    public long lastDownloaded() {
        return lastDownloaded;
    }

    public long lastTotal() {
        return lastTotal;
    }

    public boolean isFinished() {
        return finished;
    }

    /** 在飞的连接，pause() 要能掐断它们 */
    private final List<java.net.HttpURLConnection> conns =
            java.util.Collections.synchronizedList(
                    new ArrayList<java.net.HttpURLConnection>());

    private final Context context;
    private final Callback callback;

    /** 暂停标志。暂停时不发新请求，已开的段跑完就停在那儿，可继续。 */
    private volatile boolean paused;
    /** 取消标志，和内部 stop 一起判断 */
    private volatile boolean cancelled;
    /** 重新解析直链的回调；直链过期时用它换新链接 */
    private final Relink relink;

    public interface Relink {
        DownloadTarget get() throws CloudException;
    }

    private void onCancelled() {
        if (callback != null) {
            callback.onCancelled();
        }
    }

    /**
     * 暂停下载。
     *
     * <p>光设一个标志没用 —— 线程此时已经进了 SegmentIo.fetch 的读循环，
     * 而那个循环只认 cancel，不认 pause。要等整段（可能 10MB）下完才会停，
     * 实际表现就是「点了暂停还在下」。
     *
     * <p>所以这里直接把在飞的连接 abort 掉，读循环立刻抛异常退出；
     * 段线程看到 paused 就原地等着，恢复后从断点续传。
     */
    public void pause() {
        paused = true;
        abortAll(conns);
    }

    /** 继续下载：从段文件断点续传 */
    public void resume() {
        paused = false;
    }

    public boolean isPaused() {
        return paused;
    }

    /** 取消：停止所有段，保留已下载的 .part 文件（下次可续传） */
    public void cancel() {
        cancelled = true;
    }

    public boolean isCancelled() {
        return cancelled;
    }

    public CloudDownloader(Context context, Callback callback, Relink relink) {
        this.context = context.getApplicationContext();
        this.callback = callback;
        this.relink = relink;
    }

    /**
     * 下载一个文件。
     *
     * @param entry   选中的文件（用于文件名和预期大小）
     * @param target  当前直链
     * @param threads 分片数；&lt;=0 时取设置里的值
     */
    public void download(final CloudEntry entry, final DownloadTarget target, int threads)
            throws Exception {
        final int segsWanted = threads > 0 ? DownloadConfig.clampCloudThreads(threads)
                : DownloadConfig.getCloudThreads(context);

        // 和游戏包下载用同一个目录（公共 Download/Minecraft_oreUI/，
        // 没权限才回退到应用私有目录）。
        //
        // 之前这里是自己拼的 getExternalFilesDir(...)/cloud —— 那在
        // Android/data/<包名>/files/ 下面，Android 11+ 的文件管理器
        // 默认根本进不去。用户下完找不到文件，等于白下。
        File dir = yhjmew.no.ore.ui.download.GameDownloader.dir(context);
        if (!dir.exists() && !dir.mkdirs()) {
            throw new Exception("无法创建下载目录");
        }
        final File out = new File(dir, safeName(entry.name));
        // 注册进活动表，下载列表才能看到它
        this.taskName = out.getName();
        ACTIVE.put(taskName, this);

        final AtomicBoolean stop = new AtomicBoolean(false);
        final AtomicReference<Exception> err = new AtomicReference<Exception>();
        final AtomicReference<Long> discovered = new AtomicReference<Long>();


        SegmentIo.ConnHook hook = new SegmentIo.ConnHook() {
            @Override
            public void onOpen(java.net.HttpURLConnection conn) {
                conns.add(conn);
            }

            @Override
            public void onClose(java.net.HttpURLConnection conn) {
                try {
                    conns.remove(conn);
                } catch (Exception ignore) {
                }
            }
        };
        final SegmentIo.CancelCheck cancel = new SegmentIo.CancelCheck() {
            @Override
            public boolean cancelled() {
                // 暂停也算「该收手」—— 读循环看到它就退出当前这一段，
                // 段线程会回到暂停等待里，恢复后从 part 文件的长度续传。
                return stop.get() || paused || cancelled;
            }
        };

        // 探测总长：网盘直链基本都支持 Range，但 Content-Length 有时不准
        // 带上 Referer / Cookie —— 网盘 CDN 会校验来源页，
        // 只发 User-Agent 会被拒（夸克实测 412）
        final java.util.Map<String, String> dlHeaders = target.headers();
        SegmentIo.Probe probe = SegmentIo.probe(target.url, ua(target), dlHeaders, hook, cancel);
        long total = probe.total > 0 ? probe.total : entry.size;

        // 每段的最小字节数。分得太细没有收益（每个请求都要重新握手、
        // 走一遍 TCP 慢启动），分得太粗又浪费并发。
        //
        // 夸克/UC 取 64KB：它们的 CDN 对单个连接限速很凶（实测 5MB/s 左右），
        // 唯一的办法是堆并发数，所以宁可切细一点换取更多并行连接
        // （文析助手对夸克直链默认就是 512 连接）。其它家给 256KB。
        long minSpan = (target.isQuarkFamily() || target.isPan123())
                ? 64L * 1024
                : 256L * 1024;

        int segs = (probe.ranges && total > 0)
                ? Math.min(segsWanted, (int) Math.max(1, total / minSpan))
                : 1;
        if (segs < 1) {
            segs = 1;
        }
        if (callback != null) {
            callback.onLog("下载 " + entry.name + "，" + segs + " 段");
        }

        final AtomicLong[] done = new AtomicLong[segs];
        final File[] parts = new File[segs];
        final long[] starts = new long[segs];
        final long[] lens = new long[segs];
        for (int i = 0; i < segs; i++) {
            starts[i] = SegmentIo.spanStart(total, segs, i);
            lens[i] = SegmentIo.spanLength(total, segs, i);
            parts[i] = new File(dir, out.getName() + ".part" + i);
            done[i] = new AtomicLong(parts[i].isFile() ? parts[i].length() : 0);
        }

        final int segsFinal = segs;
        final long totalFinal = total;
        final CountDownLatch latch = new CountDownLatch(segs);

        for (int i = 0; i < segs; i++) {
            final int idx = i;
            new Thread(null, new Runnable() {
                @Override
                public void run() {
                    // 降到后台优先级。
                    //
                    // 分片数可以开到上千，每个分片一条线程。它们全是
                    // 纯 IO + 少量 CPU，默认优先级会和 UI 线程抢时间片 ——
                    // 界面就出现「点了没反应，五六秒后才动」。
                    // THREAD_PRIORITY_BACKGROUND 让调度器优先照顾 UI 线程。
                    android.os.Process.setThreadPriority(
                            android.os.Process.THREAD_PRIORITY_BACKGROUND);
                    try {
                        int tries = 0;
                        while (!stop.get() && !cancelled) {
                            // 暂停：原地等，不占网络。段文件已经写下去了，
                            // 恢复时从断点继续（fetch 内部 reads have=part.length()）。
                            while (paused && !cancelled && !stop.get()) {
                                try {
                                    Thread.sleep(200);
                                } catch (InterruptedException ie) {
                                    return;
                                }
                            }
                            if (cancelled) {
                                return;
                            }
                            try {
                                SegmentIo.fetch(target.url, ua(target), dlHeaders,
                                        parts[idx], starts[idx],
                                        lens[idx], done[idx], segsFinal > 1, cancel, hook,
                                        totalFinal > 0);
                                // fetch 正常返回也未必是下完了：暂停时它会
                                // 提前退出（段长未知那条分支直接 return）。
                                // 这种情况回到循环顶部，等恢复后接着下。
                                if (paused && !cancelled && !stop.get()) {
                                    continue;
                                }
                                return;
                            } catch (SegmentIo.RangeUnsupported ru) {
                                err.compareAndSet(null, ru);
                                stop.set(true);
                                return;
                            } catch (SegmentIo.SizeDiscovered sd) {
                                discovered.compareAndSet(null, Long.valueOf(sd.total));
                                stop.set(true);
                                return;
                            } catch (Exception e) {
                                if (stop.get()) {
                                    return;
                                }
                                // 暂停导致的连接中断不是失败：不计重试，
                                // 回到循环顶部继续等，恢复后从断点接着下。
                                if (paused || cancelled) {
                                    continue;
                                }
                                tries++;
                                if (tries > 3) {
                                    err.compareAndSet(null, e);
                                    stop.set(true);
                                    return;
                                }
                                try {
                                    Thread.sleep(1000L << Math.min(tries - 1, 3));
                                } catch (InterruptedException ie) {
                                    return;
                                }
                            }
                        }
                    } finally {
                        latch.countDown();
                    }
                }
            }, "cloud-seg-" + i, 256 * 1024).start();
        }

        long lastTick = 0;
        while (true) {
            if (cancelled) {
                stop.set(true);
                abortAll(conns);
                break;
            }
            if (discovered.get() != null || err.get() != null) {
                stop.set(true);
                abortAll(conns);
                break;
            }
            long sum = 0;
            for (int i = 0; i < segsFinal; i++) {
                sum += done[i].get();
            }
            long now = System.currentTimeMillis();
            if (now - lastTick > 500) {
                lastDownloaded = sum;
                lastTotal = totalFinal;
                if (callback != null) {
                    callback.onProgress(sum, totalFinal);
                }
                lastTick = now;
            }
            if (latch.getCount() == 0) {
                break;
            }
            if (latch.await(120, TimeUnit.MILLISECONDS)) {
                break;
            }
        }
        latch.await(3, TimeUnit.SECONDS);

        // 用户取消：删掉半成品，静默退出。
        // 以前会继续往下走 merge，而 merge 看到 cancel 标志就返回 false，
        // 于是弹一个「合并失败」—— 明明是用户主动取消，不是错误。
        if (cancelled) {
            cleanup(parts);
            finished = true;
            ACTIVE.remove(taskName);
            onCancelled();
            return;
        }

        Exception failure = err.get();
        if (failure != null) {
            cleanup(parts);
            // 403 / 401 多半是直链过期。让上层重新解析一次。
            String msg = String.valueOf(failure.getMessage());
            if (msg.contains("403") || msg.contains("401") || msg.contains("HTTP 4")) {
                throw new CloudException(CloudException.Reason.CREDENTIAL_EXPIRED,
                        "下载地址已过期", msg);
            }
            throw failure;
        }

        // 拼接
        if (segsFinal > 1) {
            boolean ok = SegmentIo.merge(out, parts, totalFinal, cancel, null);
            if (!ok) {
                cleanup(parts);
                throw new Exception("合并失败");
            }
            cleanup(parts);
        } else {
            File p0 = parts[0];
            if (p0 == null || !p0.isFile()) {
                throw new Exception("没有下载到数据");
            }
            if (out.exists()) {
                out.delete();
            }
            if (!p0.renameTo(out)) {
                SegmentIo.copy(p0, out);
                p0.delete();
            }
        }

        finished = true;
        ACTIVE.remove(taskName);
        if (callback != null) {
            callback.onDone(out);
        }
    }

    private String ua(DownloadTarget t) {
        String ua = t.headers().get("User-Agent");
        return ua == null || ua.isEmpty() ? "Mozilla/5.0" : ua;
    }

    private static void cleanup(File[] parts) {
        for (File p : parts) {
            if (p != null && p.isFile()) {
                p.delete();
            }
        }
    }

    private static void abortAll(List<java.net.HttpURLConnection> conns) {
        List<java.net.HttpURLConnection> copy;
        synchronized (conns) {
            copy = new ArrayList<java.net.HttpURLConnection>(conns);
        }
        for (java.net.HttpURLConnection c : copy) {
            try {
                c.disconnect();
            } catch (Exception ignore) {
            }
        }
    }

    /** 文件名里去掉路径分隔符等危险字符 */
    static String safeName(String name) {
        if (name == null || name.trim().isEmpty()) {
            return "download.bin";
        }
        return name.replaceAll("[\\\\/:*?\"<>|]", "_");
    }
}
