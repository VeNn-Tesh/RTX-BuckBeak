package dev.sage.rtxmirror;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Warnings that show on Dash only when they matter: service, battery and charging, engine heat, low fuel. */
public final class Alerts {
    private Alerts() {}

    public static final class A { public final String key, text; public final boolean urgent; A(String k, String t, boolean u) { key = k; text = t; urgent = u; } }

    public static final double CHARGE_LOW = 13.2, CHARGE_HIGH = 14.8, BATT_LOW = 12.2;
    public static final int FUEL_LOW_KM = 40;
    /** VeNn's tyres sit at about 32 psi cold (16 Dec), so warn about 15% under that. Changeable in Settings. */
    public static final float TYRE_LOW_PSI = 27f;

    public static List<A> now(Context c) {
        SharedPreferences p = c.getSharedPreferences("p", Context.MODE_PRIVATE);
        List<A> out = new ArrayList<>();
        // Service
        float at = p.getFloat("service_at", 0);
        double odo = DataLog.get(c).odoEstimate();
        if (at > 0 && odo > 0) {
            double left = at - odo;
            if (left <= 0) out.add(new A("service", String.format(Locale.US, "Service overdue by %d km", Math.round(-left)), true));
            else if (left <= 300) out.add(new A("service", String.format(Locale.US, "Service due in %d km", Math.round(left)), false));
        }
        // Engine heat (byte still being confirmed against the dash)
        int tc = Bike.live() ? Bike.tempC() : -1;
        int limit = p.getInt("temp_limit", 110);
        if (tc >= limit) out.add(new A("temp", "Engine hot: " + tc + " °C. Ease off or stop and let it cool.", true));
        // Fuel
        int fuelLow = p.getInt("fuel_low_km", FUEL_LOW_KM);
        int range = Bike.live() && Bike.rangeKm > 0 ? Bike.rangeKm : p.getInt("snap_range", -1);
        if (range > 0 && range < fuelLow) out.add(new A("fuel", "Fuel low: about " + range + " km left", range < Math.max(10, fuelLow / 2)));
        // Tyres: live reading, else the last one saved (a slow puncture shows up before the next ride)
        float low = p.getFloat("tyre_low_psi", TYRE_LOW_PSI);
        String[] side = {"Front", "Rear"};
        for (int i = 0; i < 2; i++) {
            double psi = Bike.tyrePsi(i);
            if (psi <= 0) psi = p.getFloat(i == 0 ? "snap_tf" : "snap_tr", -1);
            if (psi > 0 && psi < low) out.add(new A("tyre" + i, String.format(Locale.US, "%s tyre low: %.1f psi (alert below %.0f). Check it before riding on.", side[i], psi, low), psi < low - 4));
            if (Bike.tyreBattV[i] > 0 && Bike.tyreBattV[i] < 2.4)
                out.add(new A("tyrebatt" + i, String.format(Locale.US, "%s tyre sensor battery low (%.1f V)", side[i], Bike.tyreBattV[i]), false));
        }
        // Charging, from the last ride (needs at least a minute above 2500 rpm)
        long fortnight = 14L * 24 * 3600_000;
        double chargeLow = p.getFloat("charge_low_v", (float) CHARGE_LOW);
        double battLow = p.getFloat("batt_low_v", (float) BATT_LOW);
        float rv = p.getFloat("run_volts", -1);
        if (rv > 0 && System.currentTimeMillis() - p.getLong("run_volts_t", 0) < fortnight) {
            if (rv < chargeLow) out.add(new A("charge", String.format(Locale.US, "Charging looks weak (%.1f V while riding, alert below %.1f V). Get the battery and charging checked.", rv, chargeLow), false));
            else if (rv > CHARGE_HIGH) out.add(new A("charge", String.format(Locale.US, "Charging voltage high (%.1f V). Get the regulator checked.", rv), false));
        }
        float bv = p.getFloat("rest_volts", -1);
        if (bv > 0 && bv < battLow && System.currentTimeMillis() - p.getLong("rest_volts_t", 0) < fortnight)
            out.add(new A("battery", String.format(Locale.US, "Battery low before the last start (%.1f V, alert below %.1f V). A ride of 20 minutes or more helps; if it stays low, check the battery.", bv, battLow), false));
        return out;
    }

    private static final java.util.Set<String> spoken = new java.util.HashSet<>();

    /** Speaks new urgent ride alerts once per ride (called every few seconds while riding). */
    public static void speakNew(Context c) {
        for (A a : now(c)) {
            boolean tyre = a.key.equals("tyre0") || a.key.equals("tyre1");
            if (!(a.key.equals("temp") || a.key.equals("fuel") || tyre)) continue;
            if (!spoken.add(a.key)) continue;
            if (tyre) { IndicatorWatch.beep(); Voice.say((a.key.equals("tyre0") ? "Front" : "Rear") + " tyre pressure low"); }
            else Voice.say(a.key.equals("temp") ? "Engine hot" : "Fuel low. About " + (Bike.rangeKm > 0 ? Bike.rangeKm : "") + " kilometres left");
        }
    }

    public static void rideStarted() { spoken.clear(); }
}
