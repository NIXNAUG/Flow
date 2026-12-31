package io.github.nixnaug.flow;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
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
    /** 第一轮每个只试一次，最多等这么久。 */
    static final int QUICK_MILLIS = 2500;
    /** 有一个能用以后再等一会儿，好挑到更快的。 */
    static final int GRACE_MILLIS = 1500;
    /** 连着的时候，别的节点快这么多毫秒以上才换过去，免得差不多快的来回跳。 */
    static final int TOLERANCE = 50;
    /** 核心最多同时测 50 个，留几个给单独的检查。 */
    private static final int THREADS = 40;
    /** 查原因时同时查几个节点。 */
    private static final int ASK = 8;

    static final class Pair {
        final String name;
        final String type;
        /** 大于 0 是毫秒数，否则是上面的状态。 */
        volatile int delay;
        /** 上次通的时候是多少。都断了以后先测这些，恢复得快。 */
        volatile int last;
        /** 这一轮还没确认它是通的：先不选它，界面上仍是原来的数字。 */
        volatile boolean doubt;
        /** 在哪一轮测完的。 */
        private volatile int seen;

        Pair(String name, String type) {
            this.name = name;
            this.type = type;
        }

        boolean works() {
            return delay > 0 && !doubt;
        }

        void set(int value) {
            delay = value;
            doubt = false;
            if (value > 0) last = value;
        }
    }

    static volatile List<Pair> pairs = new ArrayList<Pair>();
    /** 已经连上了。刚启动时直接用最低的，连上以后才看 TOLERANCE。 */
    static volatile boolean live;
    /** 用户在等结果：启动，或者自己点了测速。自动重测时不算。 */
    static volatile boolean busy;
    /** 正在自动重测或后台补测。界面上不转圈，只是先不重新排序。 */
    static volatile boolean quiet;
    /** 现在下发给核心的配置里有没有静态 IP。 */
    static volatile boolean chained = true;
    static final AtomicInteger done = new AtomicInteger();
    static volatile boolean cancelled;
    /** 上次全部测完的时刻。 */
    static volatile long tested;
    /** 每有变化加一，界面据此决定要不要重画列表。 */
    static final AtomicInteger version = new AtomicInteger();
    /** 静态 IP 或节点改过几次。 */
    static final AtomicInteger changes = new AtomicInteger();
    /** 第几轮。新的一轮开始、换了配置以后，旧的那轮马上让开，结果也不再算数。 */
    private static final AtomicInteger turn = new AtomicInteger();
    private static final Object lock = new Object();

    private Pairing() {}

    // ---------- 节点池 ----------

    /** 按新的节点池列一份，还在的节点保留上次结果。先不换上，等核心接受了新配置再用 use。 */
    static List<Pair> match(JSONArray nodes) {
        Map<String, Pair> old = new HashMap<String, Pair>();
        for (Pair p : pairs) old.put(p.name, p);
        List<Pair> fresh = new ArrayList<Pair>();
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject node = nodes.optJSONObject(i);
            Pair p = new Pair(node.optString("name"), node.optString("type")), known = old.get(p.name);
            if (known != null) {
                p.delay = known.delay;
                p.last = known.last;
                p.doubt = known.doubt;
            }
            fresh.add(p);
        }
        return fresh;
    }

    static void use(List<Pair> fresh) {
        pairs = fresh;
        version.incrementAndGet();
    }

    static void load(JSONArray nodes) {
        use(match(nodes));
        calm();
    }

    /** 静态 IP 或节点变了，以前的结果作废。 */
    static void forget() {
        changes.incrementAndGet();
        hurry();
        for (Pair p : pairs) {
            p.delay = UNTESTED;
            p.last = 0;
            p.doubt = false;
        }
        version.incrementAndGet();
    }

    /** 正在测的那轮马上停下：要换配置，或者要停止。 */
    static void hurry() {
        turn.incrementAndGet();
    }

    /** 没测完、以后也不测了的，不要一直转圈。 */
    static void calm() {
        for (Pair p : pairs) if (p.delay == TESTING) p.delay = UNTESTED;
        version.incrementAndGet();
    }

    static Pair find(String name) {
        for (Pair p : pairs) if (p.name.equals(name)) return p;
        return null;
    }

    static Pair best() {
        return best(pairs);
    }

    static Pair best(List<Pair> list) {
        Pair best = null;
        for (Pair p : list) if (p.works() && (best == null || p.delay < best.delay)) best = p;
        return best;
    }

    /** 该用哪个：now 是正在用的，它还通，而且没有别的快 TOLERANCE 以上，就接着用它；否则用最低的。 */
    static Pair prefer(List<Pair> list, String now) {
        Pair best = best(list);
        for (Pair p : list) if (p.name.equals(now) && p.works() && p.delay - best.delay < TOLERANCE) return p;
        return best;
    }

    /** 核心的自动择优现在用的是哪个节点。没连着，或者问不到，是 null。 */
    static String current() throws InterruptedException {
        if (!live) return null;
        try {
            JSONObject list = (JSONObject) Core.call("proxy.list", null, 10);
            JSONObject auto = list.getJSONObject("proxies").optJSONObject(ChainConfig.AUTO);
            String now = auto == null ? "" : auto.optString("now", "");
            if (now.startsWith(ChainConfig.COPY_PREFIX)) return now.substring(ChainConfig.COPY_PREFIX.length());
            return chained || now.isEmpty() ? null : now;
        } catch (InterruptedException stop) {
            throw stop;
        } catch (Exception e) {
            return null;
        }
    }

    /** 有没有能用的。need 是固定的节点，只有它通了才算；空串是哪个都行。 */
    static boolean ready(String need) {
        Pair wanted = need.isEmpty() ? null : find(need);
        return wanted != null ? wanted.works() : best() != null;
    }

    /** 还有没下结论的。 */
    static boolean unfinished() {
        for (Pair p : pairs) if (p.delay == TESTING || p.doubt) return true;
        return false;
    }

    // ---------- 一轮一轮地测 ----------
    // 返回这一轮算不算数：被取消，或者被新的一轮顶掉时是 false。
    // quiet 是自动进行的：界面上不转圈，保留原来的数字，测完一个换一个。

    static final int FOUND = 1, NONE = 0, GONE = -1;
    /** hunt 一个都没找到时的原因。 */
    static volatile String why = "";

    /** 尽快找到能用的：先每个试一次，有能用的就回来；一个都不通再仔细测一遍，才下结论。 */
    static int hunt(String need, boolean quiet) throws InterruptedException {
        if (!quick(need, quiet)) return GONE;
        if (ready(need)) return FOUND;
        // 原因和第二遍一起查，不用等测完。
        FutureTask<String> reason = new FutureTask<String>(new Callable<String>() {
            @Override public String call() {
                return diagnose();
            }
        });
        new Thread(reason, "diagnose").start();
        if (!run(need, quiet)) return GONE;
        if (ready(need)) return FOUND;
        why = "";
        while (!cancelled) {
            try {
                why = reason.get(50, TimeUnit.MILLISECONDS);
                return NONE;
            } catch (TimeoutException wait) {
                // 接着等，随时能取消。
            } catch (ExecutionException e) {
                return NONE;
            }
        }
        return GONE;
    }

    private static boolean quick(String need, boolean quiet) throws InterruptedException {
        // 以前通的先测。先把次序记下来，排的时候别的线程可能在改。
        List<Pair> round = new ArrayList<Pair>(pairs);
        final Map<Pair, Integer> order = new HashMap<Pair, Integer>();
        for (Pair p : round) order.put(p, p.last > 0 ? p.last : Integer.MAX_VALUE);
        Collections.sort(round, new Comparator<Pair>() {
            @Override public int compare(Pair a, Pair b) {
                return Integer.compare(order.get(a), order.get(b));
            }
        });
        return measure(round, QUICK_MILLIS, 1, quiet, need);
    }

    /** 每个仔细测：5 秒，试两次。need 不为 null 时，结果够用了就提前结束，剩下的留给 rest。 */
    static boolean run(String need, boolean quiet) throws InterruptedException {
        if (!measure(pairs, TIMEOUT_MILLIS, 2, quiet, need)) return false;
        if (!unfinished()) tested = System.currentTimeMillis();
        return true;
    }

    /** 把还没测完的、只试过一次没通过的补上。有更快的会换过去。 */
    static boolean rest() throws InterruptedException {
        List<Pair> left = new ArrayList<Pair>();
        for (Pair p : pairs) if (p.delay == TESTING || p.delay == UNTESTED || p.doubt) left.add(p);
        if (!left.isEmpty() && !measure(left, TIMEOUT_MILLIS, 2, true, null)) return false;
        tested = System.currentTimeMillis();
        return true;
    }

    private static boolean measure(final List<Pair> round, final int millis, final int tries, boolean quiet, String need)
            throws InterruptedException {
        final int mine = turn.incrementAndGet();
        synchronized (lock) {
            if (turn.get() != mine) return false;
            done.set(0);
            if (!quiet) {
                for (Pair p : round) {
                    p.delay = TESTING;
                    p.doubt = false;
                }
                busy = true;
            }
            Pairing.quiet = quiet;
            version.incrementAndGet();
            final AtomicInteger passed = new AtomicInteger();
            ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, Math.min(THREADS, round.size())));
            boolean finished = false;
            try {
                for (final Pair p : round) {
                    pool.execute(new Runnable() {
                        @Override public void run() {
                            int delay = test(target(p.name), millis, tries);
                            if (delay == UNTESTED || turn.get() != mine) return;
                            // 只试一次没通过，不下结论：留着原来的，等 rest 再测。
                            if (delay > 0 || tries > 1) {
                                p.set(delay);
                                p.seen = mine;
                            }
                            if (delay > 0) passed.incrementAndGet();
                            done.incrementAndGet();
                            version.incrementAndGet();
                        }
                    });
                }
                pool.shutdown();
                Pair wanted = need == null || need.isEmpty() ? null : find(need);
                long enough = 0;
                while (!(finished = pool.awaitTermination(50, TimeUnit.MILLISECONDS))) {
                    if (cancelled || turn.get() != mine) break;
                    if (need == null) continue;
                    long now = System.nanoTime() / 1000000;
                    if (wanted != null) {
                        // 固定了节点：它有结论就行，不用等别的。
                        finished = wanted.seen == mine;
                    } else if (enough > 0) {
                        finished = now >= enough;
                    } else if (passed.get() > 0) {
                        enough = now + GRACE_MILLIS;
                    }
                    if (finished) break;
                }
            } finally {
                pool.shutdownNow();
                if (!quiet) busy = false;
                Pairing.quiet = false;
                version.incrementAndGet();
            }
            if (!finished || cancelled || turn.get() != mine) return false;
            for (Pair p : round) if (p.seen != mine && p.delay != TESTING) p.doubt = true;
            choose();
            return true;
        }
    }

    /** 只重测一个。 */
    static void one(Pair p) throws InterruptedException {
        p.delay = TESTING;
        version.incrementAndGet();
        p.set(test(target(p.name), TIMEOUT_MILLIS, 2));
        version.incrementAndGet();
        choose();
    }

    /**
     * 告诉核心用哪个（见 prefer）。不能让它自己挑：它会另外再测，结果和界面上的对不上。
     * 指定的这个断了，核心会自动换到别的能用的。
     */
    private static void choose() throws InterruptedException {
        Pair best = prefer(pairs, current());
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

    /** 中途被打断时返回 UNTESTED。 */
    static int test(String proxy, int millis, int tries) {
        try {
            // 偶尔丢一次包不算失败，所以仔细测时试两次。
            for (int attempt = 0; attempt < tries; attempt++) {
                JSONObject r = (JSONObject) Core.call("proxy.testDelay", new JSONObject()
                        .put("proxy-name", proxy).put("test-url", ChainConfig.TEST_URL)
                        .put("timeout", millis), 30);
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

    /** 一个都没配上时，看看是机场的问题还是静态 IP 的问题：绕过静态 IP 单测节点，有一个通就知道了。每个只试一次，最多 10 秒。 */
    static String diagnose() {
        if (!chained) return Lang.t("代理节点都不通。请检查手机网络，或更新配置", "All proxy nodes failed. Check your network or update the profile");
        // 以前通过的先查。其余的隔开着查：排在一起的节点常常一起坏。
        List<Pair> all = pairs, order = new ArrayList<Pair>();
        for (Pair p : all) if (p.last > 0) order.add(p);
        for (int from = 0; from < ASK; from++) {
            for (int i = from; i < all.size(); i += ASK) if (all.get(i).last <= 0) order.add(all.get(i));
        }
        List<Callable<Boolean>> asks = new ArrayList<Callable<Boolean>>();
        for (final Pair p : order) {
            asks.add(new Callable<Boolean>() {
                @Override public Boolean call() throws Exception {
                    if (test(p.name, QUICK_MILLIS, 1) > 0) return true;
                    throw new Exception(p.name);
                }
            });
        }
        boolean alive = false;
        ExecutorService pool = Executors.newFixedThreadPool(ASK);
        try {
            alive = !asks.isEmpty() && pool.invokeAny(asks, 10, TimeUnit.SECONDS);
        } catch (InterruptedException stop) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException none) {
            alive = false;
        } catch (TimeoutException many) {
            alive = false;
        } finally {
            pool.shutdownNow();
        }
        return alive
                ? Lang.t("机场节点是通的，但都连不上静态 IP。请检查静态 IP 的类型、地址、端口、用户名和密码，或是否已过期",
                        "Proxy nodes work, but none can reach your static IP. Check static IP type, host, port, credentials, or expiration")
                : Lang.t("机场节点都不通。请检查手机网络，或更新订阅",
                        "All proxy nodes failed. Check your network or update the subscription");
    }
}
