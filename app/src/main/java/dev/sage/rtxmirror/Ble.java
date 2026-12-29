package dev.sage.rtxmirror;

import android.annotation.SuppressLint;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import java.util.*;

/** BLE link to the cluster: scan, connect, notifications, frame writes. */
@SuppressLint("MissingPermission")
public final class Ble {
    public static final UUID SERVICE = UUID.fromString("5456534D-5647-5341-5342-454E544F5251");
    public static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    public static final int SHORT_A = 0x5352, SHORT_B = 0x5354;

    public interface Events {
        void onDevice(BluetoothDevice d, String name, int rssi, boolean hasService);
        void onState(String s);
        void onPassword(String pw);
        void onWifiFrame(String ascii, String shape);
        default void onReady() {}
        default void onGaveUp() {}
        default void onDisconnected(int status) {}
    }

    private final Context ctx;
    private final Events ev;
    private final Handler h = new Handler(Looper.getMainLooper());
    private BluetoothLeScanner scanner;
    private ScanCallback scanCb;
    private volatile BluetoothGatt gatt;
    private BluetoothGattCharacteristic writeCh;
    private final ArrayDeque<byte[]> queue = new ArrayDeque<>();
    private boolean writing = false;
    private final Set<String> seen = new HashSet<>();
    private String password = "";
    private final Map<Integer, Integer> typeCounts = new java.util.concurrent.ConcurrentSkipListMap<>();
    public volatile boolean connected = false;
    public volatile boolean ready = false;
    public volatile boolean autoKeepalive = true;
    public volatile boolean navActive = false;
    /** Call state for the cluster, sent in every keepalive: 0 idle, 1 active, 2 ended. */
    public volatile int callFlag = 0;
    public boolean isReady() { return ready; }
    private boolean navWasActive = false;
    private int navSent = 0;
    private int badChk = 0, kaSent = 0;
    private volatile int reconnects = 0;
    private BluetoothDevice lastDevice;
    private boolean userDisconnect = false;

    private final Runnable keepalive = new Runnable() {
        @Override public void run() {
            if (!ready) return;
            if (autoKeepalive) {
                byte[] f = Frames.keepalive(batteryPct(), signalBars(), callFlag);
                kaSent++;
                if (kaSent <= 2) send(f, "keepalive 0x4A");
                else { synchronized (queue) { queue.add(f); } pump(); }
                if (kaSent == 3) L.i("BLE: keepalive continues every 1 s (not logged)");
            }
            if (navActive) {
                boolean wantEtaBar = ctx.getSharedPreferences("p", Context.MODE_PRIVATE).getBoolean("show_cluster_eta", true);
                boolean routing = AaNav.fresh() || Guide.active() || Nav.navigating();
                boolean useNav = routing || !AaReceiver.enabled(ctx) || wantEtaBar;
                if (useNav) {
                    byte[] nf = navFrame();
                    navSent++;
                    if (navSent <= 2) send(nf, "nav frame (route active)");
                    else { synchronized (queue) { queue.add(nf); } pump(); }
                    h.postDelayed(() -> { if (ready && navActive) { synchronized (queue) { queue.add(navFrame()); } pump(); } }, 500);
                    navWasActive = true;
                } else if (navWasActive) {
                    send(Frames.navOff(), "nav off (ETA bar hidden)");
                    navWasActive = false; navSent = 0;
                } else {
                    if (navSent == 0) {
                        send(Frames.navOff(), "nav off (ETA bar off in AA mode)");
                        navSent = 1;
                    }
                }
            } else if (navWasActive) {
                send(Frames.navOff(), "nav off");
                navWasActive = false; navSent = 0;
            }
            h.postDelayed(this, 1000);
        }
    };

    /** Live turn from AA nav channel, Google Maps notification, or BuckBeak routing; fallback keeps cluster map pane open. */
    private static byte[] navFrame() {
        if (AaNav.fresh()) return Frames.nav(AaNav.clusterCode(), AaNav.nextM, AaNav.remainM, AaNav.etaMin, 0xFF);
        if (Guide.active()) return Frames.nav(Guide.code, Guide.nextM, Guide.remainM, Guide.etaMin, 0xFF);
        if (Nav.navigating()) return Frames.nav(Nav.code, Nav.nextM, Nav.remainM, Nav.etaMin, 0xFF);
        return Frames.nav(87, 500, 5000, 10, 0xFF);
    }

    private void onReady() {
        ready = true;
        kaSent = 0;
        reconnects = 0;
        password = ""; // so the WiFi key is handed over again after every reconnect
        MediaWatch.resetCache();
        ev.onReady();
        send(Frames.initRider("RTX"), "init rider 0x52");
        h.postDelayed(() -> { if (ready) send(Frames.initDate(ctx), "init 0x7E"); }, 300);
        h.removeCallbacks(keepalive);
        h.postDelayed(keepalive, 600);
    }

    private int batteryPct() {
        try {
            android.os.BatteryManager bm = ctx.getSystemService(android.os.BatteryManager.class);
            return bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY);
        } catch (Exception e) { return -1; }
    }

    private int signalBars() {
        try {
            android.telephony.TelephonyManager tm = ctx.getSystemService(android.telephony.TelephonyManager.class);
            android.telephony.SignalStrength ss = tm.getSignalStrength();
            return ss == null ? 0 : Math.min(4, ss.getLevel());
        } catch (Exception e) { return 0; }
    }

    static byte[] dateBytes() {
        java.util.Calendar c = java.util.Calendar.getInstance();
        return new byte[]{(byte) c.get(java.util.Calendar.DAY_OF_MONTH), (byte) (c.get(java.util.Calendar.MONTH) + 1),
                (byte) (c.get(java.util.Calendar.YEAR) % 100), (byte) c.get(java.util.Calendar.HOUR_OF_DAY),
                (byte) c.get(java.util.Calendar.MINUTE), (byte) c.get(java.util.Calendar.SECOND)};
    }

    public Ble(Context c, Events e) { ctx = c.getApplicationContext(); ev = e; }

    private static int shortId(UUID u) { return (int) ((u.getMostSignificantBits() >>> 32) & 0xFFFF); }

    public void scan() {
        BluetoothManager bm = ctx.getSystemService(BluetoothManager.class);
        BluetoothAdapter ad = bm == null ? null : bm.getAdapter();
        if (ad == null || !ad.isEnabled()) { L.i("BLE: Bluetooth is off. Turn it on and retry."); return; }
        stopScan();
        seen.clear();
        scanner = ad.getBluetoothLeScanner();
        scanCb = new ScanCallback() {
            @Override public void onScanResult(int type, ScanResult r) {
                BluetoothDevice d = r.getDevice();
                String addr = d.getAddress();
                ScanRecord rec = r.getScanRecord();
                String name = rec != null && rec.getDeviceName() != null ? rec.getDeviceName() : d.getName();
                boolean has = false;
                if (rec != null && rec.getServiceUuids() != null)
                    for (ParcelUuid p : rec.getServiceUuids()) {
                        UUID u = p.getUuid();
                        if (u.equals(SERVICE) || shortId(u) == SHORT_A || shortId(u) == SHORT_B) has = true;
                    }
                if (name == null && !has) return; // skip anonymous beacons
                if (seen.add(addr)) {
                    L.i("BLE seen: " + (name == null ? "(no name)" : name) + " " + L.mask(addr) + " rssi " + r.getRssi() + (has ? "  <-- cluster service" : ""));
                    ev.onDevice(d, name, r.getRssi(), has);
                }
            }
            @Override public void onScanFailed(int code) { L.i("BLE scan failed, code " + code); }
        };
        ScanSettings s = new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build();
        scanner.startScan(null, s, scanCb);
        L.i("BLE: scanning for 12 s. Keep the bike ignition on and TVS Connect force stopped.");
        h.postDelayed(() -> { if (scanCb != null) { stopScan(); if (!connected) ev.onState("scan done"); } }, 12_000);
    }

    public void stopScan() {
        if (scanner != null && scanCb != null) {
            try { scanner.stopScan(scanCb); } catch (Exception ignored) {}
            L.i("BLE: scan stopped");
        }
        scanCb = null;
    }

    /** Connect straight to a remembered bike, no scan needed. */
    public void connectAddress(String mac) {
        BluetoothManager bm = ctx.getSystemService(BluetoothManager.class);
        BluetoothAdapter ad = bm == null ? null : bm.getAdapter();
        if (ad == null || !ad.isEnabled()) { L.i("BLE: Bluetooth is off"); ev.onGaveUp(); return; }
        reconnects = 0;
        // Android wants upper case letters here; the companion pairing hands us lower case.
        String m = mac == null ? "" : mac.trim().toUpperCase(java.util.Locale.US);
        if (!BluetoothAdapter.checkBluetoothAddress(m)) { L.i("BLE: saved bike address is invalid"); ev.onGaveUp(); return; }
        connect(ad.getRemoteDevice(m));
    }

    public void connect(BluetoothDevice d) {
        stopScan();
        disconnect();
        userDisconnect = false;
        lastDevice = d;
        password = "";
        L.i("BLE: connecting to " + L.mask(d.getAddress()) + ", bond state " + d.getBondState());
        ev.onState("connecting");
        gatt = d.connectGatt(ctx, false, cb, BluetoothDevice.TRANSPORT_LE);
    }

    public void disconnect() {
        userDisconnect = true;
        h.removeCallbacks(keepalive);
        ready = false; connected = false; writeCh = null;
        synchronized (queue) { queue.clear(); writing = false; }
        if (gatt != null) { try { gatt.disconnect(); gatt.close(); } catch (Exception ignored) {} gatt = null; }
    }

    public void send(byte[] frame, String what) {
        if (!ready || writeCh == null) { if (what != null) L.i("BLE: not ready, can't send " + what); return; }
        if (what != null) L.i("BLE tx " + what + ": " + L.hex(frame));
        synchronized (queue) { queue.add(frame); }
        pump();
    }

    private void pump() {
        byte[] next;
        synchronized (queue) {
            if (writing || queue.isEmpty() || gatt == null || writeCh == null) return;
            next = queue.poll();
            writing = true;
        }
        int props = writeCh.getProperties();
        int wt = (props & BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
                ? BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE : BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT;
        int rc;
        if (Build.VERSION.SDK_INT >= 33) rc = gatt.writeCharacteristic(writeCh, next, wt);
        else { writeCh.setWriteType(wt); writeCh.setValue(next); rc = gatt.writeCharacteristic(writeCh) ? 0 : -1; }
        if (rc != 0) L.i("BLE: write returned " + rc);
        if (wt == BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE || rc != 0) {
            h.postDelayed(() -> { synchronized (queue) { writing = false; } pump(); }, 60);
        }
    }

    public String typeSummary() {
        StringBuilder s = new StringBuilder();
        for (Map.Entry<Integer, Integer> e : typeCounts.entrySet())
            s.append(String.format("0x%02X x%d  ", e.getKey(), e.getValue()));
        return s.toString();
    }

    private void onFrame(byte[] raw, UUID from) {
        Frames.Decoded d = Frames.decode(raw);
        typeCounts.merge(d.type, 1, Integer::sum);
        if (d.type != 0x29 && d.body != null) {
            Bike.onFrame(d);
            try { ButtonTest.onFrame(d.type, d.body); } catch (Exception ignored) {}
            DataLog.get(ctx).frame(d.type, d.body);
        }
        if (d.body != null && !Frames.checksumOk(d.body)) {
            badChk++;
            if (badChk <= 5) L.i("BLE rx checksum MISMATCH: " + (d.type == 0x29 ? "(0x29, hidden)" : L.hex(d.body)));
        }
        if (d.type == 0x29) {
            String a = Frames.ascii(d.body);
            String shape = Frames.shape(d.body);
            Integer n29 = typeCounts.get(0x29);
            if (n29 != null && n29 <= 10)
                L.i("BLE rx 0x29 WiFi frame #" + n29 + " (" + d.mode + "), " + a.length() + " printable chars, shape " + shape + " (a letter, d digit, s symbol, 0 zero, x other). Text hidden.");
            ev.onWifiFrame(a, shape);
            if (!a.isEmpty() && password.isEmpty()) { password = a; ev.onPassword(a); }
            return;
        }
        if (d.type == 0xCD) {
            int code = (d.body != null && d.body.length > 2) ? (d.body[2] & 0xFF) : -1;
            L.i(String.format(java.util.Locale.US, "BLE rx: cluster graceful disconnect (0xCD, code=%d)", code));
            return;
        }
        if (d.type == 0x80) {
            Integer n80 = typeCounts.get(0x80);
            if (n80 != null && n80 == 1) L.i("BLE rx: paired TPMS sensor IDs (0x80)");
            return;
        }
        Integer c = typeCounts.get(d.type);
        if (c != null && c <= 5)
            L.i(String.format("BLE rx type 0x%02X (%s) raw: %s | decoded: %s", d.type, d.mode, L.hex(raw), L.hex(d.body)));
        else if (c != null && c % 50 == 0)
            L.i("BLE rx counts: " + typeSummary());
    }

    private final BluetoothGattCallback cb = new BluetoothGattCallback() {
        @Override public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            if (g != gatt) {
                L.i("BLE: ignoring stale callback state=" + newState + " status=" + status);
                try { g.close(); } catch (Exception ignored) {}
                return;
            }
            L.i("BLE: state " + newState + " status " + status);
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                connected = true; ev.onState("connected, discovering");
                h.postDelayed(() -> { if (g == gatt) g.discoverServices(); }, 300);
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                connected = false; ready = false; ev.onState("disconnected (status " + status + ")");
                L.i("BLE: disconnected. Status 8 = timeout, 19 = cluster closed it, 133 = generic error.");
                h.removeCallbacks(keepalive);
                if (!userDisconnect) ev.onDisconnected(status);
                if (!userDisconnect && lastDevice != null && reconnects < 5) {
                    reconnects++;
                    L.i("BLE: reconnecting in 2 s (try " + reconnects + " of 5)");
                    final BluetoothDevice d = lastDevice;
                    h.postDelayed(() -> {
                        if (!userDisconnect && g == gatt) {
                            try { g.close(); } catch (Exception ignored) {}
                            gatt = d.connectGatt(ctx, false, cb, BluetoothDevice.TRANSPORT_LE);
                        }
                    }, 2000);
                } else if (!userDisconnect) {
                    L.i("BLE: bike not reachable after " + reconnects + " tries, giving up");
                    try { g.close(); } catch (Exception ignored) {}
                    gatt = null;
                    ev.onGaveUp();
                }
            }
        }

        @Override public void onServicesDiscovered(BluetoothGatt g, int status) {
            if (g != gatt) return;
            L.i("BLE: services discovered, status " + status);
            BluetoothGattCharacteristic notifyCh = null, wCh = null;
            for (BluetoothGattService s : g.getServices()) {
                boolean target = s.getUuid().equals(SERVICE);
                L.i("  service " + s.getUuid() + (target ? "  <-- cluster" : ""));
                for (BluetoothGattCharacteristic c : s.getCharacteristics()) {
                    int p = c.getProperties();
                    int sid = shortId(c.getUuid());
                    boolean candidate = target || sid == SHORT_A || sid == SHORT_B;
                    L.i(String.format("    char %s props 0x%02X%s", c.getUuid(), p, candidate ? " *" : ""));
                    if (!candidate) continue;
                    if (notifyCh == null && (p & (BluetoothGattCharacteristic.PROPERTY_NOTIFY | BluetoothGattCharacteristic.PROPERTY_INDICATE)) != 0) notifyCh = c;
                    if (wCh == null && (p & (BluetoothGattCharacteristic.PROPERTY_WRITE | BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)) != 0) wCh = c;
                }
            }
            writeCh = wCh;
            L.i("BLE: write char " + (wCh == null ? "NOT FOUND" : wCh.getUuid()) + ", notify char " + (notifyCh == null ? "NOT FOUND" : notifyCh.getUuid()));
            if (notifyCh != null) {
                g.setCharacteristicNotification(notifyCh, true);
                BluetoothGattDescriptor d = notifyCh.getDescriptor(CCCD);
                if (d != null) {
                    byte[] v = (notifyCh.getProperties() & BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0
                            ? BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE : BluetoothGattDescriptor.ENABLE_INDICATION_VALUE;
                    if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(d, v);
                    else { d.setValue(v); g.writeDescriptor(d); }
                } else { ev.onState("ready (no CCCD)"); onReady(); }
            } else if (wCh != null) { ev.onState("ready, write only"); onReady(); } else ev.onState("no cluster characteristics");
        }

        @Override public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
            if (g != gatt) return;
            L.i("BLE: notifications on, status " + status + ". Waiting for cluster frames...");
            ev.onState("ready, listening"); onReady();
        }

        @Override public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
            if (g != gatt) return;
            if (status != 0) L.i("BLE: write status " + status);
            synchronized (queue) { writing = false; }
            pump();
        }

        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] value) {
            if (g != gatt) return;
            onFrame(value, c.getUuid());
        }

        @SuppressWarnings("deprecation")
        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
            if (g != gatt || Build.VERSION.SDK_INT >= 33) return;
            onFrame(c.getValue(), c.getUuid());
        }
    };
}
