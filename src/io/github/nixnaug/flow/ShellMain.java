package io.github.nixnaug.flow;

import android.content.AttributionSource;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;
import android.util.Log;
import java.net.InetAddress;
import java.net.ServerSocket;

/**
 * 热点助手进程的入口，由 shell 用 app_process 启动（uid 2000），见 Helper.launch。
 * 它把 HotspotShell 送给 App；App 重新打开后敲一下它的端口，它就再送一次。
 */
public final class ShellMain {
    private static final String TAG = "FlowShell";

    private ShellMain() { }

    public static void main(String[] args) {
        try {
            if (Process.myUid() != 2000 && Process.myUid() != 0) throw new SecurityException("uid " + Process.myUid());
            final int user = Integer.parseInt(args[0]);
            if (Looper.getMainLooper() == null) Looper.prepareMainLooper();
            final HotspotShell shell = new HotspotShell();
            shell.user = user;
            final int version = Helper.version(shell.context());
            final ServerSocket door = new ServerSocket(0, 4, InetAddress.getByAddress(new byte[] {127, 0, 0, 1}));
            Thread thread = new Thread("door") {
                @Override public void run() {
                    while (true) {
                        try {
                            deliver(shell, user, version, door.getLocalPort());
                        } catch (Throwable e) {
                            Log.w(TAG, "deliver", e);
                        }
                        try {
                            door.accept().close();
                            Thread.sleep(200);
                        } catch (Exception e) {
                            Log.w(TAG, "door", e);
                            return;
                        }
                    }
                }
            };
            thread.start();
            // App 被卸载后自己退出，不留在后台。
            final Handler handler = new Handler(Looper.getMainLooper());
            handler.postDelayed(new Runnable() {
                private int missing;

                @Override public void run() {
                    // 更新的一瞬间也会查不到，连续两次才算卸载。
                    missing = Helper.version(shell.context()) == 0 ? missing + 1 : 0;
                    if (missing >= 2) shell.destroy();
                    handler.postDelayed(this, 60000);
                }
            }, 60000);
            Log.i(TAG, "helper up, version " + version);
            Looper.loop();
        } catch (Throwable e) {
            Log.e(TAG, "helper", e);
            System.exit(1);
        }
    }

    /** shell 进程不是普通应用，只能走系统留给它的「外部调用者」入口去找 App 的 ContentProvider。 */
    private static void deliver(IBinder shell, int user, int version, int port) throws Exception {
        Class<?> managerClass = Class.forName("android.app.IActivityManager");
        Object manager = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null);
        IBinder token = new Binder();
        Object holder = managerClass.getMethod("getContentProviderExternal", String.class, int.class, IBinder.class, String.class)
                .invoke(manager, Helper.AUTHORITY, user, token, TAG);
        if (holder == null) throw new IllegalStateException(Lang.t("App 没有回应", "App did not respond"));
        try {
            Object provider = holder.getClass().getField("provider").get(holder);
            Bundle extras = new Bundle();
            extras.putBinder("shell", shell);
            extras.putInt("version", version);
            extras.putInt("port", port);
            AttributionSource source = new AttributionSource.Builder(Process.myUid()).setPackageName("com.android.shell").build();
            Class.forName("android.content.IContentProvider")
                    .getMethod("call", AttributionSource.class, String.class, String.class, String.class, Bundle.class)
                    .invoke(provider, source, Helper.AUTHORITY, "attach", null, extras);
        } finally {
            managerClass.getMethod("removeContentProviderExternalAsUser", String.class, IBinder.class, int.class)
                    .invoke(manager, Helper.AUTHORITY, token, user);
        }
    }
}