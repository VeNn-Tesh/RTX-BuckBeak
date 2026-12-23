package dev.sage.rtxmirror;

import android.content.Context;
import android.net.*;
import android.net.wifi.WifiNetworkSpecifier;

/** Joins the cluster's own hotspot without touching the phone's normal WiFi or mobile data. */
public final class Wifi {
    public interface Events { void onNetwork(Network n); void onLost(); default void onUnavailable() {} default void onBssid(String bssid) {} }
    private final ConnectivityManager cm;
    private final Events ev;
    private ConnectivityManager.NetworkCallback cb;
    public volatile Network network;

    public Wifi(Context c, Events e) { cm = c.getSystemService(ConnectivityManager.class); ev = e; }

    private String joinedSsid = null;

    public void join(String ssid, String pw, boolean wpa3, boolean hidden) { join(ssid, pw, wpa3, hidden, null); }

    /** bssid: the cluster's WiFi address from an earlier join. With it, Android can reuse your earlier approval. */
    public void join(String ssid, String pw, boolean wpa3, boolean hidden, String bssid) {
        if (cb != null && ssid.equals(joinedSsid)) {
            L.i("WiFi: already " + (network != null ? "joined to" : "joining") + " \"" + ssid + "\". Not asking again, because a second request drops the link.");
            return;
        }
        leave();
        joinedSsid = ssid;
        WifiNetworkSpecifier.Builder b = new WifiNetworkSpecifier.Builder().setSsid(ssid);
        if (hidden) b.setIsHiddenSsid(true);
        if (bssid != null) { try { b.setBssid(android.net.MacAddress.fromString(bssid)); } catch (Exception e) { bssid = null; } }
        if (pw != null && !pw.isEmpty()) { if (wpa3) b.setWpa3Passphrase(pw); else b.setWpa2Passphrase(pw); }
        NetworkRequest req = new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .setNetworkSpecifier(b.build())
                .build();
        final boolean withBssid = bssid != null;
        cb = new ConnectivityManager.NetworkCallback(ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO) {
            private boolean bssidSent = false;
            @Override public void onCapabilitiesChanged(Network n, NetworkCapabilities caps) {
                if (bssidSent) return;
                if (caps.getTransportInfo() instanceof android.net.wifi.WifiInfo) {
                    String b = ((android.net.wifi.WifiInfo) caps.getTransportInfo()).getBSSID();
                    if (b != null && !b.equals("02:00:00:00:00:00")) { bssidSent = true; ev.onBssid(b); }
                }
            }
            @Override public void onAvailable(Network n) {
                network = n;
                LinkProperties lp = cm.getLinkProperties(n);
                StringBuilder s = new StringBuilder("WiFi: joined cluster hotspot.");
                if (lp != null) {
                    for (LinkAddress a : lp.getLinkAddresses()) s.append(" phone IP ").append(a);
                    for (RouteInfo r : lp.getRoutes()) if (r.getGateway() != null && !r.getGateway().isAnyLocalAddress()) s.append(" gateway ").append(r.getGateway().getHostAddress());
                }
                L.i(s.toString());
                ev.onNetwork(n);
            }
            @Override public void onUnavailable() { L.i("WiFi: could not join" + (withBssid ? " using the saved cluster address" : "") + "."); cb = null; joinedSsid = null; ev.onUnavailable(); }
            @Override public void onLost(Network n) { L.i("WiFi: cluster hotspot lost"); network = null; ev.onLost(); }
        };
        L.i("WiFi: asking Android to join \"" + ssid + "\" (" + (wpa3 ? "WPA3" : "WPA2") + (hidden ? ", hidden" : "") + (withBssid ? ", saved address" : "") + "). If Android asks, tap Connect.");
        cm.requestNetwork(req, cb);
    }

    public void leave() {
        if (cb != null) { try { cm.unregisterNetworkCallback(cb); } catch (Exception ignored) {} cb = null; }
        network = null;
        joinedSsid = null;
    }
}
