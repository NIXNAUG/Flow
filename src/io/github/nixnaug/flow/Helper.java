package io.github.nixnaug.flow;

import android.content.Context;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.ssl.SSLSockets;
import android.os.Build;
import android.os.IBinder;
import android.os.RemoteException;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import io.github.nixnaug.flow.adb.AdbKey;
import io.github.nixnaug.flow.adb.AdbPairing;
import io.github.nixnaug.flow.adb.AdbShell;
import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.GeneralSecurityException;
import javax.net.ssl.SSLSocket;

/**
 * 热点助手：自带的、代替 Shizuku 的那部分。用手机自己的「无线调试」启动一个 shell 进程（ShellMain），
 * 由它替 App 开关热点。每台手机配对一次；以后重启手机，连着 Wi-Fi 时可以自己再启动。
 */
final class Helper {
    interface Listener {
        /** 助手连上、断开，或者没启动起来。任意线程。 */
        void helperChanged();
    }

    static final String AUTHORITY = "io.github.nixnaug.flow.helper";
    private static final String TAG = "Flow";
    private static final String WIFI_DEBUG = "adb_wifi_enabled";
    private static final String GRANT = "android.permission.WRITE_SECURE_SETTINGS";
    private static final Object LOCK = new Object();

    static volatile IHotspotShell shell;
    static volatile boolean starting;
    static volatile String problem = "";
    static volatile Listener listener;

    private Helper() { }

    /** 无线调试是安卓 11 加的，配对要用的公开接口是安卓 12 加的。 */
    static boolean supported() {
        return Build.VERSION.SDK_INT >= 31;
    }

    static boolean paired(Context c) {
        return new Prefs(c).paired();
    }

    static AdbKey key(Context c) throws GeneralSecurityException, IOException {
        return AdbKey.load(new File(c.getFilesDir(), "adbkey"));
    }

    // ---------- 助手进程 ----------

    /** 在 shell 里执行：找到安装包，从里面启动 ShellMain，让它脱离这次调试连接单独活着。 */
    static String launch(int user) {
        return "P=$(pm path --user " + user + " io.github.nixnaug.flow | head -n 1); P=${P#package:}; "
                + "pm grant --user " + user + " io.github.nixnaug.flow " + GRANT + " >/dev/null 2>&1; "
                + "CLASSPATH=\"$P\" setsid app_process /system/bin --nice-name=io.github.nixnaug.flow:helper "
                + "io.github.nixnaug.flow.ShellMain " + user + " </dev/null >/dev/null 2>&1 & sleep 1; echo started";
    }

    /** ShellMain 把自己的 Binder 送过来了。 */
    static void attach(Context c, IBinder binder, int version, int port) {
        IHotspotShell remote = IHotspotShell.Stub.asInterface(binder);
        if (version != version(c)) {
            Log.i(TAG, "helper is from an older install, relaunching");
            // App 更新过，让它用新的安装包重新启动自己。
            try {
                remote.relaunch();
            } catch (RemoteException e) {
                Log.w(TAG, "relaunch", e);
            }
            return;
        }
        new Prefs(c).put("helperPort", port);
        try {
            binder.linkToDeath(new Death(binder), 0);
        } catch (RemoteException dead) {
            return;
        }
        shell = remote;
        problem = "";
        synchronized (LOCK) {
            LOCK.notifyAll();
        }
        changed();
    }

    private static final class Death implements IBinder.DeathRecipient {
        private final IBinder binder;

        Death(IBinder binder) {
            this.binder = binder;
        }

        @Override public void binderDied() {
            IHotspotShell now = shell;
            if (now == null || now.asBinder() != binder) return;
            shell = null;
            changed();
        }
    }

    private static void changed() {
        Listener l = listener;
        if (l != null) l.helperChanged();
    }

    /** 用安装时间而不是版本号：同一个版本重新装一次，助手也要换。 */
    static int version(Context c) {
        try {
            return (int) (c.getPackageManager().getPackageInfo("io.github.nixnaug.flow", 0).lastUpdateTime / 1000);
        } catch (PackageManager.NameNotFoundException e) {
            return 0;
        }
    }

    /** App 重新打开时，敲一下还活着的助手，它会再把 Binder 送来。 */
    static void wake(final Context context) {
        final Context c = context.getApplicationContext();
        if (shell != null || new Prefs(c).helperPort() == 0) return;
        new Thread("helper-wake") {
            @Override public void run() {
                knock(c);
            }
        }.start();
    }

    private static boolean knock(Context c) {
        int port = new Prefs(c).helperPort();
        if (port == 0) return false;
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress("127.0.0.1", port), 1000);
            return true;
        } catch (IOException e) {
            return false;
        } finally {
            try {
                s.close();
            } catch (IOException ignored) {
                // 只是敲一下。
            }
        }
    }

    private static boolean await(long millis) {
        long end = SystemClock.elapsedRealtime() + millis;
        synchronized (LOCK) {
            while (shell == null) {
                long left = end - SystemClock.elapsedRealtime();
                if (left <= 0) return false;
                try {
                    LOCK.wait(left);
                } catch (InterruptedException e) {
                    return false;
                }
            }
        }
        return true;
    }

    // ---------- 启动 ----------

    /** 不会卡住调用方；结果看 shell 和 problem，有变化时通知 listener。 */
    static void start(Context context) {
        final Context c = context.getApplicationContext();
        synchronized (LOCK) {
            if (starting || shell != null) return;
            starting = true;
        }
        problem = "";
        new Thread("helper-start") {
            @Override public void run() {
                String why = "";
                try {
                    bring(c);
                } catch (AdbShell.Unpaired e) {
                    Log.w(TAG, "helper", e);
                    new Prefs(c).put("paired", false);
                    why = e.getMessage();
                } catch (Exception e) {
                    Log.w(TAG, "helper", e);
                    why = Lang.t("热点助手没启动起来：", "Hotspot helper failed to start: ") + (e.getMessage() == null ? e.toString() : e.getMessage());
                }
                problem = shell != null ? "" : why;
                starting = false;
                changed();
            }
        }.start();
    }

    /** 在后台线程上调用。成功返回时 shell 已经可用。 */
    static void bring(Context c) throws Exception {
        launchOnce(c);
        // 第一次启动之后才有改设置的权限。打开 USB 调试有可能重启调试服务，把助手带走，那就再来一次。
        if (keepAlive(c)) {
            Thread.sleep(2500);
            if (shell == null) launchOnce(c);
        }
    }

    /** 无线调试随 Wi-Fi 断开而关闭；USB 调试开着，调试服务才不会跟着停，助手才活得下来。返回有没有改动。 */
    private static boolean keepAlive(Context c) {
        if (c.checkSelfPermission(GRANT) != PackageManager.PERMISSION_GRANTED) return false;
        if (Settings.Global.getInt(c.getContentResolver(), Settings.Global.ADB_ENABLED, 0) == 1) return false;
        return Settings.Global.putInt(c.getContentResolver(), Settings.Global.ADB_ENABLED, 1);
    }

    private static void launchOnce(Context c) throws Exception {
        if (shell != null || knock(c) && await(3000)) return;
        if (!wifi(c)) throw new IOException(Lang.t("手机重启过，要先连一下 Wi-Fi，热点助手才能启动。任意 Wi-Fi 都行，启动后就可以断开",
                "Phone was rebooted. Connect to any Wi-Fi briefly so the hotspot helper can start, then you can disconnect"));
        boolean allowed = c.checkSelfPermission(GRANT) == PackageManager.PERMISSION_GRANTED;
        boolean was = Settings.Global.getInt(c.getContentResolver(), WIFI_DEBUG, 0) == 1;
        boolean opened = false;
        if (allowed) {
            keepAlive(c);
            if (!was) opened = Settings.Global.putInt(c.getContentResolver(), WIFI_DEBUG, 1);
        } else if (!was) {
            throw new IOException(Lang.t("先到「开发者选项」里打开「无线调试」", "Enable Wireless debugging in Developer options first"));
        }
        try {
            int port = Finder.once(c, Finder.CONNECT, 6000);
            if (port == 0) for (int open : Finder.scan()) if (port == 0 && AdbShell.answers(open)) port = open;
            if (port == 0) throw new IOException(Lang.t("没找到无线调试。如果手机问「是否允许在此网络上进行无线调试」，请选始终允许，再试一次",
                    "Wireless debugging not found. If prompted to allow on this network, choose Always allow and try again"));
            String said = AdbShell.run(port, key(c), launch(android.os.Process.myUid() / 100000));
            Log.i(TAG, "helper launch: " + said.trim());
            if (!await(12000)) throw new IOException(Lang.t("助手没有回应", "Helper did not respond"));
        } finally {
            // 只在需要的这几秒打开，用完还原。
            if (opened) Settings.Global.putInt(c.getContentResolver(), WIFI_DEBUG, 0);
        }
    }

    /** port 是广播里听到的，0 表示没听到；不对的话就在本机上找。 */
    static void pair(Context c, int port, String code) throws Exception {
        if (port == 0 || !tryPair(c, port, code)) {
            boolean done = false;
            for (int open : Finder.scan()) if (!done && open != port) done = tryPair(c, open, code);
            if (!done) throw new IOException(Lang.t("没找到配对码窗口。打开它，别关，再填一次", "Pairing dialog not found. Keep it open and try again"));
        }
        new Prefs(c).put("paired", true);
    }

    /** 不是配对窗口时返回 false；码不对会抛出 WrongCode。 */
    private static boolean tryPair(Context c, int port, String code) throws IOException, GeneralSecurityException {
        try {
            AdbPairing.pair(port, code, key(c), "Flow", new AdbPairing.Exporter() {
                @Override public byte[] export(SSLSocket socket, String label, int length) throws IOException {
                    return SSLSockets.exportKeyingMaterial(socket, label, null, length);
                }
            });
            return true;
        } catch (AdbPairing.NotPairing | java.net.ConnectException | java.net.SocketTimeoutException e) {
            Log.i(TAG, "port " + port + " is not the pairing window");
            return false;
        }
    }

    /** 手机作为客户端连着 Wi-Fi（自己开的热点不算）。 */
    static boolean wifi(Context c) {
        ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities caps = cm.getNetworkCapabilities(n);
            if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return true;
        }
        return false;
    }
}