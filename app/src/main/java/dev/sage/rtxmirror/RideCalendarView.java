package dev.sage.rtxmirror;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.location.Address;
import android.location.Geocoder;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.maplibre.android.MapLibre;
import org.maplibre.android.camera.CameraUpdateFactory;
import org.maplibre.android.geometry.LatLng;
import org.maplibre.android.maps.MapView;
import org.maplibre.android.maps.Style;
import org.maplibre.android.style.layers.CircleLayer;
import org.maplibre.android.style.layers.PropertyFactory;
import org.maplibre.android.style.sources.GeoJsonSource;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Interactive month calendar for the Rides tab:
 * - Blue ring = ride day, Yellow ring = refuel day, Dual concentric ring = both
 * - Tapping a date opens a dedicated full-screen Day Page with:
 *     - Multi-ride fast speed-synced DayMapView (minimal Google-dark style) + yellow fuel pins
 *     - Refuel cards (swipe left = Delete, swipe right = Rename, tap = full Refuel Details page)
 *     - Ride cards (swipe left = Delete with Undo, swipe right = Rename, tap = full Ride Report)
 */
final class RideCalendarView {
    interface OnRideClick { void open(DataLog.Ride r); }

    private static final int BG = Color.rgb(8, 10, 14);
    private static final int BLUE = Color.rgb(59, 130, 246);
    private static final int YELLOW = Color.rgb(250, 204, 21);
    private static final int CARD_BG = Color.rgb(16, 19, 25);
    private static final int CARD_STROKE = Color.rgb(42, 48, 60);
    private static final int TXT = Color.rgb(242, 244, 247);
    private static final int DIM = Color.rgb(142, 150, 164);

    private final Activity activity;
    private final DataLog dl;
    private final OnRideClick onRide;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final float dp;

    private final LinearLayout root;
    private final TextView monthTitle;
    private final TextView monthStats;
    private final GridLayout grid;
    private final TextView hintLine;

    private final Calendar viewing = Calendar.getInstance();
    private final Map<Integer, List<DataLog.Ride>> ridesByDay = new HashMap<>();
    private final Map<Integer, List<DataLog.Refuel>> refuelsByDay = new HashMap<>();

    RideCalendarView(Activity a, DataLog dl, OnRideClick onRide) {
        this.activity = a;
        this.dl = dl;
        this.onRide = onRide;
        this.dp = a.getResources().getDisplayMetrics().density;
        viewing.set(Calendar.DAY_OF_MONTH, 1);

        root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);

        LinearLayout calCard = styledCard(a, dp);
        LinearLayout nav = new LinearLayout(a);
        nav.setGravity(Gravity.CENTER_VERTICAL);
        nav.addView(navBtn(a, "\u2039", v -> { viewing.add(Calendar.MONTH, -1); renderCalendar(); }));
        monthTitle = txt(a, "", 18, true, TXT);
        monthTitle.setGravity(Gravity.CENTER);
        nav.addView(monthTitle, new LinearLayout.LayoutParams(0, -2, 1f));
        nav.addView(navBtn(a, "\u203A", v -> { viewing.add(Calendar.MONTH, 1); renderCalendar(); }));
        calCard.addView(nav);

        monthStats = txt(a, "", 12, false, Color.rgb(176, 186, 202));
        monthStats.setGravity(Gravity.CENTER);
        monthStats.setPadding(0, d(4), 0, d(8));
        calCard.addView(monthStats);

        LinearLayout leg = new LinearLayout(a);
        leg.setGravity(Gravity.CENTER);
        leg.setPadding(0, 0, 0, d(8));
        leg.addView(ringLegend(a, BLUE, "Ride"));
        leg.addView(ringLegend(a, YELLOW, "Refuel"));
        calCard.addView(leg);

        GridLayout wk = new GridLayout(a);
        wk.setColumnCount(7);
        for (String wd : new String[]{"M", "T", "W", "T", "F", "S", "S"}) {
            TextView tv = txt(a, wd, 11, true, DIM);
            tv.setGravity(Gravity.CENTER);
            GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
            lp.width = 0; lp.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f);
            lp.bottomMargin = d(4);
            wk.addView(tv, lp);
        }
        calCard.addView(wk, new LinearLayout.LayoutParams(-1, -2));

        grid = new GridLayout(a);
        grid.setColumnCount(7);
        calCard.addView(grid, new LinearLayout.LayoutParams(-1, -2));
        root.addView(calCard);

        hintLine = txt(a, "Tap a highlighted date to open that day's rides & refuels.", 12, false, DIM);
        hintLine.setGravity(Gravity.CENTER);
        hintLine.setPadding(0, d(10), 0, d(4));
        root.addView(hintLine);
    }

    View view() { return root; }

    void reload() {
        ridesByDay.clear();
        refuelsByDay.clear();
        List<DataLog.Ride> allRides = dl.rides(500);
        for (DataLog.Ride r : allRides) {
            int k = dayKey(r.t);
            ridesByDay.computeIfAbsent(k, x -> new ArrayList<>()).add(r);
        }
        for (List<DataLog.Ride> ls : ridesByDay.values()) {
            Collections.sort(ls, (a, b) -> Long.compare(a.t, b.t));
        }
        List<DataLog.Refuel> allRefs = dl.refuels(200);
        for (DataLog.Refuel f : allRefs) {
            int k = dayKey(f.t);
            refuelsByDay.computeIfAbsent(k, x -> new ArrayList<>()).add(f);
        }
        renderCalendar();
    }

    void destroy() {}

    private void renderCalendar() {
        SimpleDateFormat mf = new SimpleDateFormat("MMMM yyyy", Locale.ENGLISH);
        monthTitle.setText(mf.format(viewing.getTime()));

        int yr = viewing.get(Calendar.YEAR);
        int mo = viewing.get(Calendar.MONTH);
        int moPrefix = yr * 100 + (mo + 1);

        double mKm = 0, mLitres = 0, mCost = 0;
        int mRides = 0, mRefuels = 0;
        for (Map.Entry<Integer, List<DataLog.Ride>> e : ridesByDay.entrySet()) {
            if (e.getKey() / 100 != moPrefix) continue;
            mRides += e.getValue().size();
            for (DataLog.Ride r : e.getValue()) mKm += r.km;
        }
        double defPrice = dl.defaultFuelPrice();
        for (Map.Entry<Integer, List<DataLog.Refuel>> e : refuelsByDay.entrySet()) {
            if (e.getKey() / 100 != moPrefix) continue;
            mRefuels += e.getValue().size();
            for (DataLog.Refuel f : e.getValue()) {
                if (f.litres > 0) {
                    mLitres += f.litres;
                    mCost += f.litres * (f.pricePerL > 0 ? f.pricePerL : defPrice);
                }
            }
        }
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(Locale.US, "%.1f km · %d ride%s", mKm, mRides, mRides == 1 ? "" : "s"));
        if (mRefuels > 0) {
            sb.append(String.format(Locale.US, " · %d refuel%s", mRefuels, mRefuels == 1 ? "" : "s"));
            if (mLitres > 0) sb.append(String.format(Locale.US, " (%.1f L · \u20b9%.0f)", mLitres, mCost));
        }
        monthStats.setText(sb.toString());

        grid.removeAllViews();
        Calendar c = (Calendar) viewing.clone();
        c.set(Calendar.DAY_OF_MONTH, 1);
        int dow = c.get(Calendar.DAY_OF_WEEK);
        int offset = (dow == Calendar.SUNDAY) ? 6 : (dow - Calendar.MONDAY);
        int daysInMonth = c.getActualMaximum(Calendar.DAY_OF_MONTH);
        int todayKey = dayKey(System.currentTimeMillis());

        for (int i = 0; i < offset; i++) {
            View sp = new View(activity);
            GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
            lp.width = 0; lp.height = d(46); lp.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f);
            grid.addView(sp, lp);
        }

        for (int day = 1; day <= daysInMonth; day++) {
            final int key = moPrefix * 100 + day;
            boolean hasRide = ridesByDay.containsKey(key);
            boolean hasFuel = refuelsByDay.containsKey(key);
            boolean isToday = (key == todayKey);
            DayCell cell = new DayCell(activity, day, hasRide, hasFuel, isToday);
            cell.setOnClickListener(v -> {
                if (!hasRide && !hasFuel) {
                    Toast.makeText(activity, "No rides or refuels on " + formatKey(key), Toast.LENGTH_SHORT).show();
                    return;
                }
                openDayPage(key);
            });
            GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
            lp.width = 0; lp.height = d(46); lp.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f);
            grid.addView(cell, lp);
        }
    }

    // ---------------- Full-screen Day Page ----------------
    private void openDayPage(int key) {
        Dialog dlg = new Dialog(activity, android.R.style.Theme_DeviceDefault_NoActionBar);
        ScrollView sv = new ScrollView(activity);
        sv.setBackgroundColor(BG);
        LinearLayout outer = new LinearLayout(activity);
        outer.setOrientation(LinearLayout.VERTICAL);
        sv.addView(outer);

        FrameLayout mapSlot = new FrameLayout(activity);
        mapSlot.setVisibility(View.GONE);
        outer.addView(mapSlot, new LinearLayout.LayoutParams(-1, d(250)));

        LinearLayout col = new LinearLayout(activity);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(d(16), d(12), d(16), d(32));
        outer.addView(col);

        final DayMapView[] dmvRef = {null};
        LinearLayout hdr = new LinearLayout(activity);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        hdr.addView(txt(activity, formatKey(key), 22, true, TXT), new LinearLayout.LayoutParams(0, -2, 1f));
        hdr.addView(pillBtn(activity, "Close", Color.rgb(36, 42, 54), v -> dlg.dismiss()));
        col.addView(hdr);

        final TextView subV = txt(activity, "", 13, false, DIM);
        col.addView(subV);
        final LinearLayout listBox = new LinearLayout(activity);
        listBox.setOrientation(LinearLayout.VERTICAL);
        col.addView(listBox);

        final java.util.Map<Long, TextView> rideSubMap = new java.util.HashMap<>();
        final Runnable[] rebuild = new Runnable[1];
        rebuild[0] = () -> {
            reload();
            listBox.removeAllViews();
            rideSubMap.clear();
            List<DataLog.Ride> rs = ridesByDay.get(key);
            List<DataLog.Refuel> fs = refuelsByDay.get(key);
            double dKm = 0;
            if (rs != null) for (DataLog.Ride r : rs) dKm += r.km;
            int rn = rs == null ? 0 : rs.size();
            int fn = fs == null ? 0 : fs.size();
            subV.setText(String.format(Locale.US, "%.1f km · %d ride%s · %d refuel%s",
                    dKm, rn, rn == 1 ? "" : "s", fn, fn == 1 ? "" : "s"));

            if (rn == 0 && fn == 0) {
                dlg.dismiss();
                return;
            }

            SimpleDateFormat tf = new SimpleDateFormat("hh:mm a", Locale.ENGLISH);

            // Refuel cards (compact summary matching ride cards; swipe left=delete, right=rename, tap=full details)
            if (fs != null) for (DataLog.Refuel f : fs) {
                listBox.addView(buildSwipeRefuelCard(f, tf, rs, () -> openRefuelDetails(f, rs, rebuild[0]), rebuild[0]));
            }

            // Ride cards (swipe left=delete w/ undo, right=rename, tap=full Ride Report)
            if (rs != null) for (int i = 0; i < rs.size(); i++) {
                DataLog.Ride r = rs.get(i);
                int colInt = DayMapView.PALETTE_INT[i % DayMapView.PALETTE_INT.length];
                listBox.addView(buildSwipeRideCard(r, colInt, tf, rideSubMap, rebuild[0]));
            }
        };

        rebuild[0].run();

        // Populate DayMapView asynchronously
        List<DataLog.Ride> rsInit = ridesByDay.get(key);
        List<DataLog.Refuel> fsInit = refuelsByDay.get(key);
        final List<DataLog.Ride> rsCopy = rsInit == null ? new ArrayList<>() : new ArrayList<>(rsInit);
        final List<double[]> fuelCoords = new ArrayList<>();
        if (fsInit != null) for (DataLog.Refuel f : fsInit) {
            if (!Double.isNaN(f.lat)) fuelCoords.add(new double[]{f.lat, f.lon});
        }
        if (!rsCopy.isEmpty() || !fuelCoords.isEmpty()) {
            final SimpleDateFormat tfAsync = new SimpleDateFormat("hh:mm a", Locale.ENGLISH);
            final android.content.SharedPreferences prefs = activity.getSharedPreferences("p", Context.MODE_PRIVATE);
            new Thread(() -> {
                double k = prefs.getFloat("fuel_k", -1);
                if (k <= 0) {
                    Analysis.Cal cal = Analysis.calibrate(dl);
                    Analysis.saveCal(prefs, cal);
                    k = cal.k;
                }
                List<List<double[]>> routes = new ArrayList<>();
                final java.util.Map<Long, String> rideKmpl = new java.util.HashMap<>();
                double dayScanKm = 0, dayScanLoad = 0, totalDayKm = 0;
                for (DataLog.Ride r : rsCopy) {
                    totalDayKm += r.km;
                    Analysis.Stats s = Analysis.scan(dl.getReadableDatabase(), r.t, r.endT, true);
                    if (s.route.size() >= 2) routes.add(s.route);
                    dayScanKm += s.km;
                    dayScanLoad += s.load;
                    double ek = Analysis.kmpl(s.km, s.load, k);
                    if (ek <= 0 && s.avgKmpl > 0) ek = s.avgKmpl;
                    if (ek > 0) rideKmpl.put(r.t, String.format(Locale.US, "%.1f km/L", ek));
                }
                final double dayEco = Analysis.kmpl(dayScanKm, dayScanLoad, k);
                final double fTotalDayKm = totalDayKm;
                final int rn = rsCopy.size(), fn = fsInit == null ? 0 : fsInit.size();
                h.post(() -> {
                    if (!dlg.isShowing()) return;
                    if (dayEco > 0) {
                        subV.setText(String.format(Locale.US, "%.1f km · %.1f km/L avg · %d ride%s · %d refuel%s",
                                fTotalDayKm, dayEco, rn, rn == 1 ? "" : "s", fn, fn == 1 ? "" : "s"));
                    }
                    for (DataLog.Ride r : rsCopy) {
                        TextView tv = rideSubMap.get(r.t);
                        String ekTxt = rideKmpl.get(r.t);
                        if (tv != null && ekTxt != null) {
                            long mins = Math.max(1, (r.endT - r.t) / 60000);
                            double avg = r.movingS > 0 ? r.km / (r.movingS / 3600.0) : 0;
                            tv.setText(tfAsync.format(new Date(r.t)) + " · " + mins + " min · Avg " + Math.round(avg) + " km/h · " + ekTxt);
                        }
                    }
                    if (routes.isEmpty() && fuelCoords.isEmpty()) return;
                    DayMapView dmv = new DayMapView(activity, routes, fuelCoords);
                    dmvRef[0] = dmv;
                    mapSlot.removeAllViews();
                    mapSlot.addView(dmv.view(), new FrameLayout.LayoutParams(-1, -1));
                    mapSlot.setVisibility(View.VISIBLE);
                });
            }).start();
        }

        sv.setOnApplyWindowInsetsListener((v, ins) -> {
            android.graphics.Insets sb = ins.getInsets(WindowInsets.Type.systemBars());
            v.setPadding(0, sb.top, 0, sb.bottom);
            return WindowInsets.CONSUMED;
        });
        dlg.setOnDismissListener(d -> { if (dmvRef[0] != null) dmvRef[0].destroy(); });
        dlg.setContentView(sv, new ViewGroup.LayoutParams(-1, -1));
        dlg.show();
    }

    private View buildSwipeRideCard(DataLog.Ride r, int color, SimpleDateFormat tf, java.util.Map<Long, TextView> subMap, Runnable onChanged) {
        FrameLayout wrap = new FrameLayout(activity);
        LinearLayout.LayoutParams wl = new LinearLayout.LayoutParams(-1, -2);
        wl.topMargin = d(12);
        wrap.setLayoutParams(wl);
        Fx.SwipeUnder under = new Fx.SwipeUnder(activity, "Delete", "Rename");
        wrap.addView(under, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout holder = new LinearLayout(activity);
        holder.setOrientation(LinearLayout.VERTICAL);
        wrap.addView(holder, new FrameLayout.LayoutParams(-1, -2));

        LinearLayout c = styledCard(activity, dp);
        ((LinearLayout.LayoutParams) c.getLayoutParams()).topMargin = 0;
        LinearLayout top = new LinearLayout(activity);
        top.setGravity(Gravity.CENTER_VERTICAL);
        View dot = new View(activity);
        GradientDrawable dd = new GradientDrawable(); dd.setShape(GradientDrawable.OVAL); dd.setColor(color);
        dot.setBackground(dd);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(d(11), d(11)); dlp.rightMargin = d(10);
        top.addView(dot, dlp);

        LinearLayout left = new LinearLayout(activity); left.setOrientation(LinearLayout.VERTICAL);
        left.addView(txt(activity, r.title == null ? "Ride" : r.title, 17, true, TXT));
        long mins = Math.max(1, (r.endT - r.t) / 60000);
        double avg = r.movingS > 0 ? r.km / (r.movingS / 3600.0) : 0;
        TextView sub = txt(activity, tf.format(new Date(r.t)) + " · " + mins + " min · Top " + r.top + " · Avg " + Math.round(avg) + " km/h", 12, false, DIM);
        subMap.put(r.t, sub);
        left.addView(sub);
        top.addView(left, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView km = txt(activity, String.format(Locale.US, "%.1f km", r.km), 13, true, Color.WHITE);
        km.setPadding(d(10), d(5), d(10), d(5));
        GradientDrawable kb = new GradientDrawable(); kb.setColor(color); kb.setCornerRadius(d(14));
        km.setBackground(kb);
        top.addView(km);
        c.addView(top);
        holder.addView(c);

        Fx.swipe(c, under, () -> { if (onRide != null) onRide.open(r); }, toLeft -> {
            if (toLeft) {
                new AlertDialog.Builder(activity)
                        .setTitle("Delete ride?")
                        .setMessage("Hide \"" + (r.title == null ? "Ride" : r.title) + "\"? You can restore hidden rides in Settings.")
                        .setPositiveButton("Delete", (d, w) -> { dl.hideRide(r.t, true); onChanged.run(); })
                        .setNegativeButton("Cancel", null)
                        .show();
            } else {
                promptRename("Rename ride", r.title == null ? "" : r.title, name -> {
                    dl.renameRide(r.t, name);
                    onChanged.run();
                });
            }
        });
        return wrap;
    }

    private View buildSwipeRefuelCard(DataLog.Refuel f, SimpleDateFormat tf, List<DataLog.Ride> dayRides,
                                      Runnable onTap, Runnable onChanged) {
        FrameLayout wrap = new FrameLayout(activity);
        LinearLayout.LayoutParams wl = new LinearLayout.LayoutParams(-1, -2);
        wl.topMargin = d(12);
        wrap.setLayoutParams(wl);
        Fx.SwipeUnder under = new Fx.SwipeUnder(activity, "Delete", "Rename");
        wrap.addView(under, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout holder = new LinearLayout(activity);
        holder.setOrientation(LinearLayout.VERTICAL);
        wrap.addView(holder, new FrameLayout.LayoutParams(-1, -2));

        LinearLayout c = new LinearLayout(activity);
        c.setOrientation(LinearLayout.VERTICAL);
        int pad = d(14);
        c.setPadding(pad, pad, pad, pad);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.rgb(30, 26, 16));
        bg.setCornerRadius(d(18));
        bg.setStroke(d(1), Color.rgb(180, 140, 24));
        c.setBackground(bg);
        holder.addView(c, new LinearLayout.LayoutParams(-1, -2));

        double price = f.pricePerL > 0 ? f.pricePerL : dl.defaultFuelPrice();
        LinearLayout top = new LinearLayout(activity);
        top.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout left = new LinearLayout(activity); left.setOrientation(LinearLayout.VERTICAL);
        String name = (f.station != null && !f.station.isEmpty()) ? f.station : "Refuel";
        left.addView(txt(activity, "\u26FD " + name, 17, true, YELLOW));
        String sub = tf.format(new Date(f.t)) + (f.auto ? " · auto" : "")
                + String.format(Locale.US, " · %.1f km on tank", f.kmTank);
        left.addView(txt(activity, sub, 12, false, Color.rgb(218, 204, 155)));
        top.addView(left, new LinearLayout.LayoutParams(0, -2, 1f));

        String pill = f.litres > 0 ? String.format(Locale.US, "%.1f L · \u20b9%.0f", f.litres, f.litres * price) : "Add litres";
        TextView badge = txt(activity, pill, 12.5f, true, Color.BLACK);
        badge.setPadding(d(10), d(5), d(10), d(5));
        GradientDrawable kb = new GradientDrawable(); kb.setColor(YELLOW); kb.setCornerRadius(d(14));
        badge.setBackground(kb);
        top.addView(badge);
        c.addView(top);

        Fx.swipe(c, under, onTap, toLeft -> {
            if (toLeft) {
                new AlertDialog.Builder(activity)
                        .setTitle("Delete refuel?")
                        .setMessage("Remove this refuel entry permanently?")
                        .setPositiveButton("Delete", (d, w) -> { dl.deleteRefuel(f.t); onChanged.run(); })
                        .setNegativeButton("Cancel", null)
                        .show();
            } else {
                promptRename("Rename pump / station", f.station == null ? "" : f.station, nm -> {
                    dl.updateRefuel(f.t, f.litres, f.pricePerL > 0 ? f.pricePerL : price, nm, f.odoKm);
                    onChanged.run();
                });
            }
        });
        return wrap;
    }

    // ---------------- Full-screen Refuel Details Page ----------------
    private void openRefuelDetails(DataLog.Refuel f, List<DataLog.Ride> dayRides, Runnable onChanged) {
        Dialog dlg = new Dialog(activity, android.R.style.Theme_DeviceDefault_NoActionBar);
        ScrollView sv = new ScrollView(activity);
        sv.setBackgroundColor(BG);
        LinearLayout outer = new LinearLayout(activity);
        outer.setOrientation(LinearLayout.VERTICAL);
        sv.addView(outer);

        // Zoomed-in minimal Google-dark map pin if GPS coords exist
        final MapView[] mvRef = {null};
        if (!Double.isNaN(f.lat)) {
            MapLibre.getInstance(activity.getApplicationContext());
            MapView mv = new MapView(activity);
            mv.onCreate(null); mv.onStart(); mv.onResume();
            mvRef[0] = mv;
            outer.addView(mv, new LinearLayout.LayoutParams(-1, d(240)));
            mv.getMapAsync(m -> {
                m.getUiSettings().setLogoEnabled(false);
                m.getUiSettings().setCompassEnabled(false);
                m.setStyle(new Style.Builder().fromJson(ClusterStyle.minimalGoogleDark()), st -> {
                    try {
                        String ptJson = String.format(Locale.US,
                                "{\"type\":\"Feature\",\"properties\":{},\"geometry\":{\"type\":\"Point\",\"coordinates\":[%f,%f]}}",
                                f.lon, f.lat);
                        st.addSource(new GeoJsonSource("fuel-pt", ptJson));
                        st.addLayer(new CircleLayer("fuel-pt-layer", "fuel-pt").withProperties(
                                PropertyFactory.circleRadius(10f),
                                PropertyFactory.circleColor(YELLOW),
                                PropertyFactory.circleStrokeWidth(3f),
                                PropertyFactory.circleStrokeColor(Color.WHITE)
                        ));
                        m.moveCamera(CameraUpdateFactory.newLatLngZoom(new LatLng(f.lat, f.lon), 15.5));
                    } catch (Exception ignored) {}
                });
            });
        }

        LinearLayout col = new LinearLayout(activity);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(d(16), d(14), d(16), d(32));
        outer.addView(col);

        LinearLayout hdr = new LinearLayout(activity);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        String title = (f.station != null && !f.station.isEmpty()) ? f.station : "Refuel";
        hdr.addView(txt(activity, "\u26FD " + title, 22, true, YELLOW), new LinearLayout.LayoutParams(0, -2, 1f));
        hdr.addView(pillBtn(activity, "Close", Color.rgb(36, 42, 54), v -> dlg.dismiss()));
        col.addView(hdr);

        SimpleDateFormat df = new SimpleDateFormat("EEE d MMM yyyy · h:mm a", Locale.ENGLISH);
        col.addView(txt(activity, df.format(new Date(f.t)) + (f.auto ? "  ·  Auto-detected" : "  ·  Logged manually"), 13, false, DIM));

        // Summary grid card
        double price = f.pricePerL > 0 ? f.pricePerL : dl.defaultFuelPrice();
        boolean isEst = f.pricePerL <= 0;
        LinearLayout gridCard = styledCard(activity, dp);
        GridLayout g = new GridLayout(activity);
        g.setColumnCount(2);
        gridCard.addView(g);
        addStat(g, "Litres filled", f.litres > 0 ? String.format(Locale.US, "%.2f L", f.litres) : "Not entered");
        addStat(g, "Price / litre" + (isEst ? " (est)" : ""), String.format(Locale.US, "\u20b9%.2f", price));
        addStat(g, "Total cost", f.litres > 0 ? String.format(Locale.US, "\u20b9%.0f", f.litres * price) : "--");
        addStat(g, "Cost / km", (f.litres > 0 && f.kmTank > 1) ? String.format(Locale.US, "\u20b9%.2f /km", (f.litres * price) / f.kmTank) : "--");
        addStat(g, "Tank mileage", (f.litres > 0 && f.kmTank > 1) ? String.format(Locale.US, "%.1f km/L", f.kmTank / f.litres) : "--");
        addStat(g, "ODO reading", f.odoKm > 0 ? String.format(Locale.US, "%.1f km", f.odoKm) : "--");
        addStat(g, "Distance on tank", String.format(Locale.US, "%.1f km", f.kmTank));
        double beforeToday = 0;
        if (dayRides != null) for (DataLog.Ride r : dayRides) if (r.t < f.t) beforeToday += r.km;
        addStat(g, "Ridden today before", String.format(Locale.US, "%.1f km", beforeToday));
        if (f.fuelBefore >= 0 && f.fuelAfter >= 0) addStat(g, "Gauge jump", f.fuelBefore + "% \u2192 " + f.fuelAfter + "%");
        col.addView(gridCard);

        // Location line
        if (!Double.isNaN(f.lat)) {
            final TextView locV = txt(activity, "\uD83D\uDCCD Looking up address...", 13, false, Color.rgb(220, 200, 140));
            locV.setPadding(d(4), d(10), 0, d(6));
            col.addView(locV);
            new Thread(() -> {
                try {
                    @SuppressWarnings("deprecation")
                    List<Address> list = new Geocoder(activity, Locale.ENGLISH).getFromLocation(f.lat, f.lon, 1);
                    if (list != null && !list.isEmpty()) {
                        String addr = list.get(0).getAddressLine(0);
                        if (addr != null) h.post(() -> locV.setText("\uD83D\uDCCD " + addr));
                    }
                } catch (Exception ignored) {}
            }).start();
        }

        // Actions: Edit & Delete
        LinearLayout btns = new LinearLayout(activity);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, -2);
        blp.topMargin = d(14);
        Button editB = pillBtn(activity, "Edit details", YELLOW, v -> showEditRefuelDialog(f, () -> { dlg.dismiss(); onChanged.run(); }));
        editB.setTextColor(Color.BLACK);
        Button delB = pillBtn(activity, "Delete", Color.rgb(185, 42, 46), v -> {
            new AlertDialog.Builder(activity)
                    .setTitle("Delete refuel?")
                    .setMessage("Remove this refuel entry permanently?")
                    .setPositiveButton("Delete", (d, w) -> { dl.deleteRefuel(f.t); dlg.dismiss(); onChanged.run(); })
                    .setNegativeButton("Cancel", null)
                    .show();
        });
        btns.addView(editB, new LinearLayout.LayoutParams(0, -2, 1f));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(0, -2, 1f);
        dlp.leftMargin = d(10);
        btns.addView(delB, dlp);
        col.addView(btns, blp);

        sv.setOnApplyWindowInsetsListener((v, ins) -> {
            android.graphics.Insets sb = ins.getInsets(WindowInsets.Type.systemBars());
            v.setPadding(0, sb.top, 0, sb.bottom);
            return WindowInsets.CONSUMED;
        });
        dlg.setOnDismissListener(d -> {
            if (mvRef[0] != null) try { mvRef[0].onPause(); mvRef[0].onStop(); mvRef[0].onDestroy(); } catch (Exception ignored) {}
        });
        dlg.setContentView(sv, new ViewGroup.LayoutParams(-1, -1));
        dlg.show();
    }

    private void addStat(GridLayout g, String label, String val) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(d(6), d(8), d(6), d(8));
        box.addView(txt(activity, label, 11, false, DIM));
        box.addView(txt(activity, val, 17, true, TXT));
        GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
        lp.width = 0; lp.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f);
        g.addView(box, lp);
    }

    private void promptRename(String title, String current, java.util.function.Consumer<String> onSave) {
        EditText e = new EditText(activity);
        e.setText(current);
        e.setSingleLine(true);
        LinearLayout box = new LinearLayout(activity);
        box.setPadding(d(20), d(10), d(20), 0);
        box.addView(e, new LinearLayout.LayoutParams(-1, -2));
        new AlertDialog.Builder(activity)
                .setTitle(title)
                .setView(box)
                .setPositiveButton("Save", (d, w) -> {
                    String s = e.getText().toString().trim();
                    if (!s.isEmpty()) onSave.accept(s);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showEditRefuelDialog(DataLog.Refuel f, Runnable onSaved) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(d(20), d(10), d(20), d(4));

        EditText eLitres = field(box, "Litres filled", f.litres > 0 ? String.format(Locale.US, "%.2f", f.litres) : "", InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        double curPrice = f.pricePerL > 0 ? f.pricePerL : dl.defaultFuelPrice();
        EditText ePrice = field(box, "Price per litre (\u20b9/L)", String.format(Locale.US, "%.2f", curPrice), InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        EditText eOdo = field(box, "ODO reading (km)", f.odoKm > 0 ? String.format(Locale.US, "%.1f", f.odoKm) : "", InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        EditText eStation = field(box, "Pump / location name (optional)", f.station == null ? "" : f.station, InputType.TYPE_CLASS_TEXT);

        new AlertDialog.Builder(activity)
                .setTitle("Edit refuel details")
                .setView(box)
                .setPositiveButton("Save", (dlg, w) -> {
                    double lit = parseD(eLitres.getText().toString(), f.litres);
                    double pr = parseD(ePrice.getText().toString(), curPrice);
                    double odo = parseD(eOdo.getText().toString(), f.odoKm);
                    String st = eStation.getText().toString().trim();
                    dl.updateRefuel(f.t, lit, pr, st, odo);
                    onSaved.run();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private EditText field(LinearLayout parent, String hint, String val, int inputType) {
        parent.addView(txt(activity, hint, 12, false, DIM));
        EditText e = new EditText(activity);
        e.setInputType(inputType); e.setText(val); e.setSingleLine(true);
        parent.addView(e);
        return e;
    }

    private static double parseD(String s, double fallback) {
        try { double v = Double.parseDouble(s.trim()); return v > 0 ? v : fallback; }
        catch (Exception e) { return fallback; }
    }

    private final class DayCell extends View {
        final int day;
        final boolean hasRide, hasFuel, isToday;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint t = new Paint(Paint.ANTI_ALIAS_FLAG);

        DayCell(Context c, int day, boolean hasRide, boolean hasFuel, boolean isToday) {
            super(c);
            this.day = day; this.hasRide = hasRide; this.hasFuel = hasFuel; this.isToday = isToday;
            setClickable(true);
        }

        @Override protected void onDraw(Canvas cv) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            float rOuter = Math.min(cx, cy) - d(3);

            if (isToday) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(Color.argb(42, 255, 255, 255));
                cv.drawCircle(cx, cy, rOuter, p);
            }

            if (hasRide && hasFuel) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(d(2));
                p.setColor(BLUE);
                cv.drawCircle(cx, cy, rOuter - d(1), p);
                p.setColor(YELLOW);
                cv.drawCircle(cx, cy, rOuter - d(4), p);
            } else if (hasRide) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(d(2));
                p.setColor(BLUE);
                cv.drawCircle(cx, cy, rOuter - d(1), p);
            } else if (hasFuel) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(d(2));
                p.setColor(YELLOW);
                cv.drawCircle(cx, cy, rOuter - d(1), p);
            }

            t.setTextAlign(Paint.Align.CENTER);
            t.setTextSize(13 * getResources().getDisplayMetrics().scaledDensity);
            t.setTypeface((isToday || hasRide || hasFuel) ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            t.setColor((hasRide || hasFuel || isToday) ? TXT : DIM);
            cv.drawText(String.valueOf(day), cx, cy + 4.5f * dp, t);
        }
    }

    private View ringLegend(Context c, int color, String label) {
        LinearLayout ll = new LinearLayout(c);
        ll.setGravity(Gravity.CENTER_VERTICAL);
        ll.setPadding(d(8), 0, d(8), 0);
        View ring = new View(c);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(Color.TRANSPARENT);
        g.setStroke(d(2), color);
        ring.setBackground(g);
        ll.addView(ring, new LinearLayout.LayoutParams(d(10), d(10)));
        ll.addView(txt(c, "  " + label, 11, false, DIM));
        return ll;
    }

    private Button navBtn(Context c, String s, View.OnClickListener click) {
        Button b = new Button(c);
        b.setText(s); b.setTextSize(22); b.setTextColor(TXT);
        b.setBackgroundColor(Color.TRANSPARENT);
        b.setMinWidth(0); b.setMinimumWidth(0); b.setMinHeight(0); b.setMinimumHeight(0);
        b.setPadding(d(14), d(2), d(14), d(2));
        b.setOnClickListener(click);
        return b;
    }

    private Button pillBtn(Context c, String s, int bgCol, View.OnClickListener click) {
        Button b = new Button(c);
        b.setText(s); b.setAllCaps(false); b.setTextSize(13); b.setTextColor(Color.WHITE);
        b.setPadding(d(14), d(9), d(14), d(9)); b.setMinHeight(0); b.setMinimumHeight(0);
        GradientDrawable bg = new GradientDrawable(); bg.setColor(bgCol); bg.setCornerRadius(d(12));
        b.setBackground(bg);
        b.setOnClickListener(click);
        return b;
    }

    private static LinearLayout styledCard(Context c, float dp) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        int p = Math.round(14 * dp);
        l.setPadding(p, p, p, p);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CARD_BG);
        bg.setCornerRadius(18 * dp);
        bg.setStroke(Math.round(dp), CARD_STROKE);
        l.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = Math.round(10 * dp);
        l.setLayoutParams(lp);
        return l;
    }

    private static TextView txt(Context c, String s, float sp, boolean bold, int col) {
        TextView tv = new TextView(c);
        tv.setText(s); tv.setTextSize(sp); tv.setTextColor(col);
        if (bold) tv.setTypeface(Typeface.DEFAULT_BOLD);
        return tv;
    }

    private static int dayKey(long ms) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(ms);
        return c.get(Calendar.YEAR) * 10000 + (c.get(Calendar.MONTH) + 1) * 100 + c.get(Calendar.DAY_OF_MONTH);
    }

    private static String formatKey(int key) {
        Calendar c = Calendar.getInstance();
        c.set(key / 10000, ((key / 100) % 100) - 1, key % 100);
        return new SimpleDateFormat("EEE, d MMM yyyy", Locale.ENGLISH).format(c.getTime());
    }

    private int d(int v) { return Math.round(v * dp); }
}
