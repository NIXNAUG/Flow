package io.github.nixnaug.flow;

import java.util.Locale;

/** 按系统语言返回中文或英文；非中文环境一律使用英文。 */
public final class Lang {
    private Lang() {}

    public static boolean zh() {
        return "zh".equalsIgnoreCase(Locale.getDefault().getLanguage());
    }

    public static String t(String zh, String en) {
        return zh() ? zh : en;
    }
}
