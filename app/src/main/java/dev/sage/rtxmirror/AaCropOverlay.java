package dev.sage.rtxmirror;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/**
 * Interactive crop box locked to the cluster's 416:320 (1.30:1) aspect ratio
 * over the 800x480 Android Auto preview. Drag inside to pan, drag corners to resize.
 */
final class AaCropOverlay extends View {
    interface Listener {
        void onCropChanged(float cx, float cy, float cw, float ch);
    }

    // Target cluster aspect relative to the 800x480 AA frame: (416/320) / (800/480) = 0.78
    private static final float ASPECT_W_OVER_H_NORM = (416f / 320f) / ((float) AaReceiver.VIDEO_W / AaReceiver.VIDEO_H);
    private static final float MIN_CW = 0.28f;

    private static final int MODE_NONE = 0, MODE_MOVE = 1, MODE_TL = 2, MODE_TR = 3, MODE_BL = 4, MODE_BR = 5;

    private final Paint dimPaint = new Paint();
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint midDotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();

    private float cx = AaReceiver.DEF_CX, cy = AaReceiver.DEF_CY, cw = AaReceiver.DEF_CW, ch = AaReceiver.DEF_CH;
    private int dragMode = MODE_NONE;
    private float startX, startY, sCx, sCy, sCw, sCh;
    private Listener listener;
    private final float dp;

    AaCropOverlay(Context c) {
        super(c);
        dp = c.getResources().getDisplayMetrics().density;
        dimPaint.setColor(Color.argb(165, 0, 0, 0));
        borderPaint.setColor(Color.WHITE);
        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(2.2f * dp);
        handlePaint.setColor(Color.WHITE);
        handlePaint.setStyle(Paint.Style.FILL);
        midDotPaint.setColor(Color.argb(170, 220, 220, 220));
        midDotPaint.setStyle(Paint.Style.FILL);
    }

    void setListener(Listener l) {
        listener = l;
    }

    void setCrop(float x, float y, float w, float h) {
        cx = x;
        cy = y;
        cw = w;
        ch = h;
        enforceBounds();
        invalidate();
    }

    float[] getCrop() {
        return new float[]{cx, cy, cw, ch};
    }

    private void enforceBounds() {
        float maxCw = Math.min(1f, ASPECT_W_OVER_H_NORM);
        cw = Math.max(MIN_CW, Math.min(maxCw, cw));
        ch = cw / ASPECT_W_OVER_H_NORM;
        if (ch > 1f) {
            ch = 1f;
            cw = ch * ASPECT_W_OVER_H_NORM;
        }
        cx = Math.max(0f, Math.min(1f - cw, cx));
        cy = Math.max(0f, Math.min(1f - ch, cy));
    }

    @Override protected void onDraw(Canvas c) {
        float vw = getWidth(), vh = getHeight();
        if (vw <= 0 || vh <= 0) return;

        box.set(cx * vw, cy * vh, (cx + cw) * vw, (cy + ch) * vh);

        // Dim outside the crop box (4 strips so no offscreen layer needed)
        c.drawRect(0, 0, vw, box.top, dimPaint);
        c.drawRect(0, box.bottom, vw, vh, dimPaint);
        c.drawRect(0, box.top, box.left, box.bottom, dimPaint);
        c.drawRect(box.right, box.top, vw, box.bottom, dimPaint);

        // Crisp white frame
        c.drawRect(box, borderPaint);

        // Corner handles
        float r = 6.5f * dp;
        c.drawCircle(box.left, box.top, r, handlePaint);
        c.drawCircle(box.right, box.top, r, handlePaint);
        c.drawCircle(box.left, box.bottom, r, handlePaint);
        c.drawCircle(box.right, box.bottom, r, handlePaint);

        // Subtle mid-edge dots
        float mr = 3.8f * dp;
        c.drawCircle(box.centerX(), box.top, mr, midDotPaint);
        c.drawCircle(box.centerX(), box.bottom, mr, midDotPaint);
        c.drawCircle(box.left, box.centerY(), mr, midDotPaint);
        c.drawCircle(box.right, box.centerY(), mr, midDotPaint);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        float vw = getWidth(), vh = getHeight();
        if (vw <= 0 || vh <= 0) return false;
        float x = e.getX(), y = e.getY();

        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                box.set(cx * vw, cy * vh, (cx + cw) * vw, (cy + ch) * vh);
                float hit = 28f * dp;
                if (near(x, y, box.left, box.top, hit)) dragMode = MODE_TL;
                else if (near(x, y, box.right, box.top, hit)) dragMode = MODE_TR;
                else if (near(x, y, box.left, box.bottom, hit)) dragMode = MODE_BL;
                else if (near(x, y, box.right, box.bottom, hit)) dragMode = MODE_BR;
                else if (box.contains(x, y)) dragMode = MODE_MOVE;
                else {
                    dragMode = MODE_NONE;
                    return false;
                }
                startX = x;
                startY = y;
                sCx = cx;
                sCy = cy;
                sCw = cw;
                sCh = ch;
                getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (dragMode == MODE_NONE) return false;
                float dx = (x - startX) / vw;
                float dy = (y - startY) / vh;
                if (dragMode == MODE_MOVE) {
                    cx = sCx + dx;
                    cy = sCy + dy;
                } else {
                    float anchorX = (dragMode == MODE_TL || dragMode == MODE_BL) ? (sCx + sCw) : sCx;
                    float anchorY = (dragMode == MODE_TL || dragMode == MODE_TR) ? (sCy + sCh) : sCy;
                    boolean leftCorner = (dragMode == MODE_TL || dragMode == MODE_BL);
                    boolean topCorner = (dragMode == MODE_TL || dragMode == MODE_TR);

                    float candW = leftCorner ? (anchorX - (sCx + dx)) : ((sCx + sCw + dx) - anchorX);
                    float candH = topCorner ? (anchorY - (sCy + dy)) : ((sCy + sCh + dy) - anchorY);
                    float newCw = Math.max(candW, candH * ASPECT_W_OVER_H_NORM);
                    float maxCw = Math.min(leftCorner ? anchorX : (1f - anchorX),
                            (topCorner ? anchorY : (1f - anchorY)) * ASPECT_W_OVER_H_NORM);
                    newCw = Math.max(MIN_CW, Math.min(Math.min(maxCw, ASPECT_W_OVER_H_NORM), newCw));
                    float newCh = newCw / ASPECT_W_OVER_H_NORM;

                    cw = newCw;
                    ch = newCh;
                    cx = leftCorner ? (anchorX - cw) : anchorX;
                    cy = topCorner ? (anchorY - ch) : anchorY;
                }
                enforceBounds();
                invalidate();
                if (listener != null) listener.onCropChanged(cx, cy, cw, ch);
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                dragMode = MODE_NONE;
                return true;
            default:
                return false;
        }
    }

    private static boolean near(float x1, float y1, float x2, float y2, float r) {
        return Math.hypot(x1 - x2, y1 - y2) <= r;
    }
}
