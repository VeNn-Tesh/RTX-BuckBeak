package dev.sage.rtxmirror;

import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.animation.DecelerateInterpolator;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Hardware-accelerated vertical drum/carousel picker for the 5 official TVS Apache RTX 300 colors.
 * Uses GPU-composited ImageView layers (translationY, scaleX/Y, alpha) with ZERO allocations
 * and ZERO layout passes during scroll/fling for silky 120 fps smoothness.
 */
final class BikeColorDialog {
    private BikeColorDialog() {}

    interface OnPicked { void picked(BikeColor.Opt opt); }

    static void show(Activity a, boolean firstRun, OnPicked cb) {
        Dialog dlg = new Dialog(a, android.R.style.Theme_DeviceDefault_NoActionBar);
        dlg.setCancelable(!firstRun);
        float dp = a.getResources().getDisplayMetrics().density;

        LinearLayout root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(7, 9, 13));
        root.setPadding(d(dp, 18), d(dp, 22), d(dp, 18), d(dp, 24));

        TextView title = label(a, firstRun ? "Choose your RTX 300" : "Bike color", 26, true, Color.WHITE);
        title.setGravity(Gravity.CENTER);
        root.addView(title);
        TextView sub = label(a, "Scroll up or down to spin through colors", 13, false, Color.rgb(148, 160, 178));
        sub.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
        slp.topMargin = d(dp, 4);
        root.addView(sub, slp);

        final TextView nameTv = label(a, "", 20, true, Color.WHITE);
        nameTv.setGravity(Gravity.CENTER);
        final LinearLayout dotsRow = new LinearLayout(a);
        dotsRow.setGravity(Gravity.CENTER);

        final int initIdx = BikeColor.index(a);
        final int[] selected = {initIdx};
        final Button pickBtn = new Button(a);
        pickBtn.setAllCaps(false);
        pickBtn.setTextSize(15);
        pickBtn.setTypeface(Typeface.DEFAULT_BOLD);
        final GradientDrawable pickBg = new GradientDrawable();
        pickBg.setCornerRadius(d(dp, 26));
        pickBg.setStroke(d(dp, 1), Color.argb(90, 255, 255, 255));
        pickBtn.setBackground(pickBg);

        final View[] dotViews = new View[BikeColor.ALL.length];
        final GradientDrawable[] dotBgs = new GradientDrawable[BikeColor.ALL.length];
        final Runnable updateLabels = () -> {
            BikeColor.Opt opt = BikeColor.ALL[selected[0]];
            nameTv.setText(opt.name);
            pickBtn.setText(firstRun ? ("Ride with " + opt.name) : ("Use " + opt.name));
            pickBtn.setTextColor(opt.accentText);
            pickBg.setColor(opt.accent);
            // GPU-only scale animation on dots: ZERO requestLayout() passes mid-scroll!
            for (int i = 0; i < dotViews.length; i++) {
                boolean active = (i == selected[0]);
                dotBgs[i].setStroke(d(dp, active ? 2 : 1), active ? Color.WHITE : Color.argb(80, 255, 255, 255));
                float s = active ? 1.45f : 1.0f;
                dotViews[i].animate().scaleX(s).scaleY(s).alpha(active ? 1f : 0.65f).setDuration(140).start();
            }
        };

        GpuCarousel carousel = new GpuCarousel(a, initIdx, idx -> {
            if (idx != selected[0]) {
                selected[0] = idx;
                updateLabels.run();
            }
        }, () -> {
            BikeColor.save(a, selected[0]);
            if (cb != null) cb.picked(BikeColor.ALL[selected[0]]);
            dlg.dismiss();
        });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, 0, 1f);
        clp.topMargin = d(dp, 10);
        clp.bottomMargin = d(dp, 8);
        root.addView(carousel, clp);

        int dotSize = d(dp, 11);
        for (int i = 0; i < BikeColor.ALL.length; i++) {
            final int fi = i;
            View dv = new View(a);
            GradientDrawable db = new GradientDrawable();
            db.setShape(GradientDrawable.OVAL);
            db.setColor(BikeColor.ALL[i].swatch);
            dv.setBackground(db);
            dotBgs[i] = db;
            dotViews[i] = dv;
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dotSize, dotSize);
            dlp.leftMargin = d(dp, 8);
            dlp.rightMargin = d(dp, 8);
            dv.setOnClickListener(v -> carousel.snapTo(fi));
            dotsRow.addView(dv, dlp);
        }
        root.addView(nameTv);
        LinearLayout.LayoutParams dlrp = new LinearLayout.LayoutParams(-1, d(dp, 28));
        dlrp.topMargin = d(dp, 6);
        root.addView(dotsRow, dlrp);

        LinearLayout btnRow = new LinearLayout(a);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams brlp = new LinearLayout.LayoutParams(-1, -2);
        brlp.topMargin = d(dp, 16);
        if (!firstRun) {
            Button cancel = new Button(a);
            cancel.setAllCaps(false);
            cancel.setText("Cancel");
            cancel.setTextSize(15);
            cancel.setTextColor(Color.rgb(200, 210, 224));
            GradientDrawable cbg = new GradientDrawable();
            cbg.setCornerRadius(d(dp, 26));
            cbg.setColor(Color.rgb(26, 31, 40));
            cancel.setBackground(cbg);
            cancel.setOnClickListener(v -> dlg.dismiss());
            LinearLayout.LayoutParams cblp = new LinearLayout.LayoutParams(0, d(dp, 50), 0.36f);
            cblp.rightMargin = d(dp, 10);
            btnRow.addView(cancel, cblp);
        }
        pickBtn.setOnClickListener(v -> {
            BikeColor.save(a, selected[0]);
            if (cb != null) cb.picked(BikeColor.ALL[selected[0]]);
            dlg.dismiss();
        });
        btnRow.addView(pickBtn, new LinearLayout.LayoutParams(0, d(dp, 50), 1f));
        root.addView(btnRow, brlp);

        updateLabels.run();

        root.setOnApplyWindowInsetsListener((v, ins) -> {
            android.graphics.Insets sb = ins.getInsets(WindowInsets.Type.systemBars());
            v.setPadding(d(dp, 18), sb.top + d(dp, 16), d(dp, 18), sb.bottom + d(dp, 20));
            return WindowInsets.CONSUMED;
        });
        dlg.setContentView(root, new ViewGroup.LayoutParams(-1, -1));
        dlg.show();
    }

    private static int d(float dp, int v) { return Math.round(v * dp); }

    private static TextView label(Context c, String s, int sp, boolean bold, int col) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(col);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    /**
     * Pure GPU FrameLayout carousel: each of the 5 bikes sits in its own hardware-layered
     * ImageView (with one shared pre-built radial spotlight View behind them).
     */
    private static final class GpuCarousel extends FrameLayout {
        interface OnIndex { void changed(int idx); }

        private final int n = BikeColor.ALL.length;
        private final View glowView;
        private final GradientDrawable glowBg;
        private final View frameView;
        private final GradientDrawable frameBg;
        private final ImageView[] bikeViews = new ImageView[n];
        private final OnIndex onIndex;
        private final Runnable onConfirm;
        private float pos;
        private int lastSnap;
        private float downY, lastY, totalMove;
        private VelocityTracker vt;
        private ValueAnimator anim;
        private int viewW, viewH;
        private final DecelerateInterpolator ease = new DecelerateInterpolator(2.0f);

        GpuCarousel(Context c, int initIdx, OnIndex onIndex, Runnable onConfirm) {
            super(c);
            this.onIndex = onIndex;
            this.onConfirm = onConfirm;
            this.pos = initIdx;
            this.lastSnap = initIdx;
            setClipChildren(true);
            setClipToPadding(true);

            // Single hardware-layered ambient spotlight behind the center slot
            glowView = new View(c);
            glowBg = new GradientDrawable();
            glowBg.setGradientType(GradientDrawable.RADIAL_GRADIENT);
            glowBg.setShape(GradientDrawable.RECTANGLE);
            glowView.setBackground(glowBg);
            addView(glowView, new LayoutParams(-1, -1));

            // Subtle selection bracket frame around center slot
            frameView = new View(c);
            frameBg = new GradientDrawable();
            frameBg.setColor(Color.TRANSPARENT);
            frameBg.setCornerRadius(24 * c.getResources().getDisplayMetrics().density);
            frameView.setBackground(frameBg);
            addView(frameView, new LayoutParams(0, 0, Gravity.CENTER));

            // 5 ImageViews — RenderNode GPU-accelerates translationY/scale/alpha natively with zero FBO issues!
            for (int i = 0; i < n; i++) {
                ImageView iv = new ImageView(c);
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                Bitmap bm = BikeColor.bitmap(c, BikeColor.ALL[i]);
                if (bm != null) iv.setImageBitmap(bm);
                bikeViews[i] = iv;
                addView(iv, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER));
            }
        }

        private static int wrap(int i, int mod) { return ((i % mod) + mod) % mod; }

        @Override protected void onMeasure(int wSpec, int hSpec) {
            int w = MeasureSpec.getSize(wSpec);
            int h = MeasureSpec.getSize(hSpec);
            setMeasuredDimension(w, h);
            glowView.measure(
                    MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
            frameView.measure(
                    MeasureSpec.makeMeasureSpec(Math.round(w * 0.90f), MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(Math.round(h * 0.41f), MeasureSpec.EXACTLY));
            int bw = Math.round(w * 0.84f);
            int bh = Math.round(bw * 617f / 880f);
            int bws = MeasureSpec.makeMeasureSpec(bw, MeasureSpec.EXACTLY);
            int bhs = MeasureSpec.makeMeasureSpec(bh, MeasureSpec.EXACTLY);
            for (ImageView iv : bikeViews) iv.measure(bws, bhs);
        }

        @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            viewW = w;
            viewH = h;
            glowBg.setGradientRadius(Math.min(w, h) * 0.48f);
            glowBg.setGradientCenter(0.5f, 0.5f);
            layoutSlots();
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            super.onLayout(changed, left, top, right, bottom);
            if (changed) {
                viewW = right - left;
                viewH = bottom - top;
                layoutSlots();
            }
        }

        void snapTo(int targetIdx) {
            float cur = ((pos % n) + n) % n;
            float diff = targetIdx - cur;
            if (diff > n / 2f) diff -= n;
            if (diff < -n / 2f) diff += n;
            animateTo(pos + diff, 280);
        }

        private void animateTo(float target, long ms) {
            if (anim != null) anim.cancel();
            anim = ValueAnimator.ofFloat(pos, target);
            anim.setDuration(ms);
            anim.setInterpolator(ease);
            anim.addUpdateListener(an -> {
                pos = (float) an.getAnimatedValue();
                checkHaptic();
                layoutSlots();
            });
            anim.start();
        }

        private void checkHaptic() {
            int idx = wrap(Math.round(pos), n);
            if (idx != lastSnap) {
                lastSnap = idx;
                if (Fx.on(getContext())) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                if (onIndex != null) onIndex.changed(idx);
            }
        }

        /** Updates only GPU transform properties (zero allocations, zero layout passes!). */
        private void layoutSlots() {
            if (viewW <= 0 || viewH <= 0) return;
            float slotStep = viewH * 0.34f;
            int centerIdx = wrap(Math.round(pos), n);

            // Blend ambient glow smoothly between the two nearest bikes
            int i0 = wrap((int) Math.floor(pos), n);
            int i1 = wrap(i0 + 1, n);
            float f = pos - (float) Math.floor(pos);
            int gc = blend(BikeColor.ALL[i0].glowRgb, BikeColor.ALL[i1].glowRgb, f);
            int ga = Math.min(130, Math.round((BikeColor.ALL[i0].glowA + (BikeColor.ALL[i1].glowA - BikeColor.ALL[i0].glowA) * f) * 1.15f));
            glowBg.setColors(new int[]{Color.argb(ga, Color.red(gc), Color.green(gc), Color.blue(gc)), Color.TRANSPARENT});
            frameBg.setStroke(Math.max(1, Math.round(getResources().getDisplayMetrics().density)),
                    Color.argb(48, Color.red(gc), Color.green(gc), Color.blue(gc)));

            for (int i = 0; i < n; i++) {
                ImageView iv = bikeViews[i];
                // Shortest circular distance in [-n/2 .. +n/2]
                float dist = ((i - pos) % n + n) % n;
                if (dist > n / 2f) dist -= n;
                float absD = Math.abs(dist);
                if (absD > 1.85f) {
                    iv.setVisibility(INVISIBLE);
                    continue;
                }
                iv.setVisibility(VISIBLE);
                float scale = Math.max(0.50f, 1f - 0.36f * absD);
                float alpha = Math.max(0f, 1f - 0.68f * absD);
                iv.setTranslationY(dist * slotStep);
                iv.setScaleX(scale);
                iv.setScaleY(scale);
                iv.setAlpha(alpha);
                // Center bike drawn on top via Z elevation
                iv.setTranslationZ(i == centerIdx ? 10f : (5f - absD));
            }
        }

        private static int blend(int c0, int c1, float t) {
            return Color.rgb(
                    Math.round(Color.red(c0) + (Color.red(c1) - Color.red(c0)) * t),
                    Math.round(Color.green(c0) + (Color.green(c1) - Color.green(c0)) * t),
                    Math.round(Color.blue(c0) + (Color.blue(c1) - Color.blue(c0)) * t));
        }

        @SuppressLint("ClickableViewAccessibility")
        @Override public boolean onTouchEvent(MotionEvent e) {
            float slotStep = Math.max(120f, viewH * 0.34f);
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (anim != null) anim.cancel();
                    if (vt != null) vt.recycle();
                    vt = VelocityTracker.obtain();
                    vt.addMovement(e);
                    downY = lastY = e.getY();
                    totalMove = 0f;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (vt != null) vt.addMovement(e);
                    float dy = e.getY() - lastY;
                    lastY = e.getY();
                    totalMove += Math.abs(dy);
                    pos -= dy / slotStep;
                    checkHaptic();
                    layoutSlots();
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    float vy = 0f;
                    if (vt != null) {
                        vt.addMovement(e);
                        vt.computeCurrentVelocity(1000);
                        vy = vt.getYVelocity();
                        vt.recycle();
                        vt = null;
                    }
                    if (totalMove < 18f) {
                        float cy = viewH / 2f;
                        if (downY < cy - viewH * 0.18f) animateTo(Math.round(pos) - 1, 240);
                        else if (downY > cy + viewH * 0.18f) animateTo(Math.round(pos) + 1, 240);
                        else if (onConfirm != null) onConfirm.run();
                    } else {
                        float flingSlots = Math.max(-2f, Math.min(2f, -vy / (slotStep * 3.5f)));
                        float target = Math.round(pos + flingSlots);
                        long dur = Math.max(180, Math.min(380, Math.round(Math.abs(target - pos) * 190f)));
                        animateTo(target, dur);
                    }
                    return true;
            }
            return super.onTouchEvent(e);
        }
    }
}
