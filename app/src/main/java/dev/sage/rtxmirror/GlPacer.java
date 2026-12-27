package dev.sage.rtxmirror;

import android.graphics.SurfaceTexture;
import android.opengl.*;
import android.os.SystemClock;
import android.view.Surface;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

/**
 * Sits between the map and the video encoder. The map draws into our own texture as often as it likes;
 * this thread copies the latest picture into the encoder exactly {@code fps} times a second.
 * So the encoder always gets a steady frame rate, never a flood, and never has to drop frames.
 */
public final class GlPacer {
    private static final int EGL_RECORDABLE_ANDROID = 0x3142;
    private final Surface encoderInput;
    private final int w, h, fps;
    private volatile boolean running;
    private Thread t;
    private volatile Surface mapSurface;
    public volatile long frames = 0, late = 0;

    public GlPacer(Surface encoderInput, int w, int h, int fps) { this(encoderInput, w, h, fps, w, h); }

    /** Source size differs from the output for phone mirroring: a portrait screen with a 416x320 window cut out of it. */
    private final int srcW, srcH;
    /** Part of the source copied to the cluster, in 0..1 texture units: x, y (from the bottom), width, height. */
    public volatile float cx = 0, cy = 0, cw = 1, ch = 1;
    /** Optional preview surface (e.g. AA crop editor TextureView); null while riding = zero extra GPU work. */
    private volatile Surface previewSurf;
    private volatile int previewW, previewH;
    /** Intro stays armed/waiting until Streamer reports the cluster turned projection ON. */
    private volatile boolean introArmed = false;
    private volatile long introTriggerAtMs = 0;

    public void triggerIntro(long delayMs) {
        introTriggerAtMs = SystemClock.uptimeMillis() + Math.max(0, delayMs);
        introArmed = true;
    }

    public void setPreviewSurface(Surface s, int pw, int ph) {
        this.previewW = pw;
        this.previewH = ph;
        this.previewSurf = s;
    }

    public boolean hasPreviewSurface() {
        Surface s = previewSurf;
        return s != null && s.isValid();
    }

    public GlPacer(Surface encoderInput, int w, int h, int fps, int srcW, int srcH) {
        this.encoderInput = encoderInput; this.w = w; this.h = h; this.fps = fps; this.srcW = srcW; this.srcH = srcH;
    }

    /** Starts the copy thread and returns the surface the map should draw into. */
    public Surface start() throws InterruptedException {
        running = true;
        java.util.concurrent.CountDownLatch ready = new java.util.concurrent.CountDownLatch(1);
        t = new Thread(() -> run(ready), "gl-pacer");
        t.start();
        ready.await(3, java.util.concurrent.TimeUnit.SECONDS);
        return mapSurface;
    }

    public void stop() {
        running = false;
        try { if (t != null) t.join(1500); } catch (InterruptedException ignored) {}
    }

    private void run(java.util.concurrent.CountDownLatch ready) {
        try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY); } catch (Exception ignored) {}
        EGLDisplay dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        EGLContext ctx = EGL14.EGL_NO_CONTEXT;
        EGLSurface surf = EGL14.EGL_NO_SURFACE;
        SurfaceTexture st = null;
        try {
            int[] ver = new int[2];
            EGL14.eglInitialize(dpy, ver, 0, ver, 1);
            int[] attr = {EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                    EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL_RECORDABLE_ANDROID, 1, EGL14.EGL_NONE};
            EGLConfig[] cfg = new EGLConfig[1]; int[] n = new int[1];
            EGL14.eglChooseConfig(dpy, attr, 0, cfg, 0, 1, n, 0);
            ctx = EGL14.eglCreateContext(dpy, cfg[0], EGL14.EGL_NO_CONTEXT, new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
            surf = EGL14.eglCreateWindowSurface(dpy, cfg[0], encoderInput, new int[]{EGL14.EGL_NONE}, 0);
            EGL14.eglMakeCurrent(dpy, surf, surf, ctx);

            int prog = program(
                    "attribute vec4 aPos; attribute vec2 aTex; uniform mat4 uM; uniform vec4 uC; varying vec2 v;\n"
                            + "void main(){ gl_Position = aPos; v = (uM * vec4(uC.xy + aTex * uC.zw, 0.0, 1.0)).xy; }",
                    "#extension GL_OES_EGL_image_external : require\nprecision mediump float;\n"
                            + "uniform samplerExternalOES s; varying vec2 v; void main(){ gl_FragColor = texture2D(s, v); }");
            int aPos = GLES20.glGetAttribLocation(prog, "aPos"), aTex = GLES20.glGetAttribLocation(prog, "aTex");
            int uM = GLES20.glGetUniformLocation(prog, "uM");
            int uC = GLES20.glGetUniformLocation(prog, "uC");
            FloatBuffer quad = ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
            quad.put(new float[]{-1, -1, 0, 0, 1, -1, 1, 0, -1, 1, 0, 1, 1, 1, 1, 1}).position(0);

            int[] tex = new int[1];
            GLES20.glGenTextures(1, tex, 0);
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex[0]);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
            st = new SurfaceTexture(tex[0]);
            st.setDefaultBufferSize(srcW, srcH);
            mapSurface = new Surface(st);
            ready.countDown();

            // Lazy-initialized 2D overlay program & textures for the INDICATOR ON banner & AA HUD widgets.
            int ovProg = 0;
            int ovPos = 0, ovTex = 0;
            int[] ovTexIds = new int[2];
            int rpmTexId = 0;
            String lastRpmSig = "";
            int statTexId = 0;
            String lastStatSig = "";
            int callTexId = 0;
            int callH = 0;
            String lastCallSig = "";
            int introTexId = 0;
            int msgTexId = 0;
            int lastMsgState = -1;
            long introStartMs = 0;
            boolean introDone = false;
            boolean ovReady = false;

            float[] m = new float[16];
            long period = 1000 / fps, next = SystemClock.uptimeMillis();
            long t0 = System.nanoTime();
            Surface pvBound = null;
            EGLSurface pvEgl = EGL14.EGL_NO_SURFACE;
            while (running) {
                st.updateTexImage(); // latest map picture, or the previous one if the map has not redrawn
                st.getTransformMatrix(m);
                GLES20.glViewport(0, 0, w, h);
                GLES20.glUseProgram(prog);
                quad.position(0); GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, quad); GLES20.glEnableVertexAttribArray(aPos);
                quad.position(2); GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 16, quad); GLES20.glEnableVertexAttribArray(aTex);
                GLES20.glUniformMatrix4fv(uM, 1, false, m, 0);
                GLES20.glUniform4f(uC, cx, cy, cw, ch);
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);

                boolean isAa = (AaReceiver.activePacer == this);
                android.content.Context ctxApp = RtxApp.ctx;
                long nowUp = SystemClock.uptimeMillis();
                int aaState = isAa ? AaReceiver.serverState : AaReceiver.SERVER_LIVE;
                boolean wantAaMsg = isAa && !AaReceiver.videoLive()
                        && (aaState == AaReceiver.SERVER_OFF || aaState == AaReceiver.SERVER_STUCK);
                int introMode = (isAa && !introDone && ctxApp != null) ? ClusterIntro.mode(ctxApp) : ClusterIntro.MODE_OFF;
                if (introMode != ClusterIntro.MODE_OFF && introStartMs == 0 && introArmed && nowUp >= introTriggerAtMs) {
                    introStartMs = nowUp;
                    L.i("AA intro: playing " + ClusterIntro.NAMES[introMode] + " on cluster (" + ClusterIntro.DURATION_MS + " ms)");
                }
                boolean wantIntro = introMode != ClusterIntro.MODE_OFF && introStartMs > 0 && (nowUp - introStartMs) < ClusterIntro.DURATION_MS;
                if (introMode != ClusterIntro.MODE_OFF && introStartMs > 0 && !wantIntro) introDone = true;
                boolean wantRpm = isAa && !wantIntro && !wantAaMsg && ctxApp != null && AaHud.anyRpm(ctxApp);
                boolean wantStat = isAa && !wantIntro && !wantAaMsg && ctxApp != null && AaHud.anyStat(ctxApp);
                boolean wantInd = !wantIntro && IndicatorWatch.banner;
                boolean wantCalls = isAa && !wantIntro && Calls.uiVisible();

                if (wantIntro || wantAaMsg || wantRpm || wantStat || wantInd || wantCalls) {
                    if (!ovReady) {
                        ovProg = program(
                                "attribute vec4 aPos; attribute vec2 aTex; varying vec2 v;\n"
                                        + "void main(){ gl_Position = aPos; v = vec2(aTex.x, 1.0 - aTex.y); }",
                                "precision mediump float; uniform sampler2D s; varying vec2 v; void main(){ gl_FragColor = texture2D(s, v); }");
                        ovPos = GLES20.glGetAttribLocation(ovProg, "aPos");
                        ovTex = GLES20.glGetAttribLocation(ovProg, "aTex");
                        ovTexIds[0] = makeIndicatorTex(true);
                        ovTexIds[1] = makeIndicatorTex(false);
                        int[] hid = new int[5];
                        GLES20.glGenTextures(5, hid, 0);
                        rpmTexId = hid[0];
                        statTexId = hid[1];
                        callTexId = hid[2];
                        introTexId = hid[3];
                        msgTexId = hid[4];
                        for (int tid : hid) {
                            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tid);
                            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
                            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
                            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
                            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
                        }
                        ovReady = true;
                    }
                    GLES20.glEnable(GLES20.GL_BLEND);
                    GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA);
                    GLES20.glUseProgram(ovProg);
                    quad.position(0); GLES20.glVertexAttribPointer(ovPos, 2, GLES20.GL_FLOAT, false, 16, quad); GLES20.glEnableVertexAttribArray(ovPos);
                    quad.position(2); GLES20.glVertexAttribPointer(ovTex, 2, GLES20.GL_FLOAT, false, 16, quad); GLES20.glEnableVertexAttribArray(ovTex);
                    GLES20.glActiveTexture(GLES20.GL_TEXTURE0);

                    int rpmSide = wantRpm ? AaHud.rpmSide(ctxApp) : AaHud.RPM_OFF;
                    if (wantRpm) {
                        int rpm = Bike.fresh() ? Bike.rpm : -1;
                        String rsig = AaHud.rpmSig(ctxApp, rpm);
                        if (!rsig.equals(lastRpmSig)) {
                            lastRpmSig = rsig;
                            boolean bp = rsig.endsWith("|1");
                            android.graphics.Bitmap rbm = AaHud.renderRpmStrip(ctxApp, rpm, bp);
                            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, rpmTexId);
                            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, rbm, 0);
                            rbm.recycle();
                        }
                        int rx = (rpmSide == AaHud.RPM_LEFT) ? 5 : (w - AaHud.RPM_W_PX - 5);
                        int ry = Math.max(4, (h - AaHud.RPM_H_PX) / 2);
                        GLES20.glViewport(rx, ry, AaHud.RPM_W_PX, Math.min(h - 8, AaHud.RPM_H_PX));
                        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, rpmTexId);
                        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
                    } else {
                        lastRpmSig = "";
                    }

                    if (wantStat) {
                        int stype = AaHud.statType(ctxApp);
                        String ssig = AaHud.statSig(ctxApp, stype);
                        if (!ssig.equals(lastStatSig)) {
                            lastStatSig = ssig;
                            String[] lv = AaHud.statValue(stype);
                            android.graphics.Bitmap sbm = AaHud.renderStatPill(lv[0], lv[1]);
                            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, statTexId);
                            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, sbm, 0);
                            sbm.recycle();
                        }
                        int pos = AaHud.position(ctxApp);
                        int rightPad = (rpmSide == AaHud.RPM_RIGHT) ? (AaHud.RPM_W_PX + 12) : 8;
                        int sx = w - AaHud.STAT_W_PX - rightPad;
                        int sy = (pos == AaHud.POS_TOP_RIGHT) ? (h - AaHud.STAT_H_PX - 8)
                                : (pos == AaHud.POS_BOT_RIGHT) ? (wantInd ? 66 : 12)
                                : ((h - AaHud.STAT_H_PX) / 2);
                        GLES20.glViewport(sx, sy, AaHud.STAT_W_PX, AaHud.STAT_H_PX);
                        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, statTexId);
                        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
                    } else {
                        lastStatSig = "";
                    }

                    if (wantInd) {
                        boolean lit = (SystemClock.uptimeMillis() / 400) % 2 == 0;
                        int bw = Math.min(w - 20, 360);
                        int bh = 44;
                        GLES20.glViewport((w - bw) / 2, 14, bw, bh);
                        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ovTexIds[lit ? 0 : 1]);
                        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
                    }
                    if (wantCalls) {
                        String ct = Calls.uiTitle();
                        String[] rows = Calls.uiRows();
                        int sel = Calls.uiIdx();
                        boolean conf = Calls.uiConfirm();
                        String hint = Calls.uiHint();
                        String csig = ct + "|" + sel + "|" + conf + "|" + hint + "|" + android.text.TextUtils.join(",", rows);
                        if (!csig.equals(lastCallSig)) {
                            lastCallSig = csig;
                            android.graphics.Bitmap cb = AaHud.renderCallList(ct, rows, sel, conf, hint);
                            callH = cb.getHeight();
                            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, callTexId);
                            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, cb, 0);
                            cb.recycle();
                        }
                        if (callH > 0) {
                            int ch = Math.min(h - 12, callH);
                            int cwPx = Math.min(w - 16, AaHud.LIST_W_PX);
                            GLES20.glViewport((w - cwPx) / 2, (h - ch) / 2, cwPx, ch);
                            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, callTexId);
                            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
                        }
                    } else {
                        lastCallSig = "";
                    }
                    if (wantAaMsg) {
                        if (lastMsgState != aaState) {
                            lastMsgState = aaState;
                            android.graphics.Bitmap mbm = makeAaMsgBitmap(w, h, aaState == AaReceiver.SERVER_STUCK);
                            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, msgTexId);
                            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, mbm, 0);
                            mbm.recycle();
                        }
                        GLES20.glViewport(0, 0, w, h);
                        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, msgTexId);
                        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
                    }
                    if (wantIntro) {
                        float tNorm = Math.min(1f, (SystemClock.uptimeMillis() - introStartMs) / (float) ClusterIntro.DURATION_MS);
                        android.graphics.Bitmap ibm = ClusterIntro.render(introMode, tNorm, ctxApp, false);
                        GLES20.glViewport(0, 0, w, h);
                        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, introTexId);
                        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, ibm, 0);
                        ibm.recycle();
                        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
                    }
                    GLES20.glDisable(GLES20.GL_BLEND);
                }

                EGLExt.eglPresentationTimeANDROID(dpy, surf, System.nanoTime() - t0);
                EGL14.eglSwapBuffers(dpy, surf);

                // Optional uncropped preview mirror for the live crop editor (zero work when closed)
                Surface wantPv = previewSurf;
                if (wantPv != pvBound) {
                    if (pvEgl != EGL14.EGL_NO_SURFACE) {
                        EGL14.eglDestroySurface(dpy, pvEgl);
                        pvEgl = EGL14.EGL_NO_SURFACE;
                    }
                    pvBound = null;
                    if (wantPv != null && wantPv.isValid()) {
                        try {
                            pvEgl = EGL14.eglCreateWindowSurface(dpy, cfg[0], wantPv, new int[]{EGL14.EGL_NONE}, 0);
                            if (pvEgl != EGL14.EGL_NO_SURFACE) pvBound = wantPv;
                        } catch (Throwable ignored) {
                            pvEgl = EGL14.EGL_NO_SURFACE;
                        }
                    }
                }
                if (pvEgl != EGL14.EGL_NO_SURFACE && pvBound != null && pvBound.isValid()) {
                    try {
                        EGL14.eglMakeCurrent(dpy, pvEgl, pvEgl, ctx);
                        GLES20.glViewport(0, 0, Math.max(1, previewW), Math.max(1, previewH));
                        GLES20.glUseProgram(prog);
                        quad.position(0); GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, quad); GLES20.glEnableVertexAttribArray(aPos);
                        quad.position(2); GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 16, quad); GLES20.glEnableVertexAttribArray(aTex);
                        GLES20.glUniformMatrix4fv(uM, 1, false, m, 0);
                        GLES20.glUniform4f(uC, 0f, 0f, 1f, 1f);
                        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
                        EGL14.eglSwapBuffers(dpy, pvEgl);
                    } catch (Throwable ignored) {
                        try { EGL14.eglDestroySurface(dpy, pvEgl); } catch (Exception ignored2) {}
                        pvEgl = EGL14.EGL_NO_SURFACE;
                        pvBound = null;
                    } finally {
                        EGL14.eglMakeCurrent(dpy, surf, surf, ctx);
                    }
                }

                frames++;
                next += period;
                long wait = next - SystemClock.uptimeMillis();
                if (wait > 0) SystemClock.sleep(wait);
                else { late++; next = SystemClock.uptimeMillis(); }
            }
            if (ovReady) {
                try { GLES20.glDeleteTextures(2, ovTexIds, 0); } catch (Exception ignored) {}
                if (rpmTexId != 0) try { GLES20.glDeleteTextures(1, new int[]{rpmTexId}, 0); } catch (Exception ignored) {}
                if (statTexId != 0) try { GLES20.glDeleteTextures(1, new int[]{statTexId}, 0); } catch (Exception ignored) {}
                if (callTexId != 0) try { GLES20.glDeleteTextures(1, new int[]{callTexId}, 0); } catch (Exception ignored) {}
                if (introTexId != 0) try { GLES20.glDeleteTextures(1, new int[]{introTexId}, 0); } catch (Exception ignored) {}
                if (msgTexId != 0) try { GLES20.glDeleteTextures(1, new int[]{msgTexId}, 0); } catch (Exception ignored) {}
                try { GLES20.glDeleteProgram(ovProg); } catch (Exception ignored) {}
            }
            if (pvEgl != EGL14.EGL_NO_SURFACE) {
                try { EGL14.eglDestroySurface(dpy, pvEgl); } catch (Exception ignored) {}
            }
        } catch (Throwable e) {
            L.i("Pacer error: " + e);
            ready.countDown();
        } finally {
            try { if (mapSurface != null) mapSurface.release(); } catch (Exception ignored) {}
            try { if (st != null) st.release(); } catch (Exception ignored) {}
            EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
            if (surf != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(dpy, surf);
            if (ctx != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(dpy, ctx);
            EGL14.eglTerminate(dpy);
        }
    }

    private static int makeIndicatorTex(boolean lit) {
        int bw = 360, bh = 44;
        android.graphics.Bitmap bm = android.graphics.Bitmap.createBitmap(bw, bh, android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas c = new android.graphics.Canvas(bm);
        android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        p.setColor(lit ? android.graphics.Color.rgb(255, 170, 0) : 0xE6101318);
        c.drawRoundRect(new android.graphics.RectF(0, 0, bw, bh), 10f, 10f, p);
        p.setColor(lit ? android.graphics.Color.BLACK : android.graphics.Color.rgb(255, 170, 0));
        p.setTextSize(24f);
        p.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        p.setTextAlign(android.graphics.Paint.Align.CENTER);
        c.drawText("INDICATOR ON", bw / 2f, 31f, p);
        int[] id = new int[1];
        GLES20.glGenTextures(1, id, 0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id[0]);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bm, 0);
        bm.recycle();
        return id[0];
    }

    private static android.graphics.Bitmap makeAaMsgBitmap(int w, int h, boolean stuck) {
        android.graphics.Bitmap bm = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas c = new android.graphics.Canvas(bm);
        c.drawColor(android.graphics.Color.rgb(12, 15, 22));
        android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        p.setTextAlign(android.graphics.Paint.Align.CENTER);
        p.setColor(stuck ? android.graphics.Color.rgb(251, 191, 36) : android.graphics.Color.rgb(248, 113, 113));
        p.setTextSize(26f);
        p.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        c.drawText(stuck ? "AA Server Stuck" : "Android Auto Off", w / 2f, h / 2f - 22f, p);
        p.setColor(android.graphics.Color.rgb(220, 226, 236));
        p.setTextSize(19f);
        p.setTypeface(android.graphics.Typeface.DEFAULT);
        if (stuck) {
            c.drawText("Stop & Start head unit server", w / 2f, h / 2f + 14f, p);
            c.drawText("in AA dev settings on your phone", w / 2f, h / 2f + 40f, p);
        } else {
            c.drawText("Start head unit server", w / 2f, h / 2f + 14f, p);
            c.drawText("on your phone", w / 2f, h / 2f + 40f, p);
        }
        return bm;
    }

    private static int program(String vs, String fs) {
        int p = GLES20.glCreateProgram();
        GLES20.glAttachShader(p, shader(GLES20.GL_VERTEX_SHADER, vs));
        GLES20.glAttachShader(p, shader(GLES20.GL_FRAGMENT_SHADER, fs));
        GLES20.glLinkProgram(p);
        int[] ok = new int[1];
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0);
        if (ok[0] == 0) throw new RuntimeException("link: " + GLES20.glGetProgramInfoLog(p));
        return p;
    }

    private static int shader(int type, String src) {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, src);
        GLES20.glCompileShader(s);
        int[] ok = new int[1];
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) throw new RuntimeException("shader: " + GLES20.glGetShaderInfoLog(s));
        return s;
    }
}
