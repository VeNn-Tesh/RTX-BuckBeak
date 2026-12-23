package dev.sage.rtxmirror;

import android.companion.CompanionDeviceService;

/** Android calls this when the paired bike appears (ignition on) or disappears. */
public final class BikePresenceService extends CompanionDeviceService {
    private static long lastGone = 0;
    @SuppressWarnings("deprecation")
    @Override public void onDeviceAppeared(String address) {
        Link link = Link.get(this);
        if (link.active) return; // Android often repeats this event; the link is already running
        L.i("Auto connect: Android saw the bike " + L.mask(address));
        if (!AutoConnect.enabled(this)) { L.i("Auto connect is off, ignoring"); return; }
        link.start("bike turned on");
    }

    @SuppressWarnings("deprecation")
    @Override public void onDeviceDisappeared(String address) {
        // Many bikes stop advertising once connected, so this alone is not proof the bike is off.
        // The Bluetooth link itself decides: when it drops and cannot reconnect, the link stops and saves the parked pin.
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - lastGone > 5000) L.i("Auto connect: Android reports the bike out of sight " + L.mask(address));
        lastGone = now;
    }
}
