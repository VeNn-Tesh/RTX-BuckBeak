package dev.sage.rtxmirror;

import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.util.ArrayList;
import java.util.List;

/**
 * Turns the logged samples into ride reports and insights.
 *
 * The bike does not send instant fuel use (checked on 16 Dec 2026: that byte is always 0), so fuel per speed and gear
 * is ESTIMATED: fuel flow is taken as rpm x (0.15 + throttle opening), then scaled so the totals match real fuel use.
 * Real fuel use comes from refuels with litres typed in (best), else from the bike's own average km/L.
 */
public final class Analysis {
    private Analysis() {}

    /** Gear centres in km/h per 1000 rpm, measured from VeNn's rides (speedo speed). */
    static final double[] GEAR = {5.0, 7.3, 9.5, 11.5, 13.5, 15.5};
    static final int[] SPEED_EDGES = {0, 20, 30, 40, 50, 60, 70, 80, 90, 100};
    static final String[] RPM_BANDS = {"Under 3000", "3000 to 4000", "4000 to 5000", "5000 to 6000", "6000 and up"};
    static final double SPEEDO_HIGH = 1.038; // the speedo reads about 3.8% above GPS

    /** 1..6, or 0 when the clutch is in, idling or the reading is unclear. */
    static int gear(int speed, int rpm) {
        if (speed < 8 || rpm < 1500) return 0;
        double r = speed / (rpm / 1000.0);
        int best = 0; double bestD = 99;
        for (int i = 0; i < GEAR.length; i++) { double d = Math.abs(r - GEAR[i]) / GEAR[i]; if (d < bestD) { bestD = d; best = i + 1; } }
        return bestD <= 0.09 ? best : 0;
    }

    static double throttle(int raw) { return raw < 0 ? 0 : Math.max(0, Math.min(1, (raw - 40) / 160.0)); }

    /** Fuel model units for one half second sample. */
    static double load(int rpm, int thrRaw) { return rpm <= 500 ? 0 : rpm * (0.15 + throttle(thrRaw)) * 0.5; }

    public static final class Stats {
        public int n;
        public double km, movingS, idleS, engineS, load;
        public final double[] gearS = new double[7], gearKm = new double[7], gearLoad = new double[7];
        public final double[] spKm = new double[SPEED_EDGES.length], spLoad = new double[SPEED_EDGES.length];
        public final double[] rpmBandS = new double[RPM_BANDS.length];
        public int maxRpm, topSpeed, tempStart = -1, tempMax = -1, avgKmpl = -1;
        public double runVoltSum, restVolts = -1, minRunVolts = -1; public int runVoltN;
        public double speedoSum, gpsSum;
        public final List<double[]> route = new ArrayList<>();
        public long t0, t1;

        public double runVolts() { return runVoltN > 0 ? runVoltSum / runVoltN : -1; }
        /** Positive when the speedo reads high, in %. NaN if not enough GPS. */
        public double speedoErrPct() { return gpsSum > 3000 ? (speedoSum / gpsSum - 1) * 100 : Double.NaN; }
    }

    /** Reads samples between two times. With route=true it also keeps a thinned GPS track. */
    static Stats scan(SQLiteDatabase db, long t0, long t1, boolean route) {
        Stats s = new Stats();
        s.t0 = t0; s.t1 = t1;
        int k = 0;
        try (Cursor c = db.rawQuery("SELECT IFNULL(speed,-1), IFNULL(rpm,-1), IFNULL(throttle_raw,-1), IFNULL(volts,-1), IFNULL(gps_kmh,-1),"
                + " IFNULL(accuracy,99), IFNULL(temp_raw,-1), lat, lon, IFNULL(avg_kmpl,-1), IFNULL(gear,-1) FROM samples WHERE t BETWEEN ? AND ? ORDER BY t",
                new String[]{String.valueOf(t0), String.valueOf(t1)})) {
            while (c.moveToNext()) {
                int sp = c.getInt(0), rpm = c.getInt(1), thr = c.getInt(2), tr = c.getInt(6), ak = c.getInt(9);
                double v = c.getDouble(3), gps = c.getDouble(4), acc = c.getDouble(5);
                if (sp < 0 || rpm < 0) continue;
                s.n++;
                double km = sp / SPEEDO_HIGH * 0.5 / 3600.0, l = load(rpm, thr);
                s.km += km; s.load += l;
                if (sp > 3) s.movingS += 0.5;
                if (rpm > 500) {
                    s.engineS += 0.5;
                    if (sp <= 2) s.idleS += 0.5;
                    int b = rpm < 3000 ? 0 : rpm < 4000 ? 1 : rpm < 5000 ? 2 : rpm < 6000 ? 3 : 4;
                    s.rpmBandS[b] += 0.5;
                }
                int bg = c.getInt(10);
                // the bike's own gear from v0.35 on (0 when stopped or in neutral); older rides use the ratio estimate
                int g = bg >= 0 ? (sp < 3 ? 0 : Math.min(6, bg)) : gear(sp, rpm);
                s.gearS[g] += 0.5; s.gearKm[g] += km; s.gearLoad[g] += l;
                if (sp > 3) {
                    int bi = 0;
                    for (int i = SPEED_EDGES.length - 1; i >= 0; i--) if (sp >= SPEED_EDGES[i]) { bi = i; break; }
                    s.spKm[bi] += km; s.spLoad[bi] += l;
                }
                s.maxRpm = Math.max(s.maxRpm, rpm); s.topSpeed = Math.max(s.topSpeed, sp);
                if (v > 0 && rpm >= 2500) { s.runVoltSum += v; s.runVoltN++; if (s.minRunVolts < 0 || v < s.minRunVolts) s.minRunVolts = v; }
                if (v > 0 && rpm == 0 && s.restVolts < 0) s.restVolts = v;
                if (tr > 0) { int tc = tr - Bike.tempOffset; if (s.tempStart < 0) s.tempStart = tc; s.tempMax = Math.max(s.tempMax, tc); }
                if (ak > 0) s.avgKmpl = ak;
                if (gps > 15 && sp > 15 && acc <= 15) { s.speedoSum += sp; s.gpsSum += gps; }
                if (route && !c.isNull(7) && (k++ % 4 == 0)) s.route.add(new double[]{c.getDouble(7), c.getDouble(8), sp});
            }
        } catch (Exception e) { L.i("Analysis: " + e.getMessage()); }
        return s;
    }

    /** Returns the rider's most fuel-efficient speed band {lo, hi} in km/h from logged history (defaults to 40..60). */
    static int[] ecoSpeedBand(DataLog dl) {
        try {
            Stats all = scan(dl.getReadableDatabase(), 0, Long.MAX_VALUE, false);
            int bestIdx = -1;
            double bestEff = -1;
            for (int i = 0; i < SPEED_EDGES.length; i++) {
                // Require at least 0.4 km in a band so a tiny coasting burst doesn't skew it.
                if (all.spKm[i] < 0.4 || all.spLoad[i] <= 0) continue;
                double eff = all.spKm[i] / all.spLoad[i];
                if (eff > bestEff) { bestEff = eff; bestIdx = i; }
            }
            if (bestIdx >= 0) {
                int lo = SPEED_EDGES[bestIdx];
                int hi = (bestIdx + 1 < SPEED_EDGES.length) ? SPEED_EDGES[bestIdx + 1] : 100;
                if (hi - lo < 10) hi = lo + 10;
                return new int[]{lo, hi};
            }
        } catch (Exception ignored) {}
        return new int[]{40, 60};
    }

    /** Litres per load unit, and where that came from. */
    public static final class Cal { public double k = -1; public String source = "not enough data yet"; public int tanks; }

    /** Works out the fuel scale. Refuels with litres win; else the bike's own average km/L over everything logged. */
    static Cal calibrate(DataLog dl) {
        Cal cal = new Cal();
        SQLiteDatabase db = dl.getReadableDatabase();
        List<DataLog.Refuel> rf = dl.refuels(50);
        double sumK = 0; int nK = 0;
        for (int i = 0; i + 1 < rf.size(); i++) {
            DataLog.Refuel cur = rf.get(i), prev = rf.get(i + 1); // newest first
            if (cur.litres <= 0 || cur.kmTank < 20) continue;
            Stats s = scan(db, prev.t, cur.t, false);
            if (s.km < cur.kmTank * 0.8 || s.load <= 0) continue; // the log must cover most of that tank
            sumK += cur.litres / s.load; nK++;
        }
        if (nK > 0) {
            cal.k = sumK / nK; cal.tanks = nK;
            cal.source = "Calibrated with " + nK + " tank" + (nK > 1 ? "s" : "") + " where you typed the litres";
            return cal;
        }
        Stats all = scan(db, 0, Long.MAX_VALUE, false);
        if (all.avgKmpl > 0 && all.km > 5 && all.load > 0) {
            cal.k = (all.km / all.avgKmpl) / all.load;
            cal.source = "Scaled to your bike's own average of " + all.avgKmpl + " km/L. Type litres at a refuel to make it sharper.";
        }
        return cal;
    }

    /** Remembers the scale so ride reports open fast. */
    static void saveCal(SharedPreferences p, Cal c) {
        if (c.k > 0) p.edit().putFloat("fuel_k", (float) c.k).putString("fuel_k_src", c.source).apply();
    }

    static double kmpl(double km, double load, double k) {
        if (k <= 0 || load <= 0 || km < 0.3) return -1;
        return km / (load * k);
    }
}
