package dev.sage.rtxmirror;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.RectF;
import android.view.View;
import android.view.animation.LinearInterpolator;

import java.io.InputStream;
import java.util.Random;

/**
 * Real wet-paint splatter transition (~2.1 s, zero ripple ring).
 * Stamps 12 staggered, width-proportioned, rotated organic metaball splatter masks
 * (assets/paint_splat_1.png & paint_splat_2.png) across the screen so tendrils and
 * spray droplets are clearly visible before sealing, repainting the UI, and fading off.
 */
final class PaintSplashView extends View {
    private static final long DURATION_MS = 2100L;
    private static Bitmap splat1, splat2;
    private static boolean loaded;

    private static final class Hit {
        final float fx, fy, startT, sizeFrac, rotDeg;
        final int maskIdx;
        final boolean bright;

        Hit(float fx, float fy, float startT, float sizeFrac, float rotDeg, int maskIdx, boolean bright) {
            this.fx = fx; this.fy = fy; this.startT = startT;
            this.sizeFrac = sizeFrac; this.rotDeg = rotDeg;
            this.maskIdx = maskIdx; this.bright = bright;
        }
    }

    private final Paint mainPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint hiPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Hit[] hits;
    private final int mainCol;
    private final Runnable onCovered, onDone;
    private boolean firedCovered;
    private float progress;

    private static void ensureLoaded(Context c) {
        if (loaded || c == null) return;
        loaded = true;
        try (InputStream in = c.getApplicationContext().getAssets().open("paint_splat_1.png")) {
            splat1 = BitmapFactory.decodeStream(in);
        } catch (Exception ignored) {}
        try (InputStream in = c.getApplicationContext().getAssets().open("paint_splat_2.png")) {
            splat2 = BitmapFactory.decodeStream(in);
        } catch (Exception ignored) {}
    }

    PaintSplashView(Context c, int mainCol, int hiCol, Runnable onCovered, Runnable onDone) {
        super(c);
        ensureLoaded(c);
        this.mainCol = mainCol;
        this.onCovered = onCovered;
        this.onDone = onDone;

        mainPaint.setColorFilter(new PorterDuffColorFilter(mainCol, PorterDuff.Mode.SRC_IN));
        hiPaint.setColorFilter(new PorterDuffColorFilter(hiCol, PorterDuff.Mode.SRC_IN));
        fillPaint.setColor(mainCol);
        fillPaint.setStyle(Paint.Style.FILL);

        // 12 staggered hits spread nicely across the phone screen (center, corners, sides, top, bottom)
        float[][] spots = {
                {0.50f, 0.44f},
                {0.22f, 0.16f}, {0.78f, 0.20f},
                {0.24f, 0.72f}, {0.78f, 0.68f},
                {0.18f, 0.44f}, {0.82f, 0.42f},
                {0.52f, 0.14f}, {0.48f, 0.86f},
                {0.20f, 0.88f}, {0.80f, 0.88f},
                {0.46f, 0.60f}
        };
        Random rng = new Random(System.nanoTime());
        hits = new Hit[spots.length];
        for (int i = 0; i < spots.length; i++) {
            float jx = (rng.nextFloat() - 0.5f) * 0.08f;
            float jy = (rng.nextFloat() - 0.5f) * 0.06f;
            // Spread impacts evenly across t=0.00..0.44 so every drop is distinctly readable
            float startT = i == 0 ? 0f : (0.036f * i + rng.nextFloat() * 0.012f);
            startT = Math.min(0.42f, startT);
            // Width-relative sizing so tendrils & fine spray droplets show clearly!
            float sz = i == 0 ? 0.68f : (0.48f + rng.nextFloat() * 0.22f);
            hits[i] = new Hit(
                    Math.max(0f, Math.min(1f, spots[i][0] + jx)),
                    Math.max(0f, Math.min(1f, spots[i][1] + jy)),
                    startT, sz, rng.nextFloat() * 360f, i % 2, (i % 3 == 0));
        }
    }

    void play() {
        ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(DURATION_MS);
        anim.setInterpolator(new LinearInterpolator());
        anim.addUpdateListener(an -> {
            progress = (float) an.getAnimatedValue();
            if (!firedCovered && progress >= 0.62f) {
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

        if (progress < 0.64f) {
            // Sized off SCREEN WIDTH (W) so every splatter's organic tendrils & droplets are clearly visible!
            for (Hit h : hits) {
                if (progress < h.startT) continue;
                Bitmap bm = h.maskIdx == 0 ? splat1 : splat2;
                float lt = Math.min(1f, (progress - h.startT) / 0.10f);
                float pop = easeOutBack(lt);
                float sz = Math.max(4f, W * h.sizeFrac * pop);
                float cx = h.fx * W;
                float cy = h.fy * H;
                if (bm != null) {
                    cv.save();
                    cv.translate(cx, cy);
                    cv.rotate(h.rotDeg);
                    rect.set(-sz / 2f, -sz / 2f, sz / 2f, sz / 2f);
                    Paint pt = h.bright ? hiPaint : mainPaint;
                    pt.setAlpha(255);
                    cv.drawBitmap(bm, null, rect, pt);
                    cv.restore();
                } else {
                    fillPaint.setColor(mainCol);
                    cv.drawCircle(cx, cy, sz * 0.34f, fillPaint);
                }
            }
            // Gently seal gaps right before UI swap at t=0.62 (splats stay clearly visible through 0.50+)
            if (progress > 0.50f) {
                float seal = Math.min(1f, (progress - 0.50f) / 0.12f);
                fillPaint.setColor(mainCol);
                fillPaint.setAlpha(Math.round(seal * 255f));
                cv.drawRect(0, 0, W, H, fillPaint);
                fillPaint.setAlpha(255);
            }
        } else {
            // Single clean fade-off revealing the repainted app (zero ring!)
            float ft = (progress - 0.64f) / 0.36f;
            int alpha = Math.max(0, Math.min(255, Math.round((1f - easeInOut(ft)) * 255f)));
            if (alpha > 1) {
                fillPaint.setColor(mainCol);
                fillPaint.setAlpha(alpha);
                cv.drawRect(0, 0, W, H, fillPaint);
                fillPaint.setAlpha(255);
            }
        }
    }

    private static float easeOutBack(float x) {
        x = Math.max(0f, Math.min(1f, x));
        float c1 = 1.25f, c3 = c1 + 1f;
        float t = x - 1f;
        return 1f + c3 * t * t * t + c1 * t * t;
    }

    private static float easeInOut(float x) {
        x = Math.max(0f, Math.min(1f, x));
        return x < 0.5f ? 4f * x * x * x : 1f - (float) Math.pow(-2f * x + 2f, 3) / 2f;
    }
}
