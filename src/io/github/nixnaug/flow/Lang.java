package io.github.nixnaug.flow;

import android.content.res.Resources;

/** 返回中文或英文。用户在设置里选过就用选的，否则看系统语言；非中文环境一律使用英文。 */
public final class Lang {
    /** zh、en，或者空串：跟随系统。由 Prefs 读出。 */
    static volatile String choice = "";

    private Lang() {}

    public static boolean zh() {
        if (!choice.isEmpty()) return choice.equals("zh");
        return "zh".equalsIgnoreCase(Resources.getSystem().getConfiguration().getLocales().get(0).getLanguage());
    }

    public static String t(String zh, String en) {
        return zh() ? zh : en;
    }
}
