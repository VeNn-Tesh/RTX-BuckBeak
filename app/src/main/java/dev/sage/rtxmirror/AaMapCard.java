package dev.sage.rtxmirror;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.graphics.Color;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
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
    private final TextView overlayMsg;
    private final TextureView tv;
    private final Button startBtn;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final float dp;

    private Surface surf;
    private int surfW, surfH;
    private boolean visibleOnScreen = false;
    private boolean startedStandalone = false;
    private boolean suppressedByDialog = false;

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

        overlayMsg = new TextView(a);
        overlayMsg.setText("Tap Start AA to control Android Auto here");
        overlayMsg.setTextColor(Color.rgb(200, 205, 214));
        overlayMsg.setTextSize(13);
        overlayMsg.setGravity(Gravity.CENTER);
        overlayMsg.setPadding(dp(16), 0, dp(16), 0);
        stage.addView(overlayMsg, new FrameLayout.LayoutParams(-1, -1));
        card.addView(stage, new LinearLayout.LayoutParams(-1, -2));

        // Control row: Start/Stop + Back + Home + Crop
        LinearLayout controls = new LinearLayout(a);
        controls.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, -2);
        clp.topMargin = dp(10);
        card.addView(controls, clp);

        startBtn = pill("Start AA", Color.rgb(34, 80, 175), v -> {
            if (AaReceiver.activePacer != null) {
                // Clean one-tap restart while streaming on the bike
                v.setEnabled(false);
                if (v instanceof Button) ((Button) v).setText("Restarting...");
                Link.get(activity).restartVideo("user tapped Restart AA");
                h.postDelayed(this::refresh, 800);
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
        controls.addView(startBtn, weight(0, 1.25f));
        controls.addView(pill("Back", Color.rgb(34, 38, 46), v -> AaReceiver.sendKeyTap(4)), weight(6, 0.85f));
        controls.addView(pill("Home", Color.rgb(34, 38, 46), v -> AaReceiver.sendKeyTap(3)), weight(6, 0.85f));
        controls.addView(pill("Crop", Color.rgb(34, 38, 46), v -> {
            if (onCropClicked != null) onCropClicked.run();
        }), weight(6, 0.85f));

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
                if (overlayMsg.getVisibility() != View.GONE) overlayMsg.setVisibility(View.GONE);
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

        if (bikeStreaming) {
            if (active) {
                badge.setText("● On cluster");
                badge.setTextColor(Color.rgb(74, 222, 128));
            } else {
                badge.setText("● Reconnecting...");
                badge.setTextColor(Color.rgb(251, 191, 36));
            }
            startBtn.setText("Restart AA");
            startBtn.setEnabled(true);
            startBtn.setAlpha(1f);
            attachIfAllowed();
        } else if (active) {
            badge.setText("● Live");
            badge.setTextColor(Color.rgb(74, 222, 128));
            startBtn.setText("Stop AA");
            startBtn.setEnabled(true);
            startBtn.setAlpha(1f);
        } else {
            badge.setText("● Off");
            badge.setTextColor(Color.rgb(155, 162, 175));
            startBtn.setText("Start AA");
            startBtn.setEnabled(true);
            startBtn.setAlpha(1f);
            startedStandalone = false;
        }

        boolean showMsg = !active && !bikeStreaming;
        overlayMsg.setVisibility(showMsg ? View.VISIBLE : View.GONE);
        if (showMsg) {
            String st = AaReceiver.status;
            overlayMsg.setText((st == null || st.equals("Stopped."))
                    ? "Tap Start AA to preview & control Android Auto here"
                    : st);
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
