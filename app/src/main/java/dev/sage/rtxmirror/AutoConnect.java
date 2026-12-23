package dev.sage.rtxmirror;

import android.app.Activity;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanResult;
import android.companion.AssociationInfo;
import android.companion.AssociationRequest;
import android.companion.BluetoothLeDeviceFilter;
import android.companion.CompanionDeviceManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentSender;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.ParcelUuid;
import java.util.List;

/**
 * Auto connect with Android's Companion Device feature: you pick the bike once in a system dialog,
 * then Android itself watches for it (low power) and wakes our app when the bike switches on.
 */
public final class AutoConnect {
    public static final int REQ = 77;
    private AutoConnect() {}

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("p", Context.MODE_PRIVATE); }

    public static String pairedMac(Context c) {
        String m = prefs(c).getString("cdm_mac", null);
        return m == null ? null : m.toUpperCase(java.util.Locale.US);
    }
    public static boolean enabled(Context c) { return prefs(c).getBoolean("auto", true) && pairedMac(c) != null; }

    /** Shows the system "pair with your bike" dialog. */
    public static void associate(Activity a) {
        CompanionDeviceManager cdm = a.getSystemService(CompanionDeviceManager.class);
        if (cdm == null) { L.i("Auto connect: this phone has no companion device support"); return; }
        BluetoothLeDeviceFilter f = new BluetoothLeDeviceFilter.Builder()
                .setScanFilter(new ScanFilter.Builder().setServiceUuid(new ParcelUuid(Ble.SERVICE)).build())
                .build();
        AssociationRequest req = new AssociationRequest.Builder().addDeviceFilter(f).setSingleDevice(true).build();
        L.i("Auto connect: asking Android to pair with the bike. Keep the ignition on.");
        cdm.associate(req, new CompanionDeviceManager.Callback() {
            @Override public void onAssociationPending(IntentSender s) { launch(a, s); }
            @SuppressWarnings("deprecation")
            @Override public void onDeviceFound(IntentSender s) { launch(a, s); }
            @Override public void onAssociationCreated(AssociationInfo info) {
                if (info.getDeviceMacAddress() != null) saved(a, info.getDeviceMacAddress().toString());
            }
            @Override public void onFailure(CharSequence err) { L.i("Auto connect: pairing failed: " + err); }
        }, null);
    }

    private static void launch(Activity a, IntentSender s) {
        try { a.startIntentSenderForResult(s, REQ, null, 0, 0, 0); }
        catch (Exception e) { L.i("Auto connect: could not show the dialog: " + e.getMessage()); }
    }

    /** Call from the activity's onActivityResult (needed on Android 12, newer versions use onAssociationCreated). */
    public static void onResult(Activity a, int req, int res, Intent data) {
        if (req != REQ) return;
        if (res != Activity.RESULT_OK) { L.i("Auto connect: pairing cancelled"); return; }
        if (data == null || pairedMac(a) != null) return;
        try {
            @SuppressWarnings("deprecation")
            Object o = data.getParcelableExtra(CompanionDeviceManager.EXTRA_DEVICE);
            if (o instanceof ScanResult) saved(a, ((ScanResult) o).getDevice().getAddress());
        } catch (Exception ignored) {}
    }

    private static void saved(Context c, String mac) {
        mac = mac.toUpperCase(java.util.Locale.US);
        prefs(c).edit().putString("cdm_mac", mac).putString("bike_mac", mac).putBoolean("auto", true).apply();
        L.i("Auto connect: bike paired " + L.mask(mac) + ". Android will now wake the app when the bike turns on.");
        observe(c);
    }

    /** Ask Android to watch for the bike. Safe to call again; it just refreshes the request. */
    public static void observe(Context c) {
        String mac = pairedMac(c);
        if (mac == null) return;
        CompanionDeviceManager cdm = c.getSystemService(CompanionDeviceManager.class);
        try {
            if (!stillAssociated(cdm, mac)) {
                L.i("Auto connect: Android no longer has the bike paired. Pair again.");
                prefs(c).edit().remove("cdm_mac").apply();
                return;
            }
            if (prefs(c).getBoolean("auto", true)) cdm.startObservingDevicePresence(mac);
            else cdm.stopObservingDevicePresence(mac);
        } catch (Exception e) { L.i("Auto connect: watch request failed: " + e.getMessage()); }
    }

    @SuppressWarnings("deprecation")
    private static boolean stillAssociated(CompanionDeviceManager cdm, String mac) {
        if (Build.VERSION.SDK_INT >= 33) {
            List<AssociationInfo> l = cdm.getMyAssociations();
            for (AssociationInfo i : l) if (i.getDeviceMacAddress() != null && i.getDeviceMacAddress().toString().equalsIgnoreCase(mac)) return true;
            return false;
        }
        for (String m : cdm.getAssociations()) if (m.equalsIgnoreCase(mac)) return true;
        return false;
    }

    public static void setEnabled(Context c, boolean on) {
        prefs(c).edit().putBoolean("auto", on).apply();
        observe(c);
    }
}
