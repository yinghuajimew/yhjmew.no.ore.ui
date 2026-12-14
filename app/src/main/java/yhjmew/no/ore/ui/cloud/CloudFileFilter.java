package yhjmew.no.ore.ui.cloud;

/**
 * 分享里哪些文件是「我们能用」的。
 *
 * <p>上游的分享目录里通常混着好几种包，实测命名形如：
 * <pre>
 *   Minecraft PE 1.26.70.3 v8a.apk                    734.63 MB
 *   Minecraft PE 1.26.70.3 v8a路径修改去音乐包.apk      415.66 MB
 *   Minecraft PE 1.26.70.3 v8a去音乐包.apk             415.66 MB
 *   Minecraft PE 1.26.70.3 v8a原版.apks                675.78 MB
 * </pre>
 *
 * <p><b>.apks 必须排除</b>：那是 Google Play 的官方分包格式（base.apk + 各种
 * split），不是一个可改写的单体 APK。我们的处理流程（改 Manifest、改 arsc、
 * 注入 dex）对它全部不适用，而且它本来就是官方原版，没有去 oreUI 的余地。
 * 更麻烦的是如果把 .apks 当普通压缩包解开再拼回去，产出的东西装不上——
 * 用户拿到手只会看到「解析包时出现问题」，完全不知道是我们选错了文件。
 *
 * <p>另一类要留意的是名字里带「原版」的 .apk。那种通常就是官方包，
 * 里面的 oreUI 资源和我们的特征码对不上，处理会失败。它们排在候选最后，
 * 只有在没有别的选择时才用。
 */
final class CloudFileFilter {

    private CloudFileFilter() {
    }

    /** 官方分包格式，完全不处理 */
    static boolean isSplitBundle(CloudEntry e) {
        return e != null && e.name != null
                && e.name.toLowerCase(java.util.Locale.US).endsWith(".apks");
    }

    /** 可改写的单体 APK */
    static boolean isPlainApk(CloudEntry e) {
        return e != null && !e.directory && e.name != null
                && e.name.toLowerCase(java.util.Locale.US).endsWith(".apk");
    }

    /**
     * 名字里带「原版」——大概率为未修改的官方包。
     *
     * <p>只用来排序，不用来排除：万一上游只提供了这一个，也只能试。
     */
    static boolean looksStock(CloudEntry e) {
        if (e == null || e.name == null) {
            return false;
        }
        String n = e.name;
        return n.contains("原版") || n.contains("官方") || n.contains("原包");
    }

    /**
     * 给用户看的排除原因；能处理时返回 null。
     *
     * <p>分开给出原因是为了让提示有用 —— 「不支持这种文件」和
     * 「这是官方分包，改不了」对用户的意义完全不同。
     */
    static String exclusionReason(CloudEntry e) {
        if (e == null) {
            return "文件不存在";
        }
        if (e.directory) {
            return "这是文件夹";
        }
        if (isSplitBundle(e)) {
            return "官方分包格式（.apks），无法去 oreUI";
        }
        if (!isPlainApk(e)) {
            return "不是 APK 文件";
        }
        return null;
    }
}
