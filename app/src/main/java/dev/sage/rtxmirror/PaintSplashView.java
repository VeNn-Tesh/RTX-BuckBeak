package dev.sage.rtxmirror;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.view.View;
import android.view.animation.LinearInterpolator;

/**
 * Full-screen liquid paint splash transition (~1.5 s).
 * Organic glossy paint wave bursts outward with streaking droplets, covers the screen
 * (~0.45) to trigger the UI repaint underneath cleanly, then fades/expands away to reveal
 * the freshly colored app.
 */
final class PaintSplashView extends View {
    private static final long DURATION_MS = 1480L;
    private static final int DROP_COUNT = 18;

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path wave = new Path();
    private final int mainCol, hiCol;
    private final float[] dropAngles = new float[DROP_COUNT];
    private final float[] dropSpeed = new float[DROP_COUNT];
    private final float[] dropSize = new float[DROP_COUNT];
    private final float[] lobePhase = new float[8];
    private final Runnable onCovered, onDone;
    private boolean firedCovered;
    private float progress; // 0..1

    PaintSplashView(Context c, int mainCol, int hiCol, Runnable onCovered, Runnable onDone) {
        super(c);
        this.mainCol = mainCol;
        this.hiCol = hiCol;
        this.onCovered = onCovered;
        this.onDone = onDone;

        // Deterministic-looking organic scatter
        java.util.Random rng = new java.util.Random(System.nanoTime());
        for (int i = 0; i < DROP_COUNT; i++) {
            dropAngles[i] = (float) ((i * (Math.PI * 2.0 / DROP_COUNT)) + (rng.nextFloat() - 0.5f) * 0.35);
            dropSpeed[i] = 0.72f + rng.nextFloat() * 0.58f;
            dropSize[i] = 8f + rng.nextFloat() * 20f;
        }
        for (int i = 0; i < lobePhase.length; i++) lobePhase[i] = rng.nextFloat() * 6.283f;
    }

    void play() {
        ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(DURATION_MS);
        anim.setInterpolator(new LinearInterpolator());
        anim.addUpdateListener(an -> {
            progress = (float) an.getAnimatedValue();
            if (!firedCovered && progress >= 0.44f) {
                firedCovered = true;
                if (onCovered != null) onCovered.run();
            }
            invalidate();
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                if (!firedCovered) {
                    firedCovered = true;
                    if (onCovered != null) onCovered.run();
                }
                if (onDone != null) onDone.run();
            }
        });
        anim.start();
    }

    @Override protected void onDraw(Canvas cv) {
        int W = getWidth(), H = getHeight();
        if (W <= 0 || H <= 0) return;
        float cx = W / 2f;
        float cy = H * 0.44f;
        float maxR = (float) Math.hypot(W, H) * 0.74f;
        float dp = getResources().getDisplayMetrics().density;

        float coverT = Math.min(1f, progress / 0.42f);
        float revealT = progress > 0.48f ? Math.min(1f, (progress - 0.48f) / 0.52f) : 0f;

        if (revealT <= 0f) {
            // Phase 1: organic paint splash surging outward to coat the screen
            float e = easeOutCubic(coverT);
            float baseR = maxR * (0.04f + 1.06f * e);
            float wobble = (1f - e * 0.85f) * 0.24f;
            buildBlob(wave, cx, cy, baseR, wobble, progress * 3.5f);

            p.setStyle(Paint.Style.FILL);
            p.setShader(new RadialGradient(cx, cy, Math.max(10f, baseR * 1.08f),
                    new int[]{hiCol, mainCol, darken(mainCol, 0.78f)},
                    new float[]{0f, 0.62f, 1f}, Shader.TileMode.CLAMP));
            p.setAlpha(255);
            cv.drawPath(wave, p);
            p.setShader(null);

            // Glossy flying droplets ahead of the main splash wave
            for (int i = 0; i < DROP_COUNT; i++) {
                float dDist = baseR * (1.02f + 0.18f * dropSpeed[i] * (1f - e * 0.6f));
                float dx = cx + (float) Math.cos(dropAngles[i]) * dDist;
                float dy = cy + (float) Math.sin(dropAngles[i]) * dDist;
                float rad = dropSize[i] * dp * (0.4f + 0.6f * e);
                p.setColor(i % 3 == 0 ? hiCol : mainCol);
                p.setAlpha(Math.round(235 * Math.min(1f, coverT * 1.6f)));
                cv.drawCircle(dx, dy, rad, p);
            }
            p.setAlpha(255);
        } else {
            // Phase 2: liquid wash melts away cleanly to reveal the freshly painted UI!
            float er = easeInOutCubic(revealT);
            int alpha = Math.round((1f - er) * 255f);
            if (alpha > 2) {
                p.setStyle(Paint.Style.FILL);
                p.setShader(new RadialGradient(cx, cy, maxR,
                        new int[]{
                                Color.argb(Math.round(alpha * 0.78f), Color.red(hiCol), Color.green(hiCol), Color.blue(hiCol)),
                                Color.argb(alpha, Color.red(mainCol), Color.green(mainCol), Color.blue(mainCol)),
                                Color.argb(alpha, Color.red(darken(mainCol, 0.74f)), Color.green(darken(mainCol, 0.74f)), Color.blue(darken(mainCol, 0.74f)))
                        },
                        new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
                cv.drawRect(0, 0, W, H, p);
                p.setShader(null);

                // Subtle expanding highlight ripple ring as the wash clears
                float ringR = maxR * (0.18f + 0.85f * er);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth((10f * (1f - er) + 1f) * dp);
                p.setColor(Color.argb(Math.round(alpha * 0.45f), Color.red(hiCol), Color.green(hiCol), Color.blue(hiCol)));
                cv.drawCircle(cx, cy, ringR, p);
                p.setStyle(Paint.Style.FILL);
            }
        }
    }

    private void buildBlob(Path out, float cx, float cy, float baseR, float wobble, float phase) {
        out.reset();
        int steps = 48;
        for (int i = 0; i <= steps; i++) {
            double ang = (i * Math.PI * 2.0) / steps;
            float waveMod = 1f
                    + wobble * (float) Math.sin(ang * 5.0 + lobePhase[0] + phase) * 0.55f
                    + wobble * (float) Math.cos(ang * 7.0 + lobePhase[2] - phase * 0.8f) * 0.35f
                    + wobble * (float) Math.sin(ang * 3.0 + lobePhase[4]) * 0.28f;
            float rr = baseR * waveMod;
            float x = cx + (float) Math.cos(ang) * rr;
            float y = cy + (float) Math.sin(ang) * rr;
            if (i == 0) out.moveTo(x, y);
            else out.lineTo(x, y);
        }
        out.close();
    }

    private static int darken(int c, float f) {
        return Color.rgb(
                Math.round(Color.red(c) * f),
                Math.round(Color.green(c) * f),
                Math.round(Color.blue(c) * f));
    }

    private static float easeOutCubic(float x) {
        float inv = 1f - Math.max(0f, Math.min(1f, x));
        return 1f - inv * inv * inv;
    }

    private static float easeInOutCubic(float x) {
        x = Math.max(0f, Math.min(1f, x));
        return x < 0.5f ? 4f * x * x * x : 1f - (float) Math.pow(-2f * x + 2f, 3) / 2f;
    }
}
