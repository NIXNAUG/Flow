package io.github.nixnaug.flow;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.VpnService;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import com.follow.clash.core.mobile.Mobile;
import com.follow.clash.core.mobile.TunHandler;
import java.io.File;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 常驻服务：本机流量走链式代理；热点一开就把代理端口开给连上来的设备，热点关掉就收回。
 * 所有状态变化都在 worker 线程上依次进行。
 */
public class ProxyService extends VpnService {
    static final String START = "io.github.nixnaug.flow.START";
    static final String STOP = "io.github.nixnaug.flow.STOP";
    static final String RELOAD = "io.github.nixnaug.flow.RELOAD";
    /** 开机恢复：没网或配对失败时隔一会儿再试，手动启动则直接报告失败。 */
    static final String RESTORE = "io.github.nixnaug.flow.RESTORE";
    static final String TEST = "io.github.nixnaug.flow.TEST";
    /** 只测一个节点，名字放在 only 里。 */
    static final String TEST_ONE = "io.github.nixnaug.flow.TEST_ONE";
    static final String SELECT = "io.github.nixnaug.flow.SELECT";
    /** 打开手机热点，没连接时先连接。 */
    static final String HOTSPOT_ON = "io.github.nixnaug.flow.HOTSPOT_ON";
    static final String HOTSPOT_OFF = "io.github.nixnaug.flow.HOTSPOT_OFF";
    /** 换了语言，通知跟着换。 */
    static final String NOTE = "io.github.nixnaug.flow.NOTE";

    private static final String TAG = "Flow";
    private static final String CHANNEL = "running";
    private static final int NOTE_ID = 1;
    private static final long SCAN_MILLIS = 4000;
    private static final long CONFIRM_MILLIS = 800;
    private static final long RETRY_MILLIS = 20000;
    private static final long FRESH_MILLIS = 300000;
    private static final long RETRY_MAX_MILLIS = 300000;

    // 给界面看的状态。
    static volatile boolean running;
    static volatile boolean starting;
    static volatile boolean broken;
    static volatile boolean phoneOn;
    static volatile String problem = "";
    static volatile List<Hotspot> hotspots = Collections.emptyList();
    static volatile boolean nameOn;
    /** 连上的时刻（elapsedRealtime）。 */
    static volatile long since;
    static volatile String exitIp = "";
    static volatile boolean exitFailed;
    /** 查到的归属信息，原样交给网页解析；没有就是空串。 */
    static volatile String exitGeo = "";
    /** 上次查完的时刻（elapsedRealtime）。 */
    static volatile long exitAt;
    static volatile boolean exitBusy;
    static volatile String only = "";

    private HandlerThread thread;
    private Handler worker;
    private Prefs prefs;
    private ConnectivityManager connectivity;
    private Network network;
    private String sentDns = "";
    private String pendingKey = "";
    private boolean watching;
    private boolean retrying;
    private int retries;
    /** 核心里有我们下发的节点。 */
    private boolean applied;
    private Share share;
    private LocalName localName;
    private WifiManager.MulticastLock multicast;

    static void send(Context c, String action) {
        Intent intent = new Intent(c, ProxyService.class).setAction(action);
        boolean light = STOP.equals(action) || TEST.equals(action) || TEST_ONE.equals(action) || SELECT.equals(action) || HOTSPOT_OFF.equals(action)
                || NOTE.equals(action);
        if (light) c.startService(intent);
        else c.startForegroundService(intent);
    }

    @Override public void onCreate() {
        super.onCreate();
        prefs = new Prefs(this);
        connectivity = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        thread = new HandlerThread("proxy");
        thread.start();
        worker = new Handler(thread.getLooper());
        share = new Share(this, worker, shareHost);
        Helper.wake(this);
    }

    @Override public int onStartCommand(Intent intent, int flags, final int startId) {
        // 没有 action 是系统在进程被杀后拉起；android.net.VpnService 是「始终开启的 VPN」。
        final String action = intent == null || intent.getAction() == null ? RESTORE : intent.getAction();
        if (STOP.equals(action)) {
            prefs.put("wanted", false);
            Pairing.cancelled = true;
            worker.removeCallbacks(retry);
            worker.post(new Runnable() {
                @Override public void run() {
                    shutdown();
                    problem = "";
                    stopSelf(startId);
                }
            });
            return START_NOT_STICKY;
        }
        if (NOTE.equals(action)) {
            worker.post(new Runnable() {
                @Override public void run() {
                    if (running) note();
                    else if (!retrying) stopSelf(startId);
                }
            });
            return running || starting ? START_STICKY : START_NOT_STICKY;
        }
        // 在主线程按先后顺序设置：紧跟着的「停止」一定能取消这一次。
        Pairing.cancelled = false;
        if (SELECT.equals(action)) {
            worker.post(new Runnable() {
                @Override public void run() {
                    if (running) select();
                    else stopSelf(startId);
                }
            });
            return running || starting ? START_STICKY : START_NOT_STICKY;
        }
        if (HOTSPOT_OFF.equals(action)) {
            worker.post(new Runnable() {
                @Override public void run() {
                    if (running) share.turnOff();
                    else if (!retrying) stopSelf(startId);
                }
            });
            return running || starting ? START_STICKY : START_NOT_STICKY;
        }
        if (TEST.equals(action) || TEST_ONE.equals(action)) {
            final Pairing.Pair one = TEST_ONE.equals(action) ? Pairing.find(only) : null;
            worker.post(new Runnable() {
                @Override public void run() {
                    if (one == null) test();
                    else testOne(one);
                    if (!running) {
                        idle();
                        stopSelf(startId);
                    }
                }
            });
            return running || starting ? START_STICKY : START_NOT_STICKY;
        }
        if (!foreground()) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        final boolean hotspot = HOTSPOT_ON.equals(action);
        // 先记下，配对的时候界面就能显示「正在打开热点」。停止会清掉它。
        if (hotspot) Share.wish = Share.OPENING;
        final boolean restore = !START.equals(action) && !RELOAD.equals(action) && !hotspot;
        // 系统设置里开了「始终开启的 VPN」，等于一直要求连着。
        if (SERVICE_INTERFACE.equals(action)) prefs.put("wanted", true);
        worker.post(new Runnable() {
            @Override public void run() {
                if (running) {
                    if (hotspot) share.turnOn();
                    else if (!reload()) stopSelf(startId);
                    return;
                }
                // 上一次连接刚失败或被停止，不再为了热点自动重来。
                if (hotspot && Share.wish != Share.OPENING) {
                    if (!retrying) stopSelf(startId);
                    return;
                }
                retrying = restore;
                retries = 0;
                if (start()) {
                    if (hotspot) share.turnOn();
                } else if (!again()) {
                    stopSelf(startId);
                }
            }
        });
        return START_STICKY;
    }

    /** 间隔逐渐拉长到 5 分钟，直到连上或用户点停止。 */
    private boolean again() {
        if (!retrying || !prefs.wanted()) return false;
        foreground();
        worker.removeCallbacks(retry);
        worker.postDelayed(retry, Math.min(RETRY_MAX_MILLIS, RETRY_MILLIS << Math.min(retries++, 4)));
        return true;
    }

    private final Runnable retry = new Runnable() {
        @Override public void run() {
            if (!running && !start() && !again()) stopSelf();
        }
    };

    // ---------- 启动 / 停止（worker 线程） ----------

    private boolean start() {
        starting = true;
        broken = false;
        problem = "";
        try {
            foreground();
            Core.init(this);
            network = connectivity.getActiveNetwork();
            if (network != null) sendDns(connectivity.getLinkProperties(network));
            hotspots = Hotspot.find(connectivity);
            pendingKey = Hotspot.key(hotspots);
            configure();
            // 先配对再接管流量：一个都配不上就不连接，手机和热点都不动。
            pair();
            Mobile.startListener();
            running = true;
            since = SystemClock.elapsedRealtime();
            exitIp = "";
            exitGeo = "";
            exitFailed = false;
            startPhone();
            serveName();
            watch();
            share.start();
            note();
            worker.postDelayed(freshen, FRESH_MILLIS / 5);
            return true;
        } catch (Throwable e) {
            Log.w(TAG, "start", e);
            // 连核心装不进来这类错误也要显示出来，不能让 App 直接闪退。
            shutdown();
            problem = Pairing.cancelled ? "" : Lang.t("没有连接。", "Not connected. ") + message(e);
            return false;
        } finally {
            starting = false;
        }
    }

    private void pair() throws Exception {
        int good = Pairing.run();
        if (Pairing.cancelled) throw new InterruptedException(Lang.t("已取消", "Cancelled"));
        if (good == 0) throw new IllegalStateException(Pairing.diagnose());
        String fixed = prefs.node();
        Pairing.Pair chosen = fixed.isEmpty() ? null : Pairing.find(fixed);
        if (chosen != null && chosen.delay <= 0) {
            throw new IllegalStateException(Lang.t("你固定的节点「" + fixed + "」不通。可以换一个，或改回自动择优",
                    "Pinned node \"" + fixed + "\" is unreachable. Pick another or switch back to Auto"));
        }
    }

    /** 重新配对。运行中失败也不断开：断开等于让流量改走直连，此时核心会挡住流量直到恢复。 */
    private void test() {
        try {
            if (!running) {
                Core.init(this);
                Network now = connectivity.getActiveNetwork();
                if (now != null) sendDns(connectivity.getLinkProperties(now));
                configure();
            }
            int good = Pairing.run();
            if (Pairing.cancelled) return;
            String fixed = prefs.node();
            Pairing.Pair chosen = fixed.isEmpty() ? null : Pairing.find(fixed);
            boolean ok = good > 0 && (chosen == null || chosen.delay > 0);
            if (running) {
                boolean wasBroken = broken;
                broken = !ok;
                if (ok) {
                    problem = "";
                    worker.removeCallbacks(retest);
                    if (wasBroken && (exitIp.isEmpty() || exitFailed)) {
                        exitIp = "";
                        exitGeo = "";
                        exitFailed = false;
                    }
                } else {
                    problem = good == 0
                            ? Lang.t("链路断了，正在挡住流量等它恢复。", "Connection dropped. Blocking traffic until it recovers. ") + Pairing.diagnose()
                            : Lang.t("你固定的节点「" + fixed + "」断了，正在挡住流量。可以换一个，或改回自动择优",
                                    "Pinned node \"" + fixed + "\" dropped. Blocking traffic. Pick another or switch back to Auto");
                    worker.removeCallbacks(retest);
                    worker.postDelayed(retest, RETRY_MILLIS);
                }
            } else {
                problem = good > 0 ? "" : Pairing.diagnose();
            }
        } catch (Throwable e) {
            Log.w(TAG, "test", e);
            problem = message(e);
            if (running && broken) {
                worker.removeCallbacks(retest);
                worker.postDelayed(retest, RETRY_MILLIS);
            }
        }
        note();
    }

    private void testOne(Pairing.Pair asked) {
        try {
            if (!running) {
                Core.init(this);
                Network now = connectivity.getActiveNetwork();
                if (now != null) sendDns(connectivity.getLinkProperties(now));
                configure();
            }
            Pairing.Pair pair = Pairing.find(asked.name);
            if (pair != null) {
                Pairing.one(pair);
                if (running) {
                    String fixed = prefs.node();
                    if (fixed.equals(pair.name)) {
                        boolean wasBroken = broken;
                        broken = pair.delay <= 0;
                        if (!broken) {
                            problem = "";
                            worker.removeCallbacks(retest);
                            if (wasBroken && (exitIp.isEmpty() || exitFailed)) {
                                exitIp = "";
                                exitGeo = "";
                                exitFailed = false;
                            }
                        } else {
                            problem = Lang.t("你固定的节点「" + fixed + "」断了，正在挡住流量。可以换一个，或改回自动择优",
                                    "Pinned node \"" + fixed + "\" dropped. Blocking traffic. Pick another or switch back to Auto");
                            worker.removeCallbacks(retest);
                            worker.postDelayed(retest, RETRY_MILLIS);
                        }
                        note();
                    } else if (fixed.isEmpty() && pair.delay > 0 && broken) {
                        broken = false;
                        problem = "";
                        worker.removeCallbacks(retest);
                        if (exitIp.isEmpty() || exitFailed) {
                            exitIp = "";
                            exitGeo = "";
                            exitFailed = false;
                        }
                        note();
                    }
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "test one", e);
            problem = message(e);
        }
    }

    private final Runnable retest = new Runnable() {
        @Override public void run() {
            if (running) test();
        }
    };

    /** 打开 App 时，以及亮屏期间隔一阵子：重测一遍，一直用最低的。熄屏时系统会限制网络，测出来不准，所以不测。 */
    private final Runnable freshen = new Runnable() {
        @Override public void run() {
            if (!running) return;
            worker.removeCallbacks(freshen);
            worker.postDelayed(freshen, FRESH_MILLIS / 5);
            boolean awake = ((PowerManager) getSystemService(POWER_SERVICE)).isInteractive();
            if (awake && !broken && Share.wish == Share.NONE && System.currentTimeMillis() - Pairing.tested > FRESH_MILLIS) test();
        }
    };

    /** 设置改了：重新生成配置，并补上没生效的部分。 */
    private boolean reload() {
        problem = "";
        try {
            configure();
        } catch (Exception e) {
            // 核心拒绝新配置时会换成一份空配置，此时继续运行只会让人以为代理还在。
            Log.w(TAG, "reload", e);
            shutdown();
            problem = Lang.t("配置有误，已停止：", "Invalid config, stopped: ") + message(e);
            return false;
        }
        startPhone();
        share.start();
        note();
        return true;
    }

    private void shutdown() {
        unwatch();
        closeName();
        worker.removeCallbacks(retest);
        worker.removeCallbacks(freshen);
        // 顺序不能反：热点先关掉、出口先撤掉，再停核心。
        share.stop();
        idle();
        try {
            Mobile.stopTun();
            Mobile.stopListener();
        } catch (Throwable e) {
            Log.w(TAG, "stop", e);
        }
        phoneOn = false;
        running = false;
        broken = false;
        exitIp = "";
        exitGeo = "";
        exitFailed = false;
        hotspots = Collections.emptyList();
        stopForeground(true);
    }

    /** 让核心放下节点和热点 TUN，不在后台继续测速。 */
    private void idle() {
        if (!applied) return;
        try {
            apply(ChainConfig.idle(), new JSONObject());
        } catch (Exception e) {
            Log.w(TAG, "idle", e);
        }
        applied = false;
    }

    /** 换节点：已有的连接断开重连，马上生效。 */
    private void select() {
        try {
            String node = prefs.node();
            Core.call("proxy.select", new JSONObject().put("group-name", ChainConfig.EXIT)
                    .put("proxy-name", node.isEmpty() ? ChainConfig.AUTO : Pairing.target(node)), 10);
            Core.call("connection.closeAll", null, 10);
            exitIp = "";
            exitGeo = "";
            exitFailed = false;
            if (broken && network != null) {
                Pairing.Pair chosen = node.isEmpty() ? Pairing.best() : Pairing.find(node);
                if (chosen != null && chosen.delay > 0) {
                    broken = false;
                    problem = "";
                    worker.removeCallbacks(retest);
                    note();
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "select", e);
            problem = Lang.t("换节点失败：", "Failed to switch node: ") + message(e);
        }
    }

    /**
     * 查对外 IP 和归属地。慢，不要在主线程或 worker 上调用。
     * quiet 是到点自动刷新：偶尔查不到就留着上次的，不改成「查不到」。
     */
    static void findExit(boolean quiet) {
        String geo = "";
        String found = Lang.t("查不到，点这里重试", "Unavailable, tap to retry");
        boolean failed = true;
        try {
            JSONObject r = (JSONObject) Core.call("probe.outboundIp", new JSONObject()
                    .put("proxy-name", ChainConfig.EXIT)
                    // 按顺序问，前面的没及时回答才问后面的。最后一个只给 IP。
                    .put("urls", new JSONArray().put("https://api.ip.sb/geoip").put("https://ipwho.is/")
                            .put("https://ipapi.co/json/").put("https://ipinfo.io/json").put("https://api.ipify.org"))
                    .put("timeout", 15000), 25);
            String body = r == null ? "" : r.optString("body", "").trim();
            if (body.startsWith("{")) {
                geo = body;
                body = new JSONObject(body).optString("ip");
            }
            if (!body.isEmpty() && body.length() < 64) {
                found = body;
                failed = false;
            }
        } catch (Exception e) {
            Log.w(TAG, "exit", e);
        }
        if (running && !(failed && quiet && !exitIp.isEmpty())) {
            // 这次只问到 IP，而 IP 没变，归属信息就沿用上次的。
            if (geo.isEmpty() && !failed && found.equals(exitIp)) geo = exitGeo;
            exitGeo = geo;
            exitIp = found;
            exitFailed = failed;
        }
        exitAt = android.os.SystemClock.elapsedRealtime();
        exitBusy = false;
    }

    private void configure() throws Exception {
        JSONArray nodes = Nodes.load(this);
        if (nodes.length() == 0) throw new IllegalStateException(Lang.t("还没有机场节点，请先到「配置」里添加", "No proxy nodes yet. Add one in Config first"));
        String best = fastest();
        if (best != null) prefs.put("best", best);
        else best = getSharedPreferences("settings", MODE_PRIVATE).getString("best", "");
        nodes = ChainConfig.preferFirst(nodes, best);
        Pairing.load(nodes);

        ChainConfig config = new ChainConfig();
        config.exit = prefs.exit();
        Pairing.chained = config.exit != null;
        config.hotspotFd = share.fd();
        for (Hotspot h : hotspots) config.hotspotSubnets.add(h.subnet());
        JSONObject built = config.build(nodes);

        String pick = ChainConfig.AUTO;
        for (int i = 0; i < nodes.length(); i++) {
            String name = nodes.getJSONObject(i).getString("name");
            if (name.equals(prefs.node())) pick = Pairing.target(name);
        }
        applied = true;
        JSONObject selected = new JSONObject().put(ChainConfig.EXIT, pick);
        // 重新下发后核心会忘掉测过的延时，把列表里最低的那个一起告诉它。
        Pairing.Pair lowest = Pairing.best();
        if (lowest != null) selected.put(ChainConfig.AUTO, Pairing.target(lowest.name));
        apply(built, selected);
    }

    private void apply(JSONObject config, JSONObject selected) throws Exception {
        Core.write(new File(Core.home(this), "config.yaml"), ChainConfig.toYaml(config).getBytes("UTF-8"));
        Core.call("config.setup", new JSONObject()
                .put("selected-map", selected)
                .put("options", new JSONObject().put("test-url", ChainConfig.TEST_URL)
                        .put("skip-cert-verify", false).put("delay-test-timeout", 5000)), 60);
    }

    /** 当前自动选中的机场节点；没在运行时为 null。 */
    static String fastest() {
        if (!running) return null;
        try {
            JSONObject list = (JSONObject) Core.call("proxy.list", null, 10);
            JSONObject auto = list.getJSONObject("proxies").optJSONObject(ChainConfig.AUTO);
            String now = auto == null ? "" : auto.optString("now", "");
            if (now.startsWith(ChainConfig.COPY_PREFIX)) return now.substring(ChainConfig.COPY_PREFIX.length());
            return Pairing.chained || now.isEmpty() ? null : now;
        } catch (Exception e) {
            return null;
        }
    }

    private final Share.Host shareHost = new Share.Host() {
        @Override public boolean reconfigure() {
            if (!running) return true;
            if (reload()) return true;
            stopSelf();
            return false;
        }

        @Override public List<Hotspot> hotspots() {
            return hotspots;
        }

        @Override public void changed() {
            note();
        }

        @Override public void rescan() {
            if (watching) ProxyService.this.rescan(CONFIRM_MILLIS);
        }
    };

    // ---------- 本机代理 ----------

    private void startPhone() {
        if (!prefs.tun()) {
            if (phoneOn) stopPhone();
            return;
        }
        if (phoneOn) return;
        try {
            if (VpnService.prepare(this) != null) {
                problem = Lang.t("手机本机没有走" + prefs.exitWord() + "：没有 VPN 授权。请先停止，再点启动，并选「确定」允许",
                        "Device traffic is not routed via " + prefs.exitWord() + ": missing VPN permission. Stop, tap Start again, and allow VPN");
                return;
            }
            Builder builder = new Builder()
                    .setSession(getString(R.string.app_name))
                    .setMtu(9000)
                    .setBlocking(false)
                    .addAddress("198.18.0.1", 30)
                    .addRoute("0.0.0.0", 0)
                    .addDnsServer("198.18.0.2")
                    // 自己不进隧道，核心拨号、应答热点设备都走真实网络。
                    .addDisallowedApplication(getPackageName())
                    .setConfigureIntent(open());
            String address = "198.18.0.1/30";
            try {
                // 接管 IPv6，避免它绕过代理。
                builder.addAddress("fdfe:dcba:9876::1", 126).addRoute("::", 0);
                address += ",fdfe:dcba:9876::1/126";
            } catch (IllegalArgumentException noIpv6) {
                Log.i(TAG, "no IPv6 in this VPN");
            }
            if (Build.VERSION.SDK_INT >= 29) builder.setMetered(false);
            ParcelFileDescriptor tun = builder.establish();
            if (tun == null) throw new IllegalStateException(Lang.t("系统拒绝建立 VPN", "System refused to create VPN"));
            // 描述符从这里起归核心所有。
            phoneOn = Mobile.startTun(tun.detachFd(), handler, "mips", address, "0.0.0.0", "{\"mtu\":9000}");
            if (!phoneOn) throw new IllegalStateException(Lang.t("核心没有接管隧道", "Core failed to attach tunnel"));
        } catch (Exception e) {
            Log.w(TAG, "phone", e);
            problem = Lang.t("手机本机没有走" + prefs.exitWord() + "：", "Device traffic is not routed via " + prefs.exitWord() + ": ") + message(e);
            Mobile.startListener();
        }
    }

    private void stopPhone() {
        // 核心停隧道时会连监听一起停，热点还要用，所以重新打开。
        Mobile.stopTun();
        phoneOn = false;
        if (running) Mobile.startListener();
    }

    private final TunHandler handler = new TunHandler() {
        @Override public boolean protect(int fd) {
            return ProxyService.this.protect(fd);
        }

        @Override public int resolveUid(int protocol, String source, String target) {
            return -1;
        }

        @Override public String resolvePackage(int uid) {
            return "";
        }
    };

    /** 别的 VPN 抢走了位置：本机代理停掉，热点代理继续。 */
    @Override public void onRevoke() {
        worker.post(new Runnable() {
            @Override public void run() {
                if (!running) return;
                stopPhone();
                problem = Lang.t("手机的 VPN 被其他应用占用，本机没有走" + prefs.exitWord() + "。关掉那个 VPN，再重新启动这里",
                        "Another VPN took over; device traffic is not routed via " + prefs.exitWord() + ". Turn off the other VPN and restart Flow");
                note();
            }
        });
    }

    // ---------- 网络和热点变化 ----------

    private void watch() {
        if (watching) return;
        watching = true;
        connectivity.registerDefaultNetworkCallback(networkCallback, worker);
        IntentFilter filter = new IntentFilter("android.net.wifi.WIFI_AP_STATE_CHANGED");
        filter.addAction("android.net.conn.TETHER_STATE_CHANGED");
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(tetherReceiver, filter, null, worker, RECEIVER_EXPORTED);
        else registerReceiver(tetherReceiver, filter, null, worker);
        worker.postDelayed(scan, SCAN_MILLIS);
    }

    private void unwatch() {
        if (!watching) return;
        watching = false;
        connectivity.unregisterNetworkCallback(networkCallback);
        unregisterReceiver(tetherReceiver);
        worker.removeCallbacks(scan);
    }

    private final ConnectivityManager.NetworkCallback networkCallback = new ConnectivityManager.NetworkCallback() {
        @Override public void onAvailable(Network available) {
            if (!watching || available.equals(network)) return;
            boolean moved = network != null || broken;
            network = available;
            if (moved) {
                // 换了网络或断网恢复，各节点快慢跟着变，重新配对。
                Mobile.resetNetwork();
                worker.removeCallbacks(retest);
                worker.postDelayed(retest, SCAN_MILLIS);
            }
            rescan(CONFIRM_MILLIS);
            share.retry();
        }

        @Override public void onLost(Network lost) {
            if (!watching || !lost.equals(network)) return;
            network = null;
            broken = true;
            problem = Lang.t("手机没有网络，正在挡住流量等网络恢复", "No network connection. Blocking traffic until network returns");
            worker.removeCallbacks(retest);
            note();
        }

        @Override public void onLinkPropertiesChanged(Network changed, LinkProperties link) {
            if (watching && changed.equals(network)) sendDns(link);
        }
    };

    private final BroadcastReceiver tetherReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (watching) rescan(CONFIRM_MILLIS);
        }
    };

    private void rescan(long delay) {
        worker.removeCallbacks(scan);
        worker.postDelayed(scan, delay);
    }

    private final Runnable scan = new Runnable() {
        @Override public void run() {
            if (!watching) return;
            List<Hotspot> found = Hotspot.find(connectivity);
            String key = Hotspot.key(found);
            if (key.equals(Hotspot.key(hotspots))) {
                pendingKey = key;
                rescan(SCAN_MILLIS);
            } else if (!key.equals(pendingKey)) {
                // Wi-Fi 刚连上的一瞬间看着像热点，连续两次一样才算数。
                pendingKey = key;
                rescan(CONFIRM_MILLIS);
            } else {
                hotspots = found;
                if (reload()) {
                    serveName();
                    share.hotspotChanged();
                    rescan(SCAN_MILLIS);
                } else {
                    stopSelf();
                }
            }
        }
    };

    private void sendDns(LinkProperties link) {
        if (link == null) return;
        StringBuilder sb = new StringBuilder();
        for (InetAddress dns : link.getDnsServers()) {
            if (dns.isLinkLocalAddress()) continue;
            if (sb.length() > 0) sb.append(',');
            if (dns instanceof Inet6Address) sb.append('[').append(dns.getHostAddress()).append("]:53");
            else sb.append(dns.getHostAddress()).append(":53");
        }
        String value = sb.toString();
        if (value.isEmpty() || value.equals(sentDns)) return;
        sentDns = value;
        Mobile.updateDns(value);
    }

    // ---------- flow.local ----------

    private void serveName() {
        closeName();
        if (hotspots.isEmpty()) return;
        List<LocalName.Link> links = new ArrayList<LocalName.Link>();
        for (Hotspot h : hotspots) links.add(new LocalName.Link(h.name, h.address.getAddress(), h.prefix));
        try {
            WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            multicast = wifi.createMulticastLock(TAG);
            multicast.acquire();
            localName = new LocalName(links);
            localName.start();
            nameOn = true;
        } catch (Exception e) {
            // 名字只是方便记，IP 照样能用。
            Log.w(TAG, "name", e);
            closeName();
        }
    }

    private void closeName() {
        nameOn = false;
        if (localName != null) localName.close();
        localName = null;
        if (multicast != null && multicast.isHeld()) multicast.release();
        multicast = null;
    }

    // ---------- 通知 ----------

    private PendingIntent open() {
        return PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
    }

    private Notification notification() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        NotificationChannel channel = new NotificationChannel(CHANNEL, Lang.t("运行状态", "Status"), NotificationManager.IMPORTANCE_LOW);
        channel.setShowBadge(false);
        nm.createNotificationChannel(channel);
        String exit = prefs.exitWord();
        String host = nameOn ? LocalName.NAME : (hotspots.isEmpty() ? "" : hotspots.get(0).host());
        String text = !running ? (retrying && !starting ? Lang.t("没连上，稍后再试", "Not connected, retrying later") : Lang.t("正在测延时", "Testing latency"))
                : broken ? Lang.t("链路中断，正在挡住流量", "Connection dropped, blocking traffic")
                : hotspots.isEmpty() ? (!prefs.tun() ? Lang.t("虚拟网卡已关，本机代理 127.0.0.1:", "Virtual adapter off. Local proxy 127.0.0.1:") + ChainConfig.PORT : phoneOn ? Lang.t("手机流量全部走" + exit, "All device traffic via " + exit) : Lang.t("手机本机没有走" + exit, "Device traffic not routed via " + exit))
                : Share.routed ? (prefs.tun() ? Lang.t("手机和热点设备全部走" + exit, "Device & hotspot traffic via " + exit)
                        : Lang.t("热点设备全部走" + exit, "Hotspot traffic via " + exit))
                : !Share.problem.isEmpty() ? Share.problem
                : (prefs.hotspotMode().equals("manual")
                        ? Lang.t("热点设备填代理 ", "Set hotspot HTTP proxy ")
                        : Lang.t("⚠ 热点设备没有走" + exit + "。可手动填代理 ", "⚠ Hotspot not routed via " + exit + ". Manual proxy: "))
                    + host + ":" + ChainConfig.PORT;
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, ProxyService.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.status_ring)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(text)
                .setContentIntent(open())
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, Lang.t("停止", "Stop"), stop).build())
                .build();
    }

    private void note() {
        if (running) ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(NOTE_ID, notification());
    }

    private boolean foreground() {
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTE_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(NOTE_ID, notification());
            }
            return true;
        } catch (RuntimeException e) {
            Log.w(TAG, "foreground", e);
            problem = Lang.t("系统不允许在后台启动，请打开 App 启动，并允许忽略电池优化",
                    "Background start blocked by system. Open Flow to start and allow unrestricted battery usage");
            return false;
        }
    }

    @Override public void onDestroy() {
        worker.post(new Runnable() {
            @Override public void run() {
                if (running) shutdown();
                thread.quitSafely();
            }
        });
        super.onDestroy();
    }

    private static String message(Throwable e) {
        return e.getMessage() == null ? e.toString() : e.getMessage();
    }
}
