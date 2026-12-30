package io.github.nixnaug.flow;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.List;

/**
 * 在热点里应答 flow.local（mDNS），连接的设备填这个名字就不用管热点 IP 变没变。
 * 不依赖 Android 类，方便在电脑上测试。
 */
public final class LocalName extends Thread {
    public static final String NAME = "flow.local";
    private static final int PORT = 5353;
    private static final int TTL_SECONDS = 60;

    /** 一块热点网卡的地址。 */
    public static final class Link {
        final String nic;
        final byte[] ip;
        final int prefix;

        public Link(String nic, byte[] ip, int prefix) {
            this.nic = nic;
            this.ip = ip;
            this.prefix = prefix;
        }

        boolean contains(byte[] other) {
            if (other.length != ip.length) return false;
            for (int bit = 0; bit < prefix; bit++) {
                if (((ip[bit / 8] ^ other[bit / 8]) & (0x80 >> (bit % 8))) != 0) return false;
            }
            return true;
        }
    }

    private final List<Link> links;
    private final MulticastSocket socket;
    private final InetSocketAddress group;

    public LocalName(List<Link> links) throws IOException {
        super("local-name");
        setDaemon(true);
        this.links = new ArrayList<Link>(links);
        group = new InetSocketAddress(InetAddress.getByAddress(new byte[] {(byte) 224, 0, 0, (byte) 251}), PORT);
        socket = new MulticastSocket(null);
        try {
            socket.setReuseAddress(true);
            socket.bind(new InetSocketAddress(PORT));
            socket.setTimeToLive(255);
            for (Link link : this.links) socket.joinGroup(group, NetworkInterface.getByName(link.nic));
        } catch (IOException e) {
            socket.close();
            throw e;
        } catch (RuntimeException e) {
            socket.close();
            throw new IOException(e);
        }
    }

    public void close() {
        socket.close();
    }

    @Override public void run() {
        byte[] buf = new byte[9000];
        while (!socket.isClosed()) {
            DatagramPacket packet = new DatagramPacket(buf, buf.length);
            try {
                socket.receive(packet);
            } catch (IOException e) {
                if (socket.isClosed()) return;
                try {
                    Thread.sleep(500);
                } catch (InterruptedException stop) {
                    return;
                }
                continue;
            }
            try {
                answer(packet);
            } catch (Exception ignored) {
                // 局域网里别人的畸形报文，跳过。
            }
        }
    }

    private void answer(DatagramPacket packet) throws IOException {
        Link link = null;
        for (Link l : links) if (l.contains(packet.getAddress().getAddress())) link = l;
        if (link == null) return;
        byte[] d = packet.getData();
        int length = packet.getLength();
        if (length < 12 || (d[2] & 0x80) != 0) return;
        int questions = u16(d, 4);
        int[] at = {12};
        for (int i = 0; i < questions; i++) {
            String name = name(d, length, at);
            int type = u16(d, at[0]);
            boolean unicast = (d[at[0] + 2] & 0x80) != 0;
            at[0] += 4;
            if (at[0] > length) return;
            boolean ours = name.equalsIgnoreCase(NAME) && (type == 1 || type == 28 || type == 255);
            if (!ours) continue;
            boolean legacy = packet.getPort() != PORT;
            byte[] reply = reply(legacy ? u16(d, 0) : 0, legacy, type, link.ip);
            if (legacy || unicast) {
                socket.send(new DatagramPacket(reply, reply.length, packet.getSocketAddress()));
            }
            if (!legacy) {
                socket.setNetworkInterface(NetworkInterface.getByName(link.nic));
                socket.send(new DatagramPacket(reply, reply.length, group));
            }
            return;
        }
    }

    /** 问 IPv6 地址时也附上 IPv4，对方就不必等到超时。 */
    static byte[] reply(int id, boolean legacy, int type, byte[] ip) {
        boolean direct = type != 28;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        put16(out, id);
        put16(out, 0x8400);
        put16(out, legacy ? 1 : 0);
        put16(out, direct ? 1 : 0);
        put16(out, 0);
        put16(out, direct ? 0 : 1);
        if (legacy) {
            putName(out);
            put16(out, type);
            put16(out, 1);
        }
        putName(out);
        put16(out, 1);
        put16(out, legacy ? 1 : 0x8001);
        put16(out, 0);
        put16(out, legacy ? 10 : TTL_SECONDS);
        put16(out, 4);
        out.write(ip, 0, 4);
        return out.toByteArray();
    }

    private static void putName(ByteArrayOutputStream out) {
        for (String label : NAME.split("\\.")) {
            out.write(label.length());
            for (int i = 0; i < label.length(); i++) out.write(label.charAt(i));
        }
        out.write(0);
    }

    private static void put16(ByteArrayOutputStream out, int v) {
        out.write(v >> 8);
        out.write(v);
    }

    private static int u16(byte[] d, int at) {
        return (d[at] & 255) << 8 | (d[at + 1] & 255);
    }

    private static String name(byte[] d, int length, int[] at) {
        StringBuilder sb = new StringBuilder();
        int pos = at[0];
        boolean jumped = false;
        for (int guard = 0; guard < 128; guard++) {
            int n = d[pos] & 255;
            if (n == 0) {
                if (!jumped) at[0] = pos + 1;
                return sb.toString();
            }
            if ((n & 0xc0) == 0xc0) {
                if (!jumped) at[0] = pos + 2;
                jumped = true;
                pos = (n & 0x3f) << 8 | (d[pos + 1] & 255);
            } else {
                if (sb.length() > 0) sb.append('.');
                for (int i = 1; i <= n; i++) sb.append((char) (d[pos + i] & 255));
                pos += n + 1;
            }
            if (pos >= length) throw new IllegalArgumentException("bad name");
        }
        throw new IllegalArgumentException("bad name");
    }
}
