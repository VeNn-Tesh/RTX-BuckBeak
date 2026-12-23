package dev.sage.rtxmirror;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;

/**
 * The "Pulse" bike dashboard. Draws the rider's chosen RTX 300 color cutout over a
 * color-matched studio spotlight with smooth cross-fade transitions, a fuel column on
 * the left, photorealistic tread-lit glowing red tyres when PSI is low, crisp vital chips,
 * and a tactile press-and-hold ring gesture to spin bike colors.
 */
public final class PulseView extends View {

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint txt = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final Typeface mono = Typeface.create("monospace", Typeface.BOLD);

    private BikeColor.Opt curOpt;
    private Bitmap bike, prevBike;
    private int prevGlowRgb, prevGlowA;
    private float transF = 1f; // 0..1 cross-fade progress from prevBike -> bike
    private ValueAnimator transAnim;

    private Bitmap rearGlow, frontGlow;
    private float fuelPct = 50f;
    private int frontPsi = 32, rearPsi = 32, lowPsi = 27;
    private float engineC = 84f;
    private float batt = 14.4f;
    private int rangeKm = 218;

    // Tactile press-and-hold state
    private Runnable onColorHold;
    private float holdProgress; // 0..1 while finger held on bike
    private float holdDownX, holdDownY;
    private boolean holdActive, holdFired;
    private ValueAnimator holdAnim;
    private final Runnable startHoldRunnable = this::beginHoldVisual;

    private static final int RED = Color.rgb(255, 65, 51);
    private static final int DIM = Color.rgb(140, 147, 157);
    private static final int FAINT = Color.rgb(86, 92, 102);
    private static final int WHITE = Color.rgb(244, 246, 248);
    private static final int CHIPBG = Color.argb(180, 12, 14, 18);
    private static final int CHIPLINE = Color.rgb(35, 39, 46);

    public PulseView(Context c) { super(c); init(c); }
    public PulseView(Context c, AttributeSet a) { super(c, a); init(c); }

    private void init(Context c) {
        curOpt = BikeColor.current(c);
        bike = BikeColor.bitmap(c, curOpt);
        prevGlowRgb = curOpt.glowRgb;
        prevGlowA = curOpt.glowA;
        rearGlow = BikeColor.rearGlow(c);
        frontGlow = BikeColor.frontGlow(c);
        setWillNotDraw(false);
    }

    public void setOnColorHoldListener(Runnable cb) {
        this.onColorHold = cb;
    }

    private void beginHoldVisual() {
        if (!holdActive || holdFired) return;
        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
        if (Fx.on(getContext())) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        if (holdAnim != null) holdAnim.cancel();
        holdAnim = ValueAnimator.ofFloat(0f, 1f);
        holdAnim.setDuration(460);
        holdAnim.setInterpolator(new DecelerateInterpolator(1.2f));
        holdAnim.addUpdateListener(an -> {
            if (!holdActive) return;
            holdProgress = (float) an.getAnimatedValue();
            invalidate();
            if (holdProgress >= 1f && !holdFired) {
                holdFired = true;
                holdActive = false;
                if (Fx.on(getContext())) {
                    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                }
                holdProgress = 0f;
                invalidate();
                if (onColorHold != null) onColorHold.run();
            }
        });
        holdAnim.start();
    }

    private void cancelHold() {
        removeCallbacks(startHoldRunnable);
        holdActive = false;
        if (holdAnim != null) holdAnim.cancel();
        if (holdProgress > 0f) {
            holdProgress = 0f;
            invalidate();
        }
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (onColorHold == null) return super.onTouchEvent(e);
        int slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                holdDownX = e.getX();
                holdDownY = e.getY();
                holdActive = true;
                holdFired = false;
                holdProgress = 0f;
                postDelayed(startHoldRunnable, 90);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (holdActive && Math.hypot(e.getX() - holdDownX, e.getY() - holdDownY) > slop * 1.4f) {
                    cancelHold();
                }
                return holdActive;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                cancelHold();
                return true;
        }
        return super.onTouchEvent(e);
    }

    /** Switches the displayed bike color with a smooth cross-dissolve and spotlight shift. */
    public void setBikeColor(BikeColor.Opt opt, boolean animate) {
        if (opt == null || (curOpt != null && curOpt.id.equals(opt.id) && bike != null)) return;
        if (transAnim != null) transAnim.cancel();
        Bitmap nextBm = BikeColor.bitmap(getContext(), opt);
        if (animate && bike != null && nextBm != null) {
            prevBike = bike;
            prevGlowRgb = curOpt != null ? curOpt.glowRgb : opt.glowRgb;
            prevGlowA = curOpt != null ? curOpt.glowA : opt.glowA;
            curOpt = opt;
            bike = nextBm;
            transF = 0f;
            transAnim = ValueAnimator.ofFloat(0f, 1f);
            transAnim.setDuration(420);
            transAnim.setInterpolator(new DecelerateInterpolator(1.6f));
            transAnim.addUpdateListener(an -> {
                transF = (float) an.getAnimatedValue();
                if (transF >= 1f) prevBike = null;
                invalidate();
            });
            transAnim.start();
        } else {
            curOpt = opt;
            bike = nextBm;
            prevBike = null;
            prevGlowRgb = opt.glowRgb;
            prevGlowA = opt.glowA;
            transF = 1f;
            invalidate();
        }
    }

    public void setVitals(float fuelPct, int frontPsi, int rearPsi, int lowPsi,
                          float engineC, float batt, int rangeKm) {
        this.fuelPct = fuelPct; this.frontPsi = frontPsi; this.rearPsi = rearPsi;
        this.lowPsi = lowPsi; this.engineC = engineC; this.batt = batt; this.rangeKm = rangeKm;
        invalidate();
    }

    @Override protected void onMeasure(int wSpec, int hSpec) {
        int w = MeasureSpec.getSize(wSpec);
        int h = (int) (w * 0.66f);
        setMeasuredDimension(w, h);
    }

    private static int blendColor(int c0, int c1, float t) {
        int r0 = Color.red(c0), g0 = Color.green(c0), b0 = Color.blue(c0);
        int r1 = Color.red(c1), g1 = Color.green(c1), b1 = Color.blue(c1);
        return Color.rgb(
                Math.round(r0 + (r1 - r0) * t),
                Math.round(g0 + (g1 - g0) * t),
                Math.round(b0 + (b1 - b0) * t));
    }

    @Override protected void onDraw(Canvas cv) {
        int W = getWidth(), H = getHeight();
        float d = W / 360f;

        // --- Color-matched studio spotlight behind the bike (smoothly interpolated on switch) ---
        int gCol = curOpt == null ? Color.rgb(130, 152, 185) : blendColor(prevGlowRgb, curOpt.glowRgb, transF);
        int gA = curOpt == null ? 72 : Math.round(prevGlowA + (curOpt.glowA - prevGlowA) * transF);
        p.setStyle(Paint.Style.FILL);
        p.setShader(new RadialGradient(W * 0.50f, H * 0.52f, W * 0.48f,
                Color.argb(gA, Color.red(gCol), Color.green(gCol), Color.blue(gCol)),
                Color.argb(0, Color.red(gCol), Color.green(gCol), Color.blue(gCol)),
                Shader.TileMode.CLAMP));
        cv.drawRect(0, 0, W, H, p);
        p.setShader(null);

        // --- Bike, centred, leaving top room for chips and bottom strip for PSI ---
        if (bike != null) {
            float bw = W * 0.74f;
            float bh = bw * bike.getHeight() / bike.getWidth();
            float topPad = 14 * d, bottomStrip = 24 * d;
            float bx = (W - bw) / 2f;
            float avail = H - topPad - bottomStrip;
            float by = topPad + (avail - bh) / 2f;

            // Grounded soft floor shadow under the bike & tyres
            float sy = by + bh * 0.94f;
            p.setShader(new RadialGradient(W * 0.50f, sy, bw * 0.48f,
                    Color.argb(145, 0, 0, 0), Color.argb(0, 0, 0, 0), Shader.TileMode.CLAMP));
            cv.save();
            cv.scale(1f, 0.16f, W * 0.50f, sy);
            cv.drawCircle(W * 0.50f, sy, bw * 0.48f, p);
            cv.restore();
            p.setShader(null);
            p.setColor(Color.argb(115, 0, 0, 0));
            r.set(bx + bw * 0.06f, sy - 4 * d, bx + bw * 0.28f, sy + 5 * d);
            cv.drawOval(r, p);
            r.set(bx + bw * 0.71f, sy - 4 * d, bx + bw * 0.93f, sy + 5 * d);
            cv.drawOval(r, p);

            p.setFilterBitmap(true);
            float holdScale = 1f - 0.045f * Math.min(1f, holdProgress * 2.2f);
            cv.save();
            cv.scale(holdScale, holdScale, W / 2f, by + bh * 0.55f);
            r.set(bx, by, bx + bw, by + bh);
            if (prevBike != null && transF < 1f) {
                float oldShift = -14f * d * transF;
                float newShift = 14f * d * (1f - transF);
                p.setAlpha(Math.round((1f - transF) * 255f));
                cv.drawBitmap(prevBike, null, new RectF(bx + oldShift, by, bx + bw + oldShift, by + bh), p);
                p.setAlpha(Math.round(transF * 255f));
                cv.drawBitmap(bike, null, new RectF(bx + newShift, by, bx + bw + newShift, by + bh), p);
                p.setAlpha(255);
            } else {
                p.setAlpha(255);
                cv.drawBitmap(bike, null, r, p);
            }

            // Photorealistic pulsing red tyre tread glow when pressure is low
            boolean rLow = rearPsi < lowPsi;
            boolean fLow = frontPsi < lowPsi;
            if (rLow || fLow) {
                float pulse = (float) (0.42 + 0.58 * (0.5 + 0.5 * Math.sin(SystemClock.uptimeMillis() / 220.0)));
                int glowAlpha = Math.round(pulse * 255f);
                p.setAlpha(glowAlpha);
                if (rLow) {
                    if (rearGlow != null) cv.drawBitmap(rearGlow, null, r, p);
                    else tyreGlowFallback(cv, bx + bw * 0.17f, by + bh * 0.80f, 32 * d, pulse);
                }
                if (fLow) {
                    if (frontGlow != null) cv.drawBitmap(frontGlow, null, r, p);
                    else tyreGlowFallback(cv, bx + bw * 0.82f, by + bh * 0.80f, 32 * d, pulse);
                }
                p.setAlpha(255);
                postInvalidateOnAnimation();
            }
            cv.restore();

            // Tactile circular hold-progress ring while pressing and holding the bike
            if (holdProgress > 0.02f) {
                int ringCol = curOpt == null ? Color.WHITE : curOpt.accentHi;
                float rcx = W / 2f, rcy = by + bh * 0.50f, rad = 34f * d;
                RectF arc = new RectF(rcx - rad, rcy - rad, rcx + rad, rcy + rad);
                p.setStyle(Paint.Style.FILL);
                p.setColor(Color.argb(150, 10, 12, 16));
                cv.drawCircle(rcx, rcy, rad + 4f * d, p);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(4f * d);
                p.setColor(Color.argb(55, 255, 255, 255));
                cv.drawCircle(rcx, rcy, rad, p);
                p.setStrokeCap(Paint.Cap.ROUND);
                p.setColor(ringCol);
                cv.drawArc(arc, -90f, 360f * holdProgress, false, p);
                p.setStyle(Paint.Style.FILL);
                txt.setTypeface(mono); txt.setTextAlign(Paint.Align.CENTER);
                txt.setTextSize(8.5f * d); txt.setColor(Color.WHITE);
                cv.drawText("COLOR", rcx, rcy + 3f * d, txt);
            }

            // PSI under each wheel
            float psiY = by + bh + 15 * d;
            drawPsi(cv, bx + bw * 0.17f, psiY, rearPsi, d);
            drawPsi(cv, bx + bw * 0.82f, psiY, frontPsi, d);
        }

        // --- fuel column at far left ---
        float fx = 4 * d, fy0 = H * 0.16f, fh = H * 0.52f, fw = 26 * d;
        r.set(fx, fy0, fx + fw, fy0 + fh);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(110, 0, 0, 0));
        cv.drawRoundRect(r, 9 * d, 9 * d, p);
        int healthyFuel = curOpt == null ? Color.rgb(61, 123, 255) : curOpt.accentHi;
        int fuelCol = fuelPct > 50 ? healthyFuel : (fuelPct > 20 ? Color.rgb(232, 168, 31) : RED);
        float lvl = Math.max(0.03f, Math.min(1f, fuelPct / 100f));
        float ly = fy0 + fh * (1 - lvl);
        r.set(fx, ly, fx + fw, fy0 + fh);
        p.setColor(fuelCol);
        cv.drawRoundRect(r, 9 * d, 9 * d, p);
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1 * d);
        p.setColor(Color.argb(40, 255, 255, 255));
        r.set(fx, fy0, fx + fw, fy0 + fh);
        cv.drawRoundRect(r, 9 * d, 9 * d, p);
        p.setStyle(Paint.Style.FILL);
        txt.setTypeface(mono); txt.setTextAlign(Paint.Align.CENTER);
        txt.setColor(Color.rgb(6, 18, 28)); txt.setTextSize(11 * d);
        cv.drawText(((int) fuelPct) + "%", fx + fw / 2f, ly + 13 * d, txt);

        // --- chips ---
        chip(cv, 12 * d, 10 * d, false, engineInt() + "°C", "engine", WHITE);
        chip(cv, W - 12 * d, 10 * d, true, fmt1(batt) + "V", "battery", WHITE);
        rangeChip(cv, W * 0.45f, 6 * d);
    }

    private int engineInt() { return Math.round(engineC); }

    private void drawPsi(Canvas cv, float cx, float y, int psi, float d) {
        boolean unknown = psi >= 900;
        boolean low = !unknown && psi < lowPsi;
        txt.setTypeface(mono); txt.setTextAlign(Paint.Align.CENTER);
        txt.setTextSize(16 * d); txt.setColor(unknown ? FAINT : (low ? RED : WHITE));
        cv.drawText(unknown ? "--" : String.valueOf(psi), cx, y, txt);
        txt.setTextSize(8 * d); txt.setColor(DIM);
        cv.drawText("psi", cx, y + 11 * d, txt);
    }

    private void tyreGlowFallback(Canvas cv, float cx, float cy, float rad, float pulse) {
        int alpha = Math.round(200 * pulse);
        p.setShader(new RadialGradient(cx, cy, rad, Color.argb(alpha, 255, 65, 51),
                Color.argb(0, 255, 65, 51), Shader.TileMode.CLAMP));
        cv.drawCircle(cx, cy, rad, p);
        p.setShader(null);
    }

    private void chip(Canvas cv, float ax, float ay, boolean rightAlign, String big, String small, int col) {
        float d = getWidth() / 360f;
        txt.setTypeface(mono); txt.setTextAlign(Paint.Align.LEFT);
        txt.setTextSize(14 * d); float bigW = txt.measureText(big);
        txt.setTextSize(9 * d); float smallW = txt.measureText(small);
        float padX = 10 * d, gap = 6 * d;
        float w = padX * 2 + bigW + gap + smallW, h = 26 * d;
        float x = rightAlign ? ax - w : ax;
        r.set(x, ay, x + w, ay + h);
        p.setStyle(Paint.Style.FILL); p.setColor(CHIPBG);
        cv.drawRoundRect(r, 11 * d, 11 * d, p);
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1 * d); p.setColor(CHIPLINE);
        cv.drawRoundRect(r, 11 * d, 11 * d, p);
        p.setStyle(Paint.Style.FILL);
        txt.setTextSize(14 * d); txt.setColor(col);
        cv.drawText(big, x + padX, ay + h / 2f + 5 * d, txt);
        txt.setTextSize(9 * d); txt.setColor(DIM);
        cv.drawText(small, x + padX + bigW + gap, ay + h / 2f + 4 * d, txt);
    }

    private void rangeChip(Canvas cv, float cx, float topY) {
        float d = getWidth() / 360f;
        String big = rangeKm > 0 ? String.valueOf(rangeKm) : "--";
        String small = "km range";
        txt.setTypeface(mono); txt.setTextAlign(Paint.Align.LEFT);
        txt.setTextSize(12 * d); float bw = txt.measureText(big);
        txt.setTextSize(8 * d); float sw = txt.measureText(small);
        float padX = 8 * d, gap = 4 * d;
        float w = padX * 2 + bw + gap + sw, h = 20 * d;
        r.set(cx - w / 2f, topY, cx + w / 2f, topY + h);
        p.setStyle(Paint.Style.FILL); p.setColor(CHIPBG);
        cv.drawRoundRect(r, 9 * d, 9 * d, p);
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1 * d); p.setColor(CHIPLINE);
        cv.drawRoundRect(r, 9 * d, 9 * d, p);
        p.setStyle(Paint.Style.FILL);
        txt.setTextSize(12 * d); txt.setColor(WHITE);
        cv.drawText(big, r.left + padX, topY + h / 2f + 4 * d, txt);
        txt.setTextSize(8 * d); txt.setColor(DIM);
        cv.drawText(small, r.left + padX + bw + gap, topY + h / 2f + 3 * d, txt);
    }

    private static String fmt1(float v) {
        return v <= 0 ? "--" : String.format(java.util.Locale.US, "%.1f", v);
    }
}
