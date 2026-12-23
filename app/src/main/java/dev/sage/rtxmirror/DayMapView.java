package dev.sage.rtxmirror;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageButton;

import org.maplibre.android.MapLibre;
import org.maplibre.android.camera.CameraUpdateFactory;
import org.maplibre.android.geometry.LatLng;
import org.maplibre.android.geometry.LatLngBounds;
import org.maplibre.android.maps.MapLibreMap;
import org.maplibre.android.maps.MapView;
import org.maplibre.android.maps.Style;
import org.maplibre.android.style.expressions.Expression;
import org.maplibre.android.style.layers.CircleLayer;
import org.maplibre.android.style.layers.LineLayer;
import org.maplibre.android.style.layers.Property;
import org.maplibre.android.style.layers.PropertyFactory;
import org.maplibre.android.style.sources.GeoJsonSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Interactive dark multi-ride day map for the Rides Calendar:
 * - Shows every ride taken on that date in its own distinct color
 * - Fast continuous animation from Ride 1 straight through to the last ride
 * - Drops yellow pins at every refuel spot on that date
 */
final class DayMapView {
    static final String[] PALETTE_HEX = {
            "#3B82F6", // Blue
            "#22C55E", // Green
            "#F59E0B", // Amber
            "#A855F7", // Purple
            "#06B6D4", // Cyan
            "#F43F5E"  // Rose
    };

    static final int[] PALETTE_INT = {
            Color.rgb(59, 130, 246),
            Color.rgb(34, 197, 94),
            Color.rgb(245, 158, 11),
            Color.rgb(168, 85, 247),
            Color.rgb(6, 182, 212),
            Color.rgb(244, 63, 94)
    };

    private static final String EMPTY_FC = "{\"type\":\"FeatureCollection\",\"features\":[]}";

    private final List<List<double[]>> rides = new ArrayList<>();
    private final List<double[]> fuelPins;
    private final double[] rideWeights;
    private final double totalPts;
    private final LatLngBounds bounds;
    private final FrameLayout root;
    private final MapView mapView;
    private final ImageButton playBtn;
    private final float dp;

    private MapLibreMap map;
    private Style style;
    private ValueAnimator anim;
    private float progress = 0f;
    private boolean playing = false;
    private boolean destroyed = false;
    private boolean usedFallback = false;

    DayMapView(Activity a, List<List<double[]>> dayRoutes, List<double[]> refuelCoords) {
        this.dp = a.getResources().getDisplayMetrics().density;
        this.fuelPins = refuelCoords == null ? new ArrayList<>() : refuelCoords;

        LatLngBounds.Builder bb = new LatLngBounds.Builder();
        boolean anyPt = false;
        for (List<double[]> raw : dayRoutes) {
            if (raw == null || raw.size() < 2) continue;
            List<double[]> thin = thin(raw, 220);
            rides.add(thin);
            for (double[] p : thin) { bb.include(new LatLng(p[0], p[1])); anyPt = true; }
        }
        for (double[] fp : this.fuelPins) {
            if (fp != null && fp.length >= 2 && !Double.isNaN(fp[0])) {
                bb.include(new LatLng(fp[0], fp[1]));
                anyPt = true;
            }
        }
        rideWeights = new double[rides.size()];
        double totalWeight = 0;
        for (int i = 0; i < rides.size(); i++) {
            List<double[]> pts = rides.get(i);
            double w = 0;
            for (int j = 1; j < pts.size(); j++) {
                double[] p0 = pts.get(j - 1), p1 = pts.get(j);
                double segM = Nav.dist(p0[0], p0[1], p1[0], p1[1]);
                double spA = p0.length >= 3 ? p0[2] : 25.0;
                double spB = p1.length >= 3 ? p1[2] : 25.0;
                double avgSp = Math.max(12.0, (spA + spB) * 0.5);
                w += segM / avgSp;
            }
            rideWeights[i] = Math.max(1.0, w);
            totalWeight += rideWeights[i];
        }
        totalPts = Math.max(1.0, totalWeight);
        LatLngBounds b = null;
        if (anyPt) try { b = bb.build(); } catch (Exception ignored) {}
        bounds = b;

        MapLibre.getInstance(a.getApplicationContext());
        root = new FrameLayout(a) {
            @Override public boolean dispatchTouchEvent(MotionEvent ev) {
                if (getParent() != null) {
                    int act = ev.getActionMasked();
                    if (act == MotionEvent.ACTION_DOWN || act == MotionEvent.ACTION_MOVE)
                        getParent().requestDisallowInterceptTouchEvent(true);
                    else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL)
                        getParent().requestDisallowInterceptTouchEvent(false);
                }
                return super.dispatchTouchEvent(ev);
            }
        };
        root.setBackgroundColor(Color.rgb(16, 20, 28));

        mapView = new MapView(a);
        mapView.onCreate(null);
        mapView.onStart();
        mapView.onResume();
        root.addView(mapView, new FrameLayout.LayoutParams(-1, -1));

        playBtn = new ImageButton(a);
        playBtn.setColorFilter(Color.WHITE);
        playBtn.setScaleType(ImageButton.ScaleType.CENTER_INSIDE);
        playBtn.setImageResource(android.R.drawable.ic_media_play);
        playBtn.setPadding(d(8), d(8), d(8), d(8));
        GradientDrawable pb = new GradientDrawable();
        pb.setShape(GradientDrawable.OVAL);
        pb.setColor(Color.rgb(59, 130, 246));
        playBtn.setBackground(pb);
        playBtn.setElevation(4f * dp);
        playBtn.setOnClickListener(v -> {
            if (playing) pause();
            else { if (progress >= 0.995f) progress = 0f; play(); }
        });
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(d(38), d(38), Gravity.BOTTOM | Gravity.START);
        plp.setMargins(d(10), 0, 0, d(10));
        root.addView(playBtn, plp);
        if (rides.isEmpty()) playBtn.setVisibility(View.GONE);

        mapView.addOnDidFailLoadingMapListener(err -> {
            if (!destroyed && !usedFallback && map != null) {
                usedFallback = true;
                loadStyle(map, new Style.Builder().fromUri(ClusterStyle.FALLBACK_NIGHT));
            }
        });
        mapView.getMapAsync(m -> {
            if (destroyed) return;
            map = m;
            m.getUiSettings().setLogoEnabled(false);
            m.getUiSettings().setCompassEnabled(false);
            m.getUiSettings().setTiltGesturesEnabled(false);
            m.getUiSettings().setAttributionEnabled(true);
            loadStyle(m, new Style.Builder().fromJson(ClusterStyle.minimalGoogleDark()));
        });
    }

    View view() { return root; }

    private void loadStyle(MapLibreMap m, Style.Builder sb) {
        m.setStyle(sb, st -> {
            if (destroyed) return;
            style = st;
            try {
                st.addSource(new GeoJsonSource("day-bg", buildAllJson(1f)));
                st.addSource(new GeoJsonSource("day-active", buildAllJson(progress)));
                st.addSource(new GeoJsonSource("day-fuel", buildFuelPinsJson()));
                st.addSource(new GeoJsonSource("day-rider", EMPTY_FC));

                st.addLayer(new LineLayer("day-bg-layer", "day-bg").withProperties(
                        PropertyFactory.lineColor(Expression.get("c")),
                        PropertyFactory.lineOpacity(0.25f),
                        PropertyFactory.lineWidth(4.5f),
                        PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                        PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
                ));
                st.addLayer(new LineLayer("day-glow-layer", "day-active").withProperties(
                        PropertyFactory.lineColor(Expression.get("c")),
                        PropertyFactory.lineOpacity(0.35f),
                        PropertyFactory.lineWidth(11f),
                        PropertyFactory.lineBlur(5f),
                        PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                        PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
                ));
                st.addLayer(new LineLayer("day-core-layer", "day-active").withProperties(
                        PropertyFactory.lineColor(Expression.get("c")),
                        PropertyFactory.lineWidth(4.5f),
                        PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                        PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
                ));
                st.addLayer(new CircleLayer("day-fuel-layer", "day-fuel").withProperties(
                        PropertyFactory.circleRadius(8f),
                        PropertyFactory.circleColor(Color.rgb(250, 204, 21)),
                        PropertyFactory.circleStrokeWidth(2.5f),
                        PropertyFactory.circleStrokeColor(Color.WHITE)
                ));
                st.addLayer(new CircleLayer("day-rider-dot", "day-rider").withProperties(
                        PropertyFactory.circleRadius(6.5f),
                        PropertyFactory.circleColor(Color.WHITE),
                        PropertyFactory.circleStrokeWidth(3f),
                        PropertyFactory.circleStrokeColor(Expression.get("c"))
                ));
                fitCamera();
                if (!rides.isEmpty()) {
                    mapView.postDelayed(() -> { if (!destroyed && !playing) play(); }, 250);
                }
            } catch (Exception e) { L.i("DayMap error: " + e.getMessage()); }
        });
    }

    private void fitCamera() {
        if (map == null || bounds == null || destroyed) return;
        mapView.post(() -> {
            if (destroyed || map == null) return;
            try { map.moveCamera(CameraUpdateFactory.newLatLngBounds(bounds, d(32))); } catch (Exception ignored) {}
        });
    }

    private void play() {
        if (rides.isEmpty() || destroyed) return;
        playing = true;
        playBtn.setImageResource(android.R.drawable.ic_media_pause);
        long dur = Math.max(2800L, Math.min(6000L, Math.round(totalPts * 28L))); // speed-synced, brisk day replay!
        long rem = Math.max(250L, Math.round(dur * (1f - progress)));
        cancelAnim();
        anim = ValueAnimator.ofFloat(progress, 1f);
        anim.setDuration(rem);
        anim.setInterpolator(new LinearInterpolator());
        anim.addUpdateListener(va -> {
            progress = (float) va.getAnimatedValue();
            updateDynamic(true);
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                if (playing && progress >= 0.999f) {
                    playing = false;
                    playBtn.setImageResource(android.R.drawable.ic_media_play);
                    updateDynamic(false);
                }
            }
        });
        anim.start();
    }

    private void pause() {
        playing = false;
        playBtn.setImageResource(android.R.drawable.ic_media_play);
        cancelAnim();
        updateDynamic(progress < 0.995f);
    }

    private void updateDynamic(boolean showRider) {
        if (destroyed || style == null || !style.isFullyLoaded()) return;
        try {
            GeoJsonSource act = style.getSourceAs("day-active");
            if (act != null) act.setGeoJson(buildAllJson(progress));
            GeoJsonSource rdr = style.getSourceAs("day-rider");
            if (rdr != null) rdr.setGeoJson(showRider ? buildRiderJson(progress) : EMPTY_FC);
        } catch (Exception ignored) {}
    }

    private String buildAllJson(float frac) {
        if (rides.isEmpty() || frac <= 0f) return EMPTY_FC;
        double budget = frac >= 0.999f ? totalPts : (totalPts * frac);
        StringBuilder sb = new StringBuilder("{\"type\":\"FeatureCollection\",\"features\":[");
        int emitted = 0;
        for (int ri = 0; ri < rides.size() && budget > 0; ri++) {
            List<double[]> pts = rides.get(ri);
            String hex = PALETTE_HEX[ri % PALETTE_HEX.length];
            double rf = Math.max(0.0, Math.min(1.0, budget / rideWeights[ri]));
            int take = Math.min(pts.size(), Math.max(0, (int) Math.ceil(rf * pts.size())));
            if (take >= 2) {
                if (emitted > 0) sb.append(',');
                sb.append("{\"type\":\"Feature\",\"properties\":{\"c\":\"").append(hex).append("\"},\"geometry\":{\"type\":\"LineString\",\"coordinates\":[");
                for (int i = 0; i < take; i++) {
                    if (i > 0) sb.append(',');
                    sb.append(String.format(Locale.US, "[%f,%f]", pts.get(i)[1], pts.get(i)[0]));
                }
                sb.append("]}}");
                emitted++;
            }
            budget -= rideWeights[ri];
        }
        return emitted == 0 ? EMPTY_FC : sb.append("]}").toString();
    }

    private String buildRiderJson(float frac) {
        if (rides.isEmpty()) return EMPTY_FC;
        double budget = Math.max(0, Math.min(totalPts - 0.001, totalPts * frac));
        for (int ri = 0; ri < rides.size(); ri++) {
            List<double[]> pts = rides.get(ri);
            if (budget < rideWeights[ri] || ri == rides.size() - 1) {
                double rf = Math.max(0.0, Math.min(1.0, budget / rideWeights[ri]));
                int idx = Math.max(0, Math.min(pts.size() - 1, (int) Math.round(rf * (pts.size() - 1))));
                double[] pt = pts.get(idx);
                String hex = PALETTE_HEX[ri % PALETTE_HEX.length];
                return String.format(Locale.US,
                        "{\"type\":\"Feature\",\"properties\":{\"c\":\"%s\"},\"geometry\":{\"type\":\"Point\",\"coordinates\":[%f,%f]}}",
                        hex, pt[1], pt[0]);
            }
            budget -= rideWeights[ri];
        }
        return EMPTY_FC;
    }

    private String buildFuelPinsJson() {
        if (fuelPins.isEmpty()) return EMPTY_FC;
        StringBuilder sb = new StringBuilder("{\"type\":\"FeatureCollection\",\"features\":[");
        int n = 0;
        for (double[] p : fuelPins) {
            if (p == null || p.length < 2 || Double.isNaN(p[0])) continue;
            if (n > 0) sb.append(',');
            sb.append(String.format(Locale.US,
                    "{\"type\":\"Feature\",\"properties\":{},\"geometry\":{\"type\":\"Point\",\"coordinates\":[%f,%f]}}",
                    p[1], p[0]));
            n++;
        }
        return n == 0 ? EMPTY_FC : sb.append("]}").toString();
    }

    private static List<double[]> thin(List<double[]> src, int max) {
        if (src.size() <= max) return src;
        List<double[]> out = new ArrayList<>(max);
        double step = (double) (src.size() - 1) / (max - 1);
        for (int i = 0; i < max; i++) out.add(src.get((int) Math.round(i * step)));
        return out;
    }

    private void cancelAnim() {
        if (anim != null) { anim.cancel(); anim = null; }
    }

    void destroy() {
        destroyed = true;
        cancelAnim();
        try { mapView.onPause(); mapView.onStop(); mapView.onDestroy(); } catch (Exception ignored) {}
    }

    private int d(int v) { return Math.round(v * dp); }
}
