package io.github.nixnaug.flow;

import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 找出热点（Wi-Fi / USB / 蓝牙共享）所在的网卡。
 *
 * 系统没有给普通应用查询热点状态的公开接口，但上网用的网卡都能从 ConnectivityManager
 * 查到，热点网卡查不到：剩下的、带内网 IPv4 地址的网卡就是热点。
 */
final class Hotspot {
    private static final Pattern NEVER = Pattern.compile(
            "^(lo|tun|testtun|ppp|dummy|rmnet|r_rmnet|rev_rmnet|ccmni|v4-|clat|ifb|sit|ip6|ip_vti|gre|erspan|p2p|aware|nan|epdg|ipsec|umts|pdp|seth_|wwan).*");

    final String name;
    final Inet4Address address;
    final int prefix;

    private Hotspot(String name, Inet4Address address, int prefix) {
        this.name = name;
        this.address = address;
        this.prefix = prefix;
    }

    /** 与系统的编号一致：0 = Wi-Fi，1 = USB，2 = 蓝牙。 */
    int type() {
        return name.startsWith("bt") ? 2 : name.matches("(rndis|usb|ncm).*") ? 1 : 0;
    }

    static boolean wifi(List<Hotspot> list) {
        for (Hotspot h : list) if (h.type() == 0) return true;
        return false;
    }

    String host() {
        return address.getHostAddress();
    }

    String subnet() {
        byte[] b = address.getAddress();
        for (int bit = prefix; bit < 32; bit++) b[bit / 8] &= (byte) ~(0x80 >> (bit % 8));
        return (b[0] & 255) + "." + (b[1] & 255) + "." + (b[2] & 255) + "." + (b[3] & 255) + "/" + prefix;
    }

    static List<Hotspot> find(ConnectivityManager cm) {
        List<Hotspot> found = new ArrayList<Hotspot>();
        try {
            Set<String> upstream = new HashSet<String>();
            for (Network network : cm.getAllNetworks()) {
                NetworkCapabilities caps = cm.getNetworkCapabilities(network);
                LinkProperties link = cm.getLinkProperties(network);
                if (link == null || link.getInterfaceName() == null) continue;
                if (caps != null && !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        && !caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                    continue;
                }
                upstream.add(link.getInterfaceName());
            }
            for (NetworkInterface nic : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                String name = nic.getName();
                if (upstream.contains(name) || NEVER.matcher(name).matches()) continue;
                if (!nic.isUp() || nic.isLoopback() || nic.isPointToPoint()) continue;
                for (InterfaceAddress a : nic.getInterfaceAddresses()) {
                    InetAddress ip = a.getAddress();
                    int prefix = a.getNetworkPrefixLength();
                    if (ip instanceof Inet4Address && ip.isSiteLocalAddress() && prefix >= 16 && prefix < 31) {
                        found.add(new Hotspot(name, (Inet4Address) ip, prefix));
                    }
                }
            }
        } catch (Exception ignored) {
            // 网卡正在变化时枚举会失败，下一轮再查。
        }
        return found;
    }

    static String key(List<Hotspot> list) {
        StringBuilder sb = new StringBuilder();
        for (Hotspot h : list) sb.append(h.name).append('=').append(h.host()).append('/').append(h.prefix).append(';');
        return sb.toString();
    }
}
