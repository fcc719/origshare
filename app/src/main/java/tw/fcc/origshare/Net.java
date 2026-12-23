package tw.fcc.origshare;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

final class Net {
    private Net() { }

    /** [label, ipv4, hint]. Wi-Fi first, then hotspot; VPN / cellular / virtual links skipped. */
    static List<String[]> localAddresses() {
        List<String[]> wifi = new ArrayList<>(), hotspot = new ArrayList<>(), other = new ArrayList<>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                String n = ni.getName();
                if (n.startsWith("rmnet") || n.startsWith("ccmni") || n.startsWith("dummy")
                        || n.startsWith("tun") || n.startsWith("p2p") || n.startsWith("vgate")
                        || n.startsWith("ipsec") || n.startsWith("v4-") || n.startsWith("clat")) continue;
                for (InetAddress ia : Collections.list(ni.getInetAddresses())) {
                    if (!(ia instanceof Inet4Address) || ia.isLoopbackAddress()) continue;
                    String ip = ia.getHostAddress();
                    if (n.equals("wlan0")) {
                        wifi.add(new String[]{"Wi-Fi", ip, "另一支手機要連同一個 Wi-Fi"});
                    } else if (n.startsWith("ap") || n.startsWith("swlan") || n.startsWith("wlan")) {
                        hotspot.add(new String[]{"這支手機的熱點", ip, "另一支手機要連上這支手機的熱點"});
                    } else {
                        other.add(new String[]{n, ip, "其他網路"});
                    }
                }
            }
        } catch (Exception ignored) {
        }
        List<String[]> out = new ArrayList<>(wifi);
        out.addAll(hotspot);
        out.addAll(other);
        return out;
    }
}
