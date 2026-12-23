package dev.sage.rtxmirror;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;

import java.io.InputStream;
import java.util.Locale;

/**
 * Live-drawn startup intro animations (416x320) played when Android Auto starts
 * streaming to the cluster (and previewable inside ClusterDemoDialog).
 * Pre-Flight Check uses the transparent RTX BuckBeak logo (assets/logo_buckbeak.png),
 * borderless dot-leader rows with live bike values and Alerts thresholds, green/yellow/red
 * status icons, and the Minimal Wipe split-shutter outro revealing the live map underneath.
 */
public final class ClusterIntro {
    private ClusterIntro() {}

    public static final int MODE_OFF = 0;
    public static final int MODE_SWEEP = 1;
    public static final int MODE_PREFLIGHT = 2;
    public static final int MODE_WIPE = 3;

    public static final String[] NAMES = {"Off", "Ignition Sweep", "Pre-Flight Check", "Minimal Wipe"};
    public static final long DURATION_MS = 5500L;

    public static final int W_PX = 416;
    public static final int H_PX = 320;

    private static final int ST_NONE = 0;
    private static final int ST_OK = 1;
    private static final int ST_WARN = 2;
    private static final int ST_CRIT = 3;

    private static final int COL_BG = Color.rgb(8, 10, 15);
    private static final int COL_OK = Color.rgb(34, 197, 94);
    private static final int COL_WARN = Color.rgb(250, 204, 21);
    private static final int COL_CRIT = Color.rgb(239, 68, 68);
    private static final int COL_BLUE = Color.rgb(59, 130, 246);

    private static volatile Bitmap cachedLogo;
    private static volatile boolean logoTried;

    private static Bitmap logo(Context c) {
        if (logoTried) return cachedLogo;
        if (c == null) return null;
        logoTried = true;
        try (InputStream in = c.getApplicationContext().getAssets().open("logo_buckbeak.png")) {
            cachedLogo = BitmapFactory.decodeStream(in);
        } catch (Throwable t) {
            cachedLogo = null;
        }
        return cachedLogo;
    }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("p", Context.MODE_PRIVATE);
    }

    public static int mode(Context c) {
        return c == null ? MODE_PREFLIGHT : sp(c).getInt("aa_intro_mode", MODE_PREFLIGHT);
    }

    public static void setMode(Context c, int m) {
        sp(c).edit().putInt("aa_intro_mode", m).apply();
    }

    public static Bitmap render(int mode, float t, Context c, boolean demoFallback) {
        Bitmap bm = Bitmap.createBitmap(W_PX, H_PX, Bitmap.Config.ARGB_8888);
        draw(new Canvas(bm), 0, 0, W_PX, H_PX, mode, t, c, demoFallback);
        return bm;
    }

    /** Draws frame at normalized progress t in [0..1] onto any Canvas. */
    public static void draw(Canvas cv, float x, float y, float w, float h,
                            int mode, float t, Context c, boolean demoFallback) {
        if (mode == MODE_OFF) return;
        t = Math.max(0f, Math.min(1f, t));
        float s = Math.min(w / 416f, h / 320f);

        cv.save();
        cv.translate(x, y);
        if (mode == MODE_SWEEP) {
            float fadeOut = t > 0.82f ? (1f - (t - 0.82f) / 0.18f) : 1f;
            cv.saveLayerAlpha(0, 0, w, h, Math.max(0, Math.min(255, Math.round(fadeOut * 255f))));
            drawSweep(cv, w, h, s, t, c);
            cv.restore();
        } else if (mode == MODE_PREFLIGHT) {
            drawPreflight(cv, w, h, s, t, c, demoFallback);
        } else {
            drawMinimalWipe(cv, w, h, s, t, c);
        }
        cv.restore();
    }

    // ---------------- Option 1: Ignition Sweep ----------------
    private static void drawSweep(Canvas cv, float w, float h, float s, float t, Context c) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0, 0, 0, h,
                Color.rgb(10, 12, 18), Color.rgb(4, 5, 8), Shader.TileMode.CLAMP));
        cv.drawRect(0, 0, w, h, p);
        p.setShader(null);

        float cx = w / 2f, cy = h * 0.52f;
        float rad = 114f * s;
        RectF arc = new RectF(cx - rad, cy - rad, cx + rad, cy + rad);

        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(9f * s);
        p.setColor(0x28FFFFFF);
        cv.drawArc(arc, 145f, 250f, false, p);

        float sweepFrac;
        if (t < 0.45f) sweepFrac = easeOut(t / 0.45f);
        else if (t < 0.78f) sweepFrac = 1f - easeInOut((t - 0.45f) / 0.33f);
        else sweepFrac = 0f;

        if (sweepFrac > 0.01f) {
            int col = sweepFrac > 0.78f ? COL_CRIT : (sweepFrac > 0.55f ? COL_WARN : COL_OK);
            p.setStrokeWidth(18f * s);
            p.setColor(Color.argb(65, Color.red(col), Color.green(col), Color.blue(col)));
            cv.drawArc(arc, 145f, 250f * sweepFrac, false, p);
            p.setStrokeWidth(9f * s);
            p.setColor(col);
            cv.drawArc(arc, 145f, 250f * sweepFrac, false, p);
        }

        int ta = Math.round(easeOut(Math.min(1f, t / 0.28f)) * 255f);
        drawBrandOrLogoCenter(cv, cx, cy, w * 0.72f, s, ta, c);

        if (t > 0.72f) {
            float hf = (t - 0.72f) / 0.28f;
            float hw = w * easeOut(hf);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(3f * s);
            p.setColor(Color.argb(Math.round((1f - hf * 0.5f) * 230), 59, 130, 246));
            cv.drawLine(cx - hw / 2f, h - 22f * s, cx + hw / 2f, h - 22f * s, p);
        }
    }

    // ---------------- Option 2: Pre-Flight Bike Check (with Logo + Split-Shutter Outro) ----------------
    private static void drawPreflight(Canvas cv, float w, float h, float s, float t, Context c, boolean demoFallback) {
        // Minimal Wipe split-shutter outro: snappy ~0.77 s split at the end of the 5.5 s hold
        float open = t > 0.86f ? easeInOut((t - 0.86f) / 0.14f) : 0f;
        float contentFade = 1f - Math.min(1f, open * 1.15f);

        if (open <= 0.001f) {
            drawPreflightContent(cv, w, h, s, t, c, demoFallback, 1f);
        } else {
            // Left half splits outward to the left
            float shift = (w / 2f) * open;
            float mid = w / 2f;

            cv.save();
            cv.clipRect(0, 0, Math.max(0f, mid - shift), h);
            cv.translate(-shift, 0);
            drawPreflightContent(cv, w, h, s, t, c, demoFallback, contentFade);
            cv.restore();

            // Right half splits outward to the right
            cv.save();
            cv.clipRect(Math.min(w, mid + shift), 0, w, h);
            cv.translate(shift, 0);
            drawPreflightContent(cv, w, h, s, t, c, demoFallback, contentFade);
            cv.restore();

            // Crisp glowing red/blue seam along the two opening shutter edges
            if (open < 0.98f) {
                Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
                int ea = Math.round((1f - open * 0.65f) * 235f);
                edge.setStrokeWidth(2.5f * s);
                edge.setShader(new LinearGradient(0, 0, 0, h,
                        Color.argb(ea, 228, 38, 43), Color.argb(ea, 56, 189, 248), Shader.TileMode.CLAMP));
                float lx = mid - shift, rx = mid + shift;
                cv.drawLine(lx, 0, lx, h, edge);
                cv.drawLine(rx, 0, rx, h, edge);
            }
        }
    }

    private static void drawPreflightContent(Canvas cv, float w, float h, float s, float t,
                                             Context c, boolean demoFallback, float alphaMul) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(COL_BG);
        cv.drawRect(0, 0, w, h, p);

        // Soft radial studio glow behind the logo so dark-edged wings & chrome pop cleanly
        float glowA = easeOut(Math.min(1f, t / 0.14f)) * alphaMul;
        p.setShader(new RadialGradient(w / 2f, 62f * s, w * 0.50f,
                new int[]{
                        Color.argb(Math.round(58 * glowA), 56, 189, 248),
                        Color.argb(Math.round(24 * glowA), 24, 92, 214),
                        Color.TRANSPARENT
                },
                new float[]{0f, 0.52f, 1f}, Shader.TileMode.CLAMP));
        cv.drawRect(0, 0, w, h * 0.52f, p);
        p.setShader(null);

        // Top logo (RTX BuckBeak — by VeNn!)
        float logoIn = easeOut(Math.min(1f, t / 0.12f));
        int logoAlpha = Math.round(logoIn * alphaMul * 255f);
        float logoScale = 0.94f + 0.06f * logoIn;
        Bitmap bm = logo(c);
        if (bm != null) {
            float targetW = (w - 30f * s) * logoScale;
            float targetH = targetW * (bm.getHeight() / (float) bm.getWidth());
            float lx = (w - targetW) / 2f;
            float ly = 14f * s + (1f - logoIn) * 6f * s;
            // Subtle bottom-weighted dark halo wasn't needed; crisp bilinear draw with full tint
            p.setFilterBitmap(true);
            p.setAlpha(logoAlpha);
            cv.drawBitmap(bm, null, new RectF(lx, ly, lx + targetW, ly + targetH), p);
            p.setAlpha(255);
        } else {
            drawBrandCenter(cv, w / 2f, 60f * s, s * 0.85f, logoAlpha);
        }

        // Sleek gradient hairline under logo
        float divY = 122f * s;
        float divHalf = (w - 44f * s) * 0.5f * easeOut(Math.min(1f, t / 0.14f));
        p.setStrokeWidth(1.5f * s);
        p.setShader(new LinearGradient(w / 2f - divHalf, divY, w / 2f + divHalf, divY,
                Color.argb(Math.round(alphaMul * 220), 228, 38, 43),
                Color.argb(Math.round(alphaMul * 220), 56, 189, 248),
                Shader.TileMode.CLAMP));
        cv.drawLine(w / 2f - divHalf, divY, w / 2f + divHalf, divY, p);
        p.setShader(null);

        // Live telemetry + exact Settings/Alerts thresholds
        SharedPreferences prefs = c == null ? null : sp(c);
        boolean live = Bike.fresh();

        // 1. ODO + Service reminder threshold (Settings -> Service reminder)
        double odoVal = (live && Bike.odoRawKm > 0) ? Bike.odoRawKm
                : (c != null ? DataLog.get(c).odoEstimate() : -1);
        String odoTxt;
        int odoSt;
        float svcAt = prefs == null ? 0f : prefs.getFloat("service_at", 0f);
        if (odoVal > 0) {
            odoTxt = String.format(Locale.US, "%.1f km", odoVal);
            if (svcAt > 0) {
                double left = svcAt - odoVal;
                odoSt = left <= 0 ? ST_CRIT : (left <= 300 ? ST_WARN : ST_OK);
            } else {
                odoSt = ST_OK;
            }
        } else if (demoFallback) {
            odoTxt = "205.5 km";
            odoSt = ST_OK;
        } else {
            odoTxt = "--";
            odoSt = ST_NONE;
        }

        // 2. Fuel %
        int fuelVal = (live && Bike.fuelPct >= 0) ? Bike.fuelPct
                : (prefs != null ? prefs.getInt("snap_fuel", -1) : -1);
        String fuelTxt;
        int fuelSt;
        if (fuelVal >= 0) {
            fuelTxt = fuelVal + " %";
            fuelSt = fuelVal <= 15 ? ST_CRIT : (fuelVal < 25 ? ST_WARN : ST_OK);
        } else if (demoFallback) {
            fuelTxt = "88 %";
            fuelSt = ST_OK;
        } else {
            fuelTxt = "--";
            fuelSt = ST_NONE;
        }

        // 3. Range km (Alerts.FUEL_LOW_KM = 40)
        int rangeVal = (live && Bike.rangeKm > 0) ? Bike.rangeKm
                : (prefs != null ? prefs.getInt("snap_range", -1) : -1);
        String rangeTxt;
        int rangeSt;
        if (rangeVal > 0) {
            rangeTxt = rangeVal + " km";
            rangeSt = rangeVal < 20 ? ST_CRIT : (rangeVal < Alerts.FUEL_LOW_KM ? ST_WARN : ST_OK);
        } else if (demoFallback) {
            rangeTxt = "214 km";
            rangeSt = ST_OK;
        } else {
            rangeTxt = "--";
            rangeSt = ST_NONE;
        }

        // 4. Tyre pressure F/R (Settings -> Indicator and tyres -> tyre_low_psi)
        double tf = Bike.tyrePsi(0);
        if (tf <= 0 && prefs != null) tf = prefs.getFloat("snap_tf", -1f);
        double tr = Bike.tyrePsi(1);
        if (tr <= 0 && prefs != null) tr = prefs.getFloat("snap_tr", -1f);
        float lowPsi = prefs == null ? Alerts.TYRE_LOW_PSI : prefs.getFloat("tyre_low_psi", Alerts.TYRE_LOW_PSI);
        String tyreTxt;
        int tyreSt;
        if (tf > 0 || tr > 0) {
            String fs = tf > 0 ? String.format(Locale.US, "%.0f", tf) : "--";
            String rs = tr > 0 ? String.format(Locale.US, "%.0f", tr) : "--";
            tyreTxt = fs + "/" + rs + " psi";
            boolean crit = (tf > 0 && tf < lowPsi - 4f) || (tr > 0 && tr < lowPsi - 4f);
            boolean warn = (tf > 0 && tf < lowPsi) || (tr > 0 && tr < lowPsi);
            tyreSt = crit ? ST_CRIT : (warn ? ST_WARN : ST_OK);
        } else if (demoFallback) {
            tyreTxt = "31/32 psi";
            tyreSt = ST_OK;
        } else {
            tyreTxt = "--";
            tyreSt = ST_NONE;
        }

        // 5. Battery V (Alerts.BATT_LOW / CHARGE_LOW / CHARGE_HIGH)
        double bv = (live && Bike.volts > 0) ? Bike.volts
                : (prefs != null ? prefs.getFloat("snap_volts", prefs.getFloat("rest_volts", prefs.getFloat("run_volts", -1f))) : -1);
        String battTxt;
        int battSt;
        if (bv > 0) {
            battTxt = String.format(Locale.US, "%.1f V", bv);
            boolean running = live && Bike.rpm > 1000;
            if (running) {
                battSt = (bv < 12.6 || bv > 15.2) ? ST_CRIT
                        : ((bv < Alerts.CHARGE_LOW || bv > Alerts.CHARGE_HIGH) ? ST_WARN : ST_OK);
            } else {
                battSt = bv < 11.8 ? ST_CRIT : (bv < Alerts.BATT_LOW ? ST_WARN : ST_OK);
            }
        } else if (demoFallback) {
            battTxt = "12.8 V";
            battSt = ST_OK;
        } else {
            battTxt = "--";
            battSt = ST_NONE;
        }

        // 5 clean borderless dot-leader rows
        String[] labels = {"ODO", "FUEL", "RANGE", "TYRES", "BATTERY"};
        String[] vals = {odoTxt, fuelTxt, rangeTxt, tyreTxt, battTxt};
        int[] stats = {odoSt, fuelSt, rangeSt, tyreSt, battSt};
        float startY = 152f * s;
        float rowGap = 28.5f * s;
        float xL = 24f * s;
        float xR = w - 24f * s;

        for (int i = 0; i < labels.length; i++) {
            float appearAt = 0.08f + i * 0.06f;
            if (t < appearAt) continue;
            float rf = easeOut(Math.min(1f, (t - appearAt) / 0.07f));
            float iconF = easeOut(Math.max(0f, Math.min(1f, (t - (appearAt + 0.03f)) / 0.06f)));
            float y = startY + i * rowGap + (1f - rf) * 5f * s;
            drawLeaderRow(cv, xL, xR, y, s, labels[i], vals[i], stats[i], rf * alphaMul, iconF * alphaMul);
        }

        // Minimal status line at the bottom (no bulky box!)
        if (t >= 0.42f) {
            float sa = easeOut(Math.min(1f, (t - 0.42f) / 0.08f)) * alphaMul;
            int worst = ST_OK;
            String msg = "READY TO RIDE";
            if (tyreSt == ST_CRIT || fuelSt == ST_CRIT || rangeSt == ST_CRIT || battSt == ST_CRIT || odoSt == ST_CRIT) {
                worst = ST_CRIT;
                if (tyreSt == ST_CRIT) msg = "TYRE PRESSURE LOW";
                else if (rangeSt == ST_CRIT || fuelSt == ST_CRIT) msg = "FUEL CRITICAL";
                else if (battSt == ST_CRIT) msg = "CHECK BATTERY";
                else msg = "SERVICE OVERDUE";
            } else if (tyreSt == ST_WARN || fuelSt == ST_WARN || rangeSt == ST_WARN || battSt == ST_WARN || odoSt == ST_WARN) {
                worst = ST_WARN;
                if (tyreSt == ST_WARN) msg = "CHECK TYRES";
                else if (rangeSt == ST_WARN || fuelSt == ST_WARN) msg = "FUEL LOW";
                else if (battSt == ST_WARN) msg = "CHECK BATTERY";
                else msg = "SERVICE DUE SOON";
            }
            int col = worst == ST_CRIT ? COL_CRIT : (worst == ST_WARN ? COL_WARN : COL_OK);
            Paint ft = new Paint(Paint.ANTI_ALIAS_FLAG);
            ft.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
            ft.setTextAlign(Paint.Align.CENTER);
            ft.setTextSize(12.5f * s);
            ft.setLetterSpacing(0.16f);
            ft.setColor(Color.argb(Math.round(sa * 255), Color.red(col), Color.green(col), Color.blue(col)));
            cv.drawText(msg, w / 2f, h - 14f * s, ft);
        }
    }

    private static void drawLeaderRow(Canvas cv, float xL, float xR, float baselineY, float s,
                                      String label, String val, int status, float rowAlpha, float iconAlpha) {
        int aText = Math.max(0, Math.min(255, Math.round(rowAlpha * 255f)));
        Paint lp = new Paint(Paint.ANTI_ALIAS_FLAG);
        lp.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        lp.setTextAlign(Paint.Align.LEFT);
        lp.setTextSize(13.5f * s);
        lp.setLetterSpacing(0.08f);
        lp.setColor(Color.argb(Math.round(aText * 0.78f), 192, 204, 222));
        cv.drawText(label, xL, baselineY, lp);
        float labelEnd = xL + lp.measureText(label) + 8f * s;

        float iconSize = 15f * s;
        float iconCx = xR - iconSize / 2f;
        float valRight = xR - iconSize - 10f * s;

        Paint vp = new Paint(Paint.ANTI_ALIAS_FLAG);
        vp.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        vp.setTextAlign(Paint.Align.RIGHT);
        vp.setTextSize(15.5f * s);
        vp.setColor(Color.argb(aText, 245, 248, 252));
        cv.drawText(val, valRight, baselineY, vp);
        float valStart = valRight - vp.measureText(val) - 8f * s;

        // Crisp evenly spaced dot leader between label and value
        if (valStart > labelEnd + 4f * s) {
            Paint dp = new Paint(Paint.ANTI_ALIAS_FLAG);
            dp.setColor(Color.argb(Math.round(aText * 0.34f), 148, 163, 184));
            float dotY = baselineY - 3.2f * s;
            float step = 6.5f * s;
            for (float dx = labelEnd; dx <= valStart; dx += step) {
                cv.drawCircle(dx, dotY, 1.05f * s, dp);
            }
        }

        // Authentic status mark: green check, yellow !, red X, or muted dash
        if (iconAlpha > 0.01f) {
            drawStatusMark(cv, iconCx, baselineY - 5f * s, iconSize, s, status, iconAlpha);
        }
    }

    private static void drawStatusMark(Canvas cv, float cx, float cy, float sz, float s, int status, float alpha) {
        int a = Math.max(0, Math.min(255, Math.round(alpha * 255f)));
        float sc = 0.72f + 0.28f * easeOut(Math.min(1f, alpha));
        cv.save();
        cv.translate(cx, cy);
        cv.scale(sc, sc);

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);

        if (status == ST_OK) {
            // Subtle green halo + crisp green tick
            p.setStyle(Paint.Style.FILL);
            p.setColor(Color.argb(Math.round(a * 0.16f), 34, 197, 94));
            cv.drawCircle(0, 0, sz * 0.56f, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(2.4f * s);
            p.setColor(Color.argb(a, 34, 197, 94));
            Path tick = new Path();
            tick.moveTo(-sz * 0.28f, sz * 0.02f);
            tick.lineTo(-sz * 0.06f, sz * 0.26f);
            tick.lineTo(sz * 0.30f, -sz * 0.24f);
            cv.drawPath(tick, p);
        } else if (status == ST_WARN) {
            // Subtle yellow halo + bold exclamation mark
            p.setStyle(Paint.Style.FILL);
            p.setColor(Color.argb(Math.round(a * 0.18f), 250, 204, 21));
            cv.drawCircle(0, 0, sz * 0.56f, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(2.6f * s);
            p.setColor(Color.argb(a, 250, 204, 21));
            cv.drawLine(0, -sz * 0.30f, 0, sz * 0.06f, p);
            p.setStyle(Paint.Style.FILL);
            cv.drawCircle(0, sz * 0.27f, 1.55f * s, p);
        } else if (status == ST_CRIT) {
            // Subtle red halo + bold cross mark
            p.setStyle(Paint.Style.FILL);
            p.setColor(Color.argb(Math.round(a * 0.20f), 239, 68, 68));
            cv.drawCircle(0, 0, sz * 0.56f, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(2.4f * s);
            p.setColor(Color.argb(a, 239, 68, 68));
            float d = sz * 0.24f;
            cv.drawLine(-d, -d, d, d, p);
            cv.drawLine(d, -d, -d, d, p);
        } else {
            // Unknown: quiet dash
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(2f * s);
            p.setColor(Color.argb(Math.round(a * 0.5f), 148, 163, 184));
            cv.drawLine(-sz * 0.24f, 0, sz * 0.24f, 0, p);
        }
        cv.restore();
    }

    // ---------------- Option 3: Minimal Wipe ----------------
    private static void drawMinimalWipe(Canvas cv, float w, float h, float s, float t, Context c) {
        float open = t > 0.70f ? easeInOut((t - 0.70f) / 0.30f) : 0f;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(COL_BG);
        if (open <= 0f) {
            cv.drawRect(0, 0, w, h, p);
        } else {
            float half = (w / 2f) * (1f - open);
            cv.drawRect(0, 0, half, h, p);
            cv.drawRect(w - half, 0, w, h, p);
        }

        float slashF = Math.min(1f, t / 0.36f);
        if (slashF > 0f && open < 0.85f) {
            float dx = easeOut(slashF) * w;
            Path slash = new Path();
            slash.moveTo(0, h * 0.72f);
            slash.lineTo(dx, h * 0.72f - (dx / w) * h * 0.44f);
            slash.lineTo(dx, h * 0.72f - (dx / w) * h * 0.44f + 10f * s);
            slash.lineTo(0, h * 0.72f + 10f * s);
            slash.close();
            p.setShader(new LinearGradient(0, h * 0.72f, w, h * 0.28f,
                    COL_CRIT, COL_BLUE, Shader.TileMode.CLAMP));
            p.setAlpha(Math.round((1f - open) * 230f));
            cv.drawPath(slash, p);
            p.setShader(null);
            p.setAlpha(255);
        }

        int ta = Math.round(easeOut(Math.min(1f, t / 0.32f)) * (1f - open) * 255f);
        if (ta > 4) drawBrandOrLogoCenter(cv, w / 2f, h * 0.50f, w * 0.82f, s, ta, c);
    }

    private static void drawBrandOrLogoCenter(Canvas cv, float cx, float cy, float maxW, float s, int alpha, Context c) {
        Bitmap bm = logo(c);
        if (bm != null) {
            float th = maxW * (bm.getHeight() / (float) bm.getWidth());
            Paint lp = new Paint(Paint.ANTI_ALIAS_FLAG);
            lp.setFilterBitmap(true);
            lp.setAlpha(alpha);
            cv.drawBitmap(bm, null, new RectF(cx - maxW / 2f, cy - th / 2f, cx + maxW / 2f, cy + th / 2f), lp);
        } else {
            drawBrandCenter(cv, cx, cy, s, alpha);
        }
    }

    private static void drawBrandCenter(Canvas cv, float cx, float cy, float s, int alpha) {
        Paint txt = new Paint(Paint.ANTI_ALIAS_FLAG);
        txt.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        txt.setTextAlign(Paint.Align.CENTER);

        txt.setTextSize(40f * s);
        txt.setColor(Color.argb(alpha, 239, 68, 68));
        cv.drawText("RTX", cx, cy - 12f * s, txt);

        txt.setTextSize(28f * s);
        txt.setColor(Color.argb(alpha, 255, 255, 255));
        cv.drawText("BUCKBEAK", cx, cy + 20f * s, txt);

        txt.setTextSize(13f * s);
        txt.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.NORMAL));
        txt.setColor(Color.argb(Math.round(alpha * 0.85f), 148, 163, 184));
        cv.drawText("By VeNn", cx, cy + 44f * s, txt);
    }

    private static float easeOut(float x) {
        float inv = 1f - Math.max(0f, Math.min(1f, x));
        return 1f - inv * inv * inv;
    }

    private static float easeInOut(float x) {
        x = Math.max(0f, Math.min(1f, x));
        return x < 0.5f ? 4f * x * x * x : 1f - (float) Math.pow(-2f * x + 2f, 3) / 2f;
    }
}
