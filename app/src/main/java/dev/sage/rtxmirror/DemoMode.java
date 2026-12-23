package dev.sage.rtxmirror;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

/**
 * Safe home demo mode: animates realistic bike telemetry on the Pulse card without
 * connecting to the bike or writing any samples/rides to DataLog.
 * Automatically stops if a real bike link starts.
 */
public final class DemoMode {
    private DemoMode() {}

    public static volatile boolean active = false;
    private static final Handler h = new Handler(Looper.getMainLooper());
    private static long startMs = 0;
    private static Runnable onUpdate;

    // Backup of real values so stopping DemoMode leaves no fake numbers behind.
    private static int svSpeed, svRpm, svFuel, svAvgSp, svInstK, svTop, svAvgK, svIgn, svTemp, svMode, svGear, svRange;
    private static double svOdo, svVolts;
    private static int[] svTyre = new int[2];
    private static long[] svTyreMs = new long[2];
    private static long svLastFrame;

    private static final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (!active) return;
            Context c = RtxApp.ctx;
            if (c != null && Link.get(c).active) {
                stop();
                return;
            }
            long now = SystemClock.elapsedRealtime();
            double t = (now - startMs) / 1000.0;
            // Smooth city-to-cruise speed wave (0 -> 58 km/h)
            int sp = (int) Math.round(30 + 28 * Math.sin(t * 0.45));
            if (sp < 0) sp = 0;
            int g = sp < 10 ? 1 : sp < 22 ? 2 : sp < 34 ? 3 : sp < 46 ? 4 : 5;
            double ratio = Analysis.GEAR[Math.max(0, g - 1)];
            int rpm = (int) Math.round(Math.max(1400, (sp / ratio) * 1000.0));
            Bike.lastFrameMs = now;
            Bike.ignition = 1;
            Bike.speedKmh = sp;
            Bike.rpm = rpm;
            Bike.gear = g;
            Bike.fuelPct = 68;
            Bike.rangeKm = 214;
            Bike.odoRawKm = 152.4 + (t * 0.01);
            Bike.volts = 14.1 + 0.1 * Math.sin(t * 0.7);
            Bike.tempRaw = 86 + Bike.tempOffset;
            Bike.avgKmpl = 29;
            Bike.instKmpl = Math.max(14, Math.min(42, 34 - (int) Math.abs(sp - 48) / 2));
            Bike.avgSpeedKmh = 31;
            Bike.topSpeedKmh = Math.max(58, sp);
            Bike.modeRaw = 11; // Tour
            Bike.tyreKpa[0] = 221; // ~32 psi
            Bike.tyreKpa[1] = 248; // ~36 psi
            Bike.tyreMs[0] = now;
            Bike.tyreMs[1] = now;
            if (onUpdate != null) onUpdate.run();
            h.postDelayed(this, 350);
        }
    };

    public static boolean toggle(Context c, Runnable listener) {
        if (active) { stop(); return false; }
        if (Link.get(c).active) return false;
        onUpdate = listener;
        saveSnapshot();
        active = true;
        startMs = SystemClock.elapsedRealtime();
        L.i("Demo mode: started (simulated bike values, nothing saved to rides)");
        h.removeCallbacks(ticker);
        h.post(ticker);
        return true;
    }

    public static void stop() {
        if (!active) return;
        active = false;
        h.removeCallbacks(ticker);
        restoreSnapshot();
        L.i("Demo mode: stopped");
        if (onUpdate != null) onUpdate.run();
    }

    private static void saveSnapshot() {
        svSpeed = Bike.speedKmh; svRpm = Bike.rpm; svFuel = Bike.fuelPct;
        svAvgSp = Bike.avgSpeedKmh; svInstK = Bike.instKmpl; svTop = Bike.topSpeedKmh;
        svAvgK = Bike.avgKmpl; svIgn = Bike.ignition; svTemp = Bike.tempRaw;
        svMode = Bike.modeRaw; svGear = Bike.gear; svRange = Bike.rangeKm;
        svOdo = Bike.odoRawKm; svVolts = Bike.volts;
        svTyre[0] = Bike.tyreKpa[0]; svTyre[1] = Bike.tyreKpa[1];
        svTyreMs[0] = Bike.tyreMs[0]; svTyreMs[1] = Bike.tyreMs[1];
        svLastFrame = Bike.lastFrameMs;
    }

    private static void restoreSnapshot() {
        Bike.speedKmh = svSpeed; Bike.rpm = svRpm; Bike.fuelPct = svFuel;
        Bike.avgSpeedKmh = svAvgSp; Bike.instKmpl = svInstK; Bike.topSpeedKmh = svTop;
        Bike.avgKmpl = svAvgK; Bike.ignition = svIgn; Bike.tempRaw = svTemp;
        Bike.modeRaw = svMode; Bike.gear = svGear; Bike.rangeKm = svRange;
        Bike.odoRawKm = svOdo; Bike.volts = svVolts;
        Bike.tyreKpa[0] = svTyre[0]; Bike.tyreKpa[1] = svTyre[1];
        Bike.tyreMs[0] = svTyreMs[0]; Bike.tyreMs[1] = svTyreMs[1];
        Bike.lastFrameMs = svLastFrame;
    }
}
