package com.gathin.tvhome;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;

import java.lang.reflect.Method;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Lightweight Wi-Fi & Bluetooth status/device data helper used by MainActivity's
 * native frosted-glass launcher menus (popup_inputs / item_input).
 */
final class NetworkQuickDialog {

    static final class WifiEntry {
        final String ssid;
        final String status;
        final boolean connected;

        WifiEntry(String ssid, String status, boolean connected) {
            this.ssid = ssid;
            this.status = status;
            this.connected = connected;
        }
    }

    static final class WifiSnapshot {
        final String activeTitle;
        final String activeStatus;
        final boolean connected;
        final List<WifiEntry> nearby;

        WifiSnapshot(String activeTitle, String activeStatus, boolean connected, List<WifiEntry> nearby) {
            this.activeTitle = activeTitle;
            this.activeStatus = activeStatus;
            this.connected = connected;
            this.nearby = nearby;
        }
    }

    static final class BtDeviceEntry {
        final String name;
        final String status;
        final boolean connected;

        BtDeviceEntry(String name, String status, boolean connected) {
            this.name = name;
            this.status = status;
            this.connected = connected;
        }
    }

    static final class BtSnapshot {
        final boolean supported;
        final boolean enabled;
        final List<BtDeviceEntry> devices;

        BtSnapshot(boolean supported, boolean enabled, List<BtDeviceEntry> devices) {
            this.supported = supported;
            this.enabled = enabled;
            this.devices = devices;
        }
    }

    static WifiSnapshot readWifi(Context ctx) {
        WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        boolean ethernet = isEthernetConnected(ctx);
        boolean wifiOn = wm != null && wm.isWifiEnabled();
        String ip = localIpv4();
        String activeSsid = "";
        String activeTitle;
        String activeStatus;
        boolean connected = false;

        if (ethernet) {
            connected = true;
            activeTitle = "Ethernet (LAN)";
            activeStatus = ip.isEmpty() ? "Terhubung" : "Terhubung · " + ip;
        } else if (wm != null && wifiOn) {
            WifiInfo info = null;
            try { info = wm.getConnectionInfo(); } catch (Throwable ignored) {}
            if (info != null && info.getNetworkId() != -1) {
                connected = true;
                activeSsid = cleanSsid(info.getSSID());
                int pct = WifiManager.calculateSignalLevel(info.getRssi(), 101);
                String band = (Build.VERSION.SDK_INT >= 21 && info.getFrequency() >= 4900) ? "5 GHz" : "2.4 GHz";
                activeTitle = activeSsid.isEmpty() ? "Wi-Fi Terhubung" : activeSsid;
                activeStatus = pct + "% · " + band + (ip.isEmpty() ? "" : " · " + ip);
            } else {
                activeTitle = "Wi-Fi Aktif";
                activeStatus = "Belum terhubung";
            }
        } else {
            activeTitle = "Wi-Fi Nonaktif";
            activeStatus = "Mati";
        }

        List<WifiEntry> nearby = new ArrayList<>();
        for (ScanResult sr : deduplicateScans(wm)) {
            if (nearby.size() >= 4) break;
            String ssid = sr.SSID == null ? "" : sr.SSID.trim();
            if (ssid.isEmpty()) continue;
            if (!activeSsid.isEmpty() && activeSsid.equalsIgnoreCase(ssid)) continue;
            int pct = WifiManager.calculateSignalLevel(sr.level, 101);
            String band = sr.frequency >= 4900 ? "5 GHz" : "2.4 GHz";
            nearby.add(new WifiEntry(ssid, pct + "% · " + band, false));
        }
        return new WifiSnapshot(activeTitle, activeStatus, connected, nearby);
    }

    static void triggerWifiScan(Context ctx) {
        try {
            WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null && wm.isWifiEnabled()) wm.startScan();
        } catch (Throwable ignored) {}
    }

    static BtSnapshot readBluetooth() {
        BluetoothAdapter bt = BluetoothAdapter.getDefaultAdapter();
        if (bt == null) return new BtSnapshot(false, false, Collections.emptyList());
        boolean enabled = false;
        try { enabled = bt.isEnabled(); } catch (Throwable ignored) {}
        if (!enabled) return new BtSnapshot(true, false, Collections.emptyList());

        List<BluetoothDevice> bonded = new ArrayList<>();
        try {
            Set<BluetoothDevice> set = bt.getBondedDevices();
            if (set != null) bonded.addAll(set);
        } catch (Throwable ignored) {}

        Collections.sort(bonded, (a, b) -> {
            boolean ca = isBtConnected(a);
            boolean cb = isBtConnected(b);
            if (ca != cb) return ca ? -1 : 1;
            return safeBtName(a).compareToIgnoreCase(safeBtName(b));
        });

        List<BtDeviceEntry> out = new ArrayList<>();
        for (BluetoothDevice dev : bonded) {
            if (out.size() >= 5) break;
            boolean conn = isBtConnected(dev);
            String kind = btCategory(dev);
            out.add(new BtDeviceEntry(safeBtName(dev), conn ? "Terhubung" : kind, conn));
        }
        return new BtSnapshot(true, true, out);
    }

    static boolean toggleBluetooth() {
        try {
            BluetoothAdapter bt = BluetoothAdapter.getDefaultAdapter();
            if (bt == null) return false;
            return bt.isEnabled() ? bt.disable() : bt.enable();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isEthernetConnected(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            Network net = cm.getActiveNetwork();
            if (net == null) return false;
            NetworkCapabilities nc = cm.getNetworkCapabilities(net);
            return nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static List<ScanResult> deduplicateScans(WifiManager wm) {
        if (wm == null) return Collections.emptyList();
        try {
            List<ScanResult> raw = wm.getScanResults();
            if (raw == null || raw.isEmpty()) return Collections.emptyList();
            Map<String, ScanResult> best = new LinkedHashMap<>();
            for (ScanResult sr : raw) {
                if (sr == null || sr.SSID == null) continue;
                String ssid = sr.SSID.trim();
                if (ssid.isEmpty()) continue;
                ScanResult prev = best.get(ssid);
                if (prev == null || sr.level > prev.level) best.put(ssid, sr);
            }
            List<ScanResult> list = new ArrayList<>(best.values());
            Collections.sort(list, (a, b) -> Integer.compare(b.level, a.level));
            return list;
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    private static String cleanSsid(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.startsWith("\"") && s.endsWith("\"") && s.length() >= 2) {
            s = s.substring(1, s.length() - 1);
        }
        return "<unknown ssid>".equalsIgnoreCase(s) ? "" : s;
    }

    private static String localIpv4() {
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface ni = ifaces.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) {
                        return a.getHostAddress();
                    }
                }
            }
        } catch (Throwable ignored) {}
        return "";
    }

    private static boolean isBtConnected(BluetoothDevice dev) {
        if (dev == null) return false;
        try {
            Method m = dev.getClass().getMethod("isConnected");
            return Boolean.TRUE.equals(m.invoke(dev));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String safeBtName(BluetoothDevice dev) {
        if (dev == null) return "Perangkat Bluetooth";
        try {
            String n = dev.getName();
            if (n != null && !n.trim().isEmpty()) return n.trim();
            String a = dev.getAddress();
            return a != null ? a : "Perangkat Bluetooth";
        } catch (Throwable ignored) {
            return "Perangkat Bluetooth";
        }
    }

    private static String btCategory(BluetoothDevice dev) {
        try {
            BluetoothClass bc = dev.getBluetoothClass();
            if (bc == null) return "Tersimpan";
            switch (bc.getMajorDeviceClass()) {
                case BluetoothClass.Device.Major.AUDIO_VIDEO: return "Audio";
                case BluetoothClass.Device.Major.PERIPHERAL: return "Remote / Input";
                case BluetoothClass.Device.Major.PHONE: return "Smartphone";
                default: return "Tersimpan";
            }
        } catch (Throwable ignored) {
            return "Tersimpan";
        }
    }
}
