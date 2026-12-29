package dev.sage.rtxmirror;

import android.bluetooth.BluetoothDevice;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Network;
import android.os.Handler;
import android.os.Looper;

/**
 * The whole bike link in one place: Bluetooth, then the cluster WiFi, then the map video.
 * Used both by the app screen (Connect button) and by auto connect (bike turned on).
 */
public final class Link {
    public enum State { IDLE, SEARCHING, BLUETOOTH, WIFI, MIRRORING }

    private static Link inst;
    public static synchronized Link get(Context c) { if (inst == null) inst = new Link(c.getApplicationContext()); return inst; }

    /** Data only: stay linked to the bike and log, but do not take the cluster (so another app, e.g. KlustrKast, can use it). */
    public boolean dataOnly() { return prefs.getBoolean("data_only", false); }

    private final Context ctx;
    private final SharedPreferences prefs;
    private final Handler h = new Handler(Looper.getMainLooper());
    public final Ble ble;
    public final Wifi wifi;
    public volatile Streamer streamer;
    public volatile State state = State.IDLE;
    public volatile String detail = "";
    public volatile boolean active = false;
    private String password = "";
    private boolean triedWithoutBssid = false;
    private Runnable onChange;
    private long startedMs;

    private Link(Context c) {
        ctx = c;
        prefs = c.getSharedPreferences("p", Context.MODE_PRIVATE);
        ble = new Ble(c, new Ble.Events() {
            public void onDevice(BluetoothDevice d, String name, int rssi, boolean has) {
                if (has && state == State.SEARCHING && active) {
                    L.i("Link: found " + name + ", connecting");
                    prefs.edit().putString("bike_mac", d.getAddress()).putString("ssid", name == null ? prefs.getString("ssid", "") : name).apply();
                    set(State.BLUETOOTH, "Connecting to " + (name == null ? "bike" : name));
                    ble.connect(d);
                }
            }
            public void onState(String s) {
                if (s.equals("scan done") && state == State.SEARCHING && active) { set(State.IDLE, "Bike not found. Is the ignition on?"); stopInternal("not found", false); }
            }
            public void onReady() {
                h.removeCallbacks(graceExpire);
                if (bleGraceActive) {
                    bleGraceActive = false;
                    if (streamer != null && videoNet != null && !streamer.isDead()) {
                        L.i("Link: BLE reconnected inside grace window — keeping WiFi, video, and ride alive");
                        DataLog.get(ctx).event("ble_recovered", "kept ride & stream");
                        set(State.MIRRORING, "Mirroring to the cluster");
                        return;
                    }
                }
                set(State.BLUETOOTH, "Bluetooth linked, waiting for the WiFi key");
                DataLog.get(ctx).startSampling();
            }
            public void onPassword(String pw) {
                password = pw;
                h.post(() -> {
                    if (streamer != null && videoNet != null && !streamer.isDead()) return;
                    joinWifi();
                });
            }
            public void onWifiFrame(String a, String shape) {}
            public void onDisconnected(int status) { h.post(() -> pause(status)); }
            public void onGaveUp() { h.post(() -> { if (active) stopInternal("bike off or out of range", true); }); }
        });
        wifi = new Wifi(c, new Wifi.Events() {
            public void onNetwork(Network n) { h.post(() -> startVideo(n)); }
            public void onLost() { if (active) set(State.WIFI, "Cluster WiFi lost, Android is rejoining"); }
            public void onUnavailable() {
                h.post(() -> {
                    if (!active) return;
                    if (!triedWithoutBssid && prefs.getString("bssid", null) != null) {
                        triedWithoutBssid = true;
                        L.i("WiFi: retrying without the saved address");
                        joinWifi();
                    } else set(State.WIFI, "Could not join the cluster WiFi");
                });
            }
            public void onBssid(String b) {
                if (!b.equals(prefs.getString("bssid", null))) {
                    prefs.edit().putString("bssid", b).apply();
                    L.i("WiFi: saved the cluster's WiFi address for next time");
                }
            }
        });
    }

    public void setListener(Runnable r) { onChange = r; }

    private void set(State s, String d) {
        state = s; detail = d;
        Runnable r = onChange;
        if (r != null) h.post(r);
    }

    /** Start from the app or from auto connect. Uses the remembered bike if there is one, otherwise scans. */
    public synchronized void start(String why) {
        if (active) { L.i("Link: already running (" + state + ")"); return; }
        active = true;
        startedMs = System.currentTimeMillis();
        triedWithoutBssid = false;
        password = "";
        L.i("Link: starting (" + why + ")");
        DataLog.get(ctx).event("start", why);
        try { ctx.startForegroundService(new Intent(ctx, StreamService.class)); } catch (Exception e) { L.i("Service start blocked: " + e.getMessage()); }
        String mac = prefs.getString("bike_mac", null);
        if (mac != null) mac = mac.toUpperCase(java.util.Locale.US);
        if (mac != null && android.bluetooth.BluetoothAdapter.checkBluetoothAddress(mac)) {
            set(State.BLUETOOTH, "Connecting to your bike");
            try { ble.connectAddress(mac); }
            catch (Exception e) { L.i("Link: connect failed (" + e.getMessage() + "), scanning instead"); set(State.SEARCHING, "Looking for the bike"); ble.scan(); }
        } else {
            set(State.SEARCHING, "Looking for the bike");
            ble.scan();
        }
    }

    public synchronized void stop(String why) { stopInternal(why, true); }

    private synchronized void stopInternal(String why, boolean savePin) {
        if (!active && streamer == null) return;
        active = false;
        h.removeCallbacks(graceExpire);
        bleGraceActive = false;
        L.i("Link: stopping (" + why + ")");
        DataLog.get(ctx).event("stop", why);
        DataLog.get(ctx).stopSampling();
        if (savePin) saveParkedPin();
        ble.navActive = false;
        Streamer s = streamer; streamer = null;
        if (s != null) new Thread(s::stop).start();
        h.postDelayed(() -> {
            wifi.leave();
            ble.disconnect();
            ctx.stopService(new Intent(ctx, StreamService.class));
        }, s != null ? 600 : 0);
        if (state != State.IDLE || detail.isEmpty()) set(State.IDLE, "Stopped: " + why);
    }

    private static final long BLE_GRACE_MS = 18_000L;
    private static final long FLAP_WINDOW_MS = 60_000L;
    private static final long AUTO_REFRESH_COOLDOWN_MS = 60_000L;
    private final java.util.ArrayDeque<Long> recentFlaps = new java.util.ArrayDeque<>();
    private long lastAutoRefreshMs = 0;
    private boolean bleGraceActive = false;
    private long lastNetLostMs = 0;
    private int lastGraceStatus = 0;
    private final Runnable graceExpire = () -> {
        if (!active || !bleGraceActive) return;
        bleGraceActive = false;
        teardownPause(lastGraceStatus);
    };

    /** Clean one-tap (or auto) cluster reset: clears stale BLE + WiFi + stream and reconnects, keeping the ride open. */
    public synchronized void refreshCluster(String why) {
        if (!active) return;
        L.i("Link: refreshing cluster (" + why + ")");
        DataLog.get(ctx).event("refresh_cluster", why);
        h.removeCallbacks(graceExpire);
        bleGraceActive = false;
        recentFlaps.clear();
        ble.navActive = false;
        Streamer s = streamer; streamer = null;
        if (s != null) new Thread(s::stop).start();
        wifi.leave();
        videoNet = null;
        password = "";
        triedWithoutBssid = false;
        ble.disconnect();
        set(State.BLUETOOTH, "Refreshing cluster connection...");
        h.postDelayed(() -> {
            if (!active) return;
            String mac = prefs.getString("bike_mac", null);
            if (mac != null) mac = mac.toUpperCase(java.util.Locale.US);
            if (mac != null && android.bluetooth.BluetoothAdapter.checkBluetoothAddress(mac)) {
                try { ble.connectAddress(mac); }
                catch (Exception e) { L.i("Link: refresh connect failed (" + e.getMessage() + "), scanning"); ble.scan(); }
            } else {
                ble.scan();
            }
        }, 1500);
    }

    /** Bike switched off or went out of range: hold WiFi/video/ride for 18 s on transient BLE drops (19, 61, 8, ...). */
    private synchronized void pause(int status) {
        if (!active) return;
        if (status == 19 || status == 61) {
            long now = android.os.SystemClock.elapsedRealtime();
            recentFlaps.addLast(now);
            while (!recentFlaps.isEmpty() && now - recentFlaps.peekFirst() > FLAP_WINDOW_MS) {
                recentFlaps.removeFirst();
            }
            if (recentFlaps.size() >= 3 && now - lastAutoRefreshMs > AUTO_REFRESH_COOLDOWN_MS) {
                lastAutoRefreshMs = now;
                refreshCluster("auto: " + recentFlaps.size() + " BLE status 19/61 flaps in 60 s");
                return;
            }
        }
        if (streamer != null && !streamer.isDead()) {
            if (!bleGraceActive) {
                bleGraceActive = true;
                lastGraceStatus = status;
                L.i("Link: BLE lost (status " + status + "), holding WiFi/video/ride for 18 s while reconnecting");
                DataLog.get(ctx).event("ble_flap", "status " + status);
                h.removeCallbacks(graceExpire);
                h.postDelayed(graceExpire, BLE_GRACE_MS);
            }
            return;
        }
        // If onNetLost() just stopped the streamer moments before status 8/19 arrived, keep the ride alive for 18 s.
        if (bleGraceActive || (lastNetLostMs > 0 && android.os.SystemClock.elapsedRealtime() - lastNetLostMs < 5_000L)) {
            if (!bleGraceActive) {
                bleGraceActive = true;
                lastGraceStatus = status;
                L.i("Link: BLE lost (status " + status + ") right after WiFi drop — holding ride open for 18 s");
                DataLog.get(ctx).event("ble_flap", "post_net_lost status " + status);
                h.removeCallbacks(graceExpire);
                h.postDelayed(graceExpire, BLE_GRACE_MS);
            }
            return;
        }
        teardownPause(status);
    }

    private synchronized void teardownPause(int status) {
        if (!active) return;
        h.removeCallbacks(graceExpire);
        bleGraceActive = false;
        L.i("Link: bike link lost (status " + status + "), pausing video and waiting for the bike");
        DataLog.get(ctx).event("pause", "status " + status);
        DataLog.get(ctx).stopSampling();
        saveParkedPin();
        ble.navActive = false;
        Streamer s = streamer; streamer = null;
        if (s != null) new Thread(s::stop).start();
        wifi.leave();
        videoNet = null;
        password = "";
        triedWithoutBssid = false;
        set(State.BLUETOOTH, "Bike off or out of range. Waiting for it...");
    }

    private void joinWifi() {
        if (!active) return;
        if (dataOnly()) { set(State.BLUETOOTH, "Data only: logging the bike. The cluster is free for another app."); return; }
        String ssid = prefs.getString("ssid", "");
        if (ssid.isEmpty()) { set(State.WIFI, "Cluster WiFi name unknown"); return; }
        if (password.isEmpty()) return;
        set(State.WIFI, "Joining the cluster WiFi");
        String bssid = triedWithoutBssid ? null : prefs.getString("bssid", null);
        wifi.join(ssid, password, false, true, bssid);
    }

    private Network videoNet;

    /** Restarts the video on the same WiFi (switching between our map and phone mirroring). */
    public void restartVideo(String why) {
        h.post(() -> {
            Network n = videoNet;
            if (!active || n == null) return;
            L.i("Link: restarting the video (" + why + ")");
            Streamer old = streamer;
            streamer = null;
            new Thread(() -> { if (old != null) old.stop(); h.post(() -> startVideo(n)); }).start();
        });
    }

    private void startVideo(Network n) {
        if (!active) return;
        videoNet = n;
        Streamer old = streamer;
        if (old != null && old.net == n) return;
        if (old != null) { L.i("WiFi: network changed, restarting video on the new link"); streamer = null; }
        set(State.MIRRORING, "Starting the map");
        new Thread(() -> {
            if (old != null) old.stop();
            Streamer s = new Streamer(n, ctx);
            s.mapMode = prefs.getBoolean("map", true);
            s.onProjection = () -> { ble.navActive = true; set(State.MIRRORING, "Mirroring to the cluster"); };
            s.onNetLost = () -> {
                if (!active || streamer != s) return;
                lastNetLostMs = android.os.SystemClock.elapsedRealtime();
                L.i("Link: WiFi link died (ENETUNREACH/ENONET), stopping dead stream and rejoining");
                DataLog.get(ctx).event("wifi_recover", "rejoining after network loss");
                streamer = null;
                videoNet = null;
                new Thread(s::stop).start();
                wifi.leave();
                if (!password.isEmpty()) h.postDelayed(Link.this::joinWifi, 1200);
            };
            streamer = s;
            try { s.start(); } catch (Exception e) {
                L.i("Video start failed: " + e);
                streamer = null;
                String msg = String.valueOf(e.getMessage());
                if (msg.contains("EPERM") || msg.contains("Operation not permitted")) {
                    set(State.WIFI, "Blocked by VPN — turn off VPN or exclude RTX BuckBeak");
                } else {
                    set(State.WIFI, "Video failed to start");
                }
            }
        }).start();
    }

    private long pinFixMs = 0;

    private void saveParkedPin() {
        if (Double.isNaN(Bike.lat)) return;
        if (Bike.gpsMs == pinFixMs) return; // already saved for this fix
        pinFixMs = Bike.gpsMs;
        if (System.currentTimeMillis() - Bike.gpsMs > 10 * 60_000) return;
        prefs.edit().putString("park_lat", String.valueOf(Bike.lat)).putString("park_lon", String.valueOf(Bike.lon))
                .putLong("park_t", System.currentTimeMillis()).apply();
        L.i("Parked pin saved");
        DataLog.get(ctx).event("parked", Bike.lat + "," + Bike.lon);
    }

    public long uptimeMs() { return active ? System.currentTimeMillis() - startedMs : 0; }
}
