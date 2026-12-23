package dev.sage.rtxmirror;

import android.content.Context;
import android.content.Intent;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;

/**
 * Experimental "Mirror phone" mode (v0.36): sends a 416x320 window of the phone screen (for example Google Maps)
 * to the cluster instead of our own map. Android asks for screen sharing permission every time.
 * Limits, said plainly to VeNn: the phone screen must stay ON and UNLOCKED (Android stops screen sharing when
 * the phone locks, and draws nothing with the screen off). We hold a dim screen lock so it does not time out.
 */
public final class Mirror {
    private Mirror() {}
    private static volatile MediaProjection proj;
    private static PowerManager.WakeLock screen;
    private static final Handler main = new Handler(Looper.getMainLooper());

    public static boolean active() { return proj != null; }
    // Android allows only ONE capture display per permission, so it is kept and handed to each new video run.
    private static android.hardware.display.VirtualDisplay vd;

    /** Points the capture at a new surface (main thread). Creates the capture display the first time. */
    static void attach(android.view.Surface s, int w, int h, int dpi) {
        if (proj == null) return;
        if (vd == null) {
            vd = proj.createVirtualDisplay("rtx-mirror", w, h, dpi,
                    android.hardware.display.DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, s, null, null);
        } else { vd.resize(w, h, dpi); vd.setSurface(s); }
    }

    static void detach(android.view.Surface s) { if (vd != null) try { vd.setSurface(null); } catch (Exception ignored) {} }
    public static MediaProjection projection() { return proj; }

    /** Where the window sits on the screen, 0 = top, 1 = bottom. Google Maps keeps you a little below the middle. */
    public static float cropY(Context c) { return c.getSharedPreferences("p", Context.MODE_PRIVATE).getFloat("mirror_y", 0.55f); }

    /** Called by the service once it runs as a screen sharing service (Android requires that order). */
    @SuppressWarnings("deprecation")
    static void begin(Context c, int code, Intent data) {
        try {
            MediaProjectionManager m = c.getSystemService(MediaProjectionManager.class);
            MediaProjection p = m.getMediaProjection(code, data);
            if (p == null) { L.i("Mirror: Android gave no screen sharing session"); return; }
            p.registerCallback(new MediaProjection.Callback() {
                @Override public void onStop() { main.post(() -> ended(c, "Android stopped screen sharing (phone locked or sharing ended)")); }
            }, main);
            proj = p;
            if (screen == null) {
                screen = c.getSystemService(PowerManager.class).newWakeLock(PowerManager.SCREEN_DIM_WAKE_LOCK, "rtxmirror:mirror");
            }
            if (!screen.isHeld()) screen.acquire(4 * 60 * 60 * 1000L);
            L.i("Mirror: phone screen sharing started. Keep the phone unlocked; the screen stays on, dimmed.");
            DataLog.get(c).event("mirror", "start");
            Link.get(c).restartVideo("phone mirror on");
            PocketLock.watch(c);
        } catch (Exception e) { L.i("Mirror: could not start (" + e.getMessage() + ")"); }
    }

    public static void stop(Context c) {
        MediaProjection p = proj;
        if (p != null) try { p.stop(); } catch (Exception ignored) {}
        ended(c, "you tapped Stop mirror");
    }

    private static void ended(Context c, String why) {
        if (proj == null) return;
        proj = null;
        PocketLock.unwatch();
        if (vd != null) { try { vd.release(); } catch (Exception ignored) {} vd = null; }
        if (screen != null && screen.isHeld()) screen.release();
        L.i("Mirror: ended (" + why + "), back to our own map");
        DataLog.get(c).event("mirror", "end: " + why);
        Link.get(c).restartVideo("phone mirror off");
    }
}
