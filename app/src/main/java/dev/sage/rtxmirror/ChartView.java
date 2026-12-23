package dev.sage.rtxmirror;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.View;

/**
 * A small colour-coded line chart for the ride report. The line turns white in the
 * normal range, green in the safe zone and red near the limit, with faint dashed
 * guide lines at the thresholds. "gear" draws as a blue step line.
 */
public final class ChartView extends View {

    public static final int RED = Color.rgb(255, 65, 51);
    public static final int GREEN = Color.rgb(54, 208, 122);
    public static final int WHITE = Color.rgb(244, 246, 248);
    public static final int BLUE = Color.rgb(61, 123, 255);
    private static final int FAINT = Color.rgb(86, 92, 102);

    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint guide = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint lab = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();

    private float[] a = new float[0];
    private String type = "speed";

    public ChartView(Context c) {
        super(c);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeCap(Paint.Cap.ROUND);
        line.setStrokeJoin(Paint.Join.ROUND);
        guide.setStyle(Paint.Style.STROKE);
        lab.setTypeface(Typeface.create("monospace", Typeface.NORMAL));
        lab.setColor(FAINT);
    }

    public void set(float[] data, String type) { this.a = data; this.type = type; invalidate(); }

    private int seg(float v) {
        switch (type) {
            case "speed": return v > 60 ? RED : WHITE;
            case "rpm": return v > 6000 ? RED : (v >= 2500 && v <= 5000 ? GREEN : WHITE);
            case "econ": return v > 30 ? GREEN : (v < 18 ? RED : WHITE);
            case "tyre": return v < 27 ? RED : (v >= 30 && v <= 34 ? GREEN : WHITE);
            case "gear": return BLUE;
            default: return WHITE;
        }
    }

    private float[][] guides() {
        switch (type) {
            case "speed": return new float[][]{{60, RED}};
            case "rpm": return new float[][]{{6000, RED}, {5000, GREEN}, {2500, GREEN}};
            case "econ": return new float[][]{{30, GREEN}, {18, RED}};
            case "tyre": return new float[][]{{34, GREEN}, {30, GREEN}, {27, RED}};
            default: return new float[0][];
        }
    }

    @Override protected void onDraw(Canvas cv) {
        int n = a.length; if (n < 2) return;
        float W = getWidth(), H = getHeight(), d = H / 96f;
        float padT = 8 * d, padB = 14 * d, padL = 3 * d, padR = 5 * d;
        float mn = a[0], mx = a[0];
        for (float v : a) { mn = Math.min(mn, v); mx = Math.max(mx, v); }
        for (float[] g : guides()) { mn = Math.min(mn, g[0]); mx = Math.max(mx, g[0]); }
        float rng = (mx - mn); if (rng == 0) rng = 1;
        mn -= rng * 0.08f; mx += rng * 0.08f;
        final float fmn = mn, fmx = mx;

        // guides
        guide.setStrokeWidth(1 * d);
        guide.setPathEffect(new DashPathEffect(new float[]{5 * d, 5 * d}, 0));
        for (float[] g : guides()) {
            guide.setColor((int) g[1]); guide.setAlpha(55);
            float gy = y(g[0], fmn, fmx, H, padT, padB);
            cv.drawLine(padL, gy, W - padR, gy, guide);
        }

        if (type.equals("gear")) {
            line.setColor(BLUE); line.setStrokeWidth(3 * d);
            path.reset();
            for (int i = 0; i < n; i++) {
                float px = x(i, n, W, padL, padR), py = y(a[i], fmn, fmx, H, padT, padB);
                if (i == 0) path.moveTo(px, py);
                else { path.lineTo(px, y(a[i - 1], fmn, fmx, H, padT, padB)); path.lineTo(px, py); }
            }
            cv.drawPath(path, line);
            return;
        }

        // area fill
        path.reset();
        path.moveTo(x(0, n, W, padL, padR), y(a[0], fmn, fmx, H, padT, padB));
        for (int i = 1; i < n; i++) path.lineTo(x(i, n, W, padL, padR), y(a[i], fmn, fmx, H, padT, padB));
        path.lineTo(x(n - 1, n, W, padL, padR), H - padB);
        path.lineTo(x(0, n, W, padL, padR), H - padB);
        path.close();
        fill.setShader(new LinearGradient(0, padT, 0, H - padB,
                Color.argb(26, 255, 255, 255), Color.argb(0, 255, 255, 255), Shader.TileMode.CLAMP));
        cv.drawPath(path, fill);

        // coloured segments
        line.setStrokeWidth(2.6f * d);
        for (int i = 1; i < n; i++) {
            line.setColor(seg((a[i - 1] + a[i]) / 2f));
            cv.drawLine(x(i - 1, n, W, padL, padR), y(a[i - 1], fmn, fmx, H, padT, padB),
                    x(i, n, W, padL, padR), y(a[i], fmn, fmx, H, padT, padB), line);
        }

        // min/max labels
        lab.setTextSize(11 * d);
        cv.drawText(fmtV(fmx), padL + 2 * d, padT + 9 * d, lab);
        cv.drawText(fmtV(fmn), padL + 2 * d, H - padB - 2 * d, lab);
    }

    private String fmtV(float v) {
        if (type.equals("rpm")) return String.valueOf(Math.round(v / 100f) * 100);
        return String.valueOf(Math.round(v * 10) / 10f);
    }

    private static float x(int i, int n, float W, float padL, float padR) {
        return padL + (float) i / (n - 1) * (W - padL - padR);
    }
    private static float y(float v, float mn, float mx, float H, float padT, float padB) {
        return H - padB - (v - mn) / (mx - mn) * (H - padT - padB);
    }
}
