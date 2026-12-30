package io.github.nixnaug.flow;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** 无线调试每次打开端口都不一样，手机会在局域网里广播，从广播里找出本机的那个。 */
@SuppressWarnings("deprecation")
final class Finder implements NsdManager.DiscoveryListener {
    static final String PAIRING = "_adb-tls-pairing._tcp";
    static final String CONNECT = "_adb-tls-connect._tcp";
    private static final String TAG = "Flow";

    interface Found {
        /** 系统的后台线程上调用；同一个端口可能报多次。 */
        void found(int port);
    }

    private final NsdManager manager;
    private final Found found;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean open;

    Finder(Context c, String type, Found found) {
        manager = (NsdManager) c.getSystemService(Context.NSD_SERVICE);
        this.found = found;
        open = true;
        manager.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, this);
    }

    synchronized void close() {
        if (!open) return;
        open = false;
        handler.removeCallbacksAndMessages(null);
        try {
            manager.stopServiceDiscovery(this);
        } catch (IllegalArgumentException e) {
            Log.i(TAG, "discovery was not running");
        }
    }

    /** 等到一个连得上的端口；超时返回 0。 */
    static int once(Context c, String type, long millis) throws InterruptedException {
        final LinkedBlockingQueue<Integer> ports = new LinkedBlockingQueue<Integer>();
        Finder finder = new Finder(c, type, new Found() {
            @Override public void found(int port) {
                ports.add(port);
            }
        });
        try {
            long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
            while (true) {
                Integer port = ports.poll(end - System.nanoTime(), TimeUnit.NANOSECONDS);
                if (port == null) return 0;
                if (listening(port)) return port;
            }
        } finally {
            finder.close();
        }
    }

    /** 广播会有缓存，端口可能已经关了。 */
    static boolean listening(int port) {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress("127.0.0.1", port), 300);
            return true;
        } catch (IOException e) {
            return false;
        } finally {
            try {
                s.close();
            } catch (IOException ignored) {
                // 只看通不通。
            }
        }
    }

    @Override public void onServiceFound(NsdServiceInfo service) {
        resolve(service, 0);
    }

    private void resolve(final NsdServiceInfo service, final int attempt) {
        synchronized (this) {
            if (!open) return;
        }
        manager.resolveService(service, new NsdManager.ResolveListener() {
            @Override public void onServiceResolved(NsdServiceInfo info) {
                // 地址常常是不带网卡编号的 IPv6，没法用来判断是不是本机；用的人自己看本机这个端口开没开。
                Log.i(TAG, "wireless debugging port " + info.getPort());
                found.found(info.getPort());
            }

            @Override public void onResolveFailed(NsdServiceInfo info, int error) {
                // 系统一次只肯解析一个，忙的时候等一下再来。
                if (attempt >= 5) return;
                handler.postDelayed(new Runnable() {
                    @Override public void run() {
                        resolve(service, attempt + 1);
                    }
                }, 400);
            }
        });
    }

    /** 广播收不到时的后备：把本机可能用到的端口挨个试一遍，返回开着的。只连 127.0.0.1，几秒钟。 */
    static List<Integer> scan() throws InterruptedException {
        final List<Integer> open = Collections.synchronizedList(new ArrayList<Integer>());
        final AtomicInteger next = new AtomicInteger(32768);
        Thread[] threads = new Thread[16];
        for (int i = 0; i < threads.length; i++) {
            threads[i] = new Thread("port-scan") {
                @Override public void run() {
                    for (int port; (port = next.getAndIncrement()) < 61000; ) if (listening(port)) open.add(port);
                }
            };
            threads[i].start();
        }
        for (Thread t : threads) t.join();
        Collections.sort(open);
        Log.i(TAG, "open local ports: " + open.size());
        return open;
    }

    @Override public void onDiscoveryStarted(String type) { }
    @Override public void onDiscoveryStopped(String type) { }
    @Override public void onServiceLost(NsdServiceInfo service) { }
    @Override public void onStopDiscoveryFailed(String type, int error) { }
    @Override public void onStartDiscoveryFailed(String type, int error) {
        Log.w(TAG, "discovery failed: " + error);
    }
}