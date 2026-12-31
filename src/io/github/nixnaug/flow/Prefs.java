package io.github.nixnaug.flow;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONException;
import org.json.JSONObject;

/** 用户设置。默认值取自打包时的 Defaults。 */
final class Prefs {
    private final SharedPreferences sp;

    Prefs(Context c) {
        sp = c.getApplicationContext().getSharedPreferences("settings", Context.MODE_PRIVATE);
        // 每个组件一启动都会先建 Prefs，语言在这里定下来。
        Lang.choice = lang();
    }

    /** zh、en，空串是跟随系统。 */
    String lang() { return sp.getString("lang", ""); }
    /** light、dark，空串是跟随系统。 */
    String theme() { return sp.getString("theme", ""); }
    /** 虚拟网卡：开着时手机上所有应用都走代理；关掉就只有填了本机代理的应用走。 */
    boolean tun() { return sp.getBoolean("tun", true); }

    /** 配置列表和正在用的那一份，见 Profiles。 */
    String profiles() { return sp.getString("profiles", "[]"); }
    String profile() { return sp.getString("profile", ""); }
    /** 代理页的排序等显示方式，内容由网页自己定。 */
    String style() { return sp.getString("style", "{}"); }
    /**
     * 静态 IP，格式和核心的节点一样；null 是用户没填，直接走代理。
     * 读不出来时一定要报错，不能当成没填：那样会悄悄改用机场的 IP。
     */
    JSONObject exit() {
        try {
            String saved = sp.getString("exit", null);
            if (saved != null) return saved.isEmpty() ? null : new JSONObject(saved);
            // 自用包打包时写好的。
            if (Defaults.SERVER.isEmpty()) return null;
            JSONObject own = new JSONObject().put("type", "socks5").put("server", Defaults.SERVER).put("port", Defaults.PORT);
            if (!Defaults.USER.isEmpty()) own.put("username", Defaults.USER).put("password", Defaults.PASS);
            return own;
        } catch (JSONException e) {
            throw new IllegalStateException(Lang.t("静态 IP 的设置读不出来，请重新填一次", "Cannot read static IP settings. Please enter them again"), e);
        }
    }
    /** 自用包第一次打开时，把打包时写好的静态 IP 存进设置：以后换装公开包也不用重填。 */
    void adopt() {
        if (sp.contains("exit") || Defaults.SERVER.isEmpty()) return;
        put("exit", exit().toString());
    }

    /** 热点设备怎么走代理：auto 自动，manual 每台设备手动填，空串是还没选。 */
    String hotspotMode() { return sp.getString("hotspotMode", paired() ? "auto" : ""); }

    /** 界面和通知里怎么称呼出口。只是个称呼，静态 IP 读不出来时也不能因为它出错。 */
    String exitWord() {
        try {
            if (exit() == null) return Lang.t("代理", "proxy");
        } catch (IllegalStateException unreadable) {
            // 填过，只是读不出来。
        }
        return Lang.t("静态 IP", "static IP");
    }
    boolean askedBackground() { return sp.getBoolean("askedBackground", false); }
    /** 用户上次是否让代理处于开启状态，开机时据此恢复。 */
    boolean wanted() { return sp.getBoolean("wanted", false); }
    /** 自带的热点助手在这台手机上配对过。 */
    boolean paired() { return sp.getBoolean("paired", false); }
    /** 热点助手在本机等着被叫醒的端口。 */
    int helperPort() { return sp.getInt("helperPort", 0); }
    /** 每 300 秒重新查一次出口 IP。 */
    boolean ipAuto() { return sp.getBoolean("ipAuto", true); }
    /** 固定使用的机场节点，空串表示自动择优。 */
    String node() { return sp.getString("node", ""); }

    void put(String key, String value) { sp.edit().putString(key, value).apply(); }
    void put(String key, boolean value) { sp.edit().putBoolean(key, value).apply(); }
    /** 打开 App 时自动查新版本。 */
    boolean autoUpdate() { return sp.getBoolean("autoUpdate", true); }
    long updateChecked() { return sp.getLong("updateChecked", 0); }
    /** 点过「以后再说」的版本，不再自动弹。 */
    String updateLater() { return sp.getString("updateLater", ""); }

    void put(String key, long value) { sp.edit().putLong(key, value).apply(); }
    void put(String key, int value) { sp.edit().putInt(key, value).apply(); }
}
