package yhjmew.no.ore.ui.cloud;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.security.crypto.EncryptedSharedPreferences;
import androidx.security.crypto.MasterKey;

/**
 * 网盘登录凭证的本地存储。
 *
 * <p>只存 cookie，不存账号密码。用 {@link EncryptedSharedPreferences}，
 * 底层是 Android Keystore 管理的密钥，落盘内容是密文。
 *
 * <p>几条约束，都有实际理由：
 * <ul>
 *   <li>密钥在 Keystore 里，无法导出 —— 设备被 root 也只能拿到密文。</li>
 *   <li>不清空用户数据就删不掉凭证 —— 卸载时系统自动清。</li>
 *   <li>任何日志都不打印 cookie，包括异常信息（见 {@link #describe}）。</li>
 *   <li>提供 {@link #clearAll()}，设置页要有对应入口。</li>
 * </ul>
 *
 * <p>加密初始化可能失败（少数 ROM 的 Keystore 有问题）。这时不能崩，
 * 也不能静默降级成明文存 —— 应当禁用登录功能，只用游客解析。
 */
public final class CredentialStore {

    private static final String FILE_NAME = "cloud_credentials";
    private static final String KEY_PREFIX = "cookie_";

    private final SharedPreferences prefs;
    /** 加密是否可用；false 表示这台设备上不能用登录功能 */
    public final boolean available;
    private final String initError;

    public CredentialStore(Context context) {
        SharedPreferences p = null;
        String err = null;
        try {
            MasterKey key = new MasterKey.Builder(context.getApplicationContext())
                    .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                    .build();
            p = EncryptedSharedPreferences.create(
                    context.getApplicationContext(),
                    FILE_NAME,
                    key,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM);
        } catch (Exception e) {
            // Keystore 不可用。绝不退回明文存储 —— 那比不能用更糟。
            err = e.getClass().getSimpleName() + ": " + e.getMessage();
        }
        this.prefs = p;
        this.available = p != null;
        this.initError = err;
    }

    /** 加密存储为什么不可用；可用时为 null */
    public String unavailableReason() {
        return initError;
    }

    public String get(CloudLink.Platform platform) {
        if (prefs == null) {
            return null;
        }
        try {
            String v = prefs.getString(KEY_PREFIX + platform.name(), null);
            return v == null || v.isEmpty() ? null : v;
        } catch (Exception e) {
            // 解密失败（密钥被系统轮换过）：当成没登录，并清掉脏数据
            prefs.edit().remove(KEY_PREFIX + platform.name()).apply();
            return null;
        }
    }

    public void save(CloudLink.Platform platform, String cookie) {
        if (prefs == null || cookie == null || cookie.trim().isEmpty()) {
            return;
        }
        prefs.edit().putString(KEY_PREFIX + platform.name(), cookie.trim()).apply();
    }

    public void clear(CloudLink.Platform platform) {
        if (prefs == null) {
            return;
        }
        prefs.edit()
                .remove(KEY_PREFIX + platform.name())
                .remove(TOKEN_PREFIX + platform.name())
                .apply();
    }

    // ---------------------------------------------------------------- localStorage token

    private static final String TOKEN_PREFIX = "token_";

    /**
     * 取 localStorage 里的登录凭据（123 的 authorToken、光鸭的 credentials）。
     *
     * <p>这两家的登录态不在 cookie 里，用 Bearer token。单独一个命名空间
     * 存，避免和 cookie 混在一起。
     */
    /**
     * 光鸭的设备标识。
     *
     * <p>必须跨运行保持一致：账号接口会拿它和 token 里的设备绑定校验，
     * 每次随机生成就永远对不上（实测表现为带 Authorization 仍回 207）。
     * 第一次用的时候生成一个，之后一直用同一个。
     */
    public String getDeviceId() {
        if (prefs == null) {
            return null;
        }
        String id = prefs.getString("device_id", null);
        if (id == null || id.isEmpty()) {
            id = java.util.UUID.randomUUID().toString().replace("-", "");
            prefs.edit().putString("device_id", id).apply();
        }
        return id;
    }

    public String getToken(CloudLink.Platform platform) {
        if (prefs == null) {
            return null;
        }
        try {
            String v = prefs.getString(TOKEN_PREFIX + platform.name(), null);
            return v == null || v.isEmpty() ? null : v;
        } catch (Exception e) {
            prefs.edit().remove(TOKEN_PREFIX + platform.name()).apply();
            return null;
        }
    }

    public void saveToken(CloudLink.Platform platform, String token) {
        if (prefs == null || token == null || token.trim().isEmpty()) {
            return;
        }
        prefs.edit().putString(TOKEN_PREFIX + platform.name(), token.trim()).apply();
    }

    /**
     * 这家是否已登录。
     *
     * <p>不能只看 cookie：123 和光鸭登录后 cookie 可能是空的，
     * 真正的凭据在 token 里。也不知道 token 是什么就当成没登。
     */
    public boolean hasCredential(CloudLink.Platform platform) {
        return get(platform) != null || getToken(platform) != null;
    }

    /** 设置页「清除全部登录信息」 */
    public void clearAll() {
        if (prefs == null) {
            return;
        }
        prefs.edit().clear().apply();
    }

    public boolean has(CloudLink.Platform platform) {
        return get(platform) != null;
    }

    /**
     * 给日志用的描述，绝不包含 cookie 本身。
     *
     * <p>只报长度和头几个字符，够判断「是不是空」「有没有更新过」，
     * 又不至于泄露。
     */
    public static String describe(String cookie) {
        if (cookie == null || cookie.isEmpty()) {
            return "<empty>";
        }
        String head = cookie.length() <= 6 ? "" : cookie.substring(0, 6);
        return "<" + cookie.length() + " chars, " + head + "…>";
    }
}
