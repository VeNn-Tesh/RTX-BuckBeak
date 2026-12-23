package dev.sage.rtxmirror;

import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.animation.DecelerateInterpolator;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Full-screen vertical drum/carousel picker for the 5 official TVS Apache RTX 300 colors.
 * Full crisp bike in the center with a matching ambient spotlight glow, smaller faded
 * previous/next bikes peeking above and below, smooth touch scroll + fling + snap + haptics.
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
        pickBtn.setTextColor(Color.WHITE);

        final View[] dotViews = new View[BikeColor.ALL.length];
        final Runnable updateLabels = () -> {
            BikeColor.Opt opt = BikeColor.ALL[selected[0]];
            nameTv.setText(opt.name);
            pickBtn.setText(firstRun ? ("Ride with " + opt.name) : ("Use " + opt.name));
            pickBtn.setTextColor(opt.accentText);
            GradientDrawable pbg = new GradientDrawable();
            pbg.setCornerRadius(d(dp, 26));
            pbg.setColor(opt.accent);
            pbg.setStroke(d(dp, 1), Color.argb(90, 255, 255, 255));
            pickBtn.setBackground(pbg);
            for (int i = 0; i < dotViews.length; i++) {
                boolean active = (i == selected[0]);
                GradientDrawable db = new GradientDrawable();
                db.setShape(GradientDrawable.OVAL);
                db.setColor(BikeColor.ALL[i].swatch);
                db.setStroke(d(dp, active ? 2 : 1), active ? Color.WHITE : Color.argb(80, 255, 255, 255));
                dotViews[i].setBackground(db);
                int sz = d(dp, active ? 16 : 10);
                LinearLayout.LayoutParams dlp = (LinearLayout.LayoutParams) dotViews[i].getLayoutParams();
                dlp.width = sz; dlp.height = sz;
                dotViews[i].setLayoutParams(dlp);
            }
        };

        CarouselView carousel = new CarouselView(a, initIdx, idx -> {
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

        for (int i = 0; i < BikeColor.ALL.length; i++) {
            final int fi = i;
            View dv = new View(a);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(d(dp, 10), d(dp, 10));
            dlp.leftMargin = d(dp, 6); dlp.rightMargin = d(dp, 6);
            dv.setOnClickListener(v -> carousel.snapTo(fi));
            dotViews[i] = dv;
            dotsRow.addView(dv, dlp);
        }
        root.addView(nameTv);
        LinearLayout.LayoutParams dlrp = new LinearLayout.LayoutParams(-1, d(dp, 26));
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

    private static final class CarouselView extends View {
        interface OnIndex { void changed(int idx); }

        private final Bitmap[] bms = new Bitmap[BikeColor.ALL.length];
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final OnIndex onIndex;
        private final Runnable onConfirm;
        private float pos; // continuous index (can be any float; wraps modulo N)
        private int lastSnap;
        private float downY, lastY, totalMove;
        private VelocityTracker vt;
        private ValueAnimator anim;

        CarouselView(Context c, int initIdx, OnIndex onIndex, Runnable onConfirm) {
            super(c);
            this.onIndex = onIndex;
            this.onConfirm = onConfirm;
            this.pos = initIdx;
            this.lastSnap = initIdx;
            for (int i = 0; i < BikeColor.ALL.length; i++) {
                bms[i] = BikeColor.bitmap(c, BikeColor.ALL[i]);
            }
        }

        private static int wrap(int i, int n) { return ((i % n) + n) % n; }

        void snapTo(int targetIdx) {
            int n = BikeColor.ALL.length;
            float cur = ((pos % n) + n) % n;
            float diff = targetIdx - cur;
            if (diff > n / 2f) diff -= n;
            if (diff < -n / 2f) diff += n;
            animateTo(pos + diff);
        }

        private void animateTo(float target) {
            if (anim != null) anim.cancel();
            anim = ValueAnimator.ofFloat(pos, target);
            anim.setDuration(300);
            anim.setInterpolator(new DecelerateInterpolator(1.8f));
            anim.addUpdateListener(an -> {
                pos = (float) an.getAnimatedValue();
                checkHaptic();
                invalidate();
            });
            anim.start();
        }

        private void checkHaptic() {
            int idx = wrap(Math.round(pos), BikeColor.ALL.length);
            if (idx != lastSnap) {
                lastSnap = idx;
                if (Fx.on(getContext())) Fx.buzz(this);
                if (onIndex != null) onIndex.changed(idx);
            }
        }

        @Override protected void onDraw(Canvas cv) {
            int W = getWidth(), H = getHeight();
            int n = BikeColor.ALL.length;
            float cy = H / 2f;
            float slotStep = H * 0.34f; // distance from center to top/bottom peeking bikes

            // Ambient spotlight glow blended across nearest two colors
            int i0 = wrap((int) Math.floor(pos), n);
            int i1 = wrap(i0 + 1, n);
            float f = pos - (float) Math.floor(pos);
            int gc = blend(BikeColor.ALL[i0].glowRgb, BikeColor.ALL[i1].glowRgb, f);
            int ga = Math.round((BikeColor.ALL[i0].glowA + (BikeColor.ALL[i1].glowA - BikeColor.ALL[i0].glowA) * f) * 1.15f);
            p.setStyle(Paint.Style.FILL);
            p.setShader(new RadialGradient(W / 2f, cy, Math.min(W, H) * 0.46f,
                    Color.argb(Math.min(135, ga), Color.red(gc), Color.green(gc), Color.blue(gc)),
                    Color.TRANSPARENT, Shader.TileMode.CLAMP));
            cv.drawRect(0, 0, W, H, p);
            p.setShader(null);

            // Subtle selection bracket frame around center slot
            float frameW = W * 0.90f, frameH = H * 0.42f;
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(getResources().getDisplayMetrics().density);
            p.setColor(Color.argb(42, Color.red(gc), Color.green(gc), Color.blue(gc)));
            cv.drawRoundRect(new RectF((W - frameW) / 2f, cy - frameH / 2f, (W + frameW) / 2f, cy + frameH / 2f), 28, 28, p);
            p.setStyle(Paint.Style.FILL);

            // Draw slots back-to-front so center bike always sits crisply on top
            int centerRound = Math.round(pos);
            int[] offsets = {-2, 2, -1, 1, 0};
            p.setFilterBitmap(true);
            for (int off : offsets) {
                int slotIdx = centerRound + off;
                float dist = slotIdx - pos; // 0 = center, -1 = above, +1 = below
                float absD = Math.abs(dist);
                if (absD > 1.85f) continue;

                Bitmap bm = bms[wrap(slotIdx, n)];
                if (bm == null) continue;

                float scale = Math.max(0.50f, 1f - 0.36f * absD);
                float alpha = Math.max(0f, 1f - 0.68f * absD);
                float yCenter = cy + dist * slotStep;
                float bw = W * 0.80f * scale;
                float bh = bw * bm.getHeight() / bm.getWidth();

                // Soft floor shadow under each bike
                float sy = yCenter + bh * 0.44f;
                p.setShader(new RadialGradient(W / 2f, sy, bw * 0.46f,
                        Color.argb(Math.round(alpha * 120f), 0, 0, 0), Color.TRANSPARENT, Shader.TileMode.CLAMP));
                cv.save();
                cv.scale(1f, 0.16f, W / 2f, sy);
                cv.drawCircle(W / 2f, sy, bw * 0.46f, p);
                cv.restore();
                p.setShader(null);

                p.setAlpha(Math.round(alpha * 255f));
                cv.drawBitmap(bm, null, new RectF((W - bw) / 2f, yCenter - bh / 2f, (W + bw) / 2f, yCenter + bh / 2f), p);
            }
            p.setAlpha(255);
        }

        private static int blend(int c0, int c1, float t) {
            return Color.rgb(
                    Math.round(Color.red(c0) + (Color.red(c1) - Color.red(c0)) * t),
                    Math.round(Color.green(c0) + (Color.green(c1) - Color.green(c0)) * t),
                    Math.round(Color.blue(c0) + (Color.blue(c1) - Color.blue(c0)) * t));
        }

        @SuppressLint("ClickableViewAccessibility")
        @Override public boolean onTouchEvent(MotionEvent e) {
            float slotStep = Math.max(120f, getHeight() * 0.34f);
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
                    invalidate();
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
                        // Tap: top bike scrolls down, bottom bike scrolls up, center bike confirms!
                        float cy = getHeight() / 2f;
                        if (downY < cy - getHeight() * 0.18f) animateTo(Math.round(pos) - 1);
                        else if (downY > cy + getHeight() * 0.18f) animateTo(Math.round(pos) + 1);
                        else if (onConfirm != null) onConfirm.run();
                    } else {
                        float flingSlots = Math.max(-2f, Math.min(2f, -vy / (slotStep * 3.8f)));
                        animateTo(Math.round(pos + flingSlots));
                    }
                    return true;
            }
            return super.onTouchEvent(e);
        }
    }
}
