package dev.sage.rtxmirror;

import android.app.Activity;
import android.content.Context;

import com.google.android.libraries.navigation.ListenableResultFuture;
import com.google.android.libraries.navigation.NavigationApi;
import com.google.android.libraries.navigation.Navigator;
import com.google.android.libraries.navigation.RoutingOptions;
import com.google.android.libraries.navigation.Waypoint;

/**
 * Google Navigation SDK (test): Google's own two-wheeler turn-by-turn, drawn by
 * NavPresentation on our cluster display. The key is the user's own Google Maps
 * Platform key (Navigation SDK enabled, billing on), kept only in prefs.
 * Nothing here uses a leaked or borrowed certificate.
 */
public final class GoogleNav {
    public static volatile Navigator nav;
    public static volatile String status = "Not set up";
    private static boolean keyed;
    private static String keyedWith = "";

    private GoogleNav() {}

    public static String key(Context c) {
        return c.getSharedPreferences("p", Context.MODE_PRIVATE).getString("nav_key", "").trim();
    }
    public static boolean wantSdk(Context c) {
        return c.getSharedPreferences("p", Context.MODE_PRIVATE).getBoolean("nav_sdk", false);
    }
    public static boolean ready() { return nav != null; }

    public interface Cb { void done(boolean ok, String msg); }

    /** Give the SDK the key, once per process, before it starts. */
    private static synchronized boolean applyKey(Context c) {
        String k = key(c);
        if (k.isEmpty()) { status = "Add your Google Maps key first"; return false; }
        if (keyed) {
            if (!keyedWith.equals(k)) status = "Key changed. Fully close and reopen the app to use the new key.";
            return keyedWith.equals(k);
        }
        try { NavigationApi.setApiKey(k); keyed = true; keyedWith = k; return true; }
        catch (Exception e) { status = "Key error: " + e.getMessage(); return false; }
    }

    /** Accept Google's terms (shows a dialog the first time) and fetch the Navigator. */
    public static void connect(Activity a, Cb cb) {
        if (!applyKey(a)) { cb.done(false, status); return; }
        status = "Connecting to Google...";
        NavigationApi.getNavigator(a, new NavigationApi.NavigatorListener() {
            @Override public void onNavigatorReady(Navigator n) {
                nav = n;
                status = "Google Nav ready. Set a destination.";
                L.i("GoogleNav: navigator ready");
                cb.done(true, status);
            }
            @Override public void onError(int code) {
                nav = null;
                status = "Google Nav error " + code + hint(code);
                L.i("GoogleNav: error " + code);
                cb.done(false, status);
            }
        });
    }

    private static String hint(int code) {
        switch (code) {
            case 1: return " (your key is not authorized for the Navigation SDK)";
            case 2: return " (you declined the terms)";
            case 3: return " (network)";
            case 4: return " (allow Location for this app)";
            default: return "";
        }
    }

    /** Route to lat/lon in two-wheeler mode and start guidance. */
    public static void setDest(double lat, double lon, String title, Cb cb) {
        Navigator n = nav;
        if (n == null) { cb.done(false, "Connect Google Nav first"); return; }
        try {
            Waypoint wp = Waypoint.builder()
                    .setLatLng(lat, lon)
                    .setTitle(title == null || title.isEmpty() ? "Destination" : title)
                    .build();
            RoutingOptions ro = new RoutingOptions().travelMode(RoutingOptions.TravelMode.TWO_WHEELER);
            ListenableResultFuture<Navigator.RouteStatus> f = n.setDestination(wp, ro);
            f.setOnResultListener(code -> {
                if (code == Navigator.RouteStatus.OK) {
                    try { n.setAudioGuidance(Navigator.AudioGuidance.VOICE_ALERTS_AND_GUIDANCE); }
                    catch (Exception ignored) {}
                    n.startGuidance();
                    status = "Guiding (two wheeler). Turn on 'Show on cluster'.";
                    L.i("GoogleNav: route OK, two-wheeler guidance started");
                    cb.done(true, status);
                } else {
                    status = "Route failed: " + code;
                    L.i("GoogleNav: route status " + code);
                    cb.done(false, status);
                }
            });
        } catch (Exception e) {
            cb.done(false, "Destination error: " + e.getMessage());
        }
    }

    public static void stop() {
        Navigator n = nav;
        if (n != null) { try { n.stopGuidance(); n.clearDestinations(); } catch (Exception ignored) {} }
        status = "Stopped";
    }
}
