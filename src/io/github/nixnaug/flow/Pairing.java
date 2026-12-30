package io.github.nixnaug.flow;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 节点池里的每个机场节点都和静态 IP 配一次对，测「本机 → 节点 → 静态 IP → 网站」整条链路。
 * 没填静态 IP 时，测的就是节点自己。
 * 不依赖 Android 类，方便在电脑上测试。
 */
public final class Pairing {
    static final int UNTESTED = 0, TESTING = -1, FAILED = -2;
    static final int TIMEOUT_MILLIS = 5000;
    private static final int THREADS = 16;

    static final class Pair {
        final String name;
        final String type;
        /** 大于 0 是毫秒数，否则是上面的状态。 */
        volatile int delay;

        Pair(String name, String type, int delay) {
            this.name = name;
            this.type = type;
            this.delay = delay;
        }
    }

    static volatile List<Pair> pairs = new ArrayList<Pair>();
    static volatile boolean busy;
    /** 现在下发给核心的配置里有没有静态 IP。 */
    static volatile boolean chained = true;
    static final AtomicInteger done = new AtomicInteger();
    static volatile boolean cancelled;
    /** 上次全部测完的时刻。 */
    static volatile long tested;
    /** 每有变化加一，界面据此决定要不要重画列表。 */
    static final AtomicInteger version = new AtomicInteger();

    private Pairing() {}

    /** 换成新的节点池，还在的节点保留上次结果。 */
    static void load(JSONArray nodes) {
        Map<String, Integer> old = new HashMap<String, Integer>();
        for (Pair p : pairs) if (p.delay != TESTING) old.put(p.name, p.delay);
        List<Pair> fresh = new ArrayList<Pair>();
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject node = nodes.optJSONObject(i);
            String name = node.optString("name");
            Integer known = old.get(name);
            fresh.add(new Pair(name, node.optString("type"), known == null ? UNTESTED : known));
        }
        pairs = fresh;
        version.incrementAndGet();
    }

    /** 全部配对一遍，返回成功的数量。节点必须已经下发给核心。 */
    static synchronized int run() throws InterruptedException {
        final List<Pair> round = pairs;
        done.set(0);
        busy = true;
        for (Pair p : round) p.delay = TESTING;
        version.incrementAndGet();
        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        try {
            for (final Pair p : round) {
                pool.execute(new Runnable() {
                    @Override public void run() {
                        p.delay = cancelled ? UNTESTED : test(target(p.name));
                        done.incrementAndGet();
                        version.incrementAndGet();
                    }
                });
            }
            pool.shutdown();
            while (!pool.awaitTermination(200, TimeUnit.MILLISECONDS)) {
                if (cancelled) pool.shutdownNow();
            }
        } finally {
            pool.shutdownNow();
            busy = false;
            version.incrementAndGet();
        }
        int good = 0;
        for (Pair p : round) {
            if (p.delay == TESTING) p.delay = UNTESTED;
            if (p.delay > 0) good++;
        }
        tested = System.currentTimeMillis();
        choose();
        return good;
    }

    /** 只重测一个。 */
    static void one(Pair p) throws InterruptedException {
        p.delay = TESTING;
        version.incrementAndGet();
        p.delay = test(target(p.name));
        version.incrementAndGet();
        choose();
    }

    /**
     * 让核心用列表里延时最低的那个。不能让它自己挑：它会另外再测，结果和界面上的对不上。
     * 指定的这个断了，核心会自动换到别的能用的。
     */
    private static void choose() throws InterruptedException {
        Pair best = best();
        try {
            Core.call("proxy.select", new JSONObject().put("group-name", ChainConfig.AUTO)
                    .put("proxy-name", best == null ? "" : target(best.name)), 10);
        } catch (InterruptedException stop) {
            throw stop;
        } catch (Exception ignored) {
            // 没指定成功，核心就按自己测的选。
        }
    }

    /** 核心里代表「用这个节点出去」的名字。 */
    static String target(String node) {
        return chained ? ChainConfig.COPY_PREFIX + node : node;
    }

    static int test(String proxy) {
        try {
            // 偶尔丢一次包不算失败，再给一次机会。
            for (int attempt = 0; attempt < 2; attempt++) {
                JSONObject r = (JSONObject) Core.call("proxy.testDelay", new JSONObject()
                        .put("proxy-name", proxy).put("test-url", ChainConfig.TEST_URL)
                        .put("timeout", TIMEOUT_MILLIS), 30);
                int delay = r == null ? 0 : r.optInt("value");
                if (delay > 0) return delay;
                if (cancelled) return UNTESTED;
            }
        } catch (InterruptedException stop) {
            Thread.currentThread().interrupt();
            return UNTESTED;
        } catch (Exception e) {
            return FAILED;
        }
        return FAILED;
    }

    static Pair find(String name) {
        for (Pair p : pairs) if (p.name.equals(name)) return p;
        return null;
    }

    static Pair best() {
        Pair best = null;
        for (Pair p : pairs) if (p.delay > 0 && (best == null || p.delay < best.delay)) best = p;
        return best;
    }

    /** 一个都没配上时，看看是机场的问题还是静态 IP 的问题。 */
    static String diagnose() {
        if (!chained) return Lang.t("代理节点都不通。请检查手机网络，或更新配置", "All proxy nodes failed. Check your network or update the profile");
        int alive = 0;
        List<Pair> all = pairs;
        for (int i = 0; i < Math.min(all.size(), 5) && alive == 0 && !cancelled; i++) {
            if (test(all.get(i).name) > 0) alive++;
        }
        return alive > 0
                ? Lang.t("机场节点是通的，但都连不上静态 IP。请检查静态 IP 的类型、地址、端口、用户名和密码，或是否已过期",
                        "Proxy nodes work, but none can reach your static IP. Check static IP type, host, port, credentials, or expiration")
                : Lang.t("机场节点都不通。请检查手机网络，或更新订阅",
                        "All proxy nodes failed. Check your network or update the subscription");
    }
}
