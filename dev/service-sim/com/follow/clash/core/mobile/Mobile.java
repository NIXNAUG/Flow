package com.follow.clash.core.mobile;

import android.net.VpnService;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.*;

/** 假的核心，行为照着 FlClash 0.9.5 的 core/config.go、delay.go、tunnel.go：拒绝配置后换成没有规则的默认配置，流量直连。 */
public class Mobile {
    static final String PREFIX = "静态ip ⇐ ", EXIT = "出口", AUTO = "自动择优";
    static final Set<String> BUILT_IN = new HashSet<>(Arrays.asList("DIRECT", "REJECT", "REJECT-DROP", "COMPATIBLE", "PASS", "PASS-RULE", "GLOBAL", EXIT, AUTO));

    /** 节点真实的样子：大于 0 是延时，0 是不通（连接没有回音，一直等到超时）。 */
    public static final Map<String, Integer> nodes = new ConcurrentHashMap<>();
    /** 静态 IP 通不通。 */
    public static volatile boolean exit = true;
    /** 接下来几次下发一律拒绝，「全部拒绝」那份除外。 */
    public static final AtomicInteger refuse = new AtomicInteger();
    public static volatile int setupMillis = 30;

    public static volatile JSONObject config;
    public static volatile boolean fallback;
    static final Map<String, String> picked = new ConcurrentHashMap<>();
    static final Map<String, Boolean> alive = new ConcurrentHashMap<>();
    static final Map<String, Integer> last = new ConcurrentHashMap<>();
    static final Semaphore slots = new Semaphore(50);
    static volatile ResultHandler events;
    static volatile boolean logging, listening;
    static String home;
    public static final AtomicInteger tests = new AtomicInteger(), setups = new AtomicInteger(), rejects = new AtomicInteger(), closes = new AtomicInteger();
    public static volatile String exitPick = "";
    public static volatile long exitPickAt;
    public static volatile int hotspotFd;

    public static void invokeMethod(String data, ResultHandler h) {
        new Thread(() -> {
            JSONObject answer = new JSONObject().put("id", "1");
            try {
                JSONObject call = new JSONObject(data);
                Object result = handle(call.getString("method"), call.optJSONObject("arguments"));
                answer.put("result", result == null ? JSONObject.NULL : result);
            } catch (Exception e) {
                answer.put("error", new JSONObject().put("code", "core_error").put("message", "" + e.getMessage()));
            }
            h.onResult(answer.toString().getBytes(StandardCharsets.UTF_8));
        }).start();
    }

    static Object handle(String method, JSONObject a) throws Exception {
        switch (method) {
            case "core.init": home = a.getString("home-dir"); return null;
            case "config.setup": setup(a.optJSONObject("selected-map")); return null;
            case "proxy.validate": {
                JSONArray bad = new JSONArray(), list = a.getJSONArray("proxies");
                for (int i = 0; i < list.length(); i++) if (list.getJSONObject(i).optString("type").equals("broken")) bad.put(new JSONObject().put("index", i).put("message", "unsupport proxy type: broken"));
                return bad;
            }
            case "proxy.testDelay": {
                tests.incrementAndGet();
                String name = a.getString("proxy-name");
                int limit = a.getInt("timeout");
                if (!known(name)) return new JSONObject().put("value", -2);
                if (!slots.tryAcquire(limit, TimeUnit.MILLISECONDS)) return null;
                try {
                    int delay = path(name);
                    if (delay <= 0 || delay * 2 > limit) {
                        Thread.sleep(limit);
                        delay = path(name) > 0 && path(name) * 2 <= limit ? path(name) : -1;
                    } else {
                        Thread.sleep(delay * 2);
                        if (path(name) <= 0) delay = -1;
                    }
                    alive.put(name, delay > 0);
                    if (delay > 0) last.put(name, delay);
                    return new JSONObject().put("value", delay);
                } finally {
                    slots.release();
                }
            }
            case "proxy.select": {
                String group = a.getString("group-name"), name = a.getString("proxy-name");
                picked.put(group, name);
                if (group.equals(EXIT)) { exitPick = name; exitPickAt = System.nanoTime() / 1000000; }
                return new JSONObject().put("changed", true);
            }
            case "proxy.list": return new JSONObject().put("proxies", new JSONObject().put(AUTO, new JSONObject().put("now", auto())));
            case "connection.closeAll": closes.incrementAndGet(); return null;
            case "log.start": logging = true; return null;
            case "log.stop": logging = false; return null;
        }
        throw new Exception("unknown method: " + method);
    }

    static synchronized void setup(JSONObject selected) throws Exception {
        setups.incrementAndGet();
        Thread.sleep(setupMillis);
        JSONObject next = new JSONObject(new String(Files.readAllBytes(new File(home, "config.yaml").toPath()), StandardCharsets.UTF_8));
        String why = next.has("proxies") ? wrong(next) : null;
        if (why == null && next.has("proxies") && refuse.get() > 0) {
            refuse.decrementAndGet();
            why = "refused by test";
        }
        picked.clear();
        alive.clear();
        if (why != null) {
            rejects.incrementAndGet();
            fallback = true;
            config = new JSONObject();
            hotspotFd = 0;
            throw new Exception(why);
        }
        config = next;
        fallback = false;
        hotspotFd = 0;
        JSONArray listeners = next.optJSONArray("listeners");
        if (listeners != null && listeners.length() > 0) hotspotFd = listeners.getJSONObject(0).getInt("file-descriptor");
        for (Iterator<String> it = selected.keys(); it.hasNext(); ) { String k = it.next(); picked.put(k, selected.getString(k)); }
        exitPick = picked.getOrDefault(EXIT, "");
        exitPickAt = System.nanoTime() / 1000000;
    }

    /** 核心会拒绝整份配置的几种情况。 */
    static String wrong(JSONObject c) throws Exception {
        Map<String, String> next = new HashMap<>();
        Set<String> names = new HashSet<>();
        JSONArray list = c.getJSONArray("proxies");
        for (int i = 0; i < list.length(); i++) {
            JSONObject p = list.getJSONObject(i);
            String n = p.getString("name");
            if (p.optString("type").equals("broken")) return "proxy " + i + ": unsupport proxy type";
            if (BUILT_IN.contains(n) || !names.add(n)) return "proxy " + n + " is the duplicate name";
            if (!p.optString("dialer-proxy").isEmpty()) next.put(n, p.optString("dialer-proxy"));
        }
        for (String n : next.keySet()) {
            if (!names.contains(next.get(n))) return "dialer-proxy not found";
            String at = next.get(n);
            for (int i = 0; at != null; i++, at = next.get(at)) if (i > next.size()) return "proxy [" + n + "] has circular dialer-proxy dependency";
        }
        return null;
    }

    static boolean known(String name) throws JSONException {
        JSONObject c = config;
        JSONArray list = c == null ? null : c.optJSONArray("proxies");
        for (int i = 0; list != null && i < list.length(); i++) if (list.getJSONObject(i).getString("name").equals(name)) return true;
        return false;
    }

    /** 从这里出去要多久，0 是不通。 */
    static int path(String name) {
        boolean chained = name.startsWith(PREFIX);
        if (chained && !exit) return 0;
        return nodes.getOrDefault(chained ? name.substring(PREFIX.length()) : name, 0);
    }

    static String auto() throws JSONException {
        String set = picked.getOrDefault(AUTO, "");
        if (!set.isEmpty() && alive.getOrDefault(set, true)) return set;
        JSONObject c = config;
        JSONArray groups = c == null ? null : c.optJSONArray("proxy-groups");
        if (groups == null) return "";
        JSONArray all = groups.getJSONObject(1).getJSONArray("proxies");
        String best = all.getString(0);
        for (int i = 0; i < all.length(); i++) {
            String n = all.getString(i);
            if (alive.getOrDefault(n, false) && (!alive.getOrDefault(best, false) || last.get(n) < last.get(best))) best = n;
        }
        return best;
    }

    /** 手机上的一个应用访问网站，返回从哪里出去的。 */
    public static String request(String site) throws Exception {
        if (VpnService.tun == 0) return "直连（VPN 关了）";
        JSONObject c = config;
        if (fallback) return "直连（默认配置）";
        if (c == null || !c.has("proxies")) return "拦住";
        String via = picked.getOrDefault(EXIT, AUTO);
        if (via.equals(AUTO)) via = auto();
        int delay = path(via);
        if (delay <= 0) {
            Thread.sleep(5000);
            log("[TCP] dial 出口 (match Match/) 10.0.0.2:40000 --> " + site + ":443 error: i/o timeout");
            return "拦住";
        }
        Thread.sleep(delay);
        if (site.startsWith("bad")) {
            for (int i = 0; i < 4; i++) log("[TCP] dial 出口 (match Match/) 10.0.0.2:40000 --> " + site + ":443 error: connection refused");
            return "这个网站打不开";
        }
        return via.startsWith(PREFIX) ? "静态 IP" : "节点 IP";
    }

    static void log(String payload) {
        ResultHandler h = events;
        if (h == null || !logging) return;
        h.onResult(new JSONObject().put("method", "message").put("arguments", new JSONArray().put(new JSONObject().put("type", "log")
                .put("data", new JSONObject().put("LogLevel", "warning").put("Payload", payload)))).toString().getBytes(StandardCharsets.UTF_8));
    }

    public static boolean startTun(int fd, TunHandler h, String stack, String address, String dns, String options) { VpnService.tun = fd; return true; }
    public static void stopTun() { VpnService.tun = 0; }
    public static void startListener() { listening = true; }
    public static void stopListener() { listening = false; }
    public static void updateDns(String v) {}
    public static void resetNetwork() {}
    public static void setEventListener(ResultHandler h) { events = h; }
}
