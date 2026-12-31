package io.github.nixnaug.flow;

import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import com.follow.clash.core.mobile.Mobile;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.*;

/** 用真的 ProxyService 加假的核心，按真实时间跑各种断线、换配置的情况，看有没有一次直连、要等多久。 */
public class ServiceSim {
    static ProxyService service = new ProxyService();
    static final Map<String, AtomicInteger> seen = new ConcurrentHashMap<>();
    static volatile boolean browsing;
    static int id, bad;

    interface Check { boolean ok() throws Exception; }

    static long now() { return System.nanoTime() / 1000000; }

    static long until(Check c, long max) throws Exception {
        long from = now();
        while (!c.ok()) {
            if (now() - from > max) return -1;
            Thread.sleep(10);
        }
        return now() - from;
    }

    static void ok(String what, boolean good, Object more) {
        if (!good) bad++;
        System.out.println((good ? "  ok   " : "  FAIL ") + what + "  " + more);
    }

    static void within(String what, long took, long max) { ok(what, took >= 0 && took <= max, took < 0 ? "一直没等到" : String.format("%.1f 秒", took / 1000.0)); }

    static void send(String action) { service.onStartCommand(new Intent().setAction(action), 0, ++id); }

    static void profile(JSONArray nodes) throws Exception {
        File core = new File(System.getProperty("sim.dir"), "core");
        core.mkdirs();
        Files.write(new File(core, "nodes-a.json").toPath(), nodes.toString().getBytes(StandardCharsets.UTF_8));
        new Prefs(service).put("profiles", new JSONArray().put(new JSONObject().put("id", "a").put("name", "示例")).toString());
    }

    static JSONObject node(String name) { return new JSONObject().put("name", name).put("type", "ss").put("server", "203.0.113.1").put("port", 1); }

    static JSONArray pool(int good, int dead) {
        JSONArray all = new JSONArray();
        for (int i = 0; i < dead; i++) { all.put(node("坏" + i)); Mobile.nodes.put("坏" + i, 0); }
        for (int i = 0; i < good; i++) { all.put(node("好" + i)); Mobile.nodes.put("好" + i, 60 + 40 * i); }
        return all;
    }

    static void exit(String server) { new Prefs(service).put("exit", new JSONObject().put("type", "socks5").put("server", server).put("port", 443).toString()); }

    /** 和界面里换配置、换静态 IP 时做的一样。 */
    static void changed() {
        Pairing.forget();
        if (ProxyService.running) send(ProxyService.RELOAD);
        send(ProxyService.TEST);
    }

    static void pick(String name) { new Prefs(service).put("node", name); if (ProxyService.running) send(ProxyService.SELECT); }

    static void browse(final String... sites) {
        browsing = true;
        Thread t = new Thread(() -> {
            for (int i = 0; browsing; i++) {
                String site = sites[i % sites.length];
                Thread one = new Thread(() -> {
                    try { String how = Mobile.request(site); seen.computeIfAbsent(how, k -> new AtomicInteger()).incrementAndGet(); } catch (Exception e) { e.printStackTrace(System.out); }
                });
                one.setDaemon(true);
                one.start();
                try { Thread.sleep(200); } catch (InterruptedException e) { return; }
            }
        });
        t.setDaemon(true);
        t.start();
    }

    static int direct() { int n = 0; for (String k : seen.keySet()) if (k.startsWith("直连")) n += seen.get(k).get(); return n; }

    static void connect(int good, int dead, long max) throws Exception {
        profile(pool(good, dead));
        exit("203.0.113.42");
        send(ProxyService.START);
        within(good + " 好 " + dead + " 坏，点启动到连上", until(() -> ProxyService.running, max + 30000), max);
        browse("a.example", "b.example", "c.example");
    }

    public static void main(String[] args) throws Exception {
        service.onCreate();
        System.out.println("== " + args[0]);
        switch (args[0]) {
            case "静态IP断开和恢复": {
                connect(3, 30, 4000);
                until(() -> !Pairing.unfinished(), 20000);
                ok("后台补测完，不通的都标出来了", Pairing.find("坏5").delay == Pairing.FAILED && ProxyService.fastest().equals("好0"), "在用 " + ProxyService.fastest());
                Mobile.exit = false;
                within("静态 IP 断开到显示中断", until(() -> ProxyService.broken, 60000), 20000);
                until(() -> ProxyService.problem.contains("静态 IP"), 20000);
                ok("说清了是静态 IP 的问题", ProxyService.problem.contains("连不上静态 IP"), ProxyService.problem);
                Mobile.exit = true;
                within("静态 IP 恢复到显示恢复", until(() -> !ProxyService.broken, 60000), 25000);
                break;
            }
            case "用着的节点断了": {
                connect(3, 30, 4000);
                Thread.sleep(2000);
                Mobile.nodes.put("好0", 0);
                boolean[] wrong = {false};
                long t = until(() -> { wrong[0] |= ProxyService.broken; return "好1".equals(ProxyService.fastest()); }, 60000);
                within("换到别的节点", t, 15000);
                Thread.sleep(500);
                ok("没有误报中断", !wrong[0] && !ProxyService.broken, ProxyService.problem);
                break;
            }
            case "测速时换节点": {
                connect(3, 30, 4000);
                until(() -> !Pairing.unfinished(), 20000);
                send(ProxyService.TEST);
                Thread.sleep(700);
                ok("正在测，界面在转圈", Pairing.busy && Pairing.find("坏1").delay == Pairing.TESTING, Pairing.done.get() + "/33");
                long from = now();
                pick("好2");
                until(() -> Mobile.exitPick.endsWith("好2"), 60000);
                within("点选节点到生效", Mobile.exitPickAt - from, 1000);
                until(() -> !Pairing.busy, 30000);
                ok("测完以后还是选的那个", Mobile.exitPick.endsWith("好2") && !ProxyService.broken, Mobile.exitPick);
                // 正好在换配置。
                Mobile.setupMillis = 800;
                changed();
                Thread.sleep(300);
                pick("好1");
                until(() -> Mobile.exitPick.endsWith("好1"), 5000);
                Thread.sleep(2500);
                ok("换配置的同时选的节点没丢", Mobile.exitPick.endsWith("好1"), Mobile.exitPick);
                break;
            }
            case "启动时换节点": {
                profile(pool(3, 30));
                exit("203.0.113.42");
                send(ProxyService.START);
                Thread.sleep(500);
                pick("好2");
                within("连上", until(() -> ProxyService.running, 30000), 4000);
                within("用上启动时选的节点", until(() -> Mobile.exitPick.endsWith("好2"), 5000), 1000);
                break;
            }
            case "启动时换静态IP": {
                profile(pool(3, 30));
                exit("203.0.113.42");
                send(ProxyService.START);
                Thread.sleep(800);
                exit("203.0.113.77");
                changed();
                within("连上", until(() -> ProxyService.running, 30000), 5000);
                ok("用的是新填的", Mobile.config.toString().contains("203.0.113.77") && !Mobile.config.toString().contains("203.0.113.42"), "");
                break;
            }
            case "换到坏订阅": {
                connect(3, 5, 4000);
                Thread.sleep(1500);
                JSONArray worse = pool(3, 2);
                for (String n : new String[] {"DIRECT", "REJECT", "REJECT-DROP", "PASS", "PASS-RULE", "COMPATIBLE", "GLOBAL"}) worse.put(node(n));
                worse.put(node("甲").put("dialer-proxy", "乙")).put(node("乙").put("dialer-proxy", "甲")).put(node("自己").put("dialer-proxy", "自己")).put(node("两级").put("dialer-proxy", "好0")).put(node("坏类型").put("type", "broken"));
                Mobile.nodes.put("两级", 90);
                profile(worse);
                changed();
                until(() -> Pairing.find("两级") != null && Pairing.find("两级").delay > 0, 20000);
                until(() -> !Pairing.busy, 20000);
                ok("换上了，核心一次都没拒绝", Mobile.rejects.get() == 0 && Pairing.find("DIRECT") == null && Pairing.find("坏类型") == null, Pairing.pairs.size() + " 个节点");
                ok("正常的两级还能用，还走原来那一层", Pairing.find("两级").delay > 0 && Mobile.config.toString().contains("\"dialer-proxy\":\"好0\"}"), Pairing.find("两级").delay);
                ok("绕圈的留着节点，只去掉 dialer-proxy", Pairing.find("甲") != null && Pairing.find("自己") != null, "");
                ok("还在运行", ProxyService.running && !ProxyService.broken, ProxyService.problem + ProxyService.notice);
                break;
            }
            case "核心拒绝新配置": {
                Share.fd = 50;
                connect(3, 5, 4000);
                Thread.sleep(1500);
                Mobile.refuse.set(1);
                send(ProxyService.RELOAD);
                until(() -> Mobile.rejects.get() == 1, 5000);
                within("换回原来的配置", until(() -> !Mobile.fallback, 5000), 500);
                Thread.sleep(300);
                ok("还在运行，有提示", ProxyService.running && !ProxyService.broken && !ProxyService.notice.isEmpty(), ProxyService.notice);
                ok("热点的网卡重新交了一份", Share.renews == 1 && Mobile.hotspotFd == Share.fd, Mobile.hotspotFd);
                ok("那一瞬间漏出去的连接都断开了", Mobile.closes.get() > 0, Mobile.closes.get());
                System.out.println("  说明 核心换成默认配置到换回来之间，直连了 " + direct() + " 次");
                Mobile.refuse.set(1000);
                send(ProxyService.RELOAD);
                within("一直换不回来：全部拦住", until(() -> Mobile.rejects.get() > 1 && !Mobile.fallback && !Mobile.config.has("proxies"), 5000), 1000);
                Thread.sleep(500);
                seen.clear();
                Thread.sleep(3000);
                ok("VPN 还开着，界面显示中断", android.net.VpnService.tun != 0 && ProxyService.running && ProxyService.broken, ProxyService.problem);
                ok("流量全拦住", direct() == 0 && !seen.containsKey("静态 IP"), seen);
                Mobile.refuse.set(0);
                within("能用以后自己恢复", until(() -> !ProxyService.broken, 40000), 25000);
                break;
            }
            case "静态IP读不出来": {
                connect(3, 5, 4000);
                Thread.sleep(1500);
                new Prefs(service).put("exit", "{坏的");
                send(ProxyService.RELOAD);
                Thread.sleep(1500);
                ok("接着用原来的", ProxyService.running && !ProxyService.broken && ProxyService.notice.contains("读不出来"), ProxyService.notice);
                break;
            }
            case "全部不通": {
                Mobile.exit = false;
                profile(pool(3, 30));
                exit("203.0.113.42");
                send(ProxyService.START);
                until(() -> ProxyService.starting, 1000);
                within("全部不通时给出原因", until(() -> !ProxyService.starting, 90000), 25000);
                ok("没有连上，原因对", !ProxyService.running && ProxyService.problem.contains("连不上静态 IP") && android.net.VpnService.tun == 0, ProxyService.problem);
                break;
            }
            case "配对时停止": {
                Mobile.exit = false;
                profile(pool(3, 30));
                exit("203.0.113.42");
                send(ProxyService.START);
                Thread.sleep(1200);
                Mobile.exit = true;
                Pairing.cancelled = true;
                Pairing.hurry();
                send(ProxyService.STOP);
                within("马上停", until(() -> !ProxyService.starting, 5000), 300);
                Thread.sleep(4000);
                ok("过一会儿也没有自己连上", !ProxyService.running && android.net.VpnService.tun == 0 && ProxyService.problem.isEmpty(), ProxyService.problem);
                send(ProxyService.START);
                within("再启动正常", until(() -> ProxyService.running, 9000), 4000);
                break;
            }
            case "单个网站打不开": {
                connect(3, 5, 4000);
                until(() -> !Pairing.unfinished(), 20000);
                browsing = false;
                Thread.sleep(300);
                int before = Mobile.tests.get();
                browse("bad.example", "a.example");
                boolean[] wrong = {false};
                until(() -> { wrong[0] |= ProxyService.broken; return false; }, 32000);
                ok("一直没有显示中断", !wrong[0], ProxyService.problem);
                ok("32 秒里只查了几次线路", Mobile.tests.get() - before <= 3 && Mobile.tests.get() > before, (Mobile.tests.get() - before) + " 次");
                break;
            }
            case "固定的节点断了": {
                new Prefs(service).put("node", "好1");
                connect(3, 30, 4000);
                until(() -> !Pairing.unfinished(), 20000);
                Mobile.nodes.put("好1", 0);
                within("显示中断，不偷偷换别的", until(() -> ProxyService.broken, 60000), 20000);
                ok("说清是哪个节点", ProxyService.problem.contains("好1") && Mobile.exitPick.endsWith("好1"), ProxyService.problem);
                pick("");
                within("改回自动马上恢复", until(() -> !ProxyService.broken, 20000), 1000);
                break;
            }
            case "差不多快的不来回换": {
                connect(2, 0, 4000);
                until(() -> !Pairing.unfinished(), 20000);
                Mobile.nodes.put("好0", 120);
                Pairing.run(null, true);
                ok("只快 20 毫秒，不换", "好0".equals(ProxyService.fastest()) && Pairing.best().name.equals("好1"), ProxyService.fastest());
                int before = Mobile.setups.get();
                send(ProxyService.RELOAD);
                until(() -> Mobile.setups.get() > before, 5000);
                Thread.sleep(300);
                ok("重新下发配置也不换", "好0".equals(ProxyService.fastest()), ProxyService.fastest());
                Mobile.nodes.put("好0", 300);
                Pairing.run(null, true);
                ok("快 200 毫秒，换过去", "好1".equals(ProxyService.fastest()), ProxyService.fastest());
                Mobile.nodes.put("好0", 60);
                Pairing.run(null, true);
                ok("原来那个只快一点点，不换回来", "好1".equals(ProxyService.fastest()), ProxyService.fastest());
                break;
            }
            case "线路慢但还通": {
                connect(1, 3, 4000);
                until(() -> !Pairing.unfinished(), 20000);
                Mobile.nodes.put("好0", 1900);
                browse("bad.example", "a.example");
                boolean[] wrong = {false};
                until(() -> { wrong[0] |= ProxyService.broken; return false; }, 25000);
                ok("一直没有显示中断", !wrong[0], ProxyService.problem);
                break;
            }
            case "换网络": {
                connect(3, 5, 4000);
                until(() -> !Pairing.unfinished(), 20000);
                ConnectivityManager.change(null);
                within("断网马上显示", until(() -> ProxyService.broken, 5000), 500);
                Thread.sleep(3000);
                ok("没网时一直是断网的提示", ProxyService.problem.contains("没有网络"), ProxyService.problem);
                ConnectivityManager.change(new Network());
                within("网络回来后恢复", until(() -> !ProxyService.broken, 30000), 10000);
                break;
            }
            case "热点网段变了": {
                connect(3, 5, 4000);
                Hotspot.net = "192.168.43";
                within("新网段放行", until(() -> Mobile.config.toString().contains("192.168.43.0"), 20000), 8000);
                ok("还在运行", ProxyService.running && !ProxyService.broken, "");
                break;
            }
            default: throw new IllegalArgumentException(args[0]);
        }
        if (browsing) ok("连着的时候一次直连都没有", direct() == 0, seen);
        browsing = false;
        Pairing.cancelled = true;
        Pairing.hurry();
        send(ProxyService.STOP);
        ok("停止", until(() -> !ProxyService.running && android.net.VpnService.tun == 0, 2000) >= 0, "");
        System.out.println(bad == 0 ? "全部通过" : bad + " 项没通过");
        System.exit(bad == 0 ? 0 : 1);
    }
}
