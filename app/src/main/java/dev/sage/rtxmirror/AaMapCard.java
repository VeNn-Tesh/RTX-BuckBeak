package dev.sage.rtxmirror;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.graphics.Color;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Interactive Android Auto preview & touch controller shown inline on the Map tab
 * whenever "Use Android Auto on the cluster" is enabled.
 * - While streaming on the bike, mirrors GlPacer's live frame (zero second AA session).
 * - While parked / at home (no bike link), lets you start AA straight on the Map tab.
 * - Forwards all touches (tap, pan, pinch-zoom) and Back/Home keys to Android Auto.
 */
final class AaMapCard {
    private final Activity activity;
    private final LinearLayout card;
    private final TextView badge;
    private final LinearLayout serverOverlay;
    private final TextView overlayTitle, overlayBody;
    private final Button overlayOpenBtn;
    private final TextureView tv;
    private final Button startBtn;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final float dp;

    private Surface surf;
    private int surfW, surfH;
    private boolean visibleOnScreen = false;
    private boolean startedStandalone = false;
    private boolean suppressedByDialog = false;
    private long restartLockedUntilMs = 0;

    @SuppressLint("ClickableViewAccessibility")
    AaMapCard(Activity a, Runnable onCropClicked) {
        this.activity = a;
        this.dp = a.getResources().getDisplayMetrics().density;

        card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(12), dp(12), dp(12), dp(12));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.rgb(20, 23, 29));
        bg.setCornerRadius(dp(20));
        bg.setStroke(dp(1), Color.rgb(38, 42, 50));
        card.setBackground(bg);

        // Header row: title + live badge
        LinearLayout head = new LinearLayout(a);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(4), 0, dp(4), dp(8));
        TextView title = new TextView(a);
        title.setText("Android Auto");
        title.setTextSize(18);
        title.setTextColor(Color.WHITE);
        title.getPaint().setFakeBoldText(true);
        head.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));

        badge = new TextView(a);
        badge.setTextSize(12);
        badge.setTextColor(Color.rgb(155, 162, 175));
        head.addView(badge);
        card.addView(head);

        // Exact 800:480 (5:3) interactive AA stage
        FrameLayout stage = new FrameLayout(a) {
            @Override protected void onMeasure(int wSpec, int hSpec) {
                int w = MeasureSpec.getSize(wSpec);
                int hh = Math.round(w * ((float) AaReceiver.VIDEO_H / AaReceiver.VIDEO_W));
                super.onMeasure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(hh, MeasureSpec.EXACTLY));
            }
        };
        stage.setClipToOutline(true);
        GradientDrawable sbg = new GradientDrawable();
        sbg.setColor(Color.rgb(10, 12, 16));
        sbg.setCornerRadius(dp(12));
        stage.setBackground(sbg);

        tv = new TextureView(a);
        tv.setOnTouchListener((v, e) -> {
            if (!AaReceiver.running) return false;
            v.getParent().requestDisallowInterceptTouchEvent(true);
            AaReceiver.sendTouchEvent(e, v.getWidth(), v.getHeight());
            return true;
        });
        stage.addView(tv, new FrameLayout.LayoutParams(-1, -1));

        serverOverlay = new LinearLayout(a);
        serverOverlay.setOrientation(LinearLayout.VERTICAL);
        serverOverlay.setGravity(Gravity.CENTER);
        serverOverlay.setPadding(dp(14), dp(12), dp(14), dp(12));
        serverOverlay.setBackgroundColor(Color.argb(232, 12, 15, 22));
        overlayTitle = new TextView(a);
        overlayTitle.setText("Head unit server off");
        overlayTitle.setTextColor(Color.rgb(248, 113, 113));
        overlayTitle.setTextSize(14);
        overlayTitle.getPaint().setFakeBoldText(true);
        overlayTitle.setGravity(Gravity.CENTER);
        serverOverlay.addView(overlayTitle);
        overlayBody = new TextView(a);
        overlayBody.setText("Tap Version ~10× → Developer settings → Start head unit server.");
        overlayBody.setTextColor(Color.rgb(206, 212, 224));
        overlayBody.setTextSize(11.5f);
        overlayBody.setGravity(Gravity.CENTER);
        overlayBody.setPadding(0, dp(4), 0, dp(8));
        serverOverlay.addView(overlayBody);
        overlayOpenBtn = pill("Open Android Auto", Color.rgb(185, 56, 56), v -> AaReceiver.openAndroidAutoApp(activity));
        serverOverlay.addView(overlayOpenBtn, new LinearLayout.LayoutParams(-2, -2));
        stage.addView(serverOverlay, new FrameLayout.LayoutParams(-1, -1));
        card.addView(stage, new LinearLayout.LayoutParams(-1, -2));

        // Control row: Start/Stop/Open AA + Back + Home + Crop
        LinearLayout controls = new LinearLayout(a);
        controls.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, -2);
        clp.topMargin = dp(10);
        card.addView(controls, clp);

        startBtn = pill("Start AA", Color.rgb(34, 80, 175), v -> {
            if (AaReceiver.activePacer != null) {
                long now = SystemClock.elapsedRealtime();
                if (now < restartLockedUntilMs) return;
                restartLockedUntilMs = now + 3000;
                v.setEnabled(false);
                v.setAlpha(0.6f);
                if (v instanceof Button) ((Button) v).setText("Restarting...");
                Link.get(activity).restartVideo("user tapped Restart AA");
                h.postDelayed(this::refresh, 3100);
                return;
            }
            if (AaReceiver.running) {
                startedStandalone = false;
                AaReceiver.stop();
            } else {
                startStandalone();
            }
            refresh();
        });
        controls.addView(startBtn, weight(0, 1.35f));
        controls.addView(pill("Back", Color.rgb(34, 38, 46), v -> AaReceiver.sendKeyTap(4)), weight(6, 0.8f));
        controls.addView(pill("Home", Color.rgb(34, 38, 46), v -> AaReceiver.sendKeyTap(3)), weight(6, 0.8f));
        controls.addView(pill("Crop", Color.rgb(34, 38, 46), v -> {
            if (onCropClicked != null) onCropClicked.run();
        }), weight(6, 0.8f));

        // Helpful row: Search in Google Maps (keeps live touch working on the preview above)
        LinearLayout searchRow = new LinearLayout(a);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams srp = new LinearLayout.LayoutParams(-1, -2);
        srp.topMargin = dp(8);
        TextView tip = new TextView(a);
        tip.setText("Touch pans/zooms map · To type, pick two-wheeler mode:");
        tip.setTextColor(Color.rgb(150, 158, 174));
        tip.setTextSize(11);
        searchRow.addView(tip, new LinearLayout.LayoutParams(0, -2, 1f));
        Button gmBtn = pill("Search in Maps", Color.rgb(34, 42, 54), v -> AaReceiver.openGoogleMaps(activity));
        gmBtn.setTextSize(11.5f);
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(-2, -2);
        glp.leftMargin = dp(6);
        searchRow.addView(gmBtn, glp);
        card.addView(searchRow, srp);

        tv.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override public void onSurfaceTextureAvailable(SurfaceTexture st, int width, int height) {
                st.setDefaultBufferSize(AaReceiver.VIDEO_W, AaReceiver.VIDEO_H);
                surf = new Surface(st);
                surfW = width;
                surfH = height;
                attachIfAllowed();
            }

            @Override public void onSurfaceTextureSizeChanged(SurfaceTexture st, int width, int height) {
                surfW = width;
                surfH = height;
                attachIfAllowed();
            }

            @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
                detachPreviewOnly();
                if (startedStandalone) {
                    startedStandalone = false;
                    AaReceiver.stopAndWait(600);
                }
                if (surf != null) {
                    surf.release();
                    surf = null;
                }
                return true;
            }

            @Override public void onSurfaceTextureUpdated(SurfaceTexture st) {
                if (AaReceiver.videoLive() && serverOverlay.getVisibility() != View.GONE) {
                    serverOverlay.setVisibility(View.GONE);
                }
            }
        });
    }

    View view() {
        return card;
    }

    /** Called when switching tabs, resuming/pausing, or refreshing UI. */
    void sync(boolean onMapTab) {
        boolean show = AaReceiver.enabled(activity);
        card.setVisibility(show ? View.VISIBLE : View.GONE);
        visibleOnScreen = show && onMapTab && !suppressedByDialog;
        if (visibleOnScreen) {
            attachIfAllowed();
        } else {
            detachPreviewOnly();
        }
        refresh();
    }

    /** Temporarily yields the preview surface while AaCropDialog is open. */
    void setSuppressed(boolean suppressed) {
        suppressedByDialog = suppressed;
        if (suppressed) {
            detachPreviewOnly();
            if (startedStandalone) {
                startedStandalone = false;
                AaReceiver.stopAndWait(800);
            }
        } else {
            attachIfAllowed();
        }
        refresh();
    }

    void onDestroy() {
        detachPreviewOnly();
        if (startedStandalone) {
            startedStandalone = false;
            AaReceiver.stopAndWait(600);
        }
        if (surf != null) {
            surf.release();
            surf = null;
        }
    }

    private void attachIfAllowed() {
        if (!visibleOnScreen || surf == null || !surf.isValid()) return;
        GlPacer pacer = AaReceiver.activePacer;
        if (pacer != null) {
            pacer.setPreviewSurface(surf, surfW, surfH);
        }
    }

    private void detachPreviewOnly() {
        GlPacer pacer = AaReceiver.activePacer;
        if (pacer != null) {
            pacer.setPreviewSurface(null, 0, 0);
        }
    }

    private void startStandalone() {
        if (surf == null || !surf.isValid() || AaReceiver.activePacer != null) return;
        startedStandalone = true;
        AaReceiver.stopAndWait(800);
        AaReceiver.start(activity, surf, () -> h.post(this::refresh));
    }

    void refresh() {
        if (card.getVisibility() != View.VISIBLE) return;
        boolean bikeStreaming = (AaReceiver.activePacer != null);
        boolean active = AaReceiver.running;
        boolean live = AaReceiver.videoLive();
        int st = AaReceiver.serverState;
        boolean debounceLocked = SystemClock.elapsedRealtime() < restartLockedUntilMs;

        if (live) {
            badge.setText(bikeStreaming ? "● Live · On cluster" : "● Live");
            badge.setTextColor(Color.rgb(74, 222, 128));
            serverOverlay.setVisibility(View.GONE);
            startBtn.setText(bikeStreaming ? (debounceLocked ? "Restarting..." : "Restart AA") : "Stop AA");
            startBtn.setEnabled(!debounceLocked);
            startBtn.setAlpha(debounceLocked ? 0.6f : 1f);
            if (bikeStreaming) attachIfAllowed();
        } else if (st == AaReceiver.SERVER_STUCK) {
            badge.setText("● AA server stuck");
            badge.setTextColor(Color.rgb(251, 191, 36));
            overlayTitle.setText("Android Auto server is stuck");
            overlayTitle.setTextColor(Color.rgb(251, 191, 36));
            overlayBody.setText("Open Android Auto → Developer settings → Stop & Start head unit server.");
            overlayOpenBtn.setVisibility(View.VISIBLE);
            serverOverlay.setVisibility(View.VISIBLE);
            startBtn.setText(bikeStreaming ? (debounceLocked ? "Restarting..." : "Restart AA") : "Start AA");
            startBtn.setEnabled(!debounceLocked);
            startBtn.setAlpha(debounceLocked ? 0.6f : 1f);
            if (bikeStreaming) attachIfAllowed();
        } else if (st == AaReceiver.SERVER_OFF && !active) {
            badge.setText("● Head unit server off");
            badge.setTextColor(Color.rgb(248, 113, 113));
            overlayTitle.setText("Head unit server off");
            overlayTitle.setTextColor(Color.rgb(248, 113, 113));
            overlayBody.setText("1. Open Android Auto  2. Tap Version ~10×\n3. Developer settings → Start head unit server");
            overlayOpenBtn.setVisibility(View.VISIBLE);
            serverOverlay.setVisibility(View.VISIBLE);
            startBtn.setText("Retry AA");
            startBtn.setEnabled(true);
            startBtn.setAlpha(1f);
            startedStandalone = false;
        } else if (st == AaReceiver.SERVER_UNKNOWN && !active) {
            badge.setText("● Ready");
            badge.setTextColor(Color.rgb(155, 162, 175));
            overlayTitle.setText("Android Auto preview");
            overlayTitle.setTextColor(Color.WHITE);
            overlayBody.setText("Tap Start AA to preview & control Android Auto here.");
            overlayOpenBtn.setVisibility(View.GONE);
            serverOverlay.setVisibility(View.VISIBLE);
            startBtn.setText(bikeStreaming ? (debounceLocked ? "Restarting..." : "Restart AA") : "Start AA");
            startBtn.setEnabled(!debounceLocked);
            startBtn.setAlpha(debounceLocked ? 0.6f : 1f);
            startedStandalone = false;
        } else {
            badge.setText("● Connecting...");
            badge.setTextColor(Color.rgb(251, 191, 36));
            overlayTitle.setText("Connecting to Android Auto...");
            overlayTitle.setTextColor(Color.rgb(251, 191, 36));
            overlayBody.setText("Waiting for video from 127.0.0.1:5277");
            overlayOpenBtn.setVisibility(View.GONE);
            serverOverlay.setVisibility(View.VISIBLE);
            startBtn.setText(bikeStreaming ? (debounceLocked ? "Restarting..." : "Restart AA") : "Stop AA");
            startBtn.setEnabled(!debounceLocked);
            startBtn.setAlpha(debounceLocked ? 0.6f : 1f);
            if (bikeStreaming) attachIfAllowed();
        }
    }

    private Button pill(String text, int color, View.OnClickListener click) {
        Button b = new Button(activity);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(13);
        b.setTextColor(Color.WHITE);
        b.setPadding(dp(8), dp(8), dp(8), dp(8));
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(12));
        b.setBackground(bg);
        b.setOnClickListener(click);
        return b;
    }

    private LinearLayout.LayoutParams weight(int leftMarginDp, float w) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, w);
        lp.leftMargin = dp(leftMarginDp);
        return lp;
    }

    private int dp(int v) {
        return Math.round(v * dp);
    }
}
