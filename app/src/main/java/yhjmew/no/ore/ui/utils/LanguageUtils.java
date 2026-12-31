package yhjmew.no.ore.ui.utils;


import android.content.Context;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.os.LocaleListCompat;

import java.util.Locale;

import yhjmew.no.ore.ui.R;


@SuppressWarnings("CommentedOutCode")
public class LanguageUtils {
    public static final String LANG_SYSTEM = "";
    public static final String LANG_ZH_CN = "zh-CN";
    public static final String LANG_ZH_TW = "zh-TW";
    public static final String LANG_ZH_HK = "zh-HK";
    public static final String LANG_EN = "en";
    public static final String[] TAGS = {LANG_SYSTEM, LANG_EN, LANG_ZH_CN, LANG_ZH_TW, LANG_ZH_HK};

    private LanguageUtils() {
    }

    public static void switchLanguage(String languageTag) {
        if (LANG_SYSTEM.equals(languageTag)) {
            AppCompatDelegate.setApplicationLocales(LocaleListCompat.getEmptyLocaleList());
        } else {
            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(languageTag));
        }
    }

    /**
     * 原AppLocale.isChinese
     */
    public static boolean isChinese() {
        LocaleListCompat locales = AppCompatDelegate.getApplicationLocales();
        Locale locale = locales.isEmpty() ? Locale.getDefault() : locales.get(0);
        return locale != null && "zh".equalsIgnoreCase(locale.getLanguage());
    }


    public static String getCurrentLanguageTag() {
        LocaleListCompat locales = AppCompatDelegate.getApplicationLocales();
        if (locales.isEmpty()) return LANG_SYSTEM;
        Locale locale = locales.get(0);
        return locale == null ? LANG_SYSTEM : toLanguageTag(locale);
    }

    private static String toLanguageTag(@NonNull Locale locale) {
        String language = locale.getLanguage();
        String country = locale.getCountry();
        if ("zh".equalsIgnoreCase(language)) {
            if ("TW".equalsIgnoreCase(country)) return LANG_ZH_TW;
            if ("HK".equalsIgnoreCase(country) || "MO".equalsIgnoreCase(country)) return LANG_ZH_HK;
            if (country.isEmpty()) return LANG_ZH_CN;
        }
        return locale.toLanguageTag();

    }

    public static int getDisplayName(String tag) {
        switch (tag) {
            case LANG_ZH_CN:
                return R.string.btn_language_zh_cn;
            case LANG_ZH_TW:
                return R.string.btn_language_zh_tw;
            case LANG_ZH_HK:
                return R.string.btn_language_zh_hk;
            case LANG_EN:
                return R.string.btn_language_en;
            case LANG_SYSTEM:
            default:
                return R.string.btn_language_follow_system;
        }
    }

    /*
    public static String getDisplayName(String tag) {
        Locale target = LocaleListCompat.forLanguageTags(tag).get(0);
        if (target != null) {
            String displayName = target.getDisplayName();
            if (!displayName.trim().isEmpty()) return displayName;
        }
        return tag;
    }*/

    public static void showLanguageDialog(@NonNull Context context) {
        String[] names = new String[TAGS.length];
        final int[] checkedIndex = new int[]{0};
        String current = getCurrentLanguageTag();
        names[0] = context.getString(R.string.btn_language_follow_system);

        for (int i = 1; i < TAGS.length; i++) {
            names[i] = context.getString(getDisplayName(TAGS[i]));
            if (TAGS[i].equalsIgnoreCase(current)) checkedIndex[0] = i;
        }

        new AlertDialog.Builder(context).setTitle(context.getString(R.string.title_language))
                .setSingleChoiceItems(names, checkedIndex[0], (d, w) -> checkedIndex[0] = w)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    String target = TAGS[checkedIndex[0]];
                    if (!target.equalsIgnoreCase(getCurrentLanguageTag())) switchLanguage(target);
                }).setNegativeButton(android.R.string.cancel, null).show();

    }
}