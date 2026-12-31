package io.github.nixnaug.flow;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * 生成核心配置：本机/热点设备 → 机场节点（自动挑最快）→ 静态 IP → 目标网站。
 * 没填静态 IP 时少一段：本机/热点设备 → 机场节点 → 目标网站。
 *
 * 做法与原来的 Clash Verge 脚本一致：每个机场节点对应一份静态 IP 副本，dialer-proxy
 * 指向该节点，再用 url-test 对副本测速，测到的是整条链路的延时。
 *
 * 与脚本不同的是强制全部走静态 IP，国内网站也不例外，只有局域网直连。链路断了就断网，
 * 不会悄悄改走机场 IP 或直连。只有用户自己把静态 IP 清空，才直接从机场节点出去。
 * 不依赖 Android 类，方便在电脑上测试。
 */
public final class ChainConfig {
    public static final String EXIT = "出口";
    public static final String AUTO = "自动择优";
    public static final String COPY_PREFIX = "静态ip ⇐ ";
    public static final String TEST_URL = "https://www.gstatic.com/generate_204";
    public static final int PORT = 7890;
    /** 热点出口网络（见 HotspotShell）的地址，DNS 请求由核心截下应答。 */
    public static final String HOTSPOT_IP = "10.91.73.1";
    public static final int HOTSPOT_PREFIX = 30;
    public static final String HOTSPOT_DNS = "10.91.73.2";

    /** 机场常见的「信息节点」（剩余流量、到期时间、官网等），不能当中转。 */
    private static final Pattern JUNK = Pattern.compile(
            "剩余|流量|到期|过期|官网|套餐|订阅|重置|客服|公告|Traffic|Expire|Reset|Website",
            Pattern.CASE_INSENSITIVE);
    private static final Set<String> NOT_RELAY = new HashSet<String>(Arrays.asList(
            "direct", "reject", "reject-drop", "dns", "pass", "compatible", "rematch"));
    /** 核心自己占用的名字，节点叫这些会让核心拒绝整份配置。 */
    private static final Set<String> BUILT_IN = new HashSet<String>(Arrays.asList(
            "DIRECT", "REJECT", "REJECT-DROP", "PASS", "PASS-RULE", "COMPATIBLE", "GLOBAL", EXIT, AUTO));

    /** 静态 IP，核心认识的任何一种代理都行；null 表示用户没填，直接走机场节点。 */
    public JSONObject exit;
    /** 热点网段，如 192.168.43.0/24；为空表示热点没开，代理端口只在本机监听。 */
    public List<String> hotspotSubnets = new ArrayList<String>();
    /** 热点流量的 TUN 描述符，0 表示没有。重复下发同一个时核心会沿用，不会重开。 */
    public int hotspotFd;

    /** 把 name 移到最前：核心在测出延时之前先用第一个节点。 */
    public static JSONArray preferFirst(JSONArray nodes, String name) throws JSONException {
        JSONArray ordered = new JSONArray();
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < nodes.length(); i++) {
                JSONObject node = nodes.getJSONObject(i);
                if (node.getString("name").equals(name) == (pass == 0)) ordered.put(node);
            }
        }
        return ordered;
    }

    /**
     * 去掉信息节点、重名节点、和核心内置名字相同的节点，以及指向不存在节点或绕成一圈的 dialer-proxy。
     * 绕圈的只去掉 dialer-proxy，不丢节点：出口由最后一跳决定，不会变；连不上的测延时时会被淘汰。
     * 丢节点反而可能把别的节点正常依赖的那个也丢掉。
     */
    public static JSONArray cleanNodes(JSONArray raw) throws JSONException {
        JSONArray kept = new JSONArray();
        Set<String> names = new HashSet<String>();
        for (int i = 0; raw != null && i < raw.length(); i++) {
            JSONObject node = raw.optJSONObject(i);
            if (node == null) continue;
            String name = node.optString("name", "");
            String type = node.optString("type", "").toLowerCase();
            if (name.isEmpty() || type.isEmpty() || NOT_RELAY.contains(type)) continue;
            if (JUNK.matcher(name).find() || name.startsWith(COPY_PREFIX)) continue;
            if (BUILT_IN.contains(name) || !names.add(name)) continue;
            kept.put(new JSONObject(node.toString()));
        }
        Map<String, String> next = new HashMap<String, String>();
        for (int i = 0; i < kept.length(); i++) {
            JSONObject node = kept.getJSONObject(i);
            String via = node.optString("dialer-proxy", "");
            if (names.contains(via)) next.put(node.optString("name"), via);
            else node.remove("dialer-proxy");
        }
        for (int i = 0; i < kept.length(); i++) {
            JSONObject node = kept.getJSONObject(i);
            if (looped(node.optString("name"), next)) node.remove("dialer-proxy");
        }
        return kept;
    }

    /** 顺着 dialer-proxy 走，会不会回到自己。只是通向一个圈、自己不在圈里的不算。 */
    private static boolean looped(String name, Map<String, String> next) {
        String at = next.get(name);
        for (int i = 0; at != null && i < next.size(); i++) {
            if (at.equals(name)) return true;
            at = next.get(at);
        }
        return false;
    }

    public JSONObject build(JSONArray nodes) throws JSONException {
        if (nodes.length() == 0) throw new IllegalStateException(Lang.t("没有可用的机场节点", "No available proxy nodes"));

        JSONArray proxies = new JSONArray();
        JSONArray copyNames = new JSONArray();
        for (int i = 0; i < nodes.length(); i++) {
            String via = nodes.getJSONObject(i).getString("name");
            if (exit != null) {
                JSONObject copy = new JSONObject(exit.toString()).put("name", COPY_PREFIX + via).put("dialer-proxy", via);
                if (!"http".equals(exit.optString("type"))) copy.put("udp", true);
                proxies.put(copy);
            }
            copyNames.put(exit == null ? via : COPY_PREFIX + via);
        }
        for (int i = 0; i < nodes.length(); i++) proxies.put(nodes.getJSONObject(i));

        JSONArray exitMembers = new JSONArray().put(AUTO);
        for (int i = 0; i < copyNames.length(); i++) exitMembers.put(copyNames.getString(i));
        JSONArray groups = new JSONArray()
                .put(new JSONObject().put("name", EXIT).put("type", "select").put("proxies", exitMembers))
                .put(new JSONObject().put("name", AUTO).put("type", "url-test").put("url", TEST_URL)
                        .put("interval", 600).put("tolerance", 0).put("lazy", true)
                        .put("proxies", copyNames));

        boolean share = !hotspotSubnets.isEmpty();
        JSONArray allowed = new JSONArray().put("127.0.0.0/8");
        for (String subnet : hotspotSubnets) allowed.put(subnet);

        JSONArray listeners = new JSONArray();
        if (hotspotFd > 0) {
            listeners.put(new JSONObject().put("name", "hotspot").put("type", "tun").put("stack", "mips")
                    .put("device", "hotspot").put("file-descriptor", hotspotFd).put("mtu", 1500)
                    .put("inet4-address", new JSONArray().put(HOTSPOT_IP + "/" + HOTSPOT_PREFIX))
                    .put("dns-hijack", new JSONArray().put("0.0.0.0:53"))
                    .put("auto-route", false).put("auto-detect-interface", false));
        }

        return new JSONObject()
                .put("listeners", listeners)
                .put("mixed-port", PORT)
                .put("allow-lan", share)
                .put("bind-address", "*")
                .put("lan-allowed-ips", allowed)
                .put("mode", "rule")
                .put("log-level", "warning")
                .put("ipv6", false)
                .put("unified-delay", true)
                .put("tcp-concurrent", true)
                .put("find-process-mode", "off")
                .put("geo-auto-update", false)
                .put("profile", new JSONObject().put("store-selected", false).put("store-fake-ip", true))
                .put("dns", dns())
                .put("proxies", proxies)
                .put("proxy-groups", groups)
                .put("rules", rules());
    }

    /** 停止前下发：没有任何出口，核心据此关掉热点的 TUN。 */
    public static JSONObject idle() throws JSONException {
        return new JSONObject().put("mode", "rule").put("log-level", "warning")
                .put("rules", new JSONArray().put("MATCH,REJECT"));
    }

    /** 核心按 YAML 读配置。JSON 基本就是 YAML，只有 org.json 写出的 \/ 不被接受。 */
    public static String toYaml(JSONObject config) {
        return config.toString().replace("\\/", "/");
    }

    private JSONObject dns() throws JSONException {
        // 域名都交给静态 IP 那端解析；本地只解析机场节点自己的域名，不然连不上机场。
        JSONObject dns = new JSONObject()
                .put("enable", true)
                .put("ipv6", false)
                .put("enhanced-mode", "fake-ip")
                .put("fake-ip-range", "198.18.0.1/16")
                .put("fake-ip-filter", new JSONArray().put("*.lan").put("*.local").put("+.arpa"))
                .put("default-nameserver", new JSONArray().put("223.5.5.5").put("1.1.1.1"))
                .put("nameserver", new JSONArray().put("https://1.1.1.1/dns-query#" + EXIT)
                        .put("https://8.8.8.8/dns-query#" + EXIT))
                .put("proxy-server-nameserver", new JSONArray().put("https://223.5.5.5/dns-query")
                        .put("https://1.1.1.1/dns-query"))
                .put("direct-nameserver", new JSONArray().put("system").put("223.5.5.5"));
        return dns;
    }

    private static JSONArray rules() {
        return new JSONArray()
                // 不让热点设备借代理访问手机自身的本地服务。
                .put("IP-CIDR,127.0.0.0/8,REJECT,no-resolve")
                .put("DOMAIN,localhost,REJECT")
                // 只有局域网直连。
                .put("DOMAIN-SUFFIX,local,DIRECT")
                .put("DOMAIN-SUFFIX,lan,DIRECT")
                .put("IP-CIDR,10.0.0.0/8,DIRECT,no-resolve")
                .put("IP-CIDR,172.16.0.0/12,DIRECT,no-resolve")
                .put("IP-CIDR,192.168.0.0/16,DIRECT,no-resolve")
                .put("IP-CIDR,169.254.0.0/16,DIRECT,no-resolve")
                .put("IP-CIDR,224.0.0.0/4,DIRECT,no-resolve")
                .put("IP-CIDR6,fc00::/7,DIRECT,no-resolve")
                .put("IP-CIDR6,fe80::/10,DIRECT,no-resolve")
                .put("IP-CIDR6,ff00::/8,DIRECT,no-resolve")
                // QUIC 走两层代理又慢又容易断，拒绝后浏览器会立刻改用 TCP。
                .put("AND,((NETWORK,UDP),(DST-PORT,443)),REJECT")
                .put("MATCH," + EXIT)
                // 核心遇到不支持 UDP 的出口会继续往下匹配，匹配不到就直连；这一条堵住泄漏。
                .put("MATCH,REJECT");
    }
}
