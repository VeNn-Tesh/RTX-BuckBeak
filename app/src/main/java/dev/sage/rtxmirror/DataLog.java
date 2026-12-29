package dev.sage.rtxmirror;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.provider.MediaStore;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Saves everything the bike sends, on the phone only:
 * every raw BLE frame (except the WiFi password frame), a decoded sample twice a second, and link events.
 * Writes are batched on a background thread.
 */
public final class DataLog extends SQLiteOpenHelper {
    private static DataLog inst;
    private final HandlerThread ht = new HandlerThread("datalog");
    private final Handler h;
    private final List<Object[]> frames = new ArrayList<>();
    private final List<ContentValues> samples = new ArrayList<>();
    private final Context ctx;
    private boolean sampling = false;

    public static synchronized DataLog get(Context c) {
        if (inst == null) inst = new DataLog(c.getApplicationContext());
        return inst;
    }

    private DataLog(Context c) {
        super(c, "rtxlog.db", null, 6);
        ctx = c;
        ht.start();
        h = new Handler(ht.getLooper());
        h.postDelayed(this::flush, 2000);
        h.post(() -> {
            // v0.16 logged a false refuel from a 0% reading at ignition off; remove those once
            if (!sp.p().getBoolean("fix_false_refuel", false)) {
                try { int n = getWritableDatabase().delete("refuels", "fuel_before = 0", null); if (n > 0) L.i("Data: removed " + n + " false refuel record(s)"); } catch (Exception ignored) {}
                sp.p().edit().putBoolean("fix_false_refuel", true).apply();
            }
        });
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE frames (t INTEGER, type INTEGER, hex TEXT)");
        db.execSQL("CREATE TABLE samples (t INTEGER, speed INTEGER, rpm INTEGER, throttle INTEGER, throttle_raw INTEGER, fuel_pct INTEGER,"
                + " volts REAL, odo_raw REAL, range_km INTEGER, trip_km REAL, trip_min INTEGER, trip_kmpl INTEGER, trip_fuel_l REAL,"
                + " avg_speed INTEGER, top_speed INTEGER, inst_kmpl INTEGER, avg_kmpl INTEGER, ignition INTEGER,"
                + " lat REAL, lon REAL, gps_kmh REAL, bearing REAL, accuracy REAL, temp_raw INTEGER, gear INTEGER, tyre_f REAL, tyre_r REAL)");
        db.execSQL("CREATE TABLE events (t INTEGER, kind TEXT, info TEXT)");
        db.execSQL("CREATE INDEX frames_t ON frames(t)");
        db.execSQL("CREATE INDEX samples_t ON samples(t)");
        createV2(db);
    }

    private static void createV2(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS rides (t INTEGER, end_t INTEGER, title TEXT, km REAL, moving_s INTEGER, top_kmh INTEGER,"
                + " max_rpm INTEGER, fuel_l REAL, start_lat REAL, start_lon REAL, end_lat REAL, end_lon REAL, hidden INTEGER DEFAULT 0)");
        db.execSQL("CREATE TABLE IF NOT EXISTS refuels (t INTEGER, km_tank REAL, litres REAL, fuel_before INTEGER, fuel_after INTEGER, auto INTEGER, lat REAL, lon REAL, price_per_l REAL, station TEXT, odo_km REAL)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int o, int n) {
        if (o < 2) createV2(db);
        if (o < 3) { try { db.execSQL("ALTER TABLE samples ADD COLUMN temp_raw INTEGER"); } catch (Exception ignored) {} }
        if (o < 5) { try { db.execSQL("ALTER TABLE rides ADD COLUMN hidden INTEGER DEFAULT 0"); } catch (Exception ignored) {} }
        if (o < 4) {
            for (String col : new String[]{"gear INTEGER", "tyre_f REAL", "tyre_r REAL"})
                try { db.execSQL("ALTER TABLE samples ADD COLUMN " + col); } catch (Exception ignored) {}
        }
        if (o < 6) {
            for (String col : new String[]{"price_per_l REAL", "station TEXT", "odo_km REAL"})
                try { db.execSQL("ALTER TABLE refuels ADD COLUMN " + col); } catch (Exception ignored) {}
        }
    }

    // ---------------- rides and refuels ----------------
    private final SharedPrefsBox sp = new SharedPrefsBox();
    private final class SharedPrefsBox {
        android.content.SharedPreferences p() { return ctx.getSharedPreferences("p", Context.MODE_PRIVATE); }
        double d(String k) { return Double.longBitsToDouble(p().getLong(k, Double.doubleToLongBits(0))); }
        void addD(String k, double v) { p().edit().putLong(k, Double.doubleToLongBits(d(k) + v)).apply(); }
        void setD(String k, double v) { p().edit().putLong(k, Double.doubleToLongBits(v)).apply(); }
    }

    /** Current ride, measured on the phone: GPS distance, top speed, max RPM. */
    private long rideT, movingMs, lastSampleMs, lastFixMs;
    private volatile double rideKm;
    private double lastLat = Double.NaN, lastLon, startLat = Double.NaN, startLon, fuelStartL = -1;
    private int topKmh, maxRpm, runVoltN;
    private double runVoltSum, restVolts = -1;
    private boolean firstSample, refuelChecked;

    public double kmSinceRefuel() { return sp.d("km_since_refuel") + rideKm; }
    public double kmTotal() { return sp.d("km_total") + rideKm; }
    public double rideKmNow() { return rideKm; }

    /** Estimated ODO: the reading you entered plus GPS distance since then. -1 if never calibrated. */
    public double odoEstimate() {
        double bike = sp.d("odo_bike");
        if (bike > 0) return bike; // the bike's own odometer (0x10 bytes 3..5), confirmed 15 Dec 2026
        android.content.SharedPreferences p = sp.p();
        if (!p.contains("odo_cal")) return -1;
        return sp.d("odo_cal") + (kmTotal() - sp.d("odo_cal_base"));
    }

    public void calibrateOdo(double real) { sp.setD("odo_cal", real); sp.setD("odo_cal_base", kmTotal()); }

    private void rideStart() {
        rideT = System.currentTimeMillis();
        rideKm = 0; movingMs = 0; topKmh = 0; maxRpm = 0; lastSampleMs = 0; lastFixMs = 0;
        lastLat = Double.NaN; startLat = Double.NaN; fuelStartL = -1;
        firstSample = true; refuelChecked = false;
        runVoltSum = 0; runVoltN = 0; restVolts = -1;
        Alerts.rideStarted();
    }

    private void rideTick() {
        long now = System.currentTimeMillis();
        if (Bike.fresh()) {
            if (firstSample) { fuelStartL = Bike.tripFuelL; firstSample = false; }
            if (!refuelChecked && Bike.fuelPct >= 0) { refuelChecked = true; checkRefuel(true); }
            else if (Bike.fuelPct >= 0) checkRefuel(false);
            topKmh = Math.max(topKmh, Bike.speedKmh);
            maxRpm = Math.max(maxRpm, Bike.rpm);
            if (Bike.speedKmh > 3 && lastSampleMs > 0) movingMs += now - lastSampleMs;
            if (Bike.volts > 0 && Bike.rpm >= 2500) { runVoltSum += Bike.volts; runVoltN++; }
            if (Bike.volts > 0 && Bike.rpm == 0 && restVolts < 0) restVolts = Bike.volts;
        }
        lastSampleMs = now;
        if (!Double.isNaN(Bike.lat) && Bike.gpsMs != lastFixMs && Bike.accuracyM >= 0 && Bike.accuracyM <= 30) {
            lastFixMs = Bike.gpsMs;
            if (Double.isNaN(startLat)) { startLat = Bike.lat; startLon = Bike.lon; }
            if (!Double.isNaN(lastLat)) {
                float[] r = new float[1];
                android.location.Location.distanceBetween(lastLat, lastLon, Bike.lat, Bike.lon, r);
                // ignore GPS jitter while standing still
                if (r[0] > 4 && (Bike.gpsKmh > 3 || r[0] > 25) && r[0] < 500) { rideKm += r[0] / 1000.0; lastLat = Bike.lat; lastLon = Bike.lon; }
            } else { lastLat = Bike.lat; lastLon = Bike.lon; }
        }
    }

    private int fuelRef = -1;

    /** A refuel is a fuel jump of 15 points or more: while parked, or since the last ride ended. */
    private int jumpCount = 0;

    private void checkRefuel(boolean sessionStart) {
        int f = Bike.fuelPct;
        if (sessionStart) { fuelRef = sp.p().getInt("last_fuel", -1); jumpCount = 0; }
        // 0% shows up for a moment while the ignition switches on or off: never treat it as a real level
        if (f <= 0 || Bike.ignition == 0) return;
        if (fuelRef > 0 && f >= fuelRef + 15 && Bike.speedKmh <= 2) {
            if (++jumpCount >= 10) { recordRefuel(fuelRef, f, -1, true); fuelRef = f; jumpCount = 0; } // stable for 5 s
        } else {
            jumpCount = 0;
            if (fuelRef <= 0 || f < fuelRef) fuelRef = f;
        }
    }

    private void recordRefuel(int before, int after, double litres, boolean auto) {
        double km = kmSinceRefuel();
        ContentValues v = new ContentValues();
        long now = System.currentTimeMillis();
        v.put("t", now); v.put("km_tank", km);
        if (litres > 0) v.put("litres", litres);
        if (before >= 0) v.put("fuel_before", before);
        if (after >= 0) v.put("fuel_after", after);
        v.put("auto", auto ? 1 : 0);
        if (Bike.odoRawKm > 0 && Bike.odoRawKm < 1_000_000) v.put("odo_km", Bike.odoRawKm);
        double estPrice = sp.p().getFloat("fuel_price", 104.21f);
        if (estPrice > 0) v.put("price_per_l", estPrice);
        if (!Double.isNaN(Bike.lat)) { v.put("lat", Bike.lat); v.put("lon", Bike.lon); }
        getWritableDatabase().insert("refuels", null, v);
        sp.setD("km_since_refuel", -rideKm); // so kmSinceRefuel() restarts at 0 now
        L.i("Refuel " + (auto ? "detected" : "logged") + ": " + String.format(java.util.Locale.US, "%.1f", km) + " km on the last tank" + (before >= 0 ? ", fuel " + before + "% to " + after + "%" : ""));
        event("refuel", (auto ? "auto " : "manual ") + km + " km");
    }

    /** From the Log refuel button. If a refuel was auto detected in the last 3 hours without litres, fill those in instead. */
    public void logRefuel(double litres, Done cb) {
        h.post(() -> {
            String msg;
            try (Cursor c = getReadableDatabase().rawQuery("SELECT rowid, t, litres FROM refuels ORDER BY t DESC LIMIT 1", null)) {
                if (c.moveToFirst() && c.isNull(2) && System.currentTimeMillis() - c.getLong(1) < 3 * 3600_000L && litres > 0) {
                    ContentValues v = new ContentValues(); v.put("litres", litres);
                    getWritableDatabase().update("refuels", v, "rowid = ?", new String[]{String.valueOf(c.getLong(0))});
                    msg = "Added " + litres + " L to the refuel detected earlier";
                } else {
                    recordRefuel(-1, Bike.fuelPct, litres, false);
                    msg = "Refuel logged";
                }
            } catch (Exception e) { msg = "Could not log: " + e.getMessage(); }
            if (cb != null) cb.done(msg);
        });
    }

    /** km/L of the last realistic tank with litres entered (fill to fill), or -1. */
    public double lastTankKmpl() {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT km_tank, litres FROM refuels WHERE litres > 0 ORDER BY t DESC LIMIT 1", null)) {
            if (c.moveToFirst() && c.getDouble(1) > 0 && c.getDouble(0) > 1) {
                double kmpl = c.getDouble(0) / c.getDouble(1);
                if (kmpl >= 10 && kmpl <= 80) return kmpl;
            }
        } catch (Exception ignored) {}
        return -1;
    }

    private void rideEnd() {
        if (fuelRef > 0) sp.p().edit().putInt("last_fuel", fuelRef).apply();
        // Charging health for the Dash alerts: needs at least a minute of engine running above 2500 rpm
        if (runVoltN >= 120) sp.p().edit().putFloat("run_volts", (float) (runVoltSum / runVoltN)).putLong("run_volts_t", System.currentTimeMillis()).apply();
        if (restVolts > 0) sp.p().edit().putFloat("rest_volts", (float) restVolts).putLong("rest_volts_t", System.currentTimeMillis()).apply();
        double km = rideKm;
        sp.addD("km_total", km);
        sp.addD("km_since_refuel", km);
        rideKm = 0;
        if (km < 0.2) return;
        ContentValues v = new ContentValues();
        v.put("t", rideT); v.put("end_t", System.currentTimeMillis()); v.put("km", km);
        v.put("moving_s", movingMs / 1000); v.put("top_kmh", topKmh); v.put("max_rpm", maxRpm);
        if (fuelStartL >= 0 && Bike.tripFuelL >= fuelStartL) v.put("fuel_l", Bike.tripFuelL - fuelStartL);
        if (!Double.isNaN(startLat)) { v.put("start_lat", startLat); v.put("start_lon", startLon); }
        String title = "Ride";
        if (!Double.isNaN(lastLat)) {
            v.put("end_lat", lastLat); v.put("end_lon", lastLon);
            try {
                @SuppressWarnings("deprecation")
                java.util.List<android.location.Address> a = new android.location.Geocoder(ctx, java.util.Locale.ENGLISH).getFromLocation(lastLat, lastLon, 1);
                if (a != null && !a.isEmpty()) {
                    android.location.Address ad = a.get(0);
                    String t = ad.getThoroughfare() != null ? ad.getThoroughfare() : (ad.getSubLocality() != null ? ad.getSubLocality() : ad.getLocality());
                    if (t != null) title = t;
                }
            } catch (Exception ignored) {}
        }
        v.put("title", title);
        getWritableDatabase().insert("rides", null, v);
        L.i(String.format(java.util.Locale.US, "Ride saved: %.1f km, top %d km/h, max %d rpm (%s)", km, topKmh, maxRpm, title));
    }

    public static final class Ride { public long t, endT, movingS; public double startLat = Double.NaN, startLon, endLat = Double.NaN, endLon; public String title; public double km, fuelL = -1; public int top, maxRpm; }

    /** Rides are never erased: "delete" only hides them, and Settings can bring them all back. */
    public void hideRide(long t, boolean hide) {
        try { getWritableDatabase().execSQL("UPDATE rides SET hidden = ? WHERE t = ?", new Object[]{hide ? 1 : 0, t}); } catch (Exception ignored) {}
        L.i("Rides: ride " + (hide ? "hidden" : "shown again"));
    }
    public int unhideAll() {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT COUNT(*) FROM rides WHERE hidden = 1", null)) {
            int n = c.moveToFirst() ? c.getInt(0) : 0;
            getWritableDatabase().execSQL("UPDATE rides SET hidden = 0");
            return n;
        } catch (Exception e) { return 0; }
    }
    public void renameRide(long t, String title) {
        try { getWritableDatabase().execSQL("UPDATE rides SET title = ? WHERE t = ?", new Object[]{title, t}); } catch (Exception ignored) {}
    }

    public java.util.List<Ride> rides(int limit) {
        java.util.List<Ride> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery("SELECT t, end_t, title, km, moving_s, top_kmh, max_rpm, fuel_l, start_lat, start_lon, end_lat, end_lon FROM rides WHERE IFNULL(hidden,0) = 0 ORDER BY t DESC LIMIT " + limit, null)) {
            while (c.moveToNext()) {
                Ride r = new Ride();
                r.t = c.getLong(0); r.endT = c.getLong(1); r.title = c.getString(2); r.km = c.getDouble(3);
                r.movingS = c.getLong(4); r.top = c.getInt(5); r.maxRpm = c.getInt(6); if (!c.isNull(7)) r.fuelL = c.getDouble(7);
                if (!c.isNull(8)) { r.startLat = c.getDouble(8); r.startLon = c.getDouble(9); }
                if (!c.isNull(10)) { r.endLat = c.getDouble(10); r.endLon = c.getDouble(11); }
                out.add(r);
            }
        } catch (Exception ignored) {}
        return out;
    }

    public static final class Refuel {
        public long t;
        public double kmTank, litres = -1, pricePerL = -1, odoKm = -1;
        public int fuelBefore = -1, fuelAfter = -1;
        public double lat = Double.NaN, lon = Double.NaN;
        public String station = "";
        public boolean auto;
    }

    public java.util.List<Refuel> refuels(int limit) {
        java.util.List<Refuel> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT t, km_tank, litres, fuel_before, fuel_after, auto, lat, lon, price_per_l, station, odo_km FROM refuels ORDER BY t DESC LIMIT " + limit, null)) {
            while (c.moveToNext()) {
                Refuel r = new Refuel();
                r.t = c.getLong(0);
                r.kmTank = c.getDouble(1);
                if (!c.isNull(2)) r.litres = c.getDouble(2);
                if (!c.isNull(3)) r.fuelBefore = c.getInt(3);
                if (!c.isNull(4)) r.fuelAfter = c.getInt(4);
                r.auto = c.getInt(5) == 1;
                if (!c.isNull(6) && !c.isNull(7)) { r.lat = c.getDouble(6); r.lon = c.getDouble(7); }
                if (!c.isNull(8)) r.pricePerL = c.getDouble(8);
                if (!c.isNull(9)) r.station = c.getString(9);
                if (!c.isNull(10)) r.odoKm = c.getDouble(10);
                else r.odoKm = odoNear(r.t);
                out.add(r);
            }
        } catch (Exception ignored) {}
        return out;
    }

    public void updateRefuel(long t, double litres, double pricePerL, String station, double odoKm) {
        try {
            ContentValues v = new ContentValues();
            if (litres > 0) v.put("litres", litres); else v.putNull("litres");
            if (pricePerL > 0) {
                v.put("price_per_l", pricePerL);
                sp.p().edit().putFloat("fuel_price", (float) pricePerL).apply();
            }
            if (station != null) v.put("station", station.trim());
            if (odoKm > 0) v.put("odo_km", odoKm);
            getWritableDatabase().update("refuels", v, "t = ?", new String[]{String.valueOf(t)});
        } catch (Exception e) { L.i("Refuel update error: " + e.getMessage()); }
    }

    public void deleteRefuel(long t) {
        try { getWritableDatabase().delete("refuels", "t = ?", new String[]{String.valueOf(t)}); }
        catch (Exception e) { L.i("Refuel delete error: " + e.getMessage()); }
    }

    /** Finds the nearest recorded ODO reading near a refuel timestamp (for older records without odo_km). */
    public double odoNear(long t) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT odo_raw FROM samples WHERE odo_raw > 0 AND odo_raw < 1000000 AND t BETWEEN ? AND ? ORDER BY ABS(t - ?) LIMIT 1",
                new String[]{String.valueOf(t - 15 * 60_000L), String.valueOf(t + 15 * 60_000L), String.valueOf(t)})) {
            if (c.moveToFirst()) return c.getDouble(0);
        } catch (Exception ignored) {}
        return -1;
    }

    /** Helper to read the default estimated petrol price (₹/L). */
    public double defaultFuelPrice() {
        return sp.p().getFloat("fuel_price", 104.21f);
    }

    /** total km, trips, best top speed */
    public double[] rideTotals() {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT IFNULL(SUM(km),0), COUNT(*), IFNULL(MAX(top_kmh),0) FROM rides WHERE IFNULL(hidden,0) = 0", null)) {
            if (c.moveToFirst()) return new double[]{c.getDouble(0), c.getLong(1), c.getInt(2)};
        } catch (Exception ignored) {}
        return new double[]{0, 0, 0};
    }

    /** Raw frame from the bike. The WiFi password frame (0x29) is never stored. */
    public void frame(int type, byte[] decoded) {
        if (type == 0x29) return;
        synchronized (frames) { frames.add(new Object[]{System.currentTimeMillis(), type, L.hex(decoded)}); }
    }

    public void event(String kind, String info) {
        long t = System.currentTimeMillis();
        h.post(() -> {
            try {
                ContentValues v = new ContentValues();
                v.put("t", t); v.put("kind", kind); v.put("info", info);
                getWritableDatabase().insert("events", null, v);
            } catch (Exception e) { L.i("Data log event error: " + e.getMessage()); }
        });
    }

    /** Starts taking a decoded sample every 500 ms while the bike link is up. */
    public synchronized void startSampling() {
        if (sampling) return;
        sampling = true;
        h.post(this::rideStart);
        h.post(sampler);
    }

    public synchronized void stopSampling() {
        if (!sampling) return;
        sampling = false;
        h.removeCallbacks(sampler);
        h.post(this::rideEnd);
    }

    private final Runnable sampler = new Runnable() {
        @Override public void run() {
            if (!sampling) return;
            try { rideTick(); } catch (Exception e) { L.i("Ride tracking error: " + e.getMessage()); }
            if (Bike.fresh()) {
                ContentValues v = new ContentValues();
                v.put("t", System.currentTimeMillis());
                put(v, "speed", Bike.speedKmh); put(v, "rpm", Bike.rpm); put(v, "throttle", Bike.throttlePct);
                put(v, "throttle_raw", Bike.throttleRaw); put(v, "fuel_pct", Bike.fuelPct);
                put(v, "volts", Bike.volts); put(v, "odo_raw", Bike.odoRawKm);
                if (Bike.odoRawKm > 0 && Bike.odoRawKm < 1_000_000) sp.setD("odo_bike", Bike.odoRawKm); put(v, "range_km", Bike.rangeKm);
                put(v, "trip_km", Bike.tripKm); put(v, "trip_min", Bike.tripMin); put(v, "trip_kmpl", Bike.tripKmpl);
                put(v, "trip_fuel_l", Bike.tripFuelL); put(v, "avg_speed", Bike.avgSpeedKmh); put(v, "top_speed", Bike.topSpeedKmh);
                put(v, "inst_kmpl", Bike.instKmpl); put(v, "avg_kmpl", Bike.avgKmpl); put(v, "ignition", Bike.ignition);
                put(v, "temp_raw", Bike.tempRaw);
                put(v, "gear", Bike.gear);
                double tf = Bike.tyrePsi(0), tr = Bike.tyrePsi(1);
                if (tf > 0) v.put("tyre_f", Math.round(tf * 10) / 10.0);
                if (tr > 0) v.put("tyre_r", Math.round(tr * 10) / 10.0);
                try { IndicatorWatch.tick(ctx); } catch (Exception ignored) {}
                if (++snapTick % 10 == 0) { snapshot(); try { Alerts.speakNew(ctx); } catch (Exception ignored) {} }
                if (!Double.isNaN(Bike.lat) && System.currentTimeMillis() - Bike.gpsMs < 5000) {
                    v.put("lat", Bike.lat); v.put("lon", Bike.lon);
                    put(v, "gps_kmh", Bike.gpsKmh); put(v, "bearing", Bike.bearing); put(v, "accuracy", Bike.accuracyM);
                }
                synchronized (samples) { samples.add(v); }
            }
            h.postDelayed(this, 500);
        }
    };

    private int snapTick = 0;

    /**
     * Remembers the last good values while the bike is on, so Dash can show them after the ignition goes off.
     * Only takes values that look real: the bike sends 0% fuel and 0 range for a moment at switch off.
     */
    private void snapshot() {
        if (!Bike.live()) return;
        android.content.SharedPreferences.Editor e = sp.p().edit();
        if (Bike.odoRawKm > 0 && Bike.odoRawKm < 1_000_000) e.putFloat("snap_odo", (float) Bike.odoRawKm);
        if (Bike.rangeKm > 0) e.putInt("snap_range", Bike.rangeKm);
        if (Bike.fuelPct > 0) e.putInt("snap_fuel", Bike.fuelPct);
        if (Bike.avgKmpl > 0) e.putInt("snap_kmpl", Bike.avgKmpl);
        if (Bike.tripKm >= 0) e.putFloat("snap_trip", (float) Bike.tripKm);
        if (Bike.volts > 0) e.putFloat("snap_volts", (float) Bike.volts);
        if (Bike.tempRaw > 0) e.putInt("snap_temp", Bike.tempC());
        if (Bike.tyrePsi(0) > 0) e.putFloat("snap_tf", (float) Bike.tyrePsi(0));
        if (Bike.tyrePsi(1) > 0) e.putFloat("snap_tr", (float) Bike.tyrePsi(1));
        e.putLong("snap_t", System.currentTimeMillis()).apply();
    }

    private static void put(ContentValues v, String k, int x) { if (x >= 0) v.put(k, x); }
    private static void put(ContentValues v, String k, double x) { if (x >= 0) v.put(k, x); }

    private void flush() {
        List<Object[]> f; List<ContentValues> s;
        synchronized (frames) { f = new ArrayList<>(frames); frames.clear(); }
        synchronized (samples) { s = new ArrayList<>(samples); samples.clear(); }
        if (!f.isEmpty() || !s.isEmpty()) {
            try {
                SQLiteDatabase db = getWritableDatabase();
                db.beginTransaction();
                try {
                    android.database.sqlite.SQLiteStatement st = db.compileStatement("INSERT INTO frames (t, type, hex) VALUES (?, ?, ?)");
                    for (Object[] r : f) { st.bindLong(1, (Long) r[0]); st.bindLong(2, (Integer) r[1]); st.bindString(3, (String) r[2]); st.executeInsert(); st.clearBindings(); }
                    for (ContentValues v : s) db.insert("samples", null, v);
                    db.setTransactionSuccessful();
                } finally { db.endTransaction(); }
            } catch (Exception e) { L.i("Data log write error: " + e.getMessage()); }
        }
        h.postDelayed(this::flush, 2000);
    }

    public long count(String table) {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT COUNT(*) FROM " + table, null)) {
            return c.moveToFirst() ? c.getLong(0) : 0;
        } catch (Exception e) { return 0; }
    }

    public interface Done { void done(String msg); }
    public interface Saved { void saved(Uri uri, String msg); }

    /** Joins the saved log files (last 3 days) into one text file in Downloads/RTXMirror. */
    public void saveLogFile(Saved cb) {
        h.post(() -> {
            String stamp = new java.text.SimpleDateFormat("yyyyMMdd_HHmm", java.util.Locale.US).format(new java.util.Date());
            String name = "rtx_buckbeak_log_" + stamp + ".txt";
            try {
                java.io.File[] fs = L.savedFiles();
                if (fs.length == 0) throw new Exception("no saved log yet");
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                v.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain");
                v.put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/RTXMirror");
                Uri uri = ctx.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (uri == null) throw new Exception("could not create " + name);
                try (OutputStream os = ctx.getContentResolver().openOutputStream(uri)) {
                    for (java.io.File f : fs) {
                        os.write(("===== " + f.getName() + " =====\n").getBytes(StandardCharsets.UTF_8));
                        os.write(java.nio.file.Files.readAllBytes(f.toPath()));
                    }
                }
                cb.saved(uri, "Log saved as " + name + " in Downloads/RTXMirror");
            } catch (Exception e) { L.i("Log: could not save the file (" + e.getMessage() + "), sharing this session only"); cb.saved(null, null); }
        });
    }

    /** Writes everything into ONE zip file in Downloads/RTXMirror (one CSV per table inside). */
    public void exportCsv(Done cb) {
        h.post(() -> {
            String stamp = new java.text.SimpleDateFormat("yyyyMMdd_HHmm", java.util.Locale.US).format(new java.util.Date());
            String name = "rtx_buckbeak_" + stamp + ".zip";
            String m;
            try {
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                v.put(MediaStore.MediaColumns.MIME_TYPE, "application/zip");
                v.put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/RTXMirror");
                Uri uri = ctx.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (uri == null) throw new Exception("could not create " + name);
                long total = 0;
                try (OutputStream os = ctx.getContentResolver().openOutputStream(uri);
                     java.util.zip.ZipOutputStream z = new java.util.zip.ZipOutputStream(new java.io.BufferedOutputStream(os))) {
                    for (String t : new String[]{"samples", "rides", "refuels", "events", "frames"}) {
                        z.putNextEntry(new java.util.zip.ZipEntry(t + ".csv"));
                        Writer w = new java.io.BufferedWriter(new OutputStreamWriter(z, StandardCharsets.UTF_8));
                        total += writeTable(t, w);
                        w.flush();
                        z.closeEntry();
                    }
                }
                m = "Saved " + name + " in Downloads/RTXMirror (" + total + " rows)";
            } catch (Exception e) { m = "Export failed: " + e.getMessage(); }
            L.i("Data: " + m);
            if (cb != null) cb.done(m);
        });
    }

    private long writeTable(String table, Writer w) throws Exception {
        long rows = 0;
        try (Cursor c = getReadableDatabase().rawQuery("SELECT * FROM " + table + " ORDER BY t", null)) {
            int cols = c.getColumnCount();
            for (int i = 0; i < cols; i++) { if (i > 0) w.write(','); w.write(c.getColumnName(i)); }
            w.write('\n');
            java.text.SimpleDateFormat iso = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", java.util.Locale.US);
            while (c.moveToNext()) {
                for (int i = 0; i < cols; i++) {
                    if (i > 0) w.write(',');
                    if (c.isNull(i)) continue;
                    if (i == 0) { w.write(iso.format(new java.util.Date(c.getLong(0)))); continue; }
                    String s = c.getString(i);
                    if (s.indexOf(',') >= 0 || s.indexOf('"') >= 0) s = '"' + s.replace("\"", "\"\"") + '"';
                    w.write(s);
                }
                w.write('\n');
                rows++;
            }
        }
        return rows;
    }
}
