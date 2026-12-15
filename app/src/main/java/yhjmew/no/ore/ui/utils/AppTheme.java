package yhjmew.no.ore.ui.utils;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.appcompat.app.AppCompatDelegate;

/**
 * 深浅色模式。
 *
 * <p>Manifest 里用的本来就是 {@code Theme.AppCompat.DayNight}，也就是说
 * 主题本身是跟随系统的。但设置里一直没有开关，而且夜间开屏会先白一下
 * —— 系统在解析出 DayNight 之前会先画一帧默认背景。
 *
 * <p>三个档位：
 * <ul>
 *   <li>跟随系统 —— 交给 AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM</li>
 *   <li>浅色 —— MODE_NIGHT_NO</li>
 *   <li>深色 —— MODE_NIGHT_YES</li>
 * </ul>
 * 选择结果存在 SharedPreferences 里，App 启动时最先应用（见 {@link #apply}）。
 */
@SuppressWarnings("WeakerAccess")
public final class AppTheme {
    private static final String PREFS = "AppTheme";
    private static final String KEY_MODE = "mode";

    /** 跟随系统 */
    public static final int MODE_SYSTEM = 0;
    /** 浅色 */
    public static final int MODE_LIGHT = 1;
    /** 深色 */
    public static final int MODE_DARK = 2;

    private AppTheme() {
    }

    public static int getMode(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getInt(KEY_MODE, MODE_SYSTEM);
    }

    public static void setMode(Context context, int mode) {
        SharedPreferences.Editor e =
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit();
        e.putInt(KEY_MODE, mode);
        e.apply();
    }

    /**
     * 把选择应用到 AppCompatDelegate。
     *
     * <p>必须在任何 Activity 创建之前调（放在 Application.onCreate 或
     * Activity 的 super.onCreate 之前），否则会先按旧模式画一帧再切，
     * 也就是那下刺眼的白闪。
     */
    public static void apply(Context context) {
        int mode;
        switch (getMode(context)) {
            case MODE_LIGHT:
                mode = AppCompatDelegate.MODE_NIGHT_NO;
                break;
            case MODE_DARK:
                mode = AppCompatDelegate.MODE_NIGHT_YES;
                break;
            case MODE_SYSTEM:
            default:
                mode = AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM;
                break;
        }
        try {
            AppCompatDelegate.setDefaultNightMode(mode);
        } catch (Throwable ignore) {
            // 极少数 ROM 上会抛，别因此起不来
        }
    }

    /** 当前是否深色（决定要不要给日志框配深色文字等） */
    public static boolean isDark(Context context) {
        int mode = getMode(context);
        if (mode == MODE_DARK) {
            return true;
        }
        if (mode == MODE_LIGHT) {
            return false;
        }
        int night = context.getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
        return night == android.content.res.Configuration.UI_MODE_NIGHT_YES;
    }

    /** 档位的显示名资源 id */
    public static int modeLabelRes(int mode) {
        switch (mode) {
            case MODE_LIGHT:
                return yhjmew.no.ore.ui.R.string.btn_theme_light;
            case MODE_DARK:
                return yhjmew.no.ore.ui.R.string.btn_theme_dark;
            case MODE_SYSTEM:
            default:
                return yhjmew.no.ore.ui.R.string.btn_theme_follow_system;
        }
    }
}
