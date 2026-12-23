package dev.sage.rtxmirror;

import android.os.SystemClock;

/**
 * Live bike state, decoded from the cluster's BLE frames (byte positions from our protocol notes),
 * plus the phone's GPS. Values of -1 mean "not received yet" or "the bike says unknown".
 */
public final class Bike {
    private Bike() {}

    // 0x10, sent about 3 times a second
    public static volatile int speedKmh = -1, rpm = -1, throttleRaw = -1, throttlePct = -1, fuelPct = -1;
    public static volatile int avgSpeedKmh = -1, instKmpl = -1, topSpeedKmh = -1, avgKmpl = -1, tripFm = -1;
    public static volatile double odoRawKm = -1;
    public static volatile int ignition = -1; // 1 on, 0 off
    // 0x11 / 0x18
    public static volatile double volts = -1;
    /** 0x18 byte 8, raw. Engine temperature guess: raw minus 40 = degrees C (unconfirmed). */
    public static volatile int tempRaw = -1;
    /** raw minus offset = degrees C. 25 fits the 16 Dec cold start (dash 28 C, raw 53); set exactly in Settings. */
    public static volatile int tempOffset = 25;
    // riding mode, low nibble of 0x11 byte 17: 9 Urban, 10 Rain, 11 Tour, 12 Rally (the high nibble is the backlight level).
    // modeShift is kept as a safety net in case the dash ever disagrees.
    public static volatile int modeRaw = -1, modeShift = 0;
    public static final String[] MODES = {"Urban", "Rain", "Tour", "Rally"};
    public static String modeName() { return modeRaw < 9 ? "--" : MODES[((modeRaw - 9 + modeShift) % 4 + 4) % 4]; }
    // bike's own day/night: high nibble of 0x11 byte 17, 1..5 = dark, 6..10 = light (it flickers, so it must hold 10 s)
    private static int darkCand = -1; private static long darkCandMs = 0;
    private static volatile int darkStable = -1; private static volatile long darkSeenMs = 0;
    /** TRUE when the bike's cluster is in night mode, FALSE in day mode, null if unknown or not heard for 30 s. */
    public static Boolean bikeDark() {
        if (darkStable < 0 || SystemClock.elapsedRealtime() - darkSeenMs > 30_000) return null;
        return darkStable == 1;
    }
    static final long DARK_HOLD_MS = 10_000;
    // gear, 0x11 byte 5: low nibble 0 = neutral, 1..6; 0x20 set = likely clutch pulled
    public static volatile int gear = -1, gearRaw = -1;
    public static String gearName() { return gear < 0 ? "--" : gear == 0 ? "N" : String.valueOf(gear); }
    // indicators, 0x11 byte 12: 1 or 2 = one side, 3 = hazard. It blinks with the lamp, so keep the last time it was lit.
    public static volatile long indLitMs = 0, hazardLitMs = 0;
    public static volatile int indSide = 0;
    /** An indicator (not hazard) was lit in the last 1.5 s. */
    public static boolean indicatorOn() {
        long now = SystemClock.elapsedRealtime();
        return now - indLitMs < 1500 && now - hazardLitMs > 1500;
    }
    // tyre pressure sensors, 0x5F: index 0 front, 1 rear
    public static final int[] tyreKpa = {-1, -1}, tyreTempC = {-999, -999};
    public static final double[] tyreBattV = {-1, -1};
    public static final long[] tyreMs = {0, 0};
    public static double psi(int kpa) { return kpa <= 0 ? -1 : kpa * 0.145038; }
    /** Front or rear pressure in psi, -1 if not heard in the last 15 minutes. */
    public static double tyrePsi(int i) { return SystemClock.elapsedRealtime() - tyreMs[i] < 15 * 60_000 ? psi(tyreKpa[i]) : -1; }
    public static int tempC() { return tempRaw < 0 ? -1 : tempRaw - tempOffset; }
    /** The bike is on and talking: recent frames, ignition on. */
    public static boolean live() { return fresh() && ignition == 1; }
    // 0x12
    public static volatile int rangeKm = -1, tripMin = -1, tripKmpl = -1, overspeedKmh = -1, overspeedOn = -1;
    public static volatile double tripKm = -1, tripFuelL = -1;
    // 0x16 lap timer
    public static volatile String lapTime = null, bestLap = null;
    public static volatile int lapNo = -1;

    public static volatile long lastFrameMs = 0;

    // phone GPS
    public static volatile double lat = Double.NaN, lon = Double.NaN;
    public static volatile float gpsKmh = -1, bearing = -1, accuracyM = -1;
    public static volatile long gpsMs = 0;

    public static boolean fresh() { return lastFrameMs > 0 && SystemClock.elapsedRealtime() - lastFrameMs < 3000; }

    private static int u8(byte[] b, int i) { return b[i] & 0xFF; }
    private static int u16(byte[] b, int i) { return (u8(b, i) << 8) | u8(b, i + 1); }

    /** Updates the state from one decoded cluster frame. */
    public static void onFrame(Frames.Decoded d) {
        byte[] b = d.body;
        if (b == null || b.length < 20 || u8(b, 0) != 0x5A) return;
        lastFrameMs = SystemClock.elapsedRealtime();
        switch (d.type) {
            case 0x10: {
                speedKmh = u8(b, 2);
                int odo = (u8(b, 3) << 16) | u16(b, 4);
                odoRawKm = odo == 0xFFFFFF ? -1 : odo / 10.0;
                fuelPct = u8(b, 6) == 255 ? -1 : Math.min(100, u8(b, 6));
                avgSpeedKmh = ff(u8(b, 7));
                instKmpl = ff(u8(b, 8));
                topSpeedKmh = ff(u8(b, 9));
                throttleRaw = u8(b, 10);
                // raw 40 = closed, about 200 = wide open (measured on VeNn's 15 Dec rides: 40 to 197)
                throttlePct = Math.max(0, Math.min(100, Math.round((throttleRaw - 40) * 100f / 160f)));
                ignition = u8(b, 12) != 1 ? 1 : 0;
                avgKmpl = ff(u8(b, 13));
                tripFm = u16(b, 14) == 0xFFFF ? -1 : u16(b, 14);
                rpm = u16(b, 16);
                break;
            }
            case 0x11: {
                double v = volts(u8(b, 6)); if (v > 0) volts = v;
                int gr = u8(b, 5);
                if (gr != 255) { gearRaw = gr; int g = gr & 0x0F; gear = g <= 6 ? g : -1; }
                int ind = u8(b, 12);
                if (ind == 1 || ind == 2) { indLitMs = SystemClock.elapsedRealtime(); indSide = ind; }
                else if (ind == 3) hazardLitMs = SystemClock.elapsedRealtime();
                int lv = (u8(b, 17) >> 4) & 0x0F;
                if (u8(b, 17) != 255 && lv >= 1 && lv <= 10) {
                    long now = SystemClock.elapsedRealtime();
                    int dk = lv <= 5 ? 1 : 0;
                    darkSeenMs = now;
                    if (dk != darkCand) { darkCand = dk; darkCandMs = now; }
                    if (darkStable < 0) darkStable = dk; // first reading counts straight away
                    else if (dk != darkStable && now - darkCandMs >= DARK_HOLD_MS) {
                        darkStable = dk;
                        L.i("Bike: cluster switched to " + (dk == 1 ? "night" : "day") + " mode");
                    }
                }
                int m = u8(b, 17) & 0x0F;
                if (m >= 9 && m <= 12 && m != modeRaw) {
                    modeRaw = m;
                    if (RtxApp.ctx != null) { L.i("Bike: riding mode " + modeName()); DataLog.get(RtxApp.ctx).event("mode", modeName()); }
                }
                break;
            }
            case 0x18: {
                double v = volts(u8(b, 11)); if (v > 0) volts = v;
                // Likely engine temperature (65 cold, 120 to 137 warm on 15 Dec). Assumed offset 40, still to be checked against the dash.
                int t = u8(b, 8);
                tempRaw = (t == 0 || t == 255) ? -1 : t;
                break;
            }
            case 0x12: {
                rangeKm = u16(b, 3) == 0xFFFF ? -1 : u16(b, 3);
                tripKm = u16(b, 8) == 0xFFFF ? -1 : u16(b, 8) / 10.0;
                int h = u8(b, 10), m = u8(b, 11);
                tripMin = (h == 255 || m == 255) ? -1 : h * 60 + m;
                tripKmpl = ff(u8(b, 12));
                tripFuelL = u16(b, 13) == 0xFFFF ? -1 : u16(b, 13) / 10.0;
                int os = u8(b, 15);
                overspeedKmh = (os == 255 || os == 0) ? -1 : os;
                overspeedOn = u8(b, 16) & 1;
                break;
            }
            case 0x5F: {
                // bytes 4..9 are the sensor's own ID; never logged or shown
                int pos = ((u8(b, 12) >> 4) >> 1) & 1;
                int kpa = ((u8(b, 12) & 0x0F) << 8) | u8(b, 13);
                if (kpa > 30 && kpa < 600) {
                    tyreKpa[pos] = kpa;
                    tyreMs[pos] = SystemClock.elapsedRealtime();
                    int bt = u8(b, 10); tyreBattV[pos] = (bt > 0 && bt < 255) ? bt / 10.0 : -1;
                    int tt = u8(b, 11); tyreTempC[pos] = (tt > 0 && tt < 255) ? tt - 40 : -999;
                }
                break;
            }
            case 0x16: {
                lapTime = lap(u8(b, 2), u8(b, 3), u8(b, 4));
                lapNo = ff(u8(b, 5));
                bestLap = lap(u8(b, 6), u8(b, 7), u8(b, 8));
                break;
            }
            default: break;
        }
    }

    private static int ff(int v) { return v == 255 ? -1 : v; }
    private static double volts(int deci) { return (deci >= 60 && deci <= 200) ? deci / 10.0 : -1; }
    private static String lap(int m, int s, int cs) {
        if (m >= 255 || s >= 60 || cs >= 100 || (m == 0 && s == 0 && cs == 0)) return null;
        return String.format(java.util.Locale.US, "%02d:%02d.%02d", m, s, cs);
    }

    public static void onLocation(android.location.Location l) {
        lat = l.getLatitude(); lon = l.getLongitude();
        gpsKmh = l.hasSpeed() ? l.getSpeed() * 3.6f : -1;
        bearing = l.hasBearing() ? l.getBearing() : -1;
        accuracyM = l.hasAccuracy() ? l.getAccuracy() : -1;
        gpsMs = System.currentTimeMillis();
    }

    public static String n(int v) { return v < 0 ? "--" : String.valueOf(v); }
    public static String n(double v, int dec) { return v < 0 ? "--" : String.format(java.util.Locale.US, "%." + dec + "f", v); }
}
