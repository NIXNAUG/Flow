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
    }

    /** 配置列表和正在用的那一份，见 Profiles。 */
    String profiles() { return sp.getString("profiles", "[]"); }
    String profile() { return sp.getString("profile", ""); }
    /** 代理页的排序等显示方式，内容由网页自己定。 */
    String style() { return sp.getString("style", "{}"); }
    /** 26.6 以前的单份订阅，只用来搬进配置列表。 */
    String subUrl() { return sp.getString("subUrl", ""); }
    String server() { return sp.getString("server", Defaults.SERVER); }
    int port() { return sp.getInt("port", Defaults.PORT); }
    String user() { return sp.getString("user", Defaults.USER); }
    String pass() { return sp.getString("pass", Defaults.PASS); }
    /**
     * 静态 IP，格式和核心的节点一样；null 是用户没填，直接走代理。
     * 读不出来时一定要报错，不能当成没填：那样会悄悄改用机场的 IP。
     */
    JSONObject exit() {
        try {
            String saved = sp.getString("exit", null);
            if (saved != null) return saved.isEmpty() ? null : new JSONObject(saved);
            // 26.6 以前分开存的 SOCKS5。
            if (server().isEmpty()) return null;
            JSONObject old = new JSONObject().put("type", "socks5").put("server", server()).put("port", port());
            if (!user().isEmpty()) old.put("username", user()).put("password", pass());
            return old;
        } catch (JSONException e) {
            throw new IllegalStateException(Lang.t("静态 IP 的设置读不出来，请重新填一次", "Cannot read static IP settings. Please enter them again"), e);
        }
    }
    /** 自用包第一次打开时，把打包时写好的静态 IP 存进设置：以后换装公开包也不用重填。 */
    void adopt() {
        if (sp.contains("exit") || server().isEmpty()) return;
        put("exit", exit().toString());
    }

    /** 热点设备怎么走代理：auto 自动，manual 每台设备手动填，空串是还没选。 */
    String hotspotMode() { return sp.getString("hotspotMode", paired() ? "auto" : ""); }

    /** 界面和通知里怎么称呼出口。 */
    String exitWord() { return exit() == null ? Lang.t("代理", "proxy") : Lang.t("静态 IP", "static IP"); }
    boolean askedBackground() { return sp.getBoolean("askedBackground", false); }
    /** 用户上次是否让代理处于开启状态，开机时据此恢复。 */
    boolean wanted() { return sp.getBoolean("wanted", false); }
    /** 自带的热点助手在这台手机上配对过。 */
    boolean paired() { return sp.getBoolean("paired", false); }
    /** 热点助手在本机等着被叫醒的端口。 */
    int helperPort() { return sp.getInt("helperPort", 0); }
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
