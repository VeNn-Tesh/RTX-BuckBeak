package dev.sage.rtxmirror;

import android.app.Presentation;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.*;
import android.location.Location;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import org.maplibre.android.MapLibre;
import org.maplibre.android.camera.CameraPosition;
import org.maplibre.android.camera.CameraUpdateFactory;
import org.maplibre.android.geometry.LatLng;
import org.maplibre.android.maps.MapLibreMap;
import org.maplibre.android.maps.MapView;
import org.maplibre.android.maps.Style;
import org.maplibre.android.style.layers.LineLayer;
import org.maplibre.android.style.layers.Property;
import org.maplibre.android.style.layers.PropertyFactory;
import org.maplibre.android.style.sources.GeoJsonSource;
import org.maplibre.geojson.LineString;
import org.maplibre.geojson.Point;

/** The picture on the cluster: our map, the rider arrow and the HUD (RPM bar, gauges), on a private display. */
public final class MapPresentation extends Presentation {
    private MapView mapView;
    private MapLibreMap map;
    private Arrow arrow;
    private Hud hud;
    private TextView attr;
    public volatile long renders = 0;
    private Location last;
    private Boolean nightNow = null;
    private String lookNow = null;
    private boolean usingFallback = false;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final SharedPreferences prefs;

    public MapPresentation(Context outer, Display display) {
        super(outer, display);
        prefs = outer.getSharedPreferences("p", Context.MODE_PRIVATE);
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        MapLibre.getInstance(getContext().getApplicationContext());
        FrameLayout root = new FrameLayout(getContext());
        mapView = new MapView(getContext());
        mapView.onCreate(null);
        mapView.setMaximumFps(Streamer.chosenFps(getContext()));
        root.addView(mapView, new FrameLayout.LayoutParams(-1, -1));
        arrow = new Arrow(getContext());
        FrameLayout.LayoutParams ap = new FrameLayout.LayoutParams(36, 42, Gravity.CENTER_HORIZONTAL | Gravity.TOP);
        ap.topMargin = (int) (Streamer.H * 0.64f) - 21;
        root.addView(arrow, ap);
        hud = new Hud(getContext(), prefs);
        root.addView(hud, new FrameLayout.LayoutParams(-1, -1));
        wiper = new Wipe(getContext());
        root.addView(wiper, new FrameLayout.LayoutParams(-1, -1));
        attr = new TextView(getContext());
        attr.setText("© OpenStreetMap");
        attr.setTextSize(7); attr.setPadding(3, 0, 3, 1);
        root.addView(attr, new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END));
        setContentView(root);
        mapView.onStart();
        mapView.onResume();
        mapView.addOnDidFinishRenderingFrameListener((fully, a, c) -> renders++);
        mapView.addOnDidFailLoadingMapListener(err -> {
            L.i("Map: style failed to load (" + err + ")");
            if (!usingFallback && map != null) {
                usingFallback = true;
                L.i("Map: falling back to the standard OpenFreeMap style");
                map.setStyle(Boolean.TRUE.equals(nightNow) ? ClusterStyle.FALLBACK_NIGHT : ClusterStyle.FALLBACK_DAY);
            }
        });
        mapView.getMapAsync(m -> {
            map = m;
            m.getUiSettings().setAttributionEnabled(false);
            m.getUiSettings().setLogoEnabled(false);
            m.getUiSettings().setCompassEnabled(false);
            m.setPadding(0, (int) (Streamer.H * 0.28f), 0, 0); // rider sits low, more road ahead
            m.setCameraPosition(new CameraPosition.Builder().target(new LatLng(12.97, 77.59)).zoom(15.5).build());
            applyTheme(true);
            if (last != null) onLocation(last);
        });
        h.postDelayed(themeCheck, 5000);
    }

    private Wipe wiper;

    /**
     * Day/night change on the cluster: the new background colour sweeps across left to right (about 1 s),
     * the new map style loads underneath, then the cover slides off to the right. Slow on purpose: the cluster runs at 9 to 15 fps.
     */
    static final class Wipe extends View {
        private final Paint p = new Paint();
        private long t0 = 0; private boolean toNight; private Runnable mid; private boolean midDone;
        static final long IN = 1000, HOLD = 900, OUT = 1000;
        Wipe(Context c) { super(c); }
        void start(boolean night, Runnable atMiddle) { toNight = night; mid = atMiddle; midDone = false; t0 = android.os.SystemClock.uptimeMillis(); invalidate(); }
        @Override protected void onDraw(Canvas c) {
            if (t0 == 0) return;
            long e = android.os.SystemClock.uptimeMillis() - t0;
            int W = getWidth(), H = getHeight();
            p.setColor(toNight ? Color.rgb(14, 18, 26) : Color.rgb(236, 238, 242));
            float l = 0, r = W;
            if (e < IN) { float k = e / (float) IN; k = k * k * (3 - 2 * k); r = W * k; }
            else if (e < IN + HOLD) { if (!midDone) { midDone = true; if (mid != null) mid.run(); } }
            else if (e < IN + HOLD + OUT) { float k = (e - IN - HOLD) / (float) OUT; k = k * k * (3 - 2 * k); l = W * k; }
            else { t0 = 0; return; }
            c.drawRect(l, 0, r, H, p);
            // thin RTX red leading edge
            p.setColor(Color.rgb(228, 38, 43));
            if (e < IN) c.drawRect(Math.max(0, r - 4), 0, r, H, p);
            else if (e >= IN + HOLD) c.drawRect(l, 0, l + 4, H, p);
            postInvalidateDelayed(60);
        }
    }

    private int shownRoute = -1;

    /** The route as a thick line under the rider arrow. */
    private void addRouteLayer(Style s, boolean night) {
        try {
            ClusterStyle.RouteLook rl = ClusterStyle.route(ClusterStyle.look(getContext()), night);
            s.addSource(new GeoJsonSource("route"));
            if (rl.glow) s.addLayer(new LineLayer("route-glow", "route").withProperties(
                    PropertyFactory.lineColor(rl.line), PropertyFactory.lineOpacity(0.35f),
                    PropertyFactory.lineWidth(rl.casingWidth + 10f), PropertyFactory.lineBlur(6f),
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)));
            LineLayer casing = new LineLayer("route-casing", "route").withProperties(
                    PropertyFactory.lineColor(rl.casing),
                    PropertyFactory.lineWidth(rl.casingWidth),
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND));
            LineLayer line = new LineLayer("route-line", "route").withProperties(
                    PropertyFactory.lineColor(rl.line),
                    PropertyFactory.lineWidth(rl.width),
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND));
            s.addLayer(casing); s.addLayer(line);
            shownRoute = -1;
            routeCheck.run();
        } catch (Exception e) { L.i("Map: route layer failed (" + e.getMessage() + ")"); }
    }

    private final Runnable routeCheck = new Runnable() {
        @Override public void run() {
            h.removeCallbacks(this);
            h.postDelayed(this, 1000);
            if (map == null || map.getStyle() == null || shownRoute == Nav.routeVersion) return;
            GeoJsonSource src = map.getStyle().getSourceAs("route");
            if (src == null) return;
            shownRoute = Nav.routeVersion;
            Nav.Route r = Nav.route;
            java.util.List<Point> pts = new java.util.ArrayList<>();
            if (r != null) { double[] la = r.lats(), lo = r.lons(); for (int i = 0; i < la.length; i++) pts.add(Point.fromLngLat(lo[i], la[i])); }
            if (pts.size() < 2) src.setGeoJson("{\"type\":\"FeatureCollection\",\"features\":[]}");
            else src.setGeoJson(LineString.fromLngLats(pts));
        }
    };

    private final Runnable themeCheck = new Runnable() {
        @Override public void run() { applyTheme(false); h.postDelayed(this, 5000); }
    };

    /** Theme from the phone app: auto (by the sun at your location), day or night. */
    private void applyTheme(boolean force) {
        if (map == null) return;
        String mode = prefs.getString("theme", "bike");
        Boolean bd = Bike.bikeDark();
        boolean sun = ClusterStyle.isNight(Bike.lat, Bike.lon, System.currentTimeMillis());
        boolean night = mode.equals("night") || (mode.equals("auto") && sun) || (mode.equals("bike") && (bd != null ? bd : sun));
        String look = ClusterStyle.look(getContext());
        if (!force && nightNow != null && nightNow == night && look.equals(lookNow)) return;
        lookNow = look;
        boolean wipe = !force && nightNow != null && prefs.getBoolean("fx", true);
        nightNow = night;
        if (wipe) { wiper.start(night, () -> setTheme(night, mode)); return; }
        setTheme(night, mode);
    }

    private void setTheme(boolean night, String mode) {
        usingFallback = false;
        hud.night = night;
        attr.setTextColor(night ? Color.LTGRAY : Color.DKGRAY);
        attr.setBackgroundColor(night ? 0x99000000 : 0x99FFFFFF);
        String look = ClusterStyle.look(getContext());
        ClusterStyle.RouteLook rl = ClusterStyle.route(look, night);
        arrow.setColors(rl.arrow, rl.arrowEdge);
        map.setStyle(new Style.Builder().fromJson(ClusterStyle.json(night, look)), s -> {
            L.i("Map: " + (night ? "night" : "day") + " style loaded (look " + look + ", theme " + mode + ")");
            addRouteLayer(s, night);
        });
    }

    /** Called on the main thread with each GPS fix. */
    public void onLocation(Location loc) {
        last = loc;
        if (map == null) return;
        CameraPosition.Builder cb = new CameraPosition.Builder()
                .target(new LatLng(loc.getLatitude(), loc.getLongitude()))
                .zoom(zoomFor(loc.getSpeed()));
        if (loc.hasBearing() && loc.getSpeed() > 1.5f) cb.bearing(loc.getBearing());
        map.animateCamera(CameraUpdateFactory.newCameraPosition(cb.build()), 900);
    }

    private static double zoomFor(float mps) {
        float kmh = mps * 3.6f;
        if (kmh > 70) return 14.6;
        if (kmh > 40) return 15.3;
        return 16.0;
    }

    @Override protected void onStop() {
        h.removeCallbacks(themeCheck);
        h.removeCallbacks(routeCheck);
        try { mapView.onPause(); mapView.onStop(); mapView.onDestroy(); } catch (Exception ignored) {}
        super.onStop();
    }

    /** Rider arrow, always pointing up because the map turns under it. */
    static final class Arrow extends View {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), edge = new Paint(Paint.ANTI_ALIAS_FLAG);
        void setColors(int f, int e) { fill.setColor(f); edge.setColor(e); invalidate(); }
        Arrow(Context c) {
            super(c);
            fill.setColor(Color.rgb(255, 110, 0));
            edge.setColor(Color.WHITE); edge.setStyle(Paint.Style.STROKE); edge.setStrokeWidth(3);
        }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            Path p = new Path();
            p.moveTo(w / 2, 2); p.lineTo(w - 3, h - 3); p.lineTo(w / 2, h * 0.72f); p.lineTo(3, h - 3); p.close();
            c.drawPath(p, fill); c.drawPath(p, edge);
        }
    }

    /**
     * Heads up layer drawn over the map. The cluster covers our top left corner with its turn arrow
     * (about 90 x 90 px) and the left edge with its MENU tab, so nothing important goes there.
     */
    static final class Hud extends View {
        public static final int RPM_MAX = 10000;
        private final SharedPreferences prefs;
        volatile boolean night = false;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();

        Hud(Context c, SharedPreferences prefs) { super(c); this.prefs = prefs; p.setTypeface(Typeface.DEFAULT_BOLD); }

        @Override protected void onDraw(Canvas c) {
            int W = getWidth(), H = getHeight();
            if (prefs.getBoolean("hud_rpm", true)) drawRpm(c, W);
            if (prefs.getBoolean("hud_gauges", true)) {
                float y = H - 64;
                chip(c, W - 82, y, "FUEL", Bike.fuelPct < 0 ? "--" : Bike.fuelPct + "%");
                chip(c, W - 82, y - 34, "VOLT", Bike.volts < 0 ? "--" : String.format(java.util.Locale.US, "%.1f", Bike.volts));
            }
            if (Guide.active()) drawGuide(c, W);
            if (IndicatorWatch.banner) drawIndicator(c, W, H);
            if (Calls.uiVisible()) drawCalls(c, W, H);
            else if (ButtonTest.listShown) drawList(c, W, H);
            postInvalidateDelayed(110);
        }

        /** Google Maps guide banner: the next instruction, distance and ETA, below the RPM bar, clear of the cluster's turn arrow. */
        private void drawGuide(Canvas c, int W) {
            float top = prefs.getBoolean("hud_rpm", true) ? 30 : 6;
            r.set(96, top, W - 6, top + 44);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xE0101318);
            c.drawRoundRect(r, 8, 8, p);
            p.setTextAlign(Paint.Align.LEFT);
            String head = (Guide.arrived ? "Arriving" : (Guide.nextM > 0 ? Nav.fmtDist(Guide.nextM) + "  " : "")) + shortTurn(Guide.nextText);
            p.setColor(Color.WHITE); p.setTextSize(17); p.setFakeBoldText(true);
            c.drawText(ellip(head, p, W - 6 - 110), 106, top + 20, p);
            p.setFakeBoldText(false); p.setTextSize(13); p.setColor(Color.rgb(170, 220, 255));
            String foot = (Guide.remainM > 0 ? Nav.fmtDist(Guide.remainM) : "") + (Guide.etaMin > 0 ? "   " + Guide.etaMin + " min" : "") + "   via Google Maps";
            c.drawText(foot, 106, top + 38, p);
        }
        private static String shortTurn(String s) {
            if (s == null || s.isEmpty()) return "Follow Google Maps";
            return s.length() > 42 ? s.substring(0, 41) + "\u2026" : s;
        }
        private String ellip(String s, Paint pt, float max) {
            if (pt.measureText(s) <= max) return s;
            while (s.length() > 1 && pt.measureText(s + "\u2026") > max) s = s.substring(0, s.length() - 1);
            return s + "\u2026";
        }

        /** Flashing amber "INDICATOR ON" bar along the bottom (left of the fuel and volt chips). */
        private void drawIndicator(Canvas c, int W, int H) {
            boolean lit = (android.os.SystemClock.uptimeMillis() / 400) % 2 == 0;
            r.set(10, H - 58, W - 96, H - 14);
            p.setStyle(Paint.Style.FILL);
            p.setColor(lit ? Color.rgb(255, 170, 0) : 0xE0101318);
            c.drawRoundRect(r, 10, 10, p);
            p.setTextAlign(Paint.Align.CENTER);
            p.setTextSize(24); p.setFakeBoldText(true);
            p.setColor(lit ? Color.BLACK : Color.rgb(255, 170, 0));
            c.drawText("INDICATOR ON", (r.left + r.right) / 2, H - 27, p);
            p.setFakeBoldText(false);
            p.setTextAlign(Paint.Align.LEFT);
        }

        /** The call menu and recent calls list, drawn over the map while it is open. */
        private void drawCalls(Canvas c, int W, int H) {
            String[] items = Calls.uiRows();
            int sel = Calls.uiIdx();
            boolean confirm = Calls.uiConfirm();
            float row = 32, w = W - 80, x = 40;
            float hgt = 34 + row * items.length + 26;
            float y = Math.max(6, (H - hgt) / 2);
            r.set(x, y, x + w, y + hgt);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xF0101318);
            c.drawRoundRect(r, 12, 12, p);
            p.setTextAlign(Paint.Align.LEFT);
            p.setTextSize(16); p.setColor(Color.rgb(228, 38, 43));
            p.setFakeBoldText(true);
            c.drawText(Calls.uiTitle(), x + 14, y + 23, p);
            p.setFakeBoldText(false);
            for (int i = 0; i < items.length; i++) {
                float ry = y + 32 + row * i;
                boolean on = i == sel;
                if (on) {
                    r.set(x + 6, ry, x + w - 6, ry + row - 4);
                    p.setColor(confirm ? Color.rgb(30, 160, 70) : Color.rgb(24, 92, 214));
                    c.drawRoundRect(r, 8, 8, p);
                }
                p.setTextSize(19); p.setColor(Color.WHITE);
                p.setFakeBoldText(on);
                String t = items[i];
                if (t.length() > 24) t = t.substring(0, 23) + "\u2026";
                c.drawText(t, x + 18, ry + 21, p);
                p.setFakeBoldText(false);
            }
            p.setTextSize(13); p.setColor(confirm ? Color.rgb(120, 230, 140) : Color.rgb(170, 175, 185));
            c.drawText(Calls.uiHint(), x + 14, y + hgt - 9, p);
        }

        private void drawList(Canvas c, int W, int H) {
            float x = 70, y = 40, w = W - 140, row = 34;
            String[] items = ButtonTest.DUMMY;
            r.set(x, y, x + w, y + 30 + row * items.length + 26);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xE8101318);
            c.drawRoundRect(r, 12, 12, p);
            p.setTextAlign(Paint.Align.LEFT);
            p.setTextSize(15); p.setColor(Color.rgb(228, 38, 43));
            c.drawText("RECENT CALLS (TEST)", x + 12, y + 21, p);
            for (int i = 0; i < items.length; i++) {
                float ry = y + 30 + row * i;
                if (i == ButtonTest.sel) {
                    r.set(x + 6, ry, x + w - 6, ry + row - 4);
                    p.setColor(Color.rgb(24, 92, 214));
                    c.drawRoundRect(r, 8, 8, p);
                }
                p.setTextSize(17); p.setColor(Color.WHITE);
                c.drawText(items[i], x + 16, ry + 22, p);
            }
            p.setTextSize(12); p.setColor(Color.rgb(170, 175, 185));
            String lc = ButtonTest.lastCode;
            c.drawText(lc.isEmpty() ? "Press any handlebar button" : "Last: " + lc, x + 12, y + 30 + row * items.length + 18, p);
        }

        private void drawRpm(Canvas c, int W) {
            int yellow = prefs.getInt("rpm_yellow", 5000), red = prefs.getInt("rpm_red", 6000), blink = prefs.getInt("rpm_blink", 6500);
            int rpm = Bike.fresh() ? Bike.rpm : -1;
            float x0 = 96, x1 = W - 6, y0 = 5, y1 = 25;
            r.set(x0, y0, x1, y1);
            p.setStyle(Paint.Style.FILL);
            p.setColor(night ? 0xCC000000 : 0xCC1A1A1A);
            c.drawRoundRect(r, 6, 6, p);
            if (rpm > 0) {
                int col;
                boolean on = true;
                if (rpm >= blink) { col = Color.rgb(255, 30, 30); on = (SystemClock.uptimeMillis() / 160) % 2 == 0; }
                else if (rpm >= red) col = Color.rgb(255, 40, 40);
                else if (rpm >= yellow) col = Color.rgb(255, 210, 0);
                else col = Color.rgb(40, 210, 80);
                if (on) {
                    float fx = x0 + 3 + (x1 - x0 - 6) * Math.min(1f, rpm / (float) RPM_MAX);
                    r.set(x0 + 3, y0 + 3, fx, y1 - 3);
                    p.setColor(col);
                    c.drawRoundRect(r, 4, 4, p);
                }
            }
            // marks at the yellow and red points so the target band is visible
            p.setColor(Color.WHITE);
            for (int mark : new int[]{yellow, red}) {
                float mx = x0 + 3 + (x1 - x0 - 6) * Math.min(1f, mark / (float) RPM_MAX);
                c.drawRect(mx - 1, y0 + 1, mx + 1, y1 - 1, p);
            }
            String t = rpm < 0 ? "-- rpm" : String.format(java.util.Locale.US, "%.1fk", rpm / 1000f);
            p.setTextSize(15);
            p.setTextAlign(Paint.Align.RIGHT);
            p.setColor(Color.BLACK); c.drawText(t, x1 - 5, y1 - 5, p);
            p.setColor(Color.WHITE); c.drawText(t, x1 - 6, y1 - 6, p);
        }

        private void chip(Canvas c, float x, float y, String label, String value) {
            r.set(x, y, x + 76, y + 28);
            p.setStyle(Paint.Style.FILL);
            p.setColor(night ? 0xD0000000 : 0xD0202020);
            c.drawRoundRect(r, 8, 8, p);
            p.setTextAlign(Paint.Align.LEFT);
            p.setTextSize(10); p.setColor(Color.rgb(170, 175, 185));
            c.drawText(label, x + 6, y + 18, p);
            p.setTextSize(16); p.setColor(Color.WHITE);
            p.setTextAlign(Paint.Align.RIGHT);
            c.drawText(value, x + 71, y + 21, p);
        }
    }
}
