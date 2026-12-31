package io.github.nixnaug.flow;

/**
 * 从核心的日志里看出「出不去了」：10 秒内有 3 次从出口连不出去才算。
 * 单个网站打不开也会凑够次数，所以报过一次要隔一阵子才再报；查了没问题，下次隔得更久。
 * 不依赖 Android 类，方便在电脑上测试。时间都是毫秒，由外面给。
 */
final class Alarm {
    private static final long WINDOW = 10000, GAP = 15000, GAP_MAX = 60000, CALM = 120000;
    /** 核心日志里的样子：[TCP] dial 出口 (match Match/) 来源 --> 目标 error: 原因。 */
    private static final byte[] MARK = mark();

    private final long[] times = new long[2];
    private long next, gap = GAP;

    private static byte[] mark() {
        try {
            return ("] dial " + ChainConfig.EXIT + " ").getBytes("UTF-8");
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 核心发来的一批事件里，有几次连不出去。 */
    static int count(byte[] events) {
        int found = 0;
        for (int i = 0; events != null && i + MARK.length <= events.length; i++) {
            int n = 0;
            while (n < MARK.length && events[i + n] == MARK[n]) n++;
            if (n == MARK.length) {
                found++;
                i += n - 1;
            }
        }
        return found;
    }

    /** 又有一次连不出去。返回要不要去查一下线路。 */
    synchronized boolean failed(long now) {
        boolean third = times[0] > 0 && now - times[0] <= WINDOW;
        times[0] = times[1];
        times[1] = now;
        if (!third || now < next) return false;
        // 很久没报过，重新从最短的间隔算。
        if (now - next > CALM) gap = GAP;
        next = now + gap;
        times[0] = times[1] = 0;
        return true;
    }

    /** 查过了，线路是好的，多半只是某个网站的问题。 */
    synchronized void fine() {
        gap = Math.min(GAP_MAX, gap * 2);
    }
}
