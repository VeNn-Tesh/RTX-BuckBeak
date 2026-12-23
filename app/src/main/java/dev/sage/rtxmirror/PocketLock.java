package dev.sage.rtxmirror;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

/**
 * Pocket lock for phone mirroring (v0.37.1, VeNn approved the "Display over other apps" permission).
 * While mirroring, the phone screen must stay on, so a pocket could tap it. When the proximity sensor is covered
 * for 2 s (phone in a pocket), or you tap Lock now, an invisible layer covers the whole screen and eats every touch.
 * It is fully transparent, so the cluster still shows Google Maps. Unlock: hold two fingers on the screen for 2 s.
 */
public final class PocketLock {
    private PocketLock() {}
    private static final Handler h = new Handler(Looper.getMainLooper());
    private static Cover cover;
    private static SensorManager sm;
    private static SensorEventListener prox;
    private static boolean near = false;
    private static Context app;

    public static boolean allowed(Context c) { return android.provider.Settings.canDrawOverlays(c); }
    public static boolean enabled(Context c) { return c.getSharedPreferences("p", Context.MODE_PRIVATE).getBoolean("pocket_lock", true); }
    public static boolean locked() { return cover != null; }

    /** Called when mirroring starts: watch the proximity sensor. */
    static void watch(Context c) {
        app = c.getApplicationContext();
        if (!enabled(app) || !allowed(app) || prox != null) return;
        sm = app.getSystemService(SensorManager.class);
        Sensor s = sm == null ? null : sm.getDefaultSensor(Sensor.TYPE_PROXIMITY);
        if (s == null) { L.i("Pocket lock: no proximity sensor, use Lock now"); return; }
        prox = new SensorEventListener() {
            @Override public void onSensorChanged(SensorEvent e) {
                boolean n = e.values[0] < Math.min(3f, e.sensor.getMaximumRange());
                if (n == near) return;
                near = n;
                h.removeCallbacks(autoLock);
                if (n) h.postDelayed(autoLock, 2000);
            }
            @Override public void onAccuracyChanged(Sensor sensor, int a) {}
        };
        sm.registerListener(prox, s, SensorManager.SENSOR_DELAY_NORMAL, h);
        L.i("Pocket lock: watching (locks 2 s after the phone goes in a pocket)");
    }

    private static final Runnable autoLock = () -> { if (near && Mirror.active()) lock("in a pocket"); };

    /** Called when mirroring ends. */
    static void unwatch() {
        h.removeCallbacks(autoLock);
        if (sm != null && prox != null) sm.unregisterListener(prox);
        prox = null; near = false;
        unlock("mirroring ended");
    }

    public static void lock(String why) {
        if (cover != null || app == null || !allowed(app)) return;
        try {
            WindowManager wm = app.getSystemService(WindowManager.class);
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                            | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                    PixelFormat.TRANSLUCENT);
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            cover = new Cover(app);
            wm.addView(cover, lp);
            L.i("Pocket lock: ON (" + why + "). Hold two fingers 2 s to unlock.");
        } catch (Exception e) { cover = null; L.i("Pocket lock: could not lock (" + e.getMessage() + ")"); }
    }

    public static void unlock(String why) {
        Cover c = cover;
        if (c == null) return;
        cover = null;
        try { app.getSystemService(WindowManager.class).removeView(c); } catch (Exception ignored) {}
        L.i("Pocket lock: OFF (" + why + ")");
    }

    /** Invisible touch eater. A small hint shows for 1.5 s when touched, so you know why nothing reacts. */
    static final class Cover extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private long hintUntil = 0, twoSince = 0;
        Cover(Context c) { super(c); p.setTextAlign(Paint.Align.CENTER); }
        @Override public boolean onTouchEvent(MotionEvent e) {
            hintUntil = SystemClock.uptimeMillis() + 1500;
            if (e.getPointerCount() >= 2) { if (twoSince == 0) twoSince = SystemClock.uptimeMillis(); }
            else twoSince = 0;
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) twoSince = 0;
            if (twoSince > 0 && SystemClock.uptimeMillis() - twoSince >= 2000) { performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); unlock("two finger hold"); return true; }
            invalidate();
            postInvalidateDelayed(1600);
            return true;
        }
        @Override protected void onDraw(Canvas c) {
            long now = SystemClock.uptimeMillis();
            if (now > hintUntil) return;
            float cx = getWidth() / 2f, y = getHeight() - 220;
            p.setColor(0xCC000000);
            c.drawRoundRect(cx - 330, y - 70, cx + 330, y + 40, 40, 40, p);
            p.setColor(Color.WHITE); p.setTextSize(40);
            String t = twoSince > 0 ? "Keep holding..." : "Pocket lock: hold two fingers 2 s";
            c.drawText(t, cx, y - 2, p);
            if (twoSince > 0) postInvalidateDelayed(100);
        }
    }
}
