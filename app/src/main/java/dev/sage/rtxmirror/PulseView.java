package dev.sage.rtxmirror;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.View;

import java.io.InputStream;

/**
 * The "Pulse" bike dashboard. Draws BuckBeak's cut-out on the card background and
 * paints the live vitals around it: a fuel column at the rear (colour by level),
 * a red glow on a low tyre's rubber (blinking), and small chips for engine temp,
 * battery and range. Nothing overlaps the bike except the tyre glow, which is the alert.
 */
public final class PulseView extends View {

    private static Bitmap bikeCache;

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint txt = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final Typeface mono = Typeface.create("monospace", Typeface.BOLD);

    private Bitmap bike;
    private float fuelPct = 50f;         // 0..100
    private int frontPsi = 32, rearPsi = 32, lowPsi = 27;
    private float engineC = 84f;
    private float batt = 14.4f;
    private int rangeKm = 218;

    private static final int RED = Color.rgb(255, 65, 51);
    private static final int GREEN = Color.rgb(54, 208, 122);
    private static final int DIM = Color.rgb(140, 147, 157);
    private static final int FAINT = Color.rgb(86, 92, 102);
    private static final int WHITE = Color.rgb(244, 246, 248);
    private static final int CHIPBG = Color.argb(180, 12, 14, 18);
    private static final int CHIPLINE = Color.rgb(35, 39, 46);

    public PulseView(Context c) { super(c); init(c); }
    public PulseView(Context c, AttributeSet a) { super(c, a); init(c); }

    private void init(Context c) {
        bike = loadBike(c);
        setWillNotDraw(false);
    }

    private static synchronized Bitmap loadBike(Context c) {
        if (bikeCache != null) return bikeCache;
        try {
            InputStream is = c.getAssets().open("bike.png");
            bikeCache = BitmapFactory.decodeStream(is);
            is.close();
        } catch (Exception e) { bikeCache = null; }
        return bikeCache;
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

    @Override protected void onDraw(Canvas cv) {
        int W = getWidth(), H = getHeight();
        float d = W / 360f; // scale factor vs a 360dp reference

        // --- subtle studio spotlight behind the bike so it pops off the card ---
        p.setStyle(Paint.Style.FILL);
        p.setShader(new RadialGradient(W * 0.50f, H * 0.52f, W * 0.46f,
                Color.argb(72, 130, 152, 185), Color.argb(0, 32, 38, 48), Shader.TileMode.CLAMP));
        cv.drawRect(0, 0, W, H, p);
        p.setShader(null);

        // --- bike, centred, leaving top room for chips and a bottom strip for PSI ---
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
            // Slightly darker contact shadows directly under rear and front tyres
            p.setColor(Color.argb(115, 0, 0, 0));
            r.set(bx + bw * 0.06f, sy - 4 * d, bx + bw * 0.28f, sy + 5 * d);
            cv.drawOval(r, p);
            r.set(bx + bw * 0.71f, sy - 4 * d, bx + bw * 0.93f, sy + 5 * d);
            cv.drawOval(r, p);

            p.setAlpha(255);
            p.setFilterBitmap(true);
            r.set(bx, by, bx + bw, by + bh);
            cv.drawBitmap(bike, null, r, p);

            // rear tyre glow when low (blinking)
            if (rearPsi < lowPsi) tyreGlow(cv, bx + bw * 0.17f, by + bh * 0.80f, 32 * d);
            if (frontPsi < lowPsi) tyreGlow(cv, bx + bw * 0.82f, by + bh * 0.80f, 32 * d);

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
        int fuelCol = fuelPct > 50 ? Color.rgb(61, 123, 255) : (fuelPct > 20 ? Color.rgb(232, 168, 31) : RED);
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
        // fuel % inside bar
        txt.setTypeface(mono); txt.setTextAlign(Paint.Align.CENTER);
        txt.setColor(Color.rgb(6, 18, 28)); txt.setTextSize(11 * d);
        cv.drawText(((int) fuelPct) + "%", fx + fw / 2f, ly + 13 * d, txt);

        // --- chips ---
        chip(cv, 12 * d, 10 * d, false, engineInt() + "°C", "engine", WHITE);                 // top-left
        chip(cv, W - 12 * d, 10 * d, true, fmt1(batt) + "V", "battery", WHITE);                 // top-right (right-aligned)
        rangeChip(cv, W * 0.45f, 6 * d);                                                        // above tank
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

    private void tyreGlow(Canvas cv, float cx, float cy, float rad) {
        float a = (float) (0.55 + 0.45 * Math.sin(System.currentTimeMillis() / 300.0)); // pulse
        int alpha = (int) (200 * a);
        p.setShader(new RadialGradient(cx, cy, rad, Color.argb(alpha, 255, 65, 51),
                Color.argb(0, 255, 65, 51), Shader.TileMode.CLAMP));
        cv.drawCircle(cx, cy, rad, p);
        p.setShader(null);
        postInvalidateOnAnimation();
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

    private void rangeChip(Canvas cv, float cx, float ay) {
        float d = getWidth() / 360f;
        String big = rangeKm + " km"; String small = "range";
        txt.setTypeface(mono); txt.setTextAlign(Paint.Align.CENTER);
        txt.setTextSize(14 * d); float w = txt.measureText(big) + 24 * d;
        float h = 30 * d, x = cx - w / 2f;
        r.set(x, ay, x + w, ay + h);
        p.setStyle(Paint.Style.FILL); p.setColor(CHIPBG);
        cv.drawRoundRect(r, 9 * d, 9 * d, p);
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1 * d); p.setColor(CHIPLINE);
        cv.drawRoundRect(r, 9 * d, 9 * d, p);
        p.setStyle(Paint.Style.FILL);
        txt.setTextSize(13 * d); txt.setColor(WHITE);
        cv.drawText(big, cx, ay + 14 * d, txt);
        txt.setTextSize(8 * d); txt.setColor(DIM);
        cv.drawText(small, cx, ay + 25 * d, txt);
        // down arrow toward the tank
        txt.setTextSize(13 * d); txt.setColor(FAINT);
        cv.drawText("\u25be", cx, ay + h + 11 * d, txt);
    }

    private static String fmt1(float v) { return String.valueOf(Math.round(v * 10) / 10f); }
}
