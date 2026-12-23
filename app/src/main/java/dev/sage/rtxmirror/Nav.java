package dev.sage.rtxmirror;

import android.content.Context;
import android.location.Location;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turn by turn navigation: destination, route from the free OSRM router, progress along it,
 * and the values for the cluster's turn arrow (0x4E frame).
 */
public final class Nav {
    private Nav() {}

    public interface Listener { void onNavChanged(); }

    // Destination and route. Read from other threads, so replaced as whole objects.
    public static volatile String destName = null;
    public static volatile double destLat = Double.NaN, destLon = Double.NaN;
    public static volatile Route route = null;
    public static volatile String status = "";
    /** Progress, updated on each GPS fix. */
    public static volatile int nextM = 0, remainM = 0, etaMin = 0, code = 87;
    public static volatile String nextText = "";
    public static volatile boolean arrived = false;
    public static volatile int routeVersion = 0;

    private static Listener listener;
    private static Context app;
    private static int offCount = 0;
    private static long lastRouteMs = 0;
    private static boolean routing = false;
    private static long arrivedMs = 0;
    private static Step spokenFar, spokenNear;

    public static void init(Context c) { app = c.getApplicationContext(); }
    public static void setListener(Listener l) { listener = l; }
    public static boolean active() { return destName != null; }
    public static boolean navigating() { return route != null && !arrivedDone(); }
    private static boolean arrivedDone() { return arrived && System.currentTimeMillis() - arrivedMs > 15_000; }

    private static void changed() {
        Listener l = listener;
        if (l != null) l.onNavChanged();
    }

    public static final class Step {
        double lat, lon; int code; String text; double along;
    }

    public static final class Route {
        final double[] lat, lon, cum; // cum = metres from start
        final List<Step> steps;
        final double totalM, durationS;
        /** Where the route came from: "Ola Maps (traffic)" or "free router". */
        public String src = "free router";
        public double fromLat, fromLon;
        public double km() { return totalM / 1000; }
        public int minutes() { return (int) Math.max(1, Math.round(durationS * pace / 60)); }
        public List<String> firstTurns(int n) {
            List<String> o = new ArrayList<>();
            for (Step x : steps) { if (o.size() >= n) break; o.add(x.text + "  (" + fmtDist((int) Math.round(x.along)) + ")"); }
            return o;
        }
        Route(double[] lat, double[] lon, double[] cum, List<Step> steps, double totalM, double durationS) {
            this.lat = lat; this.lon = lon; this.cum = cum; this.steps = steps; this.totalM = totalM; this.durationS = durationS;
        }
        public double[] lats() { return lat; }
        public double[] lons() { return lon; }
    }

    /** Start navigating to a place. Routing starts at once if we have a GPS fix, else on the first fix. */
    public static void go(String name, double lat, double lon) { go(name, lat, lon, null); }

    /** Start navigating. A route planned in the preview is reused when you are still near where it starts. */
    public static void go(String name, double lat, double lon, Route planned) {
        destName = name == null || name.trim().isEmpty() ? String.format(Locale.US, "%.5f, %.5f", lat, lon) : name.trim();
        destLat = lat; destLon = lon;
        route = null; arrived = false; offCount = 0; lastRouteMs = 0;
        status = "Finding a route...";
        L.i("Nav: destination set (" + destName + ")");
        if (app != null) DataLog.get(app).event("nav_start", destName);
        double[] me = here();
        if (planned != null && me != null && dist(me[0], me[1], planned.fromLat, planned.fromLon) < 300) {
            setRoute(planned, "preview");
            changed();
            update(me[0], me[1], 10);
            return;
        }
        changed();
        if (!Double.isNaN(Bike.lat)) reroute(Bike.lat, Bike.lon, "new destination");
        else status = "Waiting for GPS to plan the route";
    }

    public static void stop(String why) {
        if (destName == null) return;
        L.i("Nav: route ended (" + why + ")");
        if (app != null) DataLog.get(app).event("nav_stop", why);
        destName = null; route = null; arrived = false; status = ""; nextText = "";
        routeVersion++;
        changed();
    }

    private static synchronized void reroute(double fromLat, double fromLon, String why) {
        if (routing || destName == null) return;
        routing = true; lastRouteMs = System.currentTimeMillis();
        final double tLat = destLat, tLon = destLon;
        new Thread(() -> {
            try {
                Route r = plan(fromLat, fromLon, tLat, tLon);
                if (destName == null || tLat != destLat || tLon != destLon) return; // cancelled meanwhile
                setRoute(r, why);
                if (!"off route".equals(why)) Voice.say(String.format(Locale.US, "Route ready. %.0f kilometres, about %d minutes.", Math.max(1, r.totalM / 1000), r.minutes()));
                update(fromLat, fromLon, 10);
            } catch (Exception e) {
                status = "Could not get a route. Retrying when you move.";
                L.i("Nav: route failed (" + e.getMessage() + ")");
            } finally {
                routing = false;
                changed();
            }
        }).start();
    }

    // ---- ETA: route time scaled by how fast you really ride (signals, traffic, your pace) ----
    /** Your time divided by the route's time. Starts from your last rides, then follows this ride. */
    static volatile double pace = 1.0;
    private static long paceT0 = 0; private static double paceAlong0 = 0; private static double paceSeed = 1.0;
    private static final int OLA_MONTH_CAP = 80_000;

    private static android.content.SharedPreferences sp() { return app.getSharedPreferences("p", android.content.Context.MODE_PRIVATE); }

    private static void setRoute(Route r, String why) {
        route = r; routeVersion++; offCount = 0; lastRouteMs = System.currentTimeMillis();
        boolean ola = r.src.startsWith("Ola");
        paceSeed = app == null ? 1.0 : sp().getFloat(ola ? "pace_ola" : "pace_osrm", ola ? 1.1f : 1.5f);
        if ("off route".equals(why) && paceT0 != 0) paceSeed = pace; else pace = paceSeed;
        paceT0 = System.currentTimeMillis(); paceAlong0 = 0;
        status = String.format(Locale.US, "Route %.1f km, about %d min (%s)", r.totalM / 1000, r.minutes(), r.src);
        L.i("Nav: route ready (" + why + ", " + r.src + "), " + String.format(Locale.US, "%.1f km, %d turns, route time %d min, pace x%.2f", r.totalM / 1000, r.steps.size(), Math.round(r.durationS / 60), pace));
    }

    private static void learnPace(double along, Route r) {
        if (paceT0 == 0) return;
        double done = along - paceAlong0;
        long el = System.currentTimeMillis() - paceT0;
        if (done < 600 || el < 90_000) return;
        double expected = r.durationS * done / Math.max(1, r.totalM);
        double obs = Math.max(0.6, Math.min(3.0, (el / 1000.0) / Math.max(30, expected)));
        // trust this ride more the further you have gone on it
        double w = Math.min(1.0, done / 4000.0);
        pace = paceSeed * (1 - w) + obs * w;
    }

    private static void savePace() {
        Route r = route;
        if (app == null || r == null || paceT0 == 0) return;
        String k = r.src.startsWith("Ola") ? "pace_ola" : "pace_osrm";
        float old = sp().getFloat(k, r.src.startsWith("Ola") ? 1.1f : 1.5f);
        float nw = (float) (old * 0.6 + pace * 0.4);
        sp().edit().putFloat(k, nw).apply();
        L.i(String.format(Locale.US, "Nav: ETA pace for %s saved, x%.2f", r.src, nw));
    }

    // ---- Ola Maps usage: count every call, stop at 80,000 a month (free limit is 100k) ----
    private static synchronized boolean olaCount() {
        if (app == null) return false;
        String month = new java.text.SimpleDateFormat("yyyyMM", Locale.US).format(new java.util.Date());
        android.content.SharedPreferences p = sp();
        int n = month.equals(p.getString("ola_month", "")) ? p.getInt("ola_calls", 0) : 0;
        if (n >= OLA_MONTH_CAP) return false;
        p.edit().putString("ola_month", month).putInt("ola_calls", n + 1).apply();
        if (n + 1 == OLA_MONTH_CAP) L.i("Nav: Ola Maps reached 80,000 calls this month, using the free services until the 1st");
        return true;
    }

    public static int olaCallsThisMonth() {
        if (app == null) return 0;
        String month = new java.text.SimpleDateFormat("yyyyMM", Locale.US).format(new java.util.Date());
        return month.equals(sp().getString("ola_month", "")) ? sp().getInt("ola_calls", 0) : 0;
    }

    public static boolean olaCapped() { return olaCallsThisMonth() >= OLA_MONTH_CAP; }

    /** Plan a route: Ola Maps (traffic aware) when a key is set, else or on failure the free OSRM router. Off the main thread. */
    public static Route plan(double fromLat, double fromLon, double toLat, double toLon) throws Exception {
        Route r = null;
        if (!olaKey().isEmpty()) {
            try { r = olaRoute(fromLat, fromLon, toLat, toLon); }
            catch (Exception e) {
                String m = String.valueOf(e.getMessage());
                L.i("Nav: Ola route failed (" + (m.contains("api_key") ? "error" : m) + "), using the free router");
            }
        }
        if (r == null) {
            String u = String.format(Locale.US,
                    "https://router.project-osrm.org/route/v1/driving/%.6f,%.6f;%.6f,%.6f?overview=full&geometries=geojson&steps=true",
                    fromLon, fromLat, toLon, toLat);
            JSONObject j = new JSONObject(get(u, null));
            if (!"Ok".equals(j.optString("code"))) throw new Exception("router said " + j.optString("code"));
            r = parse(j.getJSONArray("routes").getJSONObject(0));
            r.src = "free router";
        }
        r.fromLat = fromLat; r.fromLon = fromLon;
        return r;
    }

    private static double num(JSONObject o, String k) {
        Object v = o.opt(k);
        if (v instanceof Number) return ((Number) v).doubleValue();
        if (v instanceof JSONObject) return ((JSONObject) v).optDouble("value", 0);
        try { return Double.parseDouble(String.valueOf(v)); } catch (Exception e) { return 0; }
    }

    private static double[] latLng(JSONObject o) {
        if (o == null) return null;
        double la = o.optDouble("lat", Double.NaN), lo = o.has("lng") ? o.optDouble("lng", Double.NaN) : o.optDouble("lon", Double.NaN);
        return Double.isNaN(la) || Double.isNaN(lo) ? null : new double[]{la, lo};
    }

    private static List<double[]> decodePolyline(String s, double f) {
        List<double[]> out = new ArrayList<>();
        int i = 0, la = 0, lo = 0;
        while (i < s.length()) {
            int[] v = new int[2];
            for (int k = 0; k < 2; k++) {
                int res = 0, sh = 0, b;
                do { b = s.charAt(i++) - 63; res |= (b & 0x1f) << sh; sh += 5; } while (b >= 0x20 && i < s.length());
                v[k] = (res & 1) != 0 ? ~(res >> 1) : (res >> 1);
            }
            la += v[0]; lo += v[1];
            out.add(new double[]{la / f, lo / f});
        }
        return out;
    }

    /** Ola Maps directions (traffic aware). The response is Google Directions like; parsed defensively. */
    private static Route olaRoute(double fromLat, double fromLon, double toLat, double toLon) throws Exception {
        if (!olaCount()) throw new Exception("monthly limit reached");
        String u = String.format(Locale.US, "https://api.olamaps.io/routing/v1/directions?origin=%.6f,%.6f&destination=%.6f,%.6f&mode=driving&alternatives=false&steps=true&overview=full&language=en&api_key=",
                fromLat, fromLon, toLat, toLon) + URLEncoder.encode(olaKey(), "UTF-8");
        JSONObject j = new JSONObject(post(u));
        JSONArray routes = j.optJSONArray("routes");
        if (routes == null || routes.length() == 0) throw new Exception("no route (" + j.optString("status") + ")");
        JSONObject r0 = routes.getJSONObject(0);
        Object op = r0.opt("overview_polyline");
        String enc = op instanceof JSONObject ? ((JSONObject) op).optString("points") : String.valueOf(op);
        if (enc == null || enc.isEmpty() || "null".equals(enc)) throw new Exception("no line");
        List<double[]> pts = decodePolyline(enc, 1e5);
        if (pts.isEmpty() || dist(pts.get(0)[0], pts.get(0)[1], fromLat, fromLon) > 3000) pts = decodePolyline(enc, 1e6);
        if (pts.size() < 2 || dist(pts.get(0)[0], pts.get(0)[1], fromLat, fromLon) > 3000) throw new Exception("line does not start here");
        int n = pts.size();
        double[] la = new double[n], lo = new double[n], cum = new double[n];
        for (int i = 0; i < n; i++) {
            la[i] = pts.get(i)[0]; lo[i] = pts.get(i)[1];
            cum[i] = i == 0 ? 0 : cum[i - 1] + dist(la[i - 1], lo[i - 1], la[i], lo[i]);
        }
        List<Step> steps = new ArrayList<>();
        double dur = 0, plain = 0;
        JSONArray legs = r0.optJSONArray("legs");
        int searchFrom = 0;
        for (int l = 0; legs != null && l < legs.length(); l++) {
            JSONObject leg = legs.getJSONObject(l);
            double dt = num(leg, "duration_in_traffic");
            double d0 = num(leg, "duration");
            dur += dt > 0 ? dt : d0; plain += d0;
            JSONArray st = leg.optJSONArray("steps");
            for (int i = 0; st != null && i < st.length(); i++) {
                JSONObject s = st.getJSONObject(i);
                String man = s.optString("maneuver", "").toLowerCase(Locale.ROOT).replace('_', '-');
                if (man.equals("depart") || (i == 0 && l == 0)) continue;
                double[] at = latLng(s.optJSONObject("start_location"));
                if (at == null) continue;
                String[] tm = olaManeuver(man);
                Step x = new Step();
                x.lat = at[0]; x.lon = at[1];
                x.code = pictogram(tm[0], tm[1]);
                String ins = s.optString("instructions", s.optString("html_instructions", "")).replaceAll("<[^>]*>", "").trim();
                x.text = ins.isEmpty() ? describe(tm[0], tm[1], "", 0) : ins;
                int best = searchFrom; double bd = Double.MAX_VALUE;
                for (int k = searchFrom; k < n; k++) {
                    double d = dist(x.lat, x.lon, la[k], lo[k]);
                    if (d < bd) { bd = d; best = k; }
                    if (bd < 3 && d > 200) break;
                }
                searchFrom = best;
                x.along = cum[best];
                steps.add(x);
            }
        }
        if (dur <= 0) dur = cum[n - 1] / 6.0;
        Route r = new Route(la, lo, cum, steps, cum[n - 1], dur);
        r.src = "Ola Maps, traffic";
        L.i(String.format(Locale.US, "Nav: Ola route %d points, %d turns, %d min (%d min without traffic)", n, steps.size(), Math.round(dur / 60), Math.round(plain / 60)));
        return r;
    }

    /** Ola maneuver names (turn-left, turn-slight-right, uturn, roundabout-left, keep-left, ramp-right, merge, arrive...) to OSRM type and modifier. */
    private static String[] olaManeuver(String m) {
        String mod = m.contains("sharp-left") ? "sharp left" : m.contains("sharp-right") ? "sharp right"
                : m.contains("slight-left") ? "slight left" : m.contains("slight-right") ? "slight right"
                : m.contains("uturn") || m.contains("u-turn") ? "uturn"
                : m.contains("left") ? "left" : m.contains("right") ? "right" : "straight";
        String type = m.contains("arrive") ? "arrive" : m.contains("roundabout") || m.contains("rotary") ? "roundabout"
                : m.contains("keep") || m.contains("fork") ? "fork" : m.contains("ramp") || m.contains("exit") ? "off ramp"
                : m.contains("merge") ? "merge" : "turn";
        return new String[]{type, mod};
    }

    private static Route parse(JSONObject r) throws Exception {
        JSONArray coords = r.getJSONObject("geometry").getJSONArray("coordinates");
        int n = coords.length();
        double[] la = new double[n], lo = new double[n], cum = new double[n];
        for (int i = 0; i < n; i++) {
            JSONArray c = coords.getJSONArray(i);
            lo[i] = c.getDouble(0); la[i] = c.getDouble(1);
            cum[i] = i == 0 ? 0 : cum[i - 1] + dist(la[i - 1], lo[i - 1], la[i], lo[i]);
        }
        List<Step> steps = new ArrayList<>();
        JSONArray legs = r.getJSONArray("legs");
        int searchFrom = 0;
        for (int l = 0; l < legs.length(); l++) {
            JSONArray st = legs.getJSONObject(l).getJSONArray("steps");
            for (int i = 0; i < st.length(); i++) {
                JSONObject s = st.getJSONObject(i);
                JSONObject m = s.getJSONObject("maneuver");
                String type = m.optString("type"), mod = m.optString("modifier", "straight");
                if (type.equals("depart")) continue;
                Step x = new Step();
                JSONArray loc = m.getJSONArray("location");
                x.lon = loc.getDouble(0); x.lat = loc.getDouble(1);
                x.code = pictogram(type, mod);
                x.text = describe(type, mod, s.optString("name", ""), m.optInt("exit", 0));
                // position of this turn along the line
                int best = searchFrom; double bd = Double.MAX_VALUE;
                for (int k = searchFrom; k < n; k++) {
                    double d = dist(x.lat, x.lon, la[k], lo[k]);
                    if (d < bd) { bd = d; best = k; }
                    if (bd < 3 && d > 200) break;
                }
                searchFrom = best;
                x.along = cum[best];
                steps.add(x);
            }
        }
        return new Route(la, lo, cum, steps, cum[n - 1], r.optDouble("duration", cum[n - 1] / 8));
    }

    /** Called with each GPS fix (main thread). */
    public static void onLocation(Location loc) {
        if (destName == null) return;
        if (arrivedDone()) { stop("arrived"); return; }
        Route r = route;
        if (r == null) {
            if (!routing && System.currentTimeMillis() - lastRouteMs > 20_000) reroute(loc.getLatitude(), loc.getLongitude(), "first route");
            return;
        }
        update(loc.getLatitude(), loc.getLongitude(), loc.hasAccuracy() ? loc.getAccuracy() : 10);
    }

    private static void update(double la, double lo, float acc) {
        Route r = route;
        if (r == null || arrived) return;
        // nearest point on the route line
        int n = r.lat.length;
        double bestD = Double.MAX_VALUE, bestAlong = 0;
        for (int i = 0; i + 1 < n; i++) {
            double[] p = project(la, lo, r.lat[i], r.lon[i], r.lat[i + 1], r.lon[i + 1]);
            if (p[0] < bestD) { bestD = p[0]; bestAlong = r.cum[i] + p[1] * (r.cum[i + 1] - r.cum[i]); }
        }
        double toDest = dist(la, lo, destLat, destLon);
        if (toDest < 35 || r.totalM - bestAlong < 25) {
            arrived = true; arrivedMs = System.currentTimeMillis();
            code = 34; nextM = 0; remainM = 0; etaMin = 0; nextText = "You have arrived";
            L.i("Nav: arrived at " + destName);
            savePace();
            Voice.say("You have arrived");
            if (app != null) DataLog.get(app).event("nav_arrived", destName);
            changed();
            return;
        }
        // off the route? (only trust good fixes)
        if (acc <= 30 && bestD > 50) offCount++; else offCount = 0;
        if (offCount >= 3 && System.currentTimeMillis() - lastRouteMs > 15_000) {
            L.i("Nav: off the route by " + Math.round(bestD) + " m, rerouting");
            offCount = 0;
            reroute(la, lo, "off route");
        }
        Step next = null;
        for (Step s : r.steps) if (s.along > bestAlong + 3) { next = s; break; }
        double remain = r.totalM - bestAlong;
        remainM = (int) Math.round(remain);
        learnPace(bestAlong, r);
        etaMin = (int) Math.max(1, Math.ceil(r.durationS * pace * (remain / Math.max(1, r.totalM)) / 60));
        if (next == null) { code = 34; nextM = remainM; nextText = "Destination ahead"; }
        else { code = next.code; nextM = (int) Math.round(next.along - bestAlong); nextText = next.text; }
        // Voice: once when a turn is about 250 m away, and once when it is close
        if (next != null) {
            if (next != spokenFar && nextM <= 260 && nextM > 80) { spokenFar = next; Voice.say("In " + Voice.dist(nextM) + ", " + next.text); }
            else if (next != spokenNear && nextM <= 60) { spokenNear = next; spokenFar = next; Voice.say(next.text); }
        }
        changed();
    }

    /** Cluster pictogram code for an OSRM maneuver (codes taken from the protocol notes). */
    static int pictogram(String type, String mod) {
        boolean left = mod.contains("left"), right = mod.contains("right");
        switch (type) {
            case "arrive": return 34;
            case "merge": return 103;
            case "roundabout": case "rotary": case "roundabout turn": case "exit roundabout": case "exit rotary":
                if (mod.equals("uturn")) return 96;
                if (left) return 40;
                if (right) return 50;
                return 72;
            case "fork":
                return left ? 7 : right ? 23 : 87;
            case "off ramp":
                return left ? 8 : right ? 24 : 87;
        }
        switch (mod) {
            case "left": return 0;
            case "sharp left": return 1;
            case "slight left": return 2;
            case "right": return 16;
            case "sharp right": return 17;
            case "slight right": return 18;
            case "uturn": return 25;
            default: return 87;
        }
    }

    private static String describe(String type, String mod, String road, int exit) {
        String onto = road.isEmpty() ? "" : " onto " + road;
        switch (type) {
            case "arrive": return "Arrive at destination";
            case "roundabout": case "rotary": return "Roundabout, exit " + (exit > 0 ? exit : "") + onto;
            case "fork": return "Keep " + (mod.contains("left") ? "left" : "right") + onto;
            case "merge": return "Merge" + onto;
            case "off ramp": return "Take the exit" + onto;
        }
        if (mod.equals("uturn")) return "Make a U turn" + onto;
        if (mod.equals("straight")) return "Continue" + onto;
        return "Turn " + mod + onto;
    }

    // ---- finding the place ----

    public static final class Place {
        public final String name, area; public final double lat, lon;
        int score; public double distM = -1;
        Place(String n, double la, double lo) { this(n, la, lo, ""); }
        Place(String n, double la, double lo, String area) { name = n; lat = la; lon = lo; this.area = area == null ? "" : area; }
        public String label() { return area.isEmpty() ? String.valueOf(name) : name + ", " + area; }
    }

    private static final Pattern PLUS = Pattern.compile("/place/([23456789CFGHJMPQRVWX]{2,8}\\+[23456789CFGHJMPQRVWX]{2,3})");
    private static final Pattern URL_P = Pattern.compile("https?://\\S+");
    private static final Pattern[] COORDS = {
            Pattern.compile("!3d(-?\\d{1,2}\\.\\d+)!4d(-?\\d{1,3}\\.\\d+)"),
            Pattern.compile("[?&](?:q|query|daddr|destination|ll|center)=(-?\\d{1,2}\\.\\d+)(?:,|%2C)\\+?(-?\\d{1,3}\\.\\d+)"),
            Pattern.compile("/(?:search|place|dir/[^/]*)/(-?\\d{1,2}\\.\\d+),\\+?(-?\\d{1,3}\\.\\d+)"),
            Pattern.compile("markers=(-?\\d{1,2}\\.\\d+)%2C(-?\\d{1,3}\\.\\d+)"),
            Pattern.compile("center=(-?\\d{1,2}\\.\\d+)%2C(-?\\d{1,3}\\.\\d+)"),
            Pattern.compile("@(-?\\d{1,2}\\.\\d+),(-?\\d{1,3}\\.\\d+)"),
    };

    private static double[] coordsIn(String s) {
        if (s == null) return null;
        for (Pattern p : COORDS) {
            Matcher m = p.matcher(s);
            if (m.find()) {
                double la = Double.parseDouble(m.group(1)), lo = Double.parseDouble(m.group(2));
                if (Math.abs(la) <= 90 && Math.abs(lo) <= 180 && !(la == 0 && lo == 0)) return new double[]{la, lo};
            }
        }
        return null;
    }

    /** Where the phone is: the bike GPS if running, else Android's last known fix. */
    public static double[] here() {
        if (!Double.isNaN(Bike.lat)) return new double[]{Bike.lat, Bike.lon};
        try {
            android.location.LocationManager lm = app.getSystemService(android.location.LocationManager.class);
            android.location.Location best = null;
            for (String p : lm.getProviders(true)) {
                android.location.Location l = lm.getLastKnownLocation(p);
                if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
            }
            if (best != null) return new double[]{best.getLatitude(), best.getLongitude()};
        } catch (Exception ignored) {}
        return null;
    }

    /**
     * Works out the place from text shared by Google Maps (name, address and a short link).
     * Returns candidates, best first. One exact result when the link gave coordinates.
     * Runs network calls: call off the main thread.
     */
    public static List<Place> fromShare(String subject, String text) throws Exception {
        String all = text == null ? "" : text;
        String[] lines = all.split("\n");
        String name = subject;
        if (name == null || name.trim().isEmpty()) name = lines[0].trim().startsWith("http") ? null : lines[0].trim();
        if (name != null) name = name.replaceAll("https?://\\S+", "").trim();
        StringBuilder addr = new StringBuilder();
        for (int i = 1; i < lines.length; i++) if (!lines[i].contains("http")) addr.append(lines[i]).append(' ');
        L.i("Nav: shared text has " + lines.length + " lines" + (addr.length() > 0 ? ", with an address" : ", no address"));
        List<Place> out = new ArrayList<>();
        double[] c = coordsIn(all);
        Matcher um = URL_P.matcher(all);
        String url = um.find() ? um.group() : null;
        if (c == null && url != null) {
            try { c = followLink(url); }
            catch (java.io.IOException e) { L.i("Nav: Google link not reachable (" + e.getMessage() + "), searching the name instead"); }
        }
        String linkText = linkName; // "Name, street, area, city, PIN" from Google's link
        if ((name == null || name.isEmpty() || unitPart(name)) && linkText != null) name = nameFrom(linkText);
        if (c != null) { L.i("Nav: exact location from the link"); out.add(new Place(name, c[0], c[1], "Exact location from Google Maps")); return out; }
        if (linkText != null && !olaKey().isEmpty()) {
            List<String> keep = new ArrayList<>();
            for (String p : linkText.split(",")) if (!unitPart(p) && p.trim().length() > 0) keep.add(p.trim());
            List<Place> ola = olaSearch(String.join(", ", keep), 6);
            final double[] me0 = here();
            if (me0 != null) ola.removeIf(p -> p.distM > 150_000);
            if (!ola.isEmpty()) { L.i("Nav: placed by Ola Maps"); return ola; }
        }
        if (linkText != null && linkText.contains(",")) {
            Place g = geocode(linkText, name);
            if (g != null) { out.add(g); return out; }
            if (addr.length() == 0) addr.append(linkText.substring(linkText.indexOf(',') + 1));
        }
        // Search the name with the address, then the name alone, and rank by how well the area matches.
        java.util.Set<String> want = new java.util.HashSet<>();
        for (String w : addr.toString().toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) if (w.length() >= 4 && !w.matches("\\d+")) want.add(w);
        java.util.LinkedHashMap<String, Place> seen = new java.util.LinkedHashMap<>();
        String full = (name == null ? "" : name) + " " + addr;
        for (String q : new String[]{full.trim(), name}) {
            if (q == null || q.isEmpty()) continue;
            try { for (Place p : search(q, 15)) seen.put(String.format(Locale.US, "%.4f,%.4f", p.lat, p.lon), p); }
            catch (Exception e) { L.i("Nav: search failed (" + e.getMessage() + ")"); }
        }
        out.addAll(seen.values());
        final double[] me = here();
        for (Place p : out) {
            String l = p.label().toLowerCase(Locale.ROOT);
            int sc = 0; for (String w : want) if (l.contains(w)) sc++;
            p.score = sc;
            p.distM = me == null ? -1 : dist(me[0], me[1], p.lat, p.lon);
        }
        out.sort((x, y) -> x.score != y.score ? y.score - x.score : Double.compare(x.distM < 0 ? 1e12 : x.distM, y.distM < 0 ? 1e12 : y.distM));
        if (me != null) {
            int before = out.size();
            out.removeIf(p -> p.distM > 150_000);
            if (out.isEmpty() && before > 0) throw new Exception("only found places over 150 km away");
        }
        L.i("Nav: " + out.size() + " places match the name" + (want.isEmpty() ? "" : ", best area match " + (out.isEmpty() ? 0 : out.get(0).score) + " of " + want.size() + " address words"));
        if (out.isEmpty()) throw new Exception("no place found for the shared name");
        return out;
    }

    /**
     * Your provider's DNS hides Google's short link address, so look Google's names up over
     * encrypted DNS (Cloudflare, then Google, reached by IP), falling back to the phone's normal DNS.
     */
    private static final okhttp3.Dns SAFE_DNS = host -> {
        for (String doh : new String[]{"https://1.1.1.1/dns-query?type=A&name=", "https://8.8.8.8/resolve?type=A&name="}) {
            try {
                okhttp3.Response r = plain().newCall(new okhttp3.Request.Builder().url(doh + host)
                        .header("accept", "application/dns-json").build()).execute();
                String body = r.body() == null ? "" : r.body().string(); r.close();
                JSONArray ans = new JSONObject(body).optJSONArray("Answer");
                List<java.net.InetAddress> ips = new ArrayList<>();
                if (ans != null) for (int i = 0; i < ans.length(); i++) {
                    JSONObject a = ans.getJSONObject(i);
                    if (a.optInt("type") == 1) ips.add(java.net.InetAddress.getByName(a.getString("data")));
                }
                if (!ips.isEmpty()) { L.i("Nav: looked up " + host + " over encrypted DNS"); return ips; }
            } catch (Exception e) { L.i("Nav: encrypted DNS failed (" + e.getMessage() + ")"); }
        }
        return okhttp3.Dns.SYSTEM.lookup(host);
    };

    private static okhttp3.OkHttpClient plainClient, linkClient;

    private static synchronized okhttp3.OkHttpClient plain() {
        if (plainClient == null) {
            okhttp3.OkHttpClient.Builder b = new okhttp3.OkHttpClient.Builder()
                    .connectTimeout(6, java.util.concurrent.TimeUnit.SECONDS).readTimeout(10, java.util.concurrent.TimeUnit.SECONDS);
            android.net.Network n = internet();
            if (n != null) b.socketFactory(n.getSocketFactory());
            plainClient = b.build();
        }
        return plainClient;
    }

    private static synchronized okhttp3.OkHttpClient link() {
        if (linkClient == null) linkClient = plain().newBuilder().dns(SAFE_DNS).followRedirects(false).followSslRedirects(false).build();
        return linkClient;
    }

    /** Last place name seen in Google's redirect, used when the share had no name. */
    private static volatile String linkName = null;
    private static volatile boolean linkExact = false;

    private static double[] followLink(String url) throws Exception {
        String cur = url;
        linkName = null; linkExact = true;
        for (int hop = 0; hop < 8; hop++) {
            if (hop > 0 && cur.contains("google.com/maps/place/")) { L.i("Nav: Google link has no pin, using the address in it"); return null; }
            okhttp3.Response r = link().newCall(new okhttp3.Request.Builder().url(cur)
                    // A desktop browser gets the full page, which carries the place's coordinates.
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36")
                    .header("Accept-Language", "en")
                    .header("Cookie", "CONSENT=YES+").build()).execute();
            try {
                int code = r.code();
                String loc = r.header("Location");
                if (code >= 300 && code < 400 && loc != null) {
                    cur = new URL(new URL(cur), loc).toString();
                    String dec = java.net.URLDecoder.decode(cur, "UTF-8");
                    URL cu = new URL(cur);
                    String path = cu.getPath();
                    L.i("Nav: link hop " + (hop + 1) + " to " + cu.getHost() + path.substring(0, Math.min(40, path.length())) + (dec.contains("!3d") ? " (has pin)" : ""));
                    String nm = nameFromUrl(dec);
                    if (nm != null) linkName = nm.replaceAll("^[23456789CFGHJMPQRVWX]{2,8}\\+[23456789CFGHJMPQRVWX]{2,3}\\s*", "").trim();
                    Matcher pm = PLUS.matcher(dec);
                    if (!dec.contains("!3d") && pm.find()) {
                        // Google names the place by its Plus Code: decode it here, no Google API needed.
                        double[] ref = here();
                        if (ref == null) ref = coordsIn(dec);
                        if (ref == null) ref = new double[]{19.07, 72.88};
                        double[] pc = Olc.recover(pm.group(1), ref[0], ref[1]);
                        if (pc != null) { L.i("Nav: pin from the Plus Code in Google's link"); return pc; }
                    }
                    double[] c = coordsIn(dec);
                    if (c != null) return c;
                    continue;
                }
                // No pin in the link itself. We stop here and use the place's name and address from the link.
                L.i("Nav: Google link has no pin, using the address in it");
                return null;
            } finally { r.close(); }
        }
        return null;
    }

    /** "Shop No.2", "Flat 4B", "Unit 12", "Gala no 3" style parts that map services rarely know. */
    static boolean unitPart(String p) {
        return p.trim().toLowerCase(Locale.ROOT).matches("^(shop|flat|unit|gala|office|room|plot|house|block|wing|bldg|building)\\b.{0,12}\\d.*|^(ground|first|second|third|\\d+(st|nd|rd|th))\\s+floor\\b.*|^no\\.?\\s*\\d.*|^\\d+[a-z]?$|^[a-z]?-?\\d+[a-z]?$");
    }

    /** The place's name from Google's "Name, street, area" text, skipping shop or flat numbers. */
    static String nameFrom(String linkText) {
        for (String p : linkText.split(",")) if (!unitPart(p) && p.trim().length() > 1) return p.trim();
        return linkText.split(",")[0].trim();
    }

    /**
     * Android's own geocoder (Google's on most phones) for a full address, kept near you.
     * If the full text fails, it drops shop numbers, then one part from the front at a time
     * (shop name, building, street...) until something matches, and labels that pin approximate.
     */
    @SuppressWarnings("deprecation")
    private static Place geocode(String full, String name) {
        try {
            if (!android.location.Geocoder.isPresent()) { L.i("Nav: phone has no geocoder"); return null; }
            android.location.Geocoder gc = new android.location.Geocoder(app, Locale.ENGLISH);
            double[] me = here();
            List<String> parts = new ArrayList<>();
            for (String p : full.split(",")) if (p.trim().length() > 0) parts.add(p.trim());
            List<String> clean = new ArrayList<>();
            for (String p : parts) if (!unitPart(p)) clean.add(p);
            List<String> tries = new ArrayList<>();
            tries.add(full);
            if (clean.size() != parts.size()) tries.add(String.join(", ", clean));
            for (int drop = 1; drop <= clean.size() - 3; drop++) tries.add(String.join(", ", clean.subList(drop, clean.size())));
            for (int i = 0; i < tries.size(); i++) {
                String q = tries.get(i);
                List<android.location.Address> res = me == null ? gc.getFromLocationName(q, 3)
                        : gc.getFromLocationName(q, 3, me[0] - 1.5, me[1] - 1.5, me[0] + 1.5, me[1] + 1.5);
                if (res == null || res.isEmpty()) { L.i("Nav: geocoder try " + (i + 1) + " of " + tries.size() + " found nothing"); continue; }
                android.location.Address a = res.get(0);
                boolean exact = i == 0 || (i == 1 && clean.size() != parts.size());
                String area = full.substring(full.indexOf(',') + 1).trim();
                L.i("Nav: placed by the phone's geocoder on try " + (i + 1) + (exact ? "" : " (approximate, from \"" + q + "\")"));
                return new Place(name, a.getLatitude(), a.getLongitude(), exact ? area + "\nFrom the address Google shared. Check the pin."
                        : area + "\nApproximate: found \"" + q + "\". Long press the map to move the pin.");
            }
            L.i("Nav: geocoder found nothing after " + tries.size() + " tries");
            return null;
        } catch (Exception e) { L.i("Nav: geocoder failed (" + e.getMessage() + ")"); return null; }
    }

    private static String nameFromUrl(String u) {
        Matcher m = Pattern.compile("/place/([^/@]+)").matcher(u);
        if (!m.find()) return null;
        try { return java.net.URLDecoder.decode(m.group(1), "UTF-8").replace('+', ' '); } catch (Exception e) { return null; }
    }

    /** Free OpenStreetMap search (Photon), biased to where you are. Call off the main thread. */
    public static List<Place> search(String q) throws Exception { return search(q, 8); }

    /** Optional Ola Maps key (free 100k calls a month), pasted by VeNn in Settings. Never logged. */
    public static String olaKey() { return olaCapped() ? "" : olaKeyStored(); }

    /** The saved key even when this month's cap is reached (for Settings). */
    public static String olaKeyStored() {
        return app == null ? "" : app.getSharedPreferences("p", android.content.Context.MODE_PRIVATE).getString("ola_key", "").trim();
    }

    /** Ola Maps search: Indian shops and buildings that OpenStreetMap lacks. Empty list without a key. */
    static List<Place> olaSearch(String q, int limit) {
        List<Place> out = new ArrayList<>();
        String key = olaKey();
        if (key.isEmpty() || q == null || q.trim().isEmpty()) return out;
        try {
            double[] me = here();
            StringBuilder u = new StringBuilder("https://api.olamaps.io/places/v1/autocomplete?input=").append(URLEncoder.encode(q.trim(), "UTF-8"));
            if (me != null) u.append(String.format(Locale.US, "&location=%.5f,%.5f", me[0], me[1]));
            u.append("&api_key=").append(URLEncoder.encode(key, "UTF-8"));
            if (!olaCount()) return out;
            JSONObject r = new JSONObject(get(u.toString(), null));
            JSONArray p = r.optJSONArray("predictions");
            for (int i = 0; p != null && i < p.length() && out.size() < limit; i++) {
                JSONObject o = p.getJSONObject(i);
                JSONObject sf = o.optJSONObject("structured_formatting");
                String nm = sf != null ? sf.optString("main_text", "") : "";
                String ar = sf != null ? sf.optString("secondary_text", "") : "";
                String desc = o.optString("description", nm);
                if (nm.isEmpty()) nm = desc.split(",")[0].trim();
                if (ar.isEmpty() && desc.contains(",")) ar = desc.substring(desc.indexOf(',') + 1).trim();
                JSONObject loc = o.optJSONObject("geometry") != null ? o.getJSONObject("geometry").optJSONObject("location") : null;
                if (loc == null && !o.optString("place_id").isEmpty() && olaCount()) {
                    try {
                        JSONObject d = new JSONObject(get("https://api.olamaps.io/places/v1/details?place_id=" + URLEncoder.encode(o.getString("place_id"), "UTF-8")
                                + "&api_key=" + URLEncoder.encode(key, "UTF-8"), null));
                        JSONObject res = d.optJSONObject("result");
                        if (res != null && res.optJSONObject("geometry") != null) loc = res.getJSONObject("geometry").optJSONObject("location");
                    } catch (Exception ignored) {}
                }
                if (loc == null) continue;
                Place pl = new Place(nm, loc.getDouble("lat"), loc.getDouble("lng"), ar + (ar.isEmpty() ? "" : "\n") + "From Ola Maps");
                if (me != null) pl.distM = dist(me[0], me[1], pl.lat, pl.lon);
                out.add(pl);
            }
            L.i("Nav: Ola Maps found " + out.size() + " places");
        } catch (Exception e) {
            String m = String.valueOf(e.getMessage());
            L.i("Nav: Ola Maps search failed (" + (m.contains("api_key") ? "error" : m) + "), using the free search");
        }
        return out;
    }

    public static List<Place> search(String q, int limit) throws Exception {
        List<Place> ola = olaSearch(q, limit);
        List<Place> free = new ArrayList<>();
        try { free = photon(q, limit); } catch (Exception e) { if (ola.isEmpty()) throw e; }
        for (Place f : free) {
            boolean dup = false;
            for (Place o : ola) if (dist(o.lat, o.lon, f.lat, f.lon) < 60) { dup = true; break; }
            if (!dup) ola.add(f);
        }
        return ola;
    }

    private static List<Place> photon(String q, int limit) throws Exception {
        StringBuilder u = new StringBuilder("https://photon.komoot.io/api/?limit=" + limit + "&q=").append(URLEncoder.encode(q, "UTF-8"));
        double[] me = here();
        if (me != null) u.append(String.format(Locale.US, "&lat=%.4f&lon=%.4f", me[0], me[1]));
        JSONArray f = new JSONObject(get(u.toString(), null)).getJSONArray("features");
        List<Place> out = new ArrayList<>();
        for (int i = 0; i < f.length(); i++) {
            JSONObject o = f.getJSONObject(i);
            JSONArray c = o.getJSONObject("geometry").getJSONArray("coordinates");
            JSONObject p = o.getJSONObject("properties");
            String nm = p.optString("name", p.optString("street", "Place"));
            StringBuilder ar = new StringBuilder();
            for (String k : new String[]{"street", "locality", "district", "city"}) {
                String v = p.optString(k, "");
                if (!v.isEmpty() && !nm.contains(v) && ar.indexOf(v) < 0) ar.append(ar.length() > 0 ? ", " : "").append(v);
            }
            Place pl = new Place(nm, c.getDouble(1), c.getDouble(0), ar.toString());
            if (me != null) pl.distM = dist(me[0], me[1], pl.lat, pl.lon);
            out.add(pl);
        }
        return out;
    }

    private static volatile boolean netLogged = false;

    /** The network with working internet (mobile data or home WiFi), never the bike's hotspot. */
    private static android.net.Network internet() {
        if (app == null) return null;
        android.net.ConnectivityManager cm = app.getSystemService(android.net.ConnectivityManager.class);
        android.net.Network def = cm.getActiveNetwork();
        android.net.Network pick = null;
        StringBuilder sb = new StringBuilder("Nav: networks:");
        if (def == null) sb.append(" no default network;");
        for (android.net.Network n : cm.getAllNetworks()) {
            android.net.NetworkCapabilities c = cm.getNetworkCapabilities(n);
            if (c == null) continue;
            boolean inet = c.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET);
            boolean ok = c.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED);
            boolean cell = c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR);
            boolean wifi = c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI);
            boolean vpn = c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN);
            android.net.LinkProperties lp = cm.getLinkProperties(n);
            sb.append(' ').append(cell ? "mobile" : wifi ? "wifi" : vpn ? "vpn" : "other")
              .append(n.equals(def) ? "(default)" : "")
              .append(inet ? " internet" : " no-internet").append(ok ? " ok" : " unchecked");
            if (lp != null && lp.isPrivateDnsActive()) sb.append(" privateDNS=").append(lp.getPrivateDnsServerName() == null ? "auto" : lp.getPrivateDnsServerName());
            sb.append(';');
            if (inet && ok && (pick == null || n.equals(def))) pick = n;
        }
        if (cm.getRestrictBackgroundStatus() == android.net.ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED) sb.append(" Data Saver is blocking this app;");
        if (!netLogged || pick == null) { L.i(sb.toString()); netLogged = true; }
        return pick;
    }

    private static HttpURLConnection open(String u) throws Exception {
        android.net.Network n = internet();
        HttpURLConnection h = (HttpURLConnection) (n != null ? n.openConnection(new URL(u)) : new URL(u).openConnection());
        h.setConnectTimeout(6000); h.setReadTimeout(10000);
        h.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 16) RTXBuckBeak/0.19");
        h.setRequestProperty("Accept-Language", "en");
        return h;
    }

    private static String get(String u, String unused) throws Exception {
        HttpURLConnection h = open(u);
        try {
            int code = h.getResponseCode();
            if (code != 200) throw new Exception("HTTP " + code);
            return read(h.getInputStream(), 4_000_000);
        } finally { h.disconnect(); }
    }

    private static String post(String u) throws Exception {
        HttpURLConnection h = open(u);
        try {
            h.setRequestMethod("POST");
            h.setRequestProperty("X-Request-Id", java.util.UUID.randomUUID().toString());
            h.setDoOutput(true);
            h.setFixedLengthStreamingMode(0);
            h.getOutputStream().close();
            int code = h.getResponseCode();
            if (code != 200) throw new Exception("HTTP " + code);
            return read(h.getInputStream(), 4_000_000);
        } finally { h.disconnect(); }
    }

    private static String read(InputStream in, int max) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[16384]; int n;
        while ((n = in.read(buf)) > 0 && b.size() < max) b.write(buf, 0, n);
        in.close();
        return b.toString("UTF-8");
    }

    // ---- geometry ----

    static double dist(double la1, double lo1, double la2, double lo2) {
        double R = 6371000, dLa = Math.toRadians(la2 - la1), dLo = Math.toRadians(lo2 - lo1);
        double a = Math.sin(dLa / 2) * Math.sin(dLa / 2) + Math.cos(Math.toRadians(la1)) * Math.cos(Math.toRadians(la2)) * Math.sin(dLo / 2) * Math.sin(dLo / 2);
        return 2 * R * Math.asin(Math.sqrt(Math.min(1, a)));
    }

    /** Distance from a point to a short segment and the fraction along it (flat earth is fine at this scale). */
    private static double[] project(double la, double lo, double la1, double lo1, double la2, double lo2) {
        double k = Math.cos(Math.toRadians(la)) * 111320, m = 110540;
        double px = (lo - lo1) * k, py = (la - la1) * m, sx = (lo2 - lo1) * k, sy = (la2 - la1) * m;
        double l2 = sx * sx + sy * sy;
        double t = l2 == 0 ? 0 : Math.max(0, Math.min(1, (px * sx + py * sy) / l2));
        double dx = px - t * sx, dy = py - t * sy;
        return new double[]{Math.sqrt(dx * dx + dy * dy), t};
    }

    public static String fmtDist(int m) {
        if (m >= 1000) return String.format(Locale.US, "%.1f km", m / 1000f);
        return ((m + 5) / 10 * 10) + " m";
    }
}
