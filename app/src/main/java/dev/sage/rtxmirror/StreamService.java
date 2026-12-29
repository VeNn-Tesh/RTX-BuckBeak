package dev.sage.rtxmirror;

import android.app.*;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.wifi.WifiManager;
import android.os.IBinder;
import android.os.PowerManager;

/** Foreground service: keeps the CPU and WiFi awake so streaming survives the screen turning off. */
public final class StreamService extends Service {
    private static final String CH = "stream";
    private PowerManager.WakeLock wake;
    private WifiManager.WifiLock wifiLock, wifiLockHp;

    private boolean hadNoGps;

    private Notification build(boolean askGps) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CH, "Cluster link", NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = new Notification.Builder(this, CH)
                .setContentTitle("RTX BuckBeak")
                .setContentText(askGps ? "Map not following you. Tap Turn on GPS." : "Linked to your bike")
                .setSmallIcon(android.R.drawable.ic_menu_mapmode).setContentIntent(open).setOngoing(true);
        if (askGps) {
            // A tap on a notification is one of the cases where Android lets a background service use GPS.
            PendingIntent gps = PendingIntent.getForegroundService(this, 1,
                    new Intent(this, StreamService.class).setAction("gps"), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            b.addAction(new Notification.Action.Builder(null, "Turn on GPS", gps).setAuthenticationRequired(false).build());
        }
        return b.build();
    }

    @Override public int onStartCommand(Intent i, int flags, int id) {
        boolean fine = checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED;
        boolean bg = checkSelfPermission(android.Manifest.permission.ACCESS_BACKGROUND_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED;
        boolean fromTap = i != null && "gps".equals(i.getAction());
        if (!fromTap) L.i("Service: location permission " + (!fine ? "OFF" : bg ? "Allow all the time" : "only while using the app"));
        int type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE;
        if (fine) type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION;
        boolean mirror = i != null && "mirror".equals(i.getAction());
        if (mirror || Mirror.active()) type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION;
        boolean gpsOk = false;
        int fallbackType = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE;
        if (mirror || Mirror.active()) fallbackType |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION;
        try { startForeground(1, build(false), type); gpsOk = fine; }
        catch (Exception e) {
            // Started in the background (bike turned on): Android refuses GPS unless location is "Allow all the time".
            L.i("Service: GPS not allowed from the background (" + e.getClass().getSimpleName() + "). Tap \"Turn on GPS\" in the notification, or open the app once.");
            startForeground(1, build(true), fallbackType);
        }
        if (gpsOk && (fromTap || hadNoGps)) {
            L.i("Service: GPS now allowed" + (fromTap ? " (opened from the app or notification)" : ""));
            Streamer s = Link.get(this).streamer;
            if (s != null) s.restartGps();
        }
        hadNoGps = !gpsOk;
        if (mirror) {
            @SuppressWarnings("deprecation")
            Intent data = android.os.Build.VERSION.SDK_INT >= 33
                    ? i.getParcelableExtra("data", Intent.class)
                    : i.getParcelableExtra("data");
            int code = i.getIntExtra("code", 0);
            if (data != null) Mirror.begin(this, code, data);
        }
        if (wake == null) {
            wake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "rtxmirror:stream");
            wake.acquire(4 * 60 * 60 * 1000L);
            wifiLock = ((WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE))
                    .createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "rtxmirror:wifi");
            wifiLock.acquire();
            @SuppressWarnings("deprecation")
            WifiManager.WifiLock hp = ((WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE))
                    .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "rtxmirror:wifi-hp");
            hp.acquire();
            wifiLockHp = hp;
            L.i("Service: foreground, wake lock and WiFi lock held. You can lock the phone now.");
        }
        if (!Link.get(this).active) {
            // Android restarted us after the app was closed or updated, but no bike link is running: stop again.
            L.i("Service: no bike link running, stopping");
            stopSelf();
            return START_NOT_STICKY;
        }
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        if (wake != null && wake.isHeld()) wake.release();
        if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
        if (wifiLockHp != null && wifiLockHp.isHeld()) wifiLockHp.release();
        L.i("Service: stopped, locks released");
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent i) { return null; }
}
