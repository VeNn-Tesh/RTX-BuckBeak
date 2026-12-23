package dev.sage.rtxmirror;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;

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
 * Interactive dark MapLibre ride route viewer with eco-speed colored segments
 * (Blue = below eco, Green = best km/L band, Amber = above eco, Red = 100+),
 * peak speed pin, smooth animated playback, live speed pill, and fullscreen expand.
 */
final class RideMapView {
    private static final int BLUE_CORE = Color.rgb(59, 130, 246);    // #3B82F6
    private static final int GREEN_ECO = Color.rgb(34, 197, 94);     // #22C55E
    private static final int AMBER_FAST = Color.rgb(245, 158, 11);   // #F59E0B
    private static final int RED_HIGH = Color.rgb(239, 68, 68);      // #EF4444
    private static final int GREEN_START = Color.rgb(34, 197, 94);   // #22C55E
    private static final int RED_END = Color.rgb(239, 68, 68);       // #EF4444

    private final Activity activity;
    private final List<double[]> route; // [lat, lon, speedKmh]
    private final int ecoLo, ecoHi;
    private final int peakIdx;
    private final int peakKmh;
    private final FrameLayout root;
    private final MapView mapView;
    private final ImageButton playBtn;
    private final TextView speedPill;
    private final float dp;

    private MapLibreMap map;
    private Style style;
    private ValueAnimator animator;
    private float progress = 1f; // 1 = full route shown initially
    private boolean playing = false;
    private boolean destroyed = false;
    private boolean usedFallbackStyle = false;
    private boolean autoPlayPending;
    private final double[] cumDist;
    private final double totalDist;
    private final LatLngBounds bounds;

    RideMapView(Activity a, List<double[]> routePoints, boolean fullscreen, Runnable onClose, Runnable onFullscreen) {
        this(a, routePoints, null, fullscreen, !fullscreen, onClose, onFullscreen);
    }

    RideMapView(Activity a, List<double[]> routePoints, int[] ecoBand, boolean fullscreen, Runnable onClose, Runnable onFullscreen) {
        this(a, routePoints, ecoBand, fullscreen, !fullscreen, onClose, onFullscreen);
    }

    RideMapView(Activity a, List<double[]> routePoints, int[] ecoBand, boolean fullscreen, boolean autoPlay, Runnable onClose, Runnable onFullscreen) {
        this.activity = a;
        this.route = downsample(routePoints, 600);
        this.ecoLo = (ecoBand != null && ecoBand.length >= 2) ? ecoBand[0] : 40;
        this.ecoHi = (ecoBand != null && ecoBand.length >= 2) ? ecoBand[1] : 60;
        this.dp = a.getResources().getDisplayMetrics().density;
        this.autoPlayPending = autoPlay;
        this.progress = autoPlay ? 0f : 1f;

        int pIdx = -1, pSp = 0;
        for (int i = 0; i < route.size(); i++) {
            int sp = speedOf(route.get(i));
            if (sp > pSp) { pSp = sp; pIdx = i; }
        }
        this.peakIdx = pIdx;
        this.peakKmh = pSp;

        // Precompute cumulative distance AND speed-synced cumulative time (stops glide smoothly; fast stretches zip)
        cumDist = new double[route.size()];
        LatLngBounds.Builder bb = new LatLngBounds.Builder();
        double sum = 0;
        for (int i = 0; i < route.size(); i++) {
            double[] p = route.get(i);
            bb.include(new LatLng(p[0], p[1]));
            if (i > 0) {
                double[] prev = route.get(i - 1);
                double segM = Nav.dist(prev[0], prev[1], p[0], p[1]);
                double avgSp = Math.max(12.0, (speedOf(prev) + speedOf(p)) * 0.5);
                // Weight by virtual travel time: faster riding covers more map per animation frame!
                sum += segM / avgSp;
            }
            cumDist[i] = sum;
        }
        totalDist = sum;
        LatLngBounds tmpBounds = null;
        try { tmpBounds = bb.build(); } catch (Exception ignored) {}
        bounds = tmpBounds;

        MapLibre.getInstance(a.getApplicationContext());
        root = new FrameLayout(a) {
            @Override public boolean dispatchTouchEvent(MotionEvent ev) {
                // Keep ScrollView from stealing pan/zoom gestures on the map
                if (getParent() != null) {
                    int act = ev.getActionMasked();
                    if (act == MotionEvent.ACTION_DOWN || act == MotionEvent.ACTION_MOVE) {
                        getParent().requestDisallowInterceptTouchEvent(true);
                    } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                        getParent().requestDisallowInterceptTouchEvent(false);
                    }
                }
                return super.dispatchTouchEvent(ev);
            }
        };
        root.setBackgroundColor(Color.rgb(18, 22, 30));

        mapView = new MapView(a);
        mapView.onCreate(null);
        mapView.onStart();
        mapView.onResume();
        root.addView(mapView, new FrameLayout.LayoutParams(-1, -1));

        // Floating back/close button (top-left)
        if (onClose != null) {
            ImageButton back = circleBtn(a, fullscreen ? android.R.drawable.ic_menu_close_clear_cancel
                    : android.R.drawable.ic_media_previous, Color.argb(200, 14, 16, 20), Color.WHITE, dp(40));
            if (!fullscreen) {
                back.setImageDrawable(arrowLeftDrawable());
            }
            back.setOnClickListener(v -> onClose.run());
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(40), dp(40), Gravity.TOP | Gravity.START);
            lp.setMargins(dp(12), dp(12), 0, 0);
            root.addView(back, lp);
        }

        // Floating Play / Pause button (bottom-left, bright blue circle)
        playBtn = circleBtn(a, 0, BLUE_CORE, Color.WHITE, dp(44));
        playBtn.setImageDrawable(playDrawable());
        playBtn.setOnClickListener(v -> togglePlay());
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(dp(44), dp(44), Gravity.BOTTOM | Gravity.START);
        plp.setMargins(dp(12), 0, 0, dp(fullscreen ? 24 : 12));
        root.addView(playBtn, plp);

        // Compact speed legend chip (top-right)
        LinearLayout legend = new LinearLayout(a);
        legend.setOrientation(LinearLayout.VERTICAL);
        legend.setPadding(dp(9), dp(6), dp(9), dp(6));
        GradientDrawable lbg = new GradientDrawable();
        lbg.setColor(Color.argb(205, 14, 17, 23));
        lbg.setCornerRadius(dp(10));
        lbg.setStroke(dp(1), Color.argb(90, 255, 255, 255));
        legend.setBackground(lbg);
        TextView lTitle = new TextView(a);
        lTitle.setText(peakKmh > 0 ? ("Eco " + ecoLo + "–" + ecoHi + "  ·  Peak " + peakKmh + " km/h") : ("Eco " + ecoLo + "–" + ecoHi + " km/h"));
        lTitle.setTextSize(10.5f);
        lTitle.setTextColor(Color.WHITE);
        lTitle.getPaint().setFakeBoldText(true);
        legend.addView(lTitle);
        LinearLayout dots = new LinearLayout(a);
        dots.setGravity(Gravity.CENTER_VERTICAL);
        dots.setPadding(0, dp(3), 0, 0);
        dots.addView(dotLabel(a, BLUE_CORE, "Slow"));
        dots.addView(dotLabel(a, GREEN_ECO, "Eco"));
        dots.addView(dotLabel(a, AMBER_FAST, "Fast"));
        dots.addView(dotLabel(a, RED_HIGH, "100+"));
        legend.addView(dots);
        FrameLayout.LayoutParams llp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        llp.setMargins(0, dp(12), dp(12), 0);
        root.addView(legend, llp);

        // Live speed pill (bottom-center while animating)
        speedPill = new TextView(a);
        speedPill.setTextSize(13f);
        speedPill.setTextColor(Color.WHITE);
        speedPill.getPaint().setFakeBoldText(true);
        speedPill.setPadding(dp(12), dp(6), dp(12), dp(6));
        GradientDrawable spBg = new GradientDrawable();
        spBg.setColor(Color.argb(215, 14, 17, 23));
        spBg.setCornerRadius(dp(16));
        spBg.setStroke(dp(1), Color.argb(110, 255, 255, 255));
        speedPill.setBackground(spBg);
        speedPill.setVisibility(View.GONE);
        FrameLayout.LayoutParams splp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        splp.setMargins(0, 0, 0, dp(fullscreen ? 28 : 16));
        root.addView(speedPill, splp);

        // Floating Fullscreen button (bottom-right)
        if (!fullscreen && onFullscreen != null) {
            ImageButton fs = circleBtn(a, 0, Color.argb(200, 14, 16, 20), Color.WHITE, dp(40));
            fs.setImageDrawable(expandDrawable());
            fs.setOnClickListener(v -> onFullscreen.run());
            FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(dp(40), dp(40), Gravity.BOTTOM | Gravity.END);
            flp.setMargins(0, 0, dp(12), dp(12));
            root.addView(fs, flp);
        }

        mapView.addOnDidFailLoadingMapListener(err -> {
            if (!destroyed && !usedFallbackStyle && map != null) {
                usedFallbackStyle = true;
                loadStyle(map, new Style.Builder().fromUri(ClusterStyle.FALLBACK_NIGHT));
            }
        });

        mapView.getMapAsync(m -> {
            if (destroyed) return;
            map = m;
            m.getUiSettings().setLogoEnabled(false);
            m.getUiSettings().setCompassEnabled(false);
            m.getUiSettings().setRotateGesturesEnabled(true);
            m.getUiSettings().setTiltGesturesEnabled(false);
            m.getUiSettings().setAttributionEnabled(true);
            loadStyle(m, new Style.Builder().fromJson(ClusterStyle.minimalGoogleDark()));
        });
    }

    View view() {
        return root;
    }

    static void openFullscreen(Activity a, List<double[]> route) {
        openFullscreen(a, route, null);
    }

    static void openFullscreen(Activity a, List<double[]> route, int[] ecoBand) {
        Dialog dlg = new Dialog(a, android.R.style.Theme_DeviceDefault_NoActionBar);
        FrameLayout wrap = new FrameLayout(a);
        wrap.setBackgroundColor(Color.rgb(12, 14, 18));
        RideMapView rmv = new RideMapView(a, route, ecoBand, true, false, dlg::dismiss, null);
        wrap.addView(rmv.view(), new FrameLayout.LayoutParams(-1, -1));
        wrap.setOnApplyWindowInsetsListener((v, ins) -> {
            android.graphics.Insets sb = ins.getInsets(WindowInsets.Type.systemBars());
            v.setPadding(0, sb.top, 0, sb.bottom);
            return WindowInsets.CONSUMED;
        });
        dlg.setContentView(wrap, new ViewGroup.LayoutParams(-1, -1));
        dlg.setOnDismissListener(d -> rmv.destroy());
        dlg.show();
    }

    private void loadStyle(MapLibreMap m, Style.Builder sb) {
        m.setStyle(sb, st -> {
            if (destroyed) return;
            style = st;
            try {
                st.addSource(new GeoJsonSource("ride-bg", buildLineGeoJson(route, route.size())));
                st.addSource(new GeoJsonSource("ride-active", buildProgressSegmentsGeoJson(progress)));
                st.addSource(new GeoJsonSource("ride-pts", buildEndpointsGeoJson()));
                st.addSource(new GeoJsonSource("ride-rider", buildRiderGeoJson(progress, playing)));

                // Faint full-ride track underneath during playback
                st.addLayer(new LineLayer("ride-bg-layer", "ride-bg").withProperties(
                        PropertyFactory.lineColor(Color.rgb(148, 163, 184)),
                        PropertyFactory.lineOpacity(0.28f),
                        PropertyFactory.lineWidth(5f),
                        PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                        PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
                ));
                // Glowing speed-colored halo
                st.addLayer(new LineLayer("ride-glow-layer", "ride-active").withProperties(
                        PropertyFactory.lineColor(Expression.get("c")),
                        PropertyFactory.lineOpacity(0.38f),
                        PropertyFactory.lineWidth(13f),
                        PropertyFactory.lineBlur(6f),
                        PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                        PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
                ));
                // Crisp speed-colored line
                st.addLayer(new LineLayer("ride-core-layer", "ride-active").withProperties(
                        PropertyFactory.lineColor(Expression.get("c")),
                        PropertyFactory.lineWidth(5.5f),
                        PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                        PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
                ));
                // Start (green), end (red), peak speed (amber ring) pins
                st.addLayer(new CircleLayer("ride-pts-layer", "ride-pts").withProperties(
                        PropertyFactory.circleRadius(Expression.match(
                                Expression.get("k"),
                                Expression.literal(7f),
                                Expression.stop("peak", 8f)
                        )),
                        PropertyFactory.circleStrokeWidth(2.5f),
                        PropertyFactory.circleStrokeColor(Color.WHITE),
                        PropertyFactory.circleColor(Expression.match(
                                Expression.get("k"),
                                Expression.color(RED_END),
                                Expression.stop("start", Expression.color(GREEN_START)),
                                Expression.stop("peak", Expression.color(AMBER_FAST)),
                                Expression.stop("end", Expression.color(RED_END))
                        ))
                ));
                // Animated rider beacon
                st.addLayer(new CircleLayer("ride-rider-halo", "ride-rider").withProperties(
                        PropertyFactory.circleRadius(14f),
                        PropertyFactory.circleColor(BLUE_CORE),
                        PropertyFactory.circleOpacity(0.35f)
                ));
                st.addLayer(new CircleLayer("ride-rider-dot", "ride-rider").withProperties(
                        PropertyFactory.circleRadius(7f),
                        PropertyFactory.circleColor(Color.WHITE),
                        PropertyFactory.circleStrokeWidth(3f),
                        PropertyFactory.circleStrokeColor(BLUE_CORE)
                ));
                fitCamera(false);
                if (autoPlayPending && route.size() >= 2) {
                    autoPlayPending = false;
                    mapView.postDelayed(() -> {
                        if (!destroyed && !playing) play();
                    }, 300);
                }
            } catch (Exception e) {
                L.i("RideMap error: " + e.getMessage());
            }
        });
    }

    private void togglePlay() {
        if (playing) {
            pause();
        } else {
            if (progress >= 0.995f) progress = 0f;
            play();
        }
    }

    private void play() {
        if (route.size() < 2 || destroyed) return;
        playing = true;
        playBtn.setImageDrawable(pauseDrawable());
        long durationMs = Math.max(5000L, Math.min(11000L, Math.round(totalDist * 65L)));
        long remaining = Math.max(300L, Math.round(durationMs * (1f - progress)));

        cancelAnimator();
        fitCamera(true);
        animator = ValueAnimator.ofFloat(progress, 1f);
        animator.setDuration(remaining);
        animator.setInterpolator(new LinearInterpolator());
        animator.addUpdateListener(va -> {
            progress = (float) va.getAnimatedValue();
            updateDynamicSources(true);
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                if (playing && progress >= 0.999f) {
                    playing = false;
                    playBtn.setImageDrawable(playDrawable());
                    updateDynamicSources(false);
                }
            }
        });
        animator.start();
    }

    private void pause() {
        playing = false;
        playBtn.setImageDrawable(playDrawable());
        cancelAnimator();
        updateDynamicSources(progress < 0.995f);
    }

    private void updateDynamicSources(boolean showRider) {
        if (destroyed || style == null || !style.isFullyLoaded()) return;
        try {
            GeoJsonSource active = style.getSourceAs("ride-active");
            if (active != null) active.setGeoJson(buildProgressSegmentsGeoJson(progress));
            GeoJsonSource rider = style.getSourceAs("ride-rider");
            if (rider != null) rider.setGeoJson(buildRiderGeoJson(progress, showRider));
            if (showRider && !route.isEmpty()) {
                double[] pt = pointAt(progress);
                int sp = speedOf(pt);
                int col = colorForSpeed(sp);
                speedPill.setText(sp + " km/h");
                speedPill.setTextColor(col);
                speedPill.setVisibility(View.VISIBLE);
            } else {
                speedPill.setVisibility(View.GONE);
            }
        } catch (Exception ignored) {}
    }

    private void fitCamera(boolean animate) {
        if (map == null || bounds == null || destroyed) return;
        mapView.post(() -> {
            if (destroyed || map == null) return;
            try {
                int pad = dp(42);
                if (animate) map.animateCamera(CameraUpdateFactory.newLatLngBounds(bounds, pad), 450);
                else map.moveCamera(CameraUpdateFactory.newLatLngBounds(bounds, pad));
            } catch (Exception ignored) {}
        });
    }

    private static int speedOf(double[] pt) {
        return pt.length >= 3 ? Math.max(0, (int) Math.round(pt[2])) : 0;
    }

    private int colorForSpeed(int sp) {
        if (sp >= 100) return RED_HIGH;
        if (sp > ecoHi) return AMBER_FAST;
        if (sp >= ecoLo) return GREEN_ECO;
        return BLUE_CORE;
    }

    private String hexForSpeed(int sp) {
        if (sp >= 100) return "#EF4444";
        if (sp > ecoHi) return "#F59E0B";
        if (sp >= ecoLo) return "#22C55E";
        return "#3B82F6";
    }

    private String buildProgressSegmentsGeoJson(float frac) {
        if (route.size() < 2 || frac <= 0f) return EMPTY_FC;
        double target = frac >= 0.999f ? totalDist : totalDist * frac;
        StringBuilder sb = new StringBuilder("{\"type\":\"FeatureCollection\",\"features\":[");
        int segs = 0;
        for (int i = 1; i < route.size(); i++) {
            double[] a = route.get(i - 1);
            double[] b = route.get(i);
            double latB = b[0], lonB = b[1];
            boolean stopHere = false;
            if (cumDist[i] > target) {
                double seg = Math.max(1e-6, cumDist[i] - cumDist[i - 1]);
                double t = Math.max(0, Math.min(1, (target - cumDist[i - 1]) / seg));
                latB = a[0] + (b[0] - a[0]) * t;
                lonB = a[1] + (b[1] - a[1]) * t;
                stopHere = true;
            }
            int sp = Math.max(speedOf(a), speedOf(b));
            if (segs > 0) sb.append(',');
            sb.append(String.format(Locale.US,
                    "{\"type\":\"Feature\",\"properties\":{\"c\":\"%s\"},\"geometry\":{\"type\":\"LineString\",\"coordinates\":[[%f,%f],[%f,%f]]}}",
                    hexForSpeed(sp), a[1], a[0], lonB, latB));
            segs++;
            if (stopHere) break;
        }
        if (segs == 0) return EMPTY_FC;
        return sb.append("]}").toString();
    }

    private String buildRiderGeoJson(float frac, boolean visible) {
        if (!visible || route.isEmpty()) return EMPTY_FC;
        double[] pt = pointAt(frac);
        return String.format(Locale.US,
                "{\"type\":\"Feature\",\"properties\":{},\"geometry\":{\"type\":\"Point\",\"coordinates\":[%f,%f]}}",
                pt[1], pt[0]);
    }

    private String buildEndpointsGeoJson() {
        if (route.size() < 2) return EMPTY_FC;
        double[] s = route.get(0);
        double[] e = route.get(route.size() - 1);
        StringBuilder sb = new StringBuilder("{\"type\":\"FeatureCollection\",\"features\":[");
        sb.append(String.format(Locale.US, "{\"type\":\"Feature\",\"properties\":{\"k\":\"start\"},\"geometry\":{\"type\":\"Point\",\"coordinates\":[%f,%f]}},", s[1], s[0]));
        if (peakIdx > 0 && peakIdx < route.size() - 1 && peakKmh >= 15) {
            double[] pk = route.get(peakIdx);
            sb.append(String.format(Locale.US, "{\"type\":\"Feature\",\"properties\":{\"k\":\"peak\"},\"geometry\":{\"type\":\"Point\",\"coordinates\":[%f,%f]}},", pk[1], pk[0]));
        }
        sb.append(String.format(Locale.US, "{\"type\":\"Feature\",\"properties\":{\"k\":\"end\"},\"geometry\":{\"type\":\"Point\",\"coordinates\":[%f,%f]}}]}", e[1], e[0]));
        return sb.toString();
    }

    private double[] pointAt(float frac) {
        if (route.size() == 1 || frac <= 0f) return route.get(0);
        if (frac >= 1f) return route.get(route.size() - 1);
        double target = totalDist * frac;
        for (int i = 1; i < route.size(); i++) {
            if (cumDist[i] >= target) {
                double[] prev = route.get(i - 1);
                double[] cur = route.get(i);
                double seg = Math.max(1e-6, cumDist[i] - cumDist[i - 1]);
                double t = Math.max(0, Math.min(1, (target - cumDist[i - 1]) / seg));
                double sp = speedOf(prev) + (speedOf(cur) - speedOf(prev)) * t;
                return new double[]{prev[0] + (cur[0] - prev[0]) * t, prev[1] + (cur[1] - prev[1]) * t, sp};
            }
        }
        return route.get(route.size() - 1);
    }

    private View dotLabel(Activity a, int color, String label) {
        LinearLayout row = new LinearLayout(a);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, 0, dp(7), 0);
        View dot = new View(a);
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        dot.setBackground(d);
        row.addView(dot, new LinearLayout.LayoutParams(dp(7), dp(7)));
        TextView tv = new TextView(a);
        tv.setText(" " + label);
        tv.setTextSize(9.5f);
        tv.setTextColor(Color.rgb(210, 216, 226));
        row.addView(tv);
        return row;
    }

    private static String buildLineGeoJson(List<double[]> pts, int n) {
        StringBuilder sb = new StringBuilder("{\"type\":\"Feature\",\"properties\":{},\"geometry\":{\"type\":\"LineString\",\"coordinates\":[");
        for (int i = 0; i < n; i++) {
            if (i > 0) sb.append(',');
            sb.append(String.format(Locale.US, "[%f,%f]", pts.get(i)[1], pts.get(i)[0]));
        }
        return sb.append("]}}").toString();
    }

    private static List<double[]> downsample(List<double[]> src, int maxPts) {
        if (src.size() <= maxPts) return new ArrayList<>(src);
        List<double[]> out = new ArrayList<>(maxPts);
        // Always include the peak speed point so its marker is never dropped during thinning.
        int maxIdx = 0, maxSp = -1;
        for (int i = 0; i < src.size(); i++) {
            int sp = speedOf(src.get(i));
            if (sp > maxSp) { maxSp = sp; maxIdx = i; }
        }
        double step = (double) (src.size() - 1) / (maxPts - 1);
        for (int i = 0; i < maxPts; i++) {
            int idx = (int) Math.round(i * step);
            out.add(src.get(idx));
            if (i < maxPts - 1) {
                int nextIdx = (int) Math.round((i + 1) * step);
                if (maxIdx > idx && maxIdx < nextIdx) out.add(src.get(maxIdx));
            }
        }
        return out;
    }

    private void cancelAnimator() {
        if (animator != null) {
            animator.cancel();
            animator = null;
        }
    }

    void destroy() {
        destroyed = true;
        cancelAnimator();
        try { mapView.onPause(); mapView.onStop(); mapView.onDestroy(); } catch (Exception ignored) {}
    }

    private static final String EMPTY_FC = "{\"type\":\"FeatureCollection\",\"features\":[]}";

    private ImageButton circleBtn(Activity a, int iconRes, int bgColor, int tint, int sizePx) {
        ImageButton b = new ImageButton(a);
        if (iconRes != 0) b.setImageResource(iconRes);
        b.setColorFilter(tint);
        b.setScaleType(ImageButton.ScaleType.CENTER_INSIDE);
        int pad = Math.round(sizePx * 0.24f);
        b.setPadding(pad, pad, pad, pad);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(bgColor);
        b.setBackground(bg);
        b.setElevation(4f * dp);
        return b;
    }

    private android.graphics.drawable.Drawable playDrawable() {
        return new android.graphics.drawable.Drawable() {
            final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            { p.setColor(Color.WHITE); }
            @Override public void draw(android.graphics.Canvas c) {
                android.graphics.Rect b = getBounds();
                float cx = b.centerX(), cy = b.centerY(), r = Math.min(b.width(), b.height()) * 0.36f;
                android.graphics.Path path = new android.graphics.Path();
                path.moveTo(cx - r * 0.6f, cy - r);
                path.lineTo(cx + r * 0.95f, cy);
                path.lineTo(cx - r * 0.6f, cy + r);
                path.close();
                c.drawPath(path, p);
            }
            @Override public void setAlpha(int a) { p.setAlpha(a); }
            @Override public void setColorFilter(android.graphics.ColorFilter cf) { p.setColorFilter(cf); }
            @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
        };
    }

    private android.graphics.drawable.Drawable pauseDrawable() {
        return new android.graphics.drawable.Drawable() {
            final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            { p.setColor(Color.WHITE); }
            @Override public void draw(android.graphics.Canvas c) {
                android.graphics.Rect b = getBounds();
                float cx = b.centerX(), cy = b.centerY(), h = Math.min(b.width(), b.height()) * 0.36f;
                float bw = h * 0.42f, gap = h * 0.28f;
                c.drawRoundRect(cx - gap - bw, cy - h, cx - gap, cy + h, bw * 0.25f, bw * 0.25f, p);
                c.drawRoundRect(cx + gap, cy - h, cx + gap + bw, cy + h, bw * 0.25f, bw * 0.25f, p);
            }
            @Override public void setAlpha(int a) { p.setAlpha(a); }
            @Override public void setColorFilter(android.graphics.ColorFilter cf) { p.setColorFilter(cf); }
            @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
        };
    }

    private android.graphics.drawable.Drawable arrowLeftDrawable() {
        return new android.graphics.drawable.Drawable() {
            final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            { p.setColor(Color.WHITE); p.setStyle(android.graphics.Paint.Style.STROKE); p.setStrokeWidth(2.4f * dp); p.setStrokeCap(android.graphics.Paint.Cap.ROUND); p.setStrokeJoin(android.graphics.Paint.Join.ROUND); }
            @Override public void draw(android.graphics.Canvas c) {
                android.graphics.Rect b = getBounds();
                float cx = b.centerX(), cy = b.centerY(), r = Math.min(b.width(), b.height()) * 0.34f;
                android.graphics.Path path = new android.graphics.Path();
                path.moveTo(cx + r, cy); path.lineTo(cx - r, cy);
                path.moveTo(cx - r * 0.2f, cy - r * 0.78f); path.lineTo(cx - r, cy); path.lineTo(cx - r * 0.2f, cy + r * 0.78f);
                c.drawPath(path, p);
            }
            @Override public void setAlpha(int a) { p.setAlpha(a); }
            @Override public void setColorFilter(android.graphics.ColorFilter cf) { p.setColorFilter(cf); }
            @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
        };
    }

    private android.graphics.drawable.Drawable expandDrawable() {
        return new android.graphics.drawable.Drawable() {
            final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            { p.setColor(Color.WHITE); p.setStyle(android.graphics.Paint.Style.STROKE); p.setStrokeWidth(2.2f * dp); p.setStrokeCap(android.graphics.Paint.Cap.ROUND); p.setStrokeJoin(android.graphics.Paint.Join.ROUND); }
            @Override public void draw(android.graphics.Canvas c) {
                android.graphics.Rect b = getBounds();
                float l = b.centerX() - b.width() * 0.30f, r = b.centerX() + b.width() * 0.30f;
                float t = b.centerY() - b.height() * 0.30f, bt = b.centerY() + b.height() * 0.30f;
                float s = (r - l) * 0.32f;
                android.graphics.Path path = new android.graphics.Path();
                path.moveTo(l, t + s); path.lineTo(l, t); path.lineTo(l + s, t);
                path.moveTo(r - s, t); path.lineTo(r, t); path.lineTo(r, t + s);
                path.moveTo(l, bt - s); path.lineTo(l, bt); path.lineTo(l + s, bt);
                path.moveTo(r - s, bt); path.lineTo(r, bt); path.lineTo(r, bt - s);
                c.drawPath(path, p);
            }
            @Override public void setAlpha(int a) { p.setAlpha(a); }
            @Override public void setColorFilter(android.graphics.ColorFilter cf) { p.setColorFilter(cf); }
            @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
        };
    }

    private int dp(int v) {
        return Math.round(v * dp);
    }
}
