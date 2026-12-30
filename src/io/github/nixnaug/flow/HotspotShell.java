package io.github.nixnaug.flow;

import android.content.Context;
import android.content.ContextWrapper;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

/**
 * 让热点设备不用设置代理的关键：运行在 shell 进程里（uid 2000），不需要 root。
 * 这个进程由自带的热点助手（ShellMain）或 Shizuku 启动，两边共用这一份代码。
 *
 * 安卓不让热点流量进 VPN，但系统自带一个测试用的开关：热点可以优先走「测试网络」。
 * shell 有权建测试网络、有权打开这个开关。于是建一张测试网络，热点流量就全部进入它的
 * TUN，再把 TUN 交给 App 里的代理核心。安卓 13 起自带这个开关，更早的看系统组件版本。
 *
 * 做法参考了 Shizzi（MIT）和 v2rayNG #5903（GPL-3.0）。
 */
public class HotspotShell extends IHotspotShell.Stub {
    private static final String TAG = "FlowShell";
    private static final String SHELL = "com.android.shell";
    private static final String PREFIX = "testtun";
    private static final int TRANSPORT_TEST = 7;
    private static final int TYPE_WIFI = 0;
    /** App 意外退出后先断网等它回来，过了这么久还没回来就关掉热点并收场。 */
    private static final long ORPHAN_MILLIS = 120000;

    private final Context context;
    private final ConnectivityManager connectivity;
    private final Handler handler;

    private Object tunInterface;
    private ParcelFileDescriptor tun;
    private String name = "";
    private ConnectivityManager.NetworkCallback hold;
    private IBinder client;
    /** 给哪个用户服务，ShellMain 填。 */
    int user;

    /** ShellMain 和旧版 Shizuku 用无参构造。 */
    public HotspotShell() throws Exception {
        this(systemContext());
    }

    public HotspotShell(Context app) throws Exception {
        context = shellContext(app);
        connectivity = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        HandlerThread thread = new HandlerThread("hotspot-shell");
        thread.start();
        handler = new Handler(thread.getLooper());
    }

    @Override public void destroy() {
        try {
            // 热点还在用时被换掉（App 更新、授权被收回）：先关热点，不让设备改走手机流量。
            if (!name().isEmpty()) close(new int[] {0, 1, 2});
        } finally {
            System.exit(0);
        }
    }

    @Override public void relaunch() {
        try {
            new ProcessBuilder("/system/bin/sh", "-c", Helper.launch(user)).start();
        } catch (java.io.IOException e) {
            Log.w(TAG, "relaunch", e);
        }
        destroy();
    }

    Context context() {
        return context;
    }

    @Override public synchronized String name() {
        return name;
    }

    @Override public synchronized ParcelFileDescriptor open(String current, IBinder app) {
        try {
            watch(app);
            if (tun != null && find(name) != null) {
                // App 重启过，把还在用的那张网络再给它一次。
                return name.equals(current) ? null : tun.dup();
            }
            release();
            prefer(true);
            if (current != null && !current.isEmpty() && find(current) != null) {
                name = current;
                keep();
                return null;
            }
            sweep();
            keep();
            create();
            return tun.dup();
        } catch (Throwable e) {
            Throwable cause = unwrap(e);
            Log.w(TAG, "open", cause);
            watch(null);
            release();
            if (cause instanceof NoSuchMethodException || cause instanceof ClassNotFoundException) {
                throw new IllegalStateException(Lang.t("这台手机的系统没有所需接口（一般要安卓 13 以上）",
                        "Required system API is unavailable on this device (usually requires Android 13+)"));
            }
            throw new IllegalStateException(text(cause));
        }
    }

    private void create() throws Exception {
        Object manager = service("test_network");
        LinkAddress[] addresses = (LinkAddress[]) Array.newInstance(LinkAddress.class, 1);
        Constructor<LinkAddress> link = LinkAddress.class.getDeclaredConstructor(InetAddress.class, int.class);
        link.setAccessible(true);
        addresses[0] = link.newInstance(InetAddress.getByName(ChainConfig.HOTSPOT_IP), ChainConfig.HOTSPOT_PREFIX);
        try {
            tunInterface = manager.getClass().getMethod("createTunInterface", LinkAddress[].class)
                    .invoke(manager, new Object[] {addresses});
        } catch (NoSuchMethodException other) {
            tunInterface = manager.getClass().getMethod("createTunInterface", java.util.Collection.class)
                    .invoke(manager, java.util.Arrays.asList(addresses));
        }
        tun = (ParcelFileDescriptor) tunInterface.getClass().getMethod("getFileDescriptor").invoke(tunInterface);
        name = (String) tunInterface.getClass().getMethod("getInterfaceName").invoke(tunInterface);

        LinkProperties link2 = new LinkProperties();
        link2.setInterfaceName(name);
        link2.setDnsServers(java.util.Collections.singletonList(InetAddress.getByName(ChainConfig.HOTSPOT_DNS)));
        // 网络的寿命挂在系统自己身上：本进程或 App 突然没了，热点不会立刻改走手机流量。
        IBinder token = (IBinder) Class.forName("android.os.ServiceManager")
                .getMethod("getService", String.class).invoke(null, Context.CONNECTIVITY_SERVICE);
        manager.getClass().getMethod("setupTestNetwork", LinkProperties.class, boolean.class, IBinder.class)
                .invoke(manager, link2, true, token);
        for (int i = 0; i < 100; i++) {
            if (find(name) != null) return;
            Thread.sleep(100);
        }
        throw new IllegalStateException(Lang.t("系统没有接受热点出口网络", "System did not accept the hotspot routing network"));
    }

    @Override public String upstream() {
        try {
            for (String line : dump().split("\n")) {
                String t = line.trim();
                if (!t.startsWith("Current upstream interface(s):")) continue;
                int from = t.indexOf('['), to = t.lastIndexOf(']');
                return from < 0 || to < from ? "" : t.substring(from + 1, to).trim();
            }
        } catch (Exception e) {
            Log.w(TAG, "upstream", e);
        }
        return "";
    }

    @Override public synchronized String restart(int[] types) {
        try {
            turnOff(types);
            StringBuilder problems = new StringBuilder();
            for (int type : types) {
                String problem = launch(type);
                if (!problem.isEmpty()) problems.append(problem);
            }
            return problems.toString();
        } catch (Throwable e) {
            Log.w(TAG, "restart", unwrap(e));
            return text(unwrap(e));
        }
    }

    @Override public synchronized String start(int type) {
        try {
            return launch(type);
        } catch (Throwable e) {
            Log.w(TAG, "start", unwrap(e));
            return text(unwrap(e));
        }
    }

    @Override public synchronized void stop(int[] types) {
        try {
            turnOff(types);
        } catch (Throwable e) {
            Log.w(TAG, "stop", unwrap(e));
        }
    }

    @Override public synchronized void close(int[] types) {
        try {
            turnOff(types);
        } catch (Throwable e) {
            Log.w(TAG, "close", unwrap(e));
        }
        watch(null);
        release();
    }

    // ---------- 热点开关 ----------

    private void turnOff(int[] types) throws Exception {
        if (types.length == 0) return;
        Object manager = service("tethering");
        for (int type : types) manager.getClass().getMethod("stopTethering", int.class).invoke(manager, type);
        for (int i = 0; i < 40 && dump().contains("- TetheredState"); i++) Thread.sleep(200);
        // 网卡消失到能再次打开之间，不少机型还需要一点时间。
        Thread.sleep(1000);
    }

    private String launch(int type) throws Exception {
        // 上一个 shell 进程退出时会把这个开关关掉，开热点前再确认一次。
        if (!name.isEmpty()) prefer(true);
        Class<?> builderClass = Class.forName("android.net.TetheringManager$TetheringRequest$Builder");
        String failure = "";
        // 先请求免运营商校验，被拒再按普通方式请求。
        for (int attempt = 0; attempt < 2; attempt++) {
            Object builder = builderClass.getConstructor(int.class).newInstance(type);
            if (attempt == 0) {
                try {
                    builderClass.getMethod("setExemptFromEntitlementCheck", boolean.class).invoke(builder, true);
                } catch (NoSuchMethodException absent) {
                    continue;
                }
            }
            failure = launch(builderClass.getMethod("build").invoke(builder));
            if (failure.isEmpty()) return "";
        }
        if (type == TYPE_WIFI) {
            try {
                Object wifi = service(Context.WIFI_SERVICE);
                Object accepted = wifi.getClass().getMethod("startTetheredHotspot",
                        Class.forName("android.net.wifi.SoftApConfiguration")).invoke(wifi, new Object[] {null});
                if (Boolean.TRUE.equals(accepted)) return "";
            } catch (ReflectiveOperationException | RuntimeException e) {
                // 备用办法也不行，报前一种办法的原因。
                Log.w(TAG, "wifi", unwrap(e));
            }
        }
        return failure;
    }

    private String launch(Object request) throws Exception {
        Object manager = service("tethering");
        Class<?> callbackClass = Class.forName("android.net.TetheringManager$StartTetheringCallback");
        final CountDownLatch done = new CountDownLatch(1);
        final String[] result = {Lang.t("系统没有回应", "System did not respond")};
        Object callback = Proxy.newProxyInstance(callbackClass.getClassLoader(), new Class<?>[] {callbackClass},
                new InvocationHandler() {
                    @Override public Object invoke(Object proxy, Method method, Object[] args) {
                        String called = method.getName();
                        if (called.equals("hashCode")) return System.identityHashCode(proxy);
                        if (called.equals("equals")) return proxy == args[0];
                        if (called.equals("toString")) return "callback";
                        if (called.equals("onTetheringStarted")) result[0] = "";
                        else if (called.equals("onTetheringFailed")) result[0] = Lang.t("错误码 ", "error code ") + args[0];
                        else return null;
                        done.countDown();
                        return null;
                    }
                });
        Executor direct = new Executor() {
            @Override public void execute(Runnable r) {
                r.run();
            }
        };
        manager.getClass().getMethod("startTethering",
                Class.forName("android.net.TetheringManager$TetheringRequest"), Executor.class, callbackClass)
                .invoke(manager, request, direct, callback);
        done.await(12, TimeUnit.SECONDS);
        return result[0];
    }

    // ---------- 出口网络 ----------

    private void prefer(boolean on) throws Exception {
        Object manager = service("tethering");
        manager.getClass().getMethod("setPreferTestNetworks", boolean.class).invoke(manager, on);
    }

    /** 没有人请求的网络几秒后就会被系统回收。 */
    private void keep() {
        if (hold != null) return;
        ConnectivityManager.NetworkCallback callback = new ConnectivityManager.NetworkCallback();
        connectivity.requestNetwork(request(), callback);
        hold = callback;
    }

    static NetworkRequest request() {
        return new NetworkRequest.Builder()
                .addTransportType(TRANSPORT_TEST)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_TRUSTED)
                .build();
    }

    private Network find(String iface) {
        for (Network network : connectivity.getAllNetworks()) {
            LinkProperties link = connectivity.getLinkProperties(network);
            if (link != null && iface.equals(link.getInterfaceName())) return network;
        }
        return null;
    }

    /** 清掉上次没来得及收的测试网络，否则热点可能选中一张没人处理的。 */
    private void sweep() {
        for (Network network : connectivity.getAllNetworks()) {
            LinkProperties link = connectivity.getLinkProperties(network);
            if (link != null && link.getInterfaceName() != null && link.getInterfaceName().startsWith(PREFIX)) {
                teardown(network);
            }
        }
    }

    private void teardown(Network network) {
        try {
            Object manager = service("test_network");
            manager.getClass().getMethod("teardownTestNetwork", Network.class).invoke(manager, network);
        } catch (Throwable e) {
            Log.w(TAG, "teardown", unwrap(e));
        }
    }

    private synchronized void release() {
        if (!name.isEmpty() || tun != null) {
            try {
                prefer(false);
            } catch (Throwable e) {
                Log.w(TAG, "prefer", unwrap(e));
            }
        }
        if (!name.isEmpty()) {
            Network network = find(name);
            if (network != null) teardown(network);
        }
        if (hold != null) connectivity.unregisterNetworkCallback(hold);
        hold = null;
        if (tun != null) {
            try {
                tun.close();
            } catch (java.io.IOException ignored) {
                // 已经关了。
            }
        }
        tun = null;
        tunInterface = null;
        name = "";
    }

    // ---------- App 意外退出 ----------

    private final IBinder.DeathRecipient death = new IBinder.DeathRecipient() {
        @Override public void binderDied() {
            handler.postDelayed(orphaned, ORPHAN_MILLIS);
        }
    };

    private final Runnable orphaned = new Runnable() {
        @Override public void run() {
            Log.i(TAG, "app is gone, closing");
            close(new int[] {0, 1, 2});
        }
    };

    private void watch(IBinder app) {
        handler.removeCallbacks(orphaned);
        if (client != null) {
            try {
                client.unlinkToDeath(death, 0);
            } catch (RuntimeException ignored) {
                // 对方已经不在了。
            }
        }
        client = app;
        if (app == null) return;
        try {
            app.linkToDeath(death, 0);
        } catch (android.os.RemoteException dead) {
            handler.postDelayed(orphaned, ORPHAN_MILLIS);
        }
    }

    // ---------- 工具 ----------

    private Object service(String name) {
        Object service = context.getSystemService(name);
        if (service == null) throw new IllegalStateException(Lang.t("系统没有提供 " + name + " 服务", "System service unavailable: " + name));
        return service;
    }

    private static String dump() throws Exception {
        Process process = new ProcessBuilder("/system/bin/dumpsys", "tethering").redirectErrorStream(true).start();
        try {
            InputStream in = process.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            return out.toString("UTF-8");
        } finally {
            process.destroy();
        }
    }

    private static Throwable unwrap(Throwable e) {
        while (e instanceof InvocationTargetException && e.getCause() != null) e = e.getCause();
        return e;
    }

    private static String text(Throwable e) {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }

    private static Context systemContext() throws Exception {
        Class<?> thread = Class.forName("android.app.ActivityThread");
        return (Context) thread.getMethod("getSystemContext").invoke(thread.getMethod("systemMain").invoke(null));
    }

    /** 系统会核对「调用者 uid」和「自报的包名」，所以要用 com.android.shell 的身份。 */
    private static Context shellContext(Context app) throws Exception {
        Context base = app;
        while (base instanceof ContextWrapper && ((ContextWrapper) base).getBaseContext() != null) {
            base = ((ContextWrapper) base).getBaseContext();
        }
        Context shell = base.createPackageContext(SHELL, 0);
        try {
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                Field field = shell.getClass().getDeclaredField("mAttributionSource");
                field.setAccessible(true);
                Object source = field.get(shell);
                field.set(shell, source.getClass().getMethod("withPackageName", String.class).invoke(source, SHELL));
            } else {
                Field field = shell.getClass().getDeclaredField("mOpPackageName");
                field.setAccessible(true);
                field.set(shell, SHELL);
            }
            return shell;
        } catch (ReflectiveOperationException changed) {
            return createShellContext(base, shell);
        }
    }

    /** 字段改名时的备用办法：直接按 shell 的包名建一个应用上下文。 */
    private static Context createShellContext(Context base, Context shell) throws Exception {
        Class<?> impl = Class.forName("android.app.ContextImpl");
        Class<?> thread = Class.forName("android.app.ActivityThread");
        Class<?> apk = Class.forName("android.app.LoadedApk");
        Field main = impl.getDeclaredField("mMainThread");
        main.setAccessible(true);
        Field info = impl.getDeclaredField("mPackageInfo");
        info.setAccessible(true);
        Method create = impl.getDeclaredMethod("createAppContext", thread, apk, String.class);
        create.setAccessible(true);
        return (Context) create.invoke(null, main.get(base), info.get(shell), SHELL);
    }
}
