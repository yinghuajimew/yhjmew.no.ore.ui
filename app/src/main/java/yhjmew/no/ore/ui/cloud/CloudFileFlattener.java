package yhjmew.no.ore.ui.cloud;

/**
 * 把分享目录展开成一列「可下载的文件」。
 *
 * <p>为什么要平铺：上游的分享有时是一个文件夹，点进去才看到 apk；
 * 有时根目录就直接摆着文件。让用户在两种形态之间来回点太麻烦，
 * 而他真正想做的事只有一件 —— 拿到那个能用的包。所以这里递归展开，
 * 把能处理的文件按优先级排成一列。
 *
 * <p>展开的几条约束：
 * <ul>
 *   <li>{@code .apks} 直接跳过（官方分包格式，改不了）。</li>
 *   <li>名字带「原版」的排后面（大概是官方包，特征码对不上）。</li>
 *   <li>递归深度设上限：网盘的分享目录可能被人做成很深的嵌套，
 *       无上限递归会耗尽栈或者发出几百个请求。</li>
 * </ul>
 */
final class CloudFileFlattener {

    /** 递归深度上限。分享目录通常 1-2 层，给到 4 已经很宽了 */
    private static final int MAX_DEPTH = 4;
    /** 一次展开最多扫描多少个条目，防止被超大的分享拖死 */
    private static final int MAX_ENTRIES = 500;

    interface Fetcher {
        java.util.List<CloudEntry> list(String parentId) throws CloudException;
    }

    private final Fetcher fetcher;
    private int scanned;

    CloudFileFlattener(Fetcher fetcher) {
        this.fetcher = fetcher;
    }

    /**
     * 展开成可下载文件列表，已按优先级排序。
     *
     * @param rootId 根目录 ID
     */
    java.util.List<CloudEntry> flatten(String rootId) throws CloudException {
        java.util.List<CloudEntry> files = new java.util.ArrayList<CloudEntry>();
        walk(rootId, 0, files, new java.util.HashSet<String>());
        sortByPreference(files);
        return files;
    }

    private void walk(String parentId, int depth,
                      java.util.List<CloudEntry> out,
                      java.util.Set<String> visited) throws CloudException {
        if (depth > MAX_DEPTH || scanned >= MAX_ENTRIES) {
            return;
        }
        if (!visited.add(parentId)) {
            // 分享里偶有目录互相指向，防环
            return;
        }
        java.util.List<CloudEntry> entries = fetcher.list(parentId);
        if (entries == null) {
            return;
        }
        for (CloudEntry e : entries) {
            if (scanned >= MAX_ENTRIES) {
                return;
            }
            scanned++;
            if (e.directory) {
                walk(e.id, depth + 1, out, visited);
                continue;
            }
            if (CloudFileFilter.isSplitBundle(e)) {
                // 官方分包，直接跳过 —— 不放进候选，避免被误选
                continue;
            }
            if (CloudFileFilter.isPlainApk(e)) {
                out.add(e);
            }
        }
    }

    /**
     * 排序：普通 apk 在前，带「原版」的在后；同组按名字排。
     *
     * <p>不按大小排：不同修改版的体积没有可比性，按名字反而稳定。
     */
    static void sortByPreference(java.util.List<CloudEntry> files) {
        java.util.Collections.sort(files, new java.util.Comparator<CloudEntry>() {
            @Override
            public int compare(CloudEntry a, CloudEntry b) {
                boolean sa = CloudFileFilter.looksStock(a);
                boolean sb = CloudFileFilter.looksStock(b);
                if (sa != sb) {
                    return sa ? 1 : -1;
                }
                String na = a.name == null ? "" : a.name;
                String nb = b.name == null ? "" : b.name;
                return na.compareTo(nb);
            }
        });
    }
}
