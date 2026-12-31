package yhjmew.no.ore.ui.utils;

import android.content.Context;

import java.util.Locale;

/**
 * 判断当前是不是中文界面。
 *
 * <p>语言的切换本身由 {@link LanguageUtils} 负责（走 AppCompatDelegate +
 * LocaleListCompat，系统会自己处理资源重载）。这里只保留一个查询：
 * 界面是不是中文。
 *
 * <p>为什么要单独有个查询：网盘相关功能（账号登录、网盘分片数设置、
 * 下载来源里的夸克 / UC）只在中文下显示 —— 那些都是国内服务，英文
 * 界面的用户用不上。
 */
public final class AppLocale {

    private AppLocale() {
    }

    /**
     * 当前是不是中文环境（简体 / 台繁 / 港繁都算）。
     */
    public static boolean isChinese(Context context) {
        if (context == null) {
            return true;
        }
        // 直接看 Locale.getDefault()。AppCompatDelegate 切换语言时会同步
        // 改掉它，所以和实际生效的界面语言一致。
        Locale l = Locale.getDefault();
        return l != null && "zh".equals(l.getLanguage());
    }
}
