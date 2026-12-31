package io.github.nixnaug.flow;

import android.content.Context;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URL;
import java.util.Iterator;
import org.json.JSONArray;
import org.json.JSONObject;

/** 机场节点：从订阅链接或粘贴的内容取得，解析、校验。存在哪里见 Profiles。 */
final class Nodes {
    private static final int MAX_BYTES = 32 * 1024 * 1024;

    private Nodes() {}

    static final class Fetched {
        JSONArray nodes;
        byte[] body;
        /** 机场给的名字和用量，没给就是空的。 */
        String name = "";
        long used, total, expire;
    }

    /** 正在用的那份配置里的节点。以前存下的文件里可能有现在不要的节点，所以再过滤一遍。 */
    static JSONArray load(Context c) throws Exception {
        JSONObject profile = Profiles.current(c);
        File file = profile == null ? null : Profiles.file(c, profile.getString("id"));
        return file != null && file.isFile() ? ChainConfig.cleanNodes(new JSONArray(new String(Core.read(file), "UTF-8"))) : new JSONArray();
    }

    /** source 是订阅链接，或者直接粘贴的配置 / 节点链接。 */
    static Fetched fetch(Context c, String source) throws Exception {
        Core.init(c);
        if (source.isEmpty()) throw new IOException(Lang.t("请先填写机场订阅链接", "Please enter a subscription link first"));
        Fetched got;
        if (Profiles.link(source)) {
            got = download(source);
        } else {
            got = new Fetched();
            got.body = source.getBytes("UTF-8");
        }
        got.nodes = dropInvalid(ChainConfig.cleanNodes(parse(c, got.body, true)));
        if (got.nodes.length() == 0) throw new IOException(Lang.t("订阅里没有可用的节点", "No usable nodes found in subscription"));
        return got;
    }

    /** 解析单个节点，用于静态 IP 和手动添加。text 是一条节点链接，或者核心格式的 JSON。 */
    static JSONObject one(Context c, String text) throws Exception {
        Core.init(c);
        text = text.trim();
        JSONArray found = text.startsWith("{") ? new JSONArray().put(new JSONObject(text)) : parse(c, text.getBytes("UTF-8"), false);
        // 名字可能是空的，或者像「剩余流量」那样会被当成信息节点，先换掉再校验。
        for (int i = 0; i < found.length(); i++) {
            JSONObject node = new JSONObject(found.getJSONObject(i).toString());
            String name = node.optString("name");
            JSONArray valid = dropInvalid(new JSONArray().put(node.put("name", "node")));
            if (valid.length() == 1) return valid.getJSONObject(0).put("name", name);
        }
        throw new IOException(Lang.t("这个节点填得不对，核心不接受。请检查各项内容", "Invalid node configuration. Please check all fields"));
    }

    /** 机场在响应头里给的流量用量，例如 upload=1; download=2; total=3; expire=4。 */
    private static void describe(Fetched got, HttpURLConnection http) {
        String info = http.getHeaderField("subscription-userinfo");
        if (info != null) {
            for (String part : info.split(";")) {
                String[] pair = part.trim().split("=");
                if (pair.length != 2 || !pair[1].trim().matches("[0-9]{1,18}")) continue;
                long value = Long.parseLong(pair[1].trim());
                if (pair[0].equals("upload") || pair[0].equals("download")) got.used += value;
                else if (pair[0].equals("total")) got.total = value;
                else if (pair[0].equals("expire")) got.expire = value * 1000;
            }
        }
        try {
            String title = http.getHeaderField("profile-title"), file = http.getHeaderField("content-disposition");
            if (title != null) {
                got.name = title.startsWith("base64:")
                        ? new String(java.util.Base64.getDecoder().decode(title.substring(7).trim()), "UTF-8") : title;
            } else if (file != null) {
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("filename\\*=(?:UTF-8|utf-8)''([^;]+)").matcher(file);
                java.util.regex.Matcher plain = java.util.regex.Pattern.compile("filename=\"?([^\";]+)").matcher(file);
                if (m.find()) got.name = java.net.URLDecoder.decode(m.group(1), "UTF-8");
                else if (plain.find()) got.name = plain.group(1);
            }
        } catch (Exception odd) {
            got.name = "";
        }
        got.name = got.name.replaceAll("(?i)\\.ya?ml$", "").trim();
    }

    private static JSONArray parse(Context c, byte[] body, boolean followProviders) throws Exception {
        File temp = new File(Core.home(c), "subscription.tmp");
        Core.write(temp, body);
        JSONObject path = new JSONObject().put("path", temp.getPath());
        try {
            JSONObject config;
            try {
                config = (JSONObject) Core.call("config.read", path, 60);
            } catch (IOException notYaml) {
                try {
                    Object converted = Core.call("proxy.convert", path, 60);
                    return converted instanceof JSONArray ? (JSONArray) converted : new JSONArray();
                } catch (IOException notLinks) {
                    throw new IOException(Lang.t("内容不是节点配置，请检查订阅链接是否过期", "Not a valid node config. Check if the subscription link has expired"), notLinks);
                }
            }
            JSONArray nodes = config.optJSONArray("proxies");
            if (nodes == null) nodes = new JSONArray();
            JSONObject providers = config.optJSONObject("proxy-providers");
            if (followProviders && providers != null) {
                for (Iterator<String> it = providers.keys(); it.hasNext(); ) {
                    JSONObject provider = providers.optJSONObject(it.next());
                    String url = provider == null ? "" : provider.optString("url", "");
                    if (!url.startsWith("http")) continue;
                    JSONArray more = parse(c, download(url).body, false);
                    for (int i = 0; i < more.length(); i++) nodes.put(more.get(i));
                }
            }
            return nodes;
        } finally {
            temp.delete();
        }
    }

    /** 核心挨个检查，返回不合格的：index 是第几个，message 是原因。只检查，不影响正在用的配置。 */
    static JSONArray issues(JSONArray proxies) throws Exception {
        Object issues = Core.call("proxy.validate", new JSONObject().put("proxies", proxies), 60);
        return issues instanceof JSONArray ? (JSONArray) issues : new JSONArray();
    }

    /** 一个写错的节点会让核心拒绝整份配置，所以先逐个校验。 */
    private static JSONArray dropInvalid(JSONArray nodes) throws Exception {
        JSONArray list = issues(nodes);
        java.util.Set<Integer> bad = new java.util.HashSet<Integer>();
        for (int i = 0; i < list.length(); i++) bad.add(list.getJSONObject(i).getInt("index"));
        JSONArray kept = new JSONArray();
        for (int i = 0; i < nodes.length(); i++) if (!bad.contains(i)) kept.put(nodes.get(i));
        return ChainConfig.cleanNodes(kept);
    }

    /** 先直连下载；连不上且代理已在运行时，再经代理试一次。 */
    private static Fetched download(String url) throws IOException {
        try {
            return fetch(url, Proxy.NO_PROXY);
        } catch (IOException direct) {
            if (!ProxyService.running) throw new IOException(Lang.t("订阅下载失败：", "Failed to download subscription: ") + direct.getMessage(), direct);
            try {
                return fetch(url, new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", ChainConfig.PORT)));
            } catch (IOException proxied) {
                throw new IOException(Lang.t("订阅下载失败：", "Failed to download subscription: ") + direct.getMessage(), direct);
            }
        }
    }

    private static Fetched fetch(String address, Proxy proxy) throws IOException {
        URL url = new URL(address);
        for (int hop = 0; hop < 6; hop++) {
            HttpURLConnection http = (HttpURLConnection) url.openConnection(proxy);
            try {
                http.setConnectTimeout(15000);
                http.setReadTimeout(30000);
                http.setInstanceFollowRedirects(false);
                // 机场按 UA 决定给哪种格式，这个标识会拿到 Clash 配置。
                http.setRequestProperty("User-Agent", "clash.meta");
                int code = http.getResponseCode();
                if (code >= 300 && code < 400 && http.getHeaderField("Location") != null) {
                    url = new URL(url, http.getHeaderField("Location"));
                    continue;
                }
                if (code != 200) throw new IOException(Lang.t("服务器返回 ", "Server returned ") + code);
                InputStream in = http.getInputStream();
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[65536];
                for (int n; (n = in.read(buf)) > 0; ) {
                    out.write(buf, 0, n);
                    if (out.size() > MAX_BYTES) throw new IOException(Lang.t("内容过大", "Response too large"));
                }
                Fetched got = new Fetched();
                got.body = out.toByteArray();
                describe(got, http);
                return got;
            } finally {
                http.disconnect();
            }
        }
        throw new IOException(Lang.t("重定向次数过多", "Too many redirects"));
    }
}
