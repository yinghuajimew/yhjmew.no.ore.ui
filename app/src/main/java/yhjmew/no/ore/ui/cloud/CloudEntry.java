package yhjmew.no.ore.ui.cloud;

/**
 * 分享里的一个条目：文件或目录。
 */
public final class CloudEntry {

    /** 网盘那边的文件 ID */
    public final String id;
    public final String name;
    public final boolean directory;
    /** 字节数；目录或未知时为 -1 */
    public final long size;
    /** 修改时间，原样保留（各家格式不一，只用于显示） */
    public final String updatedAt;

    public CloudEntry(String id, String name, boolean directory, long size, String updatedAt) {
        this.id = id;
        this.name = name;
        this.directory = directory;
        this.size = size;
        this.updatedAt = updatedAt;
    }

    /** 界面上显示的体积，目录显示为空 */
    public String displaySize() {
        if (directory || size <= 0) {
            return "";
        }
        return humanSize(size);
    }

    public static String humanSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        double kb = bytes / 1024.0;
        if (kb < 1024) {
            return String.format(java.util.Locale.US, "%.0f KB", kb);
        }
        double mb = kb / 1024.0;
        if (mb < 1024) {
            return String.format(java.util.Locale.US, "%.1f MB", mb);
        }
        return String.format(java.util.Locale.US, "%.2f GB", mb / 1024.0);
    }
}
