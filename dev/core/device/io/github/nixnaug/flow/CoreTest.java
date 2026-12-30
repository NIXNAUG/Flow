package io.github.nixnaug.flow;

import android.content.Context;
import android.content.ContextWrapper;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** 在手机的 shell 里用真正的核心检查：手动填的每种节点能不能用，有没有静态 IP 时代理链对不对。不影响正在运行的 App。 */
public final class CoreTest {
    static int bad;
    static java.io.PrintStream out;

    static void ok(String what, boolean good, String more) {
        out.println((good ? "  ok   " : "  FAIL ") + what + (good ? "" : "   " + more));
        if (!good) bad++;
    }

    public static void main(String[] args) throws Exception {
        final File dir = new File(args[0]);
        // app_process 会把 System.out 转进系统日志，所以写到自己的文件里。
        out = new java.io.PrintStream(new File(dir, "result.txt"), "UTF-8");
        Context c = new ContextWrapper(null) {
            @Override public File getFilesDir() { return dir; }
        };
        Core.init(c);
        List<JSONObject> nodes = new ArrayList<JSONObject>();
        BufferedReader in = new BufferedReader(new FileReader(args[1]));
        for (String line; (line = in.readLine()) != null; ) if (!line.trim().isEmpty()) nodes.add(new JSONObject(line));
        JSONArray pool = new JSONArray();
        for (JSONObject n : nodes) {
            String name = n.getString("name");
            try {
                JSONObject one = Nodes.one(c, n.toString());
                ok("手动填 " + name, one.getString("name").equals(name), one.toString());
                pool.put(one);
            } catch (Exception e) {
                ok("手动填 " + name, false, e.getMessage());
            }
        }
        String[] exits = {null, "{\"type\":\"socks5\",\"server\":\"203.0.113.42\",\"port\":443,\"username\":\"u\",\"password\":\"p\"}",
                "{\"type\":\"socks5\",\"server\":\"203.0.113.42\",\"port\":443,\"tls\":true,\"skip-cert-verify\":true}",
                "{\"type\":\"http\",\"server\":\"203.0.113.42\",\"port\":8080,\"username\":\"u\",\"password\":\"p\"}",
                "{\"type\":\"http\",\"server\":\"203.0.113.42\",\"port\":443,\"tls\":true}",
                "ss://YWVzLTEyOC1nY206cGFzcw==@203.0.113.42:8388#x", "trojan://pw@203.0.113.42:443?sni=a.com#x",
                "vless://b831381d-6324-4d53-ad4f-8cda48b30811@203.0.113.42:443?security=tls&sni=a.com#x"};
        for (String e : exits) {
            String what = e == null ? "没填静态 IP" : "静态 IP " + e.substring(0, Math.min(34, e.length()));
            try {
                ChainConfig config = new ChainConfig();
                if (e != null) {
                    config.exit = Nodes.one(c, e);
                    config.exit.remove("name");
                }
                JSONObject built = config.build(pool);
                built.put("mixed-port", 27890).put("dns", new JSONObject().put("enable", false));
                Core.write(new File(Core.home(c), "config.yaml"), ChainConfig.toYaml(built).getBytes("UTF-8"));
                Core.call("config.setup", new JSONObject().put("selected-map", new JSONObject().put(ChainConfig.EXIT, ChainConfig.AUTO))
                        .put("options", new JSONObject().put("test-url", ChainConfig.TEST_URL).put("skip-cert-verify", false)
                                .put("delay-test-timeout", 3000)), 60);
                JSONObject proxies = ((JSONObject) Core.call("proxy.list", null, 10)).getJSONObject("proxies");
                boolean right = true;
                String seen = "";
                for (String group : new String[] {ChainConfig.EXIT, ChainConfig.AUTO}) {
                    JSONArray all = proxies.getJSONObject(group).getJSONArray("all");
                    if (all.length() < pool.length()) right = false;
                    for (int i = 0; i < all.length(); i++) {
                        String name = all.getString(i);
                        if (name.equals(ChainConfig.AUTO)) continue;
                        // 有静态 IP 时，出口里绝不能混进机场节点本身。
                        if (name.startsWith(ChainConfig.COPY_PREFIX) != (e != null)) {
                            right = false;
                            seen = name;
                        }
                    }
                }
                JSONArray rules = built.getJSONArray("rules");
                right &= rules.getString(rules.length() - 1).equals("MATCH,REJECT");
                ok(what, right, seen);
            } catch (Exception x) {
                ok(what, false, x.getMessage());
            }
        }
        out.println(bad == 0 ? "全部通过" : bad + " 项不对");
        System.exit(0);
    }
}