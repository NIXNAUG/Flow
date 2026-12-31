package io.github.nixnaug.flow;

import android.content.Context;
import android.net.ConnectivityManager;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;
import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * 热点设备免设置：连上热点助手（HotspotShell），拿到热点流量的 TUN 交给代理核心，
 * 并确认热点真的走了它。除注明外都在 ProxyService 的 worker 线程上运行。
 */
final class Share {
    static final int UNSUPPORTED = 0, SETUP = 1, STOPPED = 2, READY = 3;

    private static final String TAG = "Flow";
    private static final long CHECK_MILLIS = 3000;
    private static final long RECHECK_MILLIS = 30000;
    private static final long WISH_MILLIS = 45000;

    /** 热点流量已确认进入代理。 */
    static volatile boolean routed;
    /** 出口已备好，开热点即可。 */
    static volatile boolean prepared;
    static volatile String problem = "";
    /** shell 进程还连着，能开关热点。 */
    static volatile boolean linked;
    /** 用户在 App 里点了热点开关，还没有结果。 */
    static final int NONE = 0, OPENING = 1, CLOSING = 2;
    static volatile int wish;

    interface Host {
        /** TUN 有变化，重新下发配置。 */
        boolean reconfigure();
        List<Hotspot> hotspots();
        void changed();
        /** 马上再看一次热点开没开。 */
        void rescan();
    }

    private final Context context;
    private final Handler worker;
    private final Host host;
    private final ConnectivityManager connectivity;
    private final IBinder token = new Binder();

    private boolean active;
    private IHotspotShell shell;
    /** turnOn 来过，正等出口备好。 */
    private boolean asked;
    private String name = "";
    private int coreFd;
    private ConnectivityManager.NetworkCallback hold;
    /** 同一张 TUN 的备份：核心停掉时会关掉它那份，热点关不掉时靠这份继续占着，设备只会断网，不会改走手机流量。 */
    private ParcelFileDescriptor spare;
    private static ConnectivityManager.NetworkCallback leftHold;
    private static ParcelFileDescriptor leftTun;
    private int misses;
    private int restarts;

    Share(Context context, Handler worker, Host host) {
        this.context = context;
        this.worker = worker;
        this.host = host;
        connectivity = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
    }

    /** 任意线程。SETUP：这台手机还没设置过；STOPPED：设置过，助手没在运行，用的时候会自己启动。 */
    static int state(Context c) {
        if (Helper.shell != null) return READY;
        if (!Helper.supported()) return UNSUPPORTED;
        return Helper.paired(c) ? STOPPED : SETUP;
    }

    /** 交给核心的描述符，0 表示没有。 */
    int fd() {
        return coreFd;
    }

    void start() {
        if (active) {
            connect();
            return;
        }
        active = true;
        problem = "";
        dropLeft();
        Helper.listener = helper;
        Helper.wake(context);
        connect();
    }

    void stop() {
        settle();
        if (!active) return;
        active = false;
        Helper.listener = null;
        worker.removeCallbacks(check);
        // 助手停了，热点却还开着：没法替用户关，只能先占住出口。
        boolean stuck = shell == null && prepared && !host.hotspots().isEmpty();
        if (shell != null) {
            try {
                // 先关热点再撤出口，免得连着的设备突然改走手机流量。
                // 助手留着，下次马上能用。
                shell.close(name.isEmpty() ? new int[0] : types());
            } catch (Exception e) {
                Log.w(TAG, "share stop", e);
            }
        }
        if (stuck) {
            leftHold = hold;
            leftTun = spare;
            hold = null;
            spare = null;
        }
        forget();
        link(null);
        problem = stuck ? Lang.t("代理断开了，但热点助手已停，关不掉热点。连着的设备现在上不了网，请到系统设置里关热点",
                "Proxy stopped, but the hotspot helper is not running and cannot turn off the hotspot. Connected devices have no internet; turn off the hotspot in system settings") : "";
        host.changed();
    }

    /** 再次连接时，放掉上次占住的出口。 */
    private void dropLeft() {
        if (leftHold != null) connectivity.unregisterNetworkCallback(leftHold);
        close(leftTun);
        leftHold = null;
        leftTun = null;
    }

    private void link(IHotspotShell to) {
        shell = to;
        linked = to != null;
    }

    private static void close(ParcelFileDescriptor fd) {
        try {
            if (fd != null) fd.close();
        } catch (IOException ignored) {
            // 已经关了。
        }
    }

    /** 换到 Wi-Fi 时调用：重启手机后，助手要等连上 Wi-Fi 才启动得了。 */
    void retry() {
        connect();
    }

    private void connect() {
        if (!active || shell != null || !"auto".equals(new Prefs(context).hotspotMode())) return;
        IHotspotShell ready = Helper.shell;
        if (ready != null) opened(ready);
        else if (state(context) == STOPPED) Helper.start(context);
    }

    private final Helper.Listener helper = new Helper.Listener() {
        @Override public void helperChanged() {
            worker.post(new Runnable() {
                @Override public void run() {
                    if (!active) return;
                    if (shell != null && Helper.shell != shell) {
                        // 网络和 TUN 由本进程撑着，热点照常走代理，只是暂时没法开关。
                        link(null);
                        host.changed();
                    }
                    if (Helper.shell != null) {
                        connect();
                    } else if (wish == OPENING && !Helper.starting && !Helper.problem.isEmpty()) {
                        fail(Helper.problem);
                        host.changed();
                    }
                }
            });
        }
    };

    private void opened(IHotspotShell remote) {
        if (shell != null) return;
        link(remote);
        try {
            if (hold == null) {
                // 自己也请求一份：助手停掉时网络不会被系统回收。
                ConnectivityManager.NetworkCallback callback = new ConnectivityManager.NetworkCallback();
                connectivity.requestNetwork(HotspotShell.request(), callback);
                hold = callback;
            }
            ParcelFileDescriptor tun = shell.open(name, token);
            if (tun != null) {
                name = shell.name();
                nonBlocking(tun);
                close(spare);
                spare = tun.dup();
                // 从这里起归核心所有，核心撤掉监听时会关闭它。
                coreFd = tun.detachFd();
                if (!host.reconfigure()) throw new IOException(Lang.t("配置没有换上", "Config was not applied"));
            }
            prepared = true;
            problem = "";
            misses = restarts = 0;
            recheck(CHECK_MILLIS);
            // 启动过程中助手已经就绪时，turnOn 随后会来开，这里不重复请求。
            if (wish == OPENING && asked) launch();
        } catch (Exception e) {
            Log.w(TAG, "share open", e);
            settle();
            forget();
            problem = Lang.t("免设置没开起来：", "Failed to start auto hotspot: ") + e.getMessage();
        }
        host.changed();
    }

    /** 核心关掉了它那份 TUN：用留着的备份再给它一份，不能拿原来的编号，那可能已经是别的文件了。 */
    void renew() {
        if (coreFd == 0) return;
        coreFd = 0;
        try {
            if (spare != null) coreFd = spare.dup().detachFd();
        } catch (IOException e) {
            Log.w(TAG, "renew", e);
        }
    }

    /** 核心靠非阻塞读才能随时关掉 TUN。系统打开时本来就是，这里只防个别机型改过。 */
    private static void nonBlocking(ParcelFileDescriptor tun) {
        try {
            int flags = Os.fcntlInt(tun.getFileDescriptor(), OsConstants.F_GETFL, 0);
            Os.fcntlInt(tun.getFileDescriptor(), OsConstants.F_SETFL, flags | OsConstants.O_NONBLOCK);
        } catch (ErrnoException e) {
            Log.w(TAG, "non-blocking", e);
        }
    }

    private void forget() {
        close(spare);
        spare = null;
        if (hold != null) connectivity.unregisterNetworkCallback(hold);
        hold = null;
        coreFd = 0;
        name = "";
        prepared = routed = false;
    }

    // ---------- App 里的热点开关 ----------

    /** 出口备好了才开热点，设备一连上就走静态 IP。 */
    void turnOn() {
        wish = OPENING;
        problem = "";
        worker.removeCallbacks(giveUp);
        worker.postDelayed(giveUp, WISH_MILLIS);
        asked = !prepared || shell == null;
        if (!prepared) {
            connect();
        } else if (shell == null) {
            // 助手停过：先接上，接上后 opened 会继续开热点。
            connect();
            if (shell == null && !Helper.starting) fail(Lang.t("热点助手停了，暂时不能在这里开关热点", "Hotspot helper stopped; cannot toggle hotspot here right now"));
        } else {
            launch();
        }
        host.changed();
    }

    void turnOff() {
        problem = "";
        if (!Hotspot.wifi(host.hotspots())) {
            settle();
        } else if (shell == null) {
            fail(Lang.t("热点助手停了，请到系统设置里关热点", "Hotspot helper stopped. Turn off the hotspot in system settings"));
        } else {
            wish = CLOSING;
            worker.removeCallbacks(check);
            worker.removeCallbacks(giveUp);
            worker.postDelayed(giveUp, WISH_MILLIS);
            try {
                shell.stop(new int[] {0});
            } catch (Exception e) {
                Log.w(TAG, "hotspot off", e);
                fail(Lang.t("关不掉热点，请到系统设置里关", "Cannot turn off hotspot. Turn it off in system settings"));
            }
            host.rescan();
        }
        host.changed();
    }

    private void launch() {
        if (Hotspot.wifi(host.hotspots())) {
            // 已经开着，只差确认它走没走代理。
            recheck(0);
            return;
        }
        try {
            String failure = shell.start(0);
            if (!failure.isEmpty()) {
                fail(Lang.t("热点没打开（" + failure + "）。可以到系统设置里手动打开",
                        "Failed to enable hotspot (" + failure + "). You can enable it in system settings"));
                return;
            }
        } catch (Exception e) {
            Log.w(TAG, "hotspot on", e);
            fail(Lang.t("热点没打开：", "Failed to enable hotspot: ") + e.getMessage());
            return;
        }
        host.rescan();
    }

    private void fail(String why) {
        settle();
        problem = why;
    }

    private void settle() {
        wish = NONE;
        asked = false;
        worker.removeCallbacks(giveUp);
    }

    /** 点了开关却一直没有结果。 */
    private final Runnable giveUp = new Runnable() {
        @Override public void run() {
            if (wish == NONE) return;
            boolean opening = wish == OPENING, on = Hotspot.wifi(host.hotspots());
            settle();
            if (problem.isEmpty() && opening != on) {
                problem = opening
                        ? Lang.t("热点没打开，可以到系统设置里手动打开", "Hotspot did not turn on. You can enable it in system settings")
                        : Lang.t("热点还开着，请到系统设置里关", "Hotspot is still on. Turn it off in system settings");
            }
            recheck(0);
            host.changed();
        }
    };

    /** 热点开关有变化。 */
    void hotspotChanged() {
        misses = 0;
        if (host.hotspots().isEmpty()) routed = false;
        if (wish == CLOSING && !Hotspot.wifi(host.hotspots())) settle();
        recheck(CHECK_MILLIS / 2);
    }

    private void recheck(long delay) {
        worker.removeCallbacks(check);
        if (prepared) worker.postDelayed(check, delay);
    }

    private final Runnable check = new Runnable() {
        @Override public void run() {
            if (!active || !prepared || shell == null || host.hotspots().isEmpty() || wish == CLOSING) return;
            try {
                verify();
            } catch (Exception e) {
                Log.w(TAG, "share check", e);
                recheck(RECHECK_MILLIS);
            }
            host.changed();
        }
    };

    private void verify() throws Exception {
        String upstream = shell.upstream();
        if (upstream.equals(name)) {
            routed = true;
            if (wish == OPENING && Hotspot.wifi(host.hotspots())) settle();
            problem = "";
            misses = restarts = 0;
            recheck(RECHECK_MILLIS);
            return;
        }
        routed = false;
        // 刚开热点时系统还在挑出口，空着就多等两轮。
        if (upstream.isEmpty() && ++misses < 3) {
            recheck(CHECK_MILLIS);
            return;
        }
        if (restarts < 2) {
            restarts++;
            problem = Lang.t("热点原先没走代理，正在重启热点", "Hotspot was not routed through proxy; restarting hotspot");
            host.changed();
            String failure = shell.restart(types());
            problem = "";
            if (!failure.isEmpty()) fail(Lang.t("热点已关闭，请在系统设置里重新打开（" + failure + "）",
                    "Hotspot turned off. Re-enable it in system settings (" + failure + ")"));
            misses = 0;
            recheck(CHECK_MILLIS);
            return;
        }
        // 强制走静态 IP：进不了代理就不让用，不能放着它直接走手机流量。
        shell.stop(types());
        fail(Lang.t("热点进不了代理，已经把热点关掉。可以重新打开热点再试一次",
                "Hotspot could not route through proxy and was turned off. Try enabling it again"));
        restarts = 0;
    }

    private int[] types() {
        Set<Integer> set = new TreeSet<Integer>();
        for (Hotspot h : host.hotspots()) set.add(h.type());
        int[] types = new int[set.size()];
        int i = 0;
        for (int type : set) types[i++] = type;
        return types;
    }
}
