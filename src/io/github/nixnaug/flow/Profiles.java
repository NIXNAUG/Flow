package io.github.nixnaug.flow;

import android.content.Context;
import java.io.File;
import java.net.URI;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** 配置列表：可以存好几份机场订阅，用其中一份。每份的节点单独存一个文件。 */
final class Profiles {
    /** 正在更新的配置。 */
    static final Set<String> updating = Collections.synchronizedSet(new HashSet<String>());

    private Profiles() {}

    static synchronized JSONArray list(Context c) {
        Prefs prefs = new Prefs(c);
        try {
            JSONArray saved = new JSONArray(prefs.profiles());
            if (saved.length() == 0 && old(c).isFile()) return adopt(c, prefs);
            return saved;
        } catch (JSONException e) {
            return new JSONArray();
        }
    }

    /** 26.6 以前只有一份订阅，搬进列表里。 */
    private static JSONArray adopt(Context c, Prefs prefs) throws JSONException {
        String url = prefs.subUrl();
        JSONObject first = new JSONObject().put("id", "1").put("name", title(url)).put("url", link(url) ? url : "")
                .put("at", old(c).lastModified());
        if (!old(c).renameTo(file(c, "1"))) return new JSONArray();
        JSONArray all = new JSONArray().put(first);
        prefs.put("profiles", all.toString());
        prefs.put("profile", "1");
        return all;
    }

    private static File old(Context c) {
        return new File(Core.home(c), "nodes.json");
    }

    static File file(Context c, String id) {
        return new File(Core.home(c), "nodes-" + id + ".json");
    }

    static JSONObject find(Context c, String id) {
        JSONArray all = list(c);
        for (int i = 0; i < all.length(); i++) if (all.optJSONObject(i).optString("id").equals(id)) return all.optJSONObject(i);
        return null;
    }

    static JSONObject current(Context c) {
        JSONArray all = list(c);
        JSONObject chosen = find(c, new Prefs(c).profile());
        return chosen != null ? chosen : all.optJSONObject(0);
    }

    /** 新建一份，返回它的编号。source 是订阅链接，或者粘贴的节点链接、配置文件内容。 */
    static String add(Context c, String source, String name) throws Exception {
        source = source.trim();
        String id = Long.toString(System.currentTimeMillis(), 36);
        store(c, new JSONObject().put("id", id).put("url", link(source) ? source : ""), source, name.trim());
        return id;
    }

    /** 手动填的节点都放在同一份本地配置里，返回它的编号。重名的替换掉。 */
    static synchronized String addNode(Context c, JSONObject node) throws Exception {
        String id = "manual";
        JSONObject profile = find(c, id);
        if (profile == null) profile = new JSONObject().put("id", id).put("name", Lang.t("手动添加", "Manual")).put("url", "");
        File file = file(c, id);
        JSONArray before = file.isFile() ? new JSONArray(new String(Core.read(file), "UTF-8")) : new JSONArray(), after = new JSONArray();
        for (int i = 0; i < before.length(); i++) {
            if (!before.getJSONObject(i).optString("name").equals(node.optString("name"))) after.put(before.get(i));
        }
        after = ChainConfig.cleanNodes(after.put(node));
        boolean kept = false;
        for (int i = 0; i < after.length(); i++) kept |= after.getJSONObject(i).optString("name").equals(node.optString("name"));
        if (!kept) throw new java.io.IOException(Lang.t("换个名称：不能空着，也不要带「流量、到期、官网」这类字", "Use another name: cannot be empty or contain keywords like Traffic, Expire, or Website"));
        Core.write(file, after.toString().getBytes("UTF-8"));
        save(c, profile.put("at", System.currentTimeMillis()).put("count", after.length()));
        return id;
    }

    static synchronized void removeNode(Context c, String name) throws Exception {
        JSONObject profile = find(c, "manual");
        File file = file(c, "manual");
        if (profile == null || !file.isFile()) return;
        JSONArray before = new JSONArray(new String(Core.read(file), "UTF-8")), after = new JSONArray();
        for (int i = 0; i < before.length(); i++) if (!before.getJSONObject(i).optString("name").equals(name)) after.put(before.get(i));
        Core.write(file, after.toString().getBytes("UTF-8"));
        save(c, profile.put("count", after.length()));
    }

    /** 重新下载。只有链接来的才能更新。 */
    static int sync(Context c, String id) throws Exception {
        JSONObject profile = find(c, id);
        if (profile == null || profile.optString("url").isEmpty()) return 0;
        return store(c, profile, profile.getString("url"), profile.optString("name"));
    }

    private static int store(Context c, JSONObject profile, String source, String name) throws Exception {
        String id = profile.getString("id");
        updating.add(id);
        try {
            Nodes.Fetched got = Nodes.fetch(c, source);
            Core.write(file(c, id), got.nodes.toString().getBytes("UTF-8"));
            profile.put("name", !name.isEmpty() ? name : !got.name.isEmpty() ? got.name : title(source))
                    .put("at", System.currentTimeMillis()).put("count", got.nodes.length())
                    .put("used", got.used).put("total", got.total).put("expire", got.expire);
            save(c, profile);
            return got.nodes.length();
        } finally {
            updating.remove(id);
        }
    }

    static void rename(Context c, String id, String name, String url) throws JSONException {
        JSONObject profile = find(c, id);
        if (profile == null) return;
        if (!name.trim().isEmpty()) profile.put("name", name.trim());
        if (link(url.trim())) profile.put("url", url.trim());
        save(c, profile);
    }

    /** 已有的替换，没有的加在最后。第一份自动选中。 */
    private static synchronized void save(Context c, JSONObject profile) throws JSONException {
        Prefs prefs = new Prefs(c);
        JSONArray all = list(c);
        int at = all.length();
        for (int i = 0; i < all.length(); i++) {
            if (all.getJSONObject(i).optString("id").equals(profile.optString("id"))) at = i;
        }
        all.put(at, profile);
        prefs.put("profiles", all.toString());
        if (all.length() == 1) prefs.put("profile", profile.getString("id"));
    }

    static synchronized void remove(Context c, String id) throws JSONException {
        JSONArray all = list(c), left = new JSONArray();
        for (int i = 0; i < all.length(); i++) if (!all.getJSONObject(i).optString("id").equals(id)) left.put(all.get(i));
        Prefs prefs = new Prefs(c);
        prefs.put("profiles", left.toString());
        if (prefs.profile().equals(id)) prefs.put("profile", left.length() == 0 ? "" : left.getJSONObject(0).getString("id"));
        file(c, id).delete();
    }

    static boolean link(String s) {
        return (s.startsWith("http://") || s.startsWith("https://")) && !s.contains("\n");
    }

    /** 机场没给名字时，用网址的域名；域名是 IP 的看不出是谁，就叫「订阅」。 */
    private static String title(String source) {
        if (!link(source)) return Lang.t("本地配置", "Local profile");
        try {
            String host = new URI(source).getHost();
            return host == null || host.matches("[0-9.]+") || host.contains(":") ? Lang.t("订阅", "Subscription") : host;
        } catch (Exception e) {
            return Lang.t("订阅", "Subscription");
        }
    }
}