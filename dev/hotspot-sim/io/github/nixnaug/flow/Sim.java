package io.github.nixnaug.flow;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Sys;
import android.os.Binder;
import android.os.Handler;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;

/** 热点逻辑：真的 Share 和 HotspotShell，配上假的系统。每一项直接判断对错。 */
public class Sim {
    static List<Hotspot> seen = List.of();
    static boolean usb;
    static Handler h;
    static Share s;
    /** 第几个 App 进程。崩溃的那个留在内存里，什么都看不到、也什么都不做。 */
    static int process;
    static int bad;

    // ---------- 工具 ----------

    static void ok(String what, boolean good) {
        System.out.println((good ? "  ok   " : "  FAIL ") + what + (good ? "" : "   开关=" + Share.wish + " 备好=" + Share.prepared
                + " 走代理=" + Share.routed + " 系统热点=" + Sys.hotspot + " 出口=" + Sys.upstream + " 连着=" + Share.linked + " 提示=" + Share.problem));
        if (!good) bad++;
    }

    static void z(double seconds) throws Exception {
        Thread.sleep((long) (seconds * 1000));
    }

    static void on(Handler h, Runnable r) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        h.post(() -> { try { r.run(); } finally { done.countDown(); } });
        done.await();
    }

    static List<Hotspot> now() {
        List<Hotspot> l = new ArrayList<>();
        if (usb) l.add(new Hotspot("rndis0"));
        if (Sys.hotspot) l.add(new Hotspot());
        return l;
    }

    /** 新的 App 进程：系统和热点助手保持原样。 */
    static void app() {
        Share.prepared = Share.routed = Share.linked = false;
        Share.problem = "";
        Share.wish = Share.NONE;
        ConnectivityManager.holds.clear();
        h = new Handler(null);
        int mine = ++process;
        s = new Share(new Context(), h, new Share.Host() {
            public boolean reconfigure() { return true; }
            public List<Hotspot> hotspots() { return mine == process ? seen : List.of(); }
            public void changed() { }
            public void rescan() { }
        });
        Share me = s;
        Thread watch = new Thread(() -> {
            while (mine == process) {
                try {
                    Thread.sleep(350);
                    if (mine == process && now().size() != seen.size()) on(h, () -> { seen = now(); me.hotspotChanged(); });
                } catch (Exception stop) {
                    return;
                }
            }
        });
        watch.setDaemon(true);
        watch.start();
    }

    static void fresh() {
        Sys.broken = Sys.refuseStart = usb = false;
        Sys.off();
        seen = List.of();
        Helper.shell = null;
        Helper.starting = false;
        Helper.problem = "";
        Helper.paired = Helper.wifi = true;
        Helper.starts = 0;
        app();
    }

    static void crash() throws Exception {
        java.lang.reflect.Field f = Share.class.getDeclaredField("token");
        f.setAccessible(true);
        process++;
        ((Binder) f.get(s)).die();
    }

    static boolean through() {
        return Sys.hotspot && Share.routed && Share.wish == Share.NONE && Sys.upstream.startsWith("testtun");
    }

    // ---------- 各种情况 ----------

    public static void main(String[] a) throws Exception {
        Handler.SPEED = .2;
        Context c = new Context();

        System.out.println("平常用");
        fresh();
        Helper.paired = false;
        ok("没设置过", Share.state(c) == Share.SETUP);
        Helper.paired = true;
        ok("设置过、没运行", Share.state(c) == Share.STOPPED);
        on(h, s::start); z(.8);
        ok("连上代理后助手自己启动", Share.linked && Share.prepared && Helper.starts == 1 && Share.state(c) == Share.READY);
        on(h, s::turnOn); z(2.5);
        ok("点开热点，走代理", through());
        on(h, s::turnOff); z(1.8);
        ok("点关热点", !Sys.hotspot && Share.wish == Share.NONE);
        Sys.on(); z(1.5);
        ok("在系统里打开热点，也走代理", through());
        Sys.off(); z(1); Sys.on(); z(1.5);
        ok("在系统里关掉再开，还是走代理", through());
        on(h, s::stop); z(.5);
        ok("断开代理，热点一起关，助手留着", !Sys.hotspot && Helper.shell != null && !Share.prepared && Sys.nets.size() == 1 && !Sys.prefer);
        z(.8);
        on(h, () -> { Share.wish = Share.OPENING; s.start(); s.turnOn(); }); z(3);
        ok("没连接时直接点开，沿用原来的助手", through() && Helper.starts == 1);
        on(h, s::stop); z(1);
        fresh();
        Sys.on(); z(.5);
        on(h, s::start); z(4);
        ok("热点本来就开着，连上代理后改走代理", through());
        on(h, s::stop); z(.5);
        fresh();
        on(h, () -> { Share.wish = Share.OPENING; s.start(); s.turnOn(); s.stop(); }); z(1.5);
        ok("开到一半断开，不留下热点", !Sys.hotspot && Share.wish == Share.NONE);
        fresh();
        usb = true;
        on(h, s::start); z(.9);
        on(h, s::turnOn); z(2.5);
        boolean opened = through();
        on(h, s::turnOff); z(1.8);
        ok("USB 共享开着，只开关 Wi-Fi 热点", opened && !Sys.hotspot && seen.size() == 1 && seen.get(0).name.equals("rndis0"));
        on(h, s::stop); z(.5);

        System.out.println("助手停了、启动不了");
        fresh();
        on(h, s::start); z(.6);
        on(h, s::turnOn); z(2.5);
        Helper.die(); z(.4);
        ok("开着热点时助手停了：仍走代理", Sys.hotspot && Share.routed && !Share.linked);
        on(h, s::stop); z(.4);
        ok("此时断开：占住出口不漏，并提示去系统里关", Sys.hotspot && Sys.upstream.startsWith("testtun")
                && (Share.problem.contains("系统设置") || Share.problem.contains("system settings")));
        fresh();
        Helper.wifi = false;
        on(h, () -> { Share.wish = Share.OPENING; s.start(); s.turnOn(); }); z(1.5);
        ok("启动不了：说明原因，不开热点", !Sys.hotspot && Share.wish == Share.NONE && Share.problem.contains("Wi-Fi"));
        Helper.wifi = true;
        on(h, s::turnOn); z(3.5);
        ok("连上 Wi-Fi 后再点", through());
        on(h, s::stop); z(1);
        fresh();
        on(h, s::start); z(.8);
        Helper.die(); z(.4);
        on(h, s::turnOn); z(3.5);
        ok("热点没开时助手停了，点开会重新启动它", through() && Helper.starts >= 2);
        on(h, s::stop); z(1);
        fresh();
        Helper.wifi = false;
        on(h, s::start); z(1);
        ok("没点热点时启动不了：不打扰", Share.problem.isEmpty());
        Helper.wifi = true;
        on(h, s::retry); z(1);
        ok("换到 Wi-Fi 后自己接上", Share.linked && Share.prepared);
        on(h, s::stop); z(.5);

        System.out.println("App 崩溃");
        fresh();
        on(h, s::start); z(.6);
        on(h, s::turnOn); z(2.5);
        String up = Sys.upstream;
        crash(); z(.3);
        ok("崩溃期间不漏", up.startsWith("testtun") && up.equals(Sys.upstream));
        app();
        on(h, s::start); z(3);
        ok("马上重启：接着用原来的网络", through() && up.equals(Sys.upstream));
        crash(); z(4);
        ok("一直没回来：热点关掉，系统恢复原样", !Sys.hotspot && !Sys.prefer && Sys.nets.size() == 1);

        System.out.println("机型限制");
        fresh();
        on(h, s::start); z(.6);
        Sys.refuseStart = true;
        on(h, s::turnOn); z(1);
        ok("系统不让开：说明原因", !Sys.hotspot && Share.wish == Share.NONE && !Share.problem.isEmpty());
        Sys.refuseStart = false; Sys.on(); z(1.5);
        ok("用户到系统里打开后照样走代理", through());
        on(h, s::stop); z(.5);
        fresh();
        Sys.broken = true;
        on(h, () -> { s.start(); s.turnOn(); }); z(12);
        ok("不支持的机型：不谎报走代理，说明原因", !Share.routed && Share.wish == Share.NONE && !Share.problem.isEmpty());

        System.out.println(bad == 0 ? "全部通过" : bad + " 项不对");
        System.exit(bad == 0 ? 0 : 1);
    }
}
