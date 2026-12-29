package dev.sage.rtxmirror;

import android.graphics.*;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.net.Network;
import android.os.SystemClock;
import android.view.Surface;
import java.io.InputStream;
import java.net.*;
import java.nio.ByteBuffer;

/**
 * Draws a test pattern offscreen into the H.264 encoder and sends RTP over UDP to the cluster.
 * Nothing here uses the phone display, so it keeps running with the screen off.
 * Ports and format come from our protocol notes and are not yet verified on the real cluster.
 */
public final class Streamer {
    public static final String CLUSTER_IP = "192.168.1.1";
    public static final int VIDEO_PORT = 5000, ACK_PORT = 5001, CONTROL_PORT = 4444, HEARTBEAT_PORT = 2000;
    public static final int W = 416, H = 320, KEYFRAME_S = 3;
    /** 9 (proven) or 15 (v0.36 option, as DashNav shows the cluster copes when frames are evenly paced). */
    public volatile int fps = 9;
    /** More frames need more bits each second to stay as sharp. */
    private int bitrate() { return fps >= 15 ? 800_000 : 550_000; }
    public static int chosenFps(android.content.Context c) {
        android.content.SharedPreferences p = c.getSharedPreferences("p", android.content.Context.MODE_PRIVATE);
        return p.getInt("fps", 9) >= 15 && !p.getBoolean("fps_fell_back", false) ? 15 : 9;
    }
    private long startMs;
    /** At 15 fps, signs of a struggling cluster (it reconnects, loses network, or stops answering) switch the next start back to 9. */
    private void fallbackCheck(String why) {
        if (fps < 15) return;
        android.content.SharedPreferences p = appCtx.getSharedPreferences("p", android.content.Context.MODE_PRIVATE);
        if (p.getBoolean("fps_fell_back", false)) return;
        p.edit().putBoolean("fps_fell_back", true).putLong("fps_fell_back_t", System.currentTimeMillis()).apply();
        L.i("Video: 15 fps looks too much for the cluster (" + why + "). The next start uses 9 fps.");
        try { DataLog.get(appCtx).event("fps", "fell back to 9: " + why); } catch (Exception ignored) {}
    }

    public final Network net;
    private volatile long lastCtlRxMs = 0;
    private String lastCtlSig = "";
    private volatile long udpErrors;
    private volatile boolean running;
    private volatile boolean dead = false;
    private volatile boolean netLostFired = false;
    private volatile boolean projOn = false;
    private volatile boolean introTriggered = false;
    private int consecutiveUdpErr = 0;
    private MediaCodec codec;
    private Surface input;
    private DatagramSocket videoSock, ackSock;
    private ServerSocket controlServer;
    private final ClusterVideo cv = new ClusterVideo();
    private volatile long packets, keyframes;
    private volatile int maxKfBytes;
    private long lastTs;
    private DatagramSocket out;
    private InetAddress dst;
    public volatile Boolean projection = null;
    public Runnable onProjection;
    public Runnable onNetLost;
    public volatile boolean mapMode = false;
    public boolean isDead() { return dead || !running; }
    private void triggerNetLost(String why) {
        if (!running || netLostFired) return;
        netLostFired = true;
        dead = true;
        fallbackCheck(why);
        L.i("Video: network lost (" + why + "), requesting WiFi rejoin");
        Runnable cb = onNetLost;
        if (cb != null) main.post(cb);
    }
    private android.hardware.display.VirtualDisplay vd;
    private GlPacer pacer;
    private MapPresentation pres;
    private NavPresentation navPres;
    private android.location.LocationManager lm;
    private android.location.LocationListener ll;
    private volatile long outFrames, fixes, dropped;
    private long winStart, winFrames, lastSendMs;
    private boolean holdUntilKey;
    private Thread statT;
    private final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
    private int rollSeq = 0, frameSeq = 0;
    private Thread drawT, drainT, ackT, ctlT, hbT;
    public volatile long frames, bytesOut, acks, hbOk, hbFail, ctlConns;
    private long startNs;

    private final android.content.Context appCtx;
    public Streamer(Network n, android.content.Context c) { net = n; appCtx = c.getApplicationContext(); }

    public void start() throws Exception {
        running = true;
        startMs = SystemClock.elapsedRealtime();
        fps = chosenFps(appCtx);
        dst = InetAddress.getByName(CLUSTER_IP);
        videoSock = new DatagramSocket();
        videoSock.setSendBufferSize(65536);
        net.bindSocket(videoSock);

        MediaFormat f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, W, H);
        f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        f.setInteger(MediaFormat.KEY_BIT_RATE, bitrate());
        f.setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR);
        f.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
        f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, KEYFRAME_S);
        f.setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline);
        f.setInteger(MediaFormat.KEY_LEVEL, MediaCodecInfo.CodecProfileLevel.AVCLevel31);
        f.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0);
        f.setInteger(MediaFormat.KEY_PREPEND_HEADER_TO_SYNC_FRAMES, 1);
        if (!mapMode) {
            f.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 1_000_000L / fps);
            f.setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, fps);
        }
        f.setFloat(MediaFormat.KEY_OPERATING_RATE, fps);
        try { f.setInteger(MediaFormat.KEY_LATENCY, 1); } catch (Exception ignored) {}
        try { f.setInteger(MediaFormat.KEY_PRIORITY, 0); } catch (Exception ignored) {}
        codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        L.i("Video: encoder " + codec.getName() + ", " + W + "x" + H + " H.264 baseline, " + bitrate() / 1000 + " kbps CBR, " + fps + " fps, keyframe every " + KEYFRAME_S + " s");
        codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        input = codec.createInputSurface();
        codec.start();
        startNs = System.nanoTime();

        drainT = new Thread(this::drainLoop, "drain"); drainT.start();
        if (mapMode) startMap(); else { drawT = new Thread(this::drawLoop, "draw"); drawT.start(); }
        ackT = new Thread(this::ackLoop, "ack"); ackT.start();
        ctlT = new Thread(this::controlLoop, "control"); ctlT.start();
        hbT = new Thread(this::heartbeatLoop, "heartbeat"); hbT.start();
        L.i("Video: sending RTP to " + CLUSTER_IP + ":" + VIDEO_PORT + ", listening UDP " + ACK_PORT + " and TCP " + CONTROL_PORT + ", heartbeat TCP " + HEARTBEAT_PORT);
    }

    /** Ask for GPS again, after Android allowed it (app opened or notification tapped). */
    public void restartGps() {
        main.post(() -> {
            if (lm == null || ll == null) return;
            try {
                lm.removeUpdates(ll);
                lm.requestLocationUpdates(android.location.LocationManager.GPS_PROVIDER, 1000, 0, ll, android.os.Looper.getMainLooper());
                L.i("GPS: listening again");
            } catch (SecurityException se) { L.i("GPS: still not allowed"); }
        });
    }

    private Surface mirrorSurface;

    /** GPS for navigation and logging while mirroring (the map path sets it up itself). */
    private void startGps() {
        lm = appCtx.getSystemService(android.location.LocationManager.class);
        ll = loc -> {
            fixes++;
            Bike.onLocation(loc);
            if (fixes == 1) L.i("GPS: first fix, accuracy " + Math.round(loc.getAccuracy()) + " m");
            Nav.onLocation(loc);
        };
        try { lm.requestLocationUpdates(android.location.LocationManager.GPS_PROVIDER, 1000, 0, ll, android.os.Looper.getMainLooper()); }
        catch (SecurityException se) { L.i("GPS: location permission missing. Allow Location for this app."); }
    }

    /** Phone mirroring: the screen is captured in portrait, then a 416x320 window of it goes to the cluster. */
    private void startMirror() {
        android.util.DisplayMetrics dm = appCtx.getResources().getDisplayMetrics();
        int sw = Math.min(dm.widthPixels, dm.heightPixels), sh = Math.max(dm.widthPixels, dm.heightPixels);
        int cw = 624, chh = Math.round(624f * sh / sw); // 1.5x the cluster width keeps text readable after scaling
        pacer = new GlPacer(input, W, H, fps, cw, chh);
        final Surface s;
        try { s = pacer.start(); } catch (InterruptedException e) { return; }
        if (s == null) { L.i("Mirror: pacer failed to start"); return; }
        float winH = (cw * (float) H / W) / chh; // window height as a part of the screen
        float y = Math.max(0, Math.min(1 - winH, Mirror.cropY(appCtx) - winH / 2));
        pacer.cx = 0; pacer.cw = 1; pacer.ch = winH; pacer.cy = 1 - y - winH; // texture y runs from the bottom
        mirrorSurface = s;
        main.post(() -> {
            try {
                Mirror.attach(s, cw, chh, dm.densityDpi / 2);
                L.i("Mirror: sending a 416x320 window of the phone screen at " + fps + " fps");
            } catch (Exception e) { L.i("Mirror: capture failed (" + e.getMessage() + ")"); }
            startGps();
        });
    }

    private boolean aaActive;
    private Thread aaWatchT;

    /** Android Auto source: decodes AA 800x480 H.264 into GlPacer, crops to 416x320, paces to steady fps. */
    private void startAa() {
        AaReceiver.stopAndWait(1500);
        pacer = new GlPacer(input, W, H, fps, AaReceiver.VIDEO_W, AaReceiver.VIDEO_H);
        float[] c = AaReceiver.loadCrop(appCtx);
        AaReceiver.applyCropToPacer(pacer, c[0], c[1], c[2], c[3]);
        AaReceiver.activePacer = pacer;
        final Surface s;
        try { s = pacer.start(); } catch (InterruptedException e) { AaReceiver.activePacer = null; return; }
        if (s == null) { AaReceiver.activePacer = null; L.i("AA: pacer failed to start"); return; }
        aaActive = true;
        AaReceiver.start(appCtx, s, null);
        L.i(String.format(java.util.Locale.US,
                "AA: sending cropped 416x320 at steady %d fps (crop x=%.2f y=%.2f w=%.2f h=%.2f)",
                fps, c[0], c[1], c[2], c[3]));
        main.post(this::startGps);
        // Auto-retry if the AA head unit server isn't up yet or drops unexpectedly (EOF / timeout / reset).
        aaWatchT = new Thread(() -> {
            long backoffMs = 2000;
            long upSince = SystemClock.elapsedRealtime();
            boolean wasRunning = AaReceiver.running;
            while (running && aaActive) {
                SystemClock.sleep(500);
                if (!running || !aaActive) break;
                if (projOn && !introTriggered && AaReceiver.videoLive() && pacer != null) {
                    introTriggered = true;
                    pacer.triggerIntro(150);
                }
                if (AaReceiver.running) {
                    if (!wasRunning) {
                        wasRunning = true;
                        upSince = SystemClock.elapsedRealtime();
                    } else if (SystemClock.elapsedRealtime() - upSince > 10_000) {
                        backoffMs = 2000;
                    }
                    continue;
                }
                wasRunning = false;
                L.i("AA: not connected, retrying in " + (backoffMs / 1000) + " s...");
                long waitEnd = SystemClock.elapsedRealtime() + backoffMs;
                while (running && aaActive && !AaReceiver.running && SystemClock.elapsedRealtime() < waitEnd) {
                    SystemClock.sleep(250);
                }
                if (!running || !aaActive || AaReceiver.running) continue;
                AaReceiver.start(appCtx, s, null);
                wasRunning = AaReceiver.running;
                upSince = SystemClock.elapsedRealtime();
                backoffMs = Math.min(10_000, backoffMs + 2000);
            }
        }, "aa-retry");
        aaWatchT.start();
        statT = new Thread(() -> {
            long lastOut = 0, lastPkts = 0, lastBytes = 0, lastKeys = 0, lastUdpErr = 0, lastHbOk = 0, lastHbFail = 0;
            long lastMs = SystemClock.elapsedRealtime();
            while (running) {
                SystemClock.sleep(10_000);
                if (!running) break;
                long nowMs = SystemClock.elapsedRealtime();
                double sec = Math.max(0.5, (nowMs - lastMs) / 1000.0);
                long dOut = outFrames - lastOut, dPkts = packets - lastPkts, dBytes = bytesOut - lastBytes;
                long dKeys = keyframes - lastKeys, dErr = udpErrors - lastUdpErr;
                long dHbOk = hbOk - lastHbOk, dHbFail = hbFail - lastHbFail;
                boolean pv = pacer != null && pacer.hasPreviewSurface();
                long ctlAgeS = lastCtlRxMs == 0 ? -1 : (nowMs - lastCtlRxMs) / 1000;
                int kfMax = maxKfBytes;
                maxKfBytes = 0;
                android.os.PowerManager pm = (android.os.PowerManager) appCtx.getSystemService(android.content.Context.POWER_SERVICE);
                L.i(String.format(java.util.Locale.US,
                        "AA cluster: %.1f fps out, %d pkts, %.1f KB/s, %d keys (max %.1f KB), err %d, hb %d/%d, ctl %ds, %d dropped, %d late, %d GPS fixes, pv %s, screen %s",
                        dOut / sec, dPkts, (dBytes / 1024.0) / sec, dKeys, kfMax / 1024.0, dErr, dHbOk, dHbFail, ctlAgeS,
                        dropped, pacer == null ? 0 : pacer.late, fixes, pv ? "on" : "off", pm.isInteractive() ? "on" : "OFF"));
                lastOut = outFrames; lastPkts = packets; lastBytes = bytesOut; lastKeys = keyframes;
                lastUdpErr = udpErrors; lastHbOk = hbOk; lastHbFail = hbFail; lastMs = nowMs;
            }
        }, "aa-stats");
        statT.start();
    }

    private void startMap() {
        if (Mirror.active()) { startMirror(); return; }
        if (AaReceiver.enabled(appCtx)) { startAa(); return; }
        // The pacer copies the map into the encoder at exactly fps, so the encoder never floods or starves.
        pacer = new GlPacer(input, W, H, fps);
        final Surface mapSurface;
        try { mapSurface = pacer.start(); } catch (InterruptedException e) { return; }
        if (mapSurface == null) { L.i("Map: pacer failed to start"); return; }
        L.i("Video: steady " + fps + " fps pacer running");
        java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        main.post(() -> {
            try {
                android.hardware.display.DisplayManager dm = appCtx.getSystemService(android.hardware.display.DisplayManager.class);
                vd = dm.createVirtualDisplay("rtx-cluster", W, H, 160, mapSurface,
                        android.hardware.display.DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION
                        | android.hardware.display.DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY);
                if (GoogleNav.wantSdk(appCtx) && GoogleNav.ready()) {
                    navPres = new NavPresentation(appCtx, vd.getDisplay());
                    navPres.show();
                    L.i("GoogleNav: Google navigation is drawing on the cluster display");
                } else {
                    pres = new MapPresentation(appCtx, vd.getDisplay());
                    pres.show();
                    L.i("Map: drawing on a private " + W + "x" + H + " display that feeds the encoder");
                }
                lm = appCtx.getSystemService(android.location.LocationManager.class);
                ll = loc -> {
                    fixes++;
                    Bike.onLocation(loc);
                    if (fixes == 1) L.i("GPS: first fix, accuracy " + Math.round(loc.getAccuracy()) + " m");
                    Nav.onLocation(loc);
                    if (pres != null) pres.onLocation(loc);
                };
                try {
                    android.location.Location lk = lm.getLastKnownLocation(android.location.LocationManager.GPS_PROVIDER);
                    if (lk == null) lk = lm.getLastKnownLocation(android.location.LocationManager.NETWORK_PROVIDER);
                    if (lk != null && pres != null) pres.onLocation(lk);
                    lm.requestLocationUpdates(android.location.LocationManager.GPS_PROVIDER, 1000, 0, ll, android.os.Looper.getMainLooper());
                } catch (SecurityException se) { L.i("GPS: location permission missing. Allow Location for this app."); }
            } catch (Exception e) { L.i("Map start failed: " + e); }
            done.countDown();
        });
        try { done.await(5, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
        statT = new Thread(() -> {
            long lastOut = 0, lastR = 0, lastPkts = 0, lastBytes = 0, lastKeys = 0, lastUdpErr = 0, lastHbOk = 0, lastHbFail = 0;
            long lastMs = SystemClock.elapsedRealtime();
            while (running) {
                SystemClock.sleep(10_000);
                if (!running) break;
                long nowMs = SystemClock.elapsedRealtime();
                double sec = Math.max(0.5, (nowMs - lastMs) / 1000.0);
                android.os.PowerManager pm = appCtx.getSystemService(android.os.PowerManager.class);
                long r = pres == null ? 0 : pres.renders;
                L.i(String.format(java.util.Locale.US,
                        "Map: %.1f fps out, %.1f redraws/s, %d pkts, %.1f KB/s, %d keys, err %d, hb %d/%d, %d dropped, %d late, %d GPS fixes, screen %s",
                        (outFrames - lastOut) / sec, (r - lastR) / sec, packets - lastPkts,
                        ((bytesOut - lastBytes) / 1024.0) / sec, keyframes - lastKeys, udpErrors - lastUdpErr,
                        hbOk - lastHbOk, hbFail - lastHbFail, dropped, pacer == null ? 0 : pacer.late, fixes,
                        pm.isInteractive() ? "on" : "OFF"));
                lastOut = outFrames; lastR = r; lastPkts = packets; lastBytes = bytesOut; lastKeys = keyframes;
                lastUdpErr = udpErrors; lastHbOk = hbOk; lastHbFail = hbFail; lastMs = nowMs;
            }
        }, "map-stats");
        statT.start();
    }

    public void stop() {
        running = false;
        main.post(() -> {
            try { if (lm != null && ll != null) lm.removeUpdates(ll); } catch (Exception ignored) {}
            try { if (pres != null) pres.dismiss(); } catch (Exception ignored) {}
            try { if (navPres != null) { navPres.release(); navPres.dismiss(); } } catch (Exception ignored) {}
            try { if (vd != null) vd.release(); } catch (Exception ignored) {}
            if (mirrorSurface != null) Mirror.detach(mirrorSurface);
        });
        if (aaActive) {
            aaActive = false;
            AaReceiver.activePacer = null;
            if (aaWatchT != null) aaWatchT.interrupt();
            AaReceiver.stopAndWait(1500);
            if (aaWatchT != null) try { aaWatchT.join(500); } catch (InterruptedException ignored) {}
        }
        if (pacer != null) pacer.stop();
        try { if (controlServer != null) controlServer.close(); } catch (Exception ignored) {}
        try { if (ackSock != null) ackSock.close(); } catch (Exception ignored) {}
        for (Thread t : new Thread[]{drawT, drainT, hbT}) { try { if (t != null) t.join(2500); } catch (Exception ignored) {} }
        try { if (codec != null) { codec.stop(); codec.release(); } } catch (Exception ignored) {}
        try { if (input != null) input.release(); } catch (Exception ignored) {}
        try { if (videoSock != null) videoSock.close(); } catch (Exception ignored) {}
        L.i("Video: stopped. " + stats());
    }

    public String stats() {
        return String.format(java.util.Locale.US, "projection %s, frames %d, packets %d, sent %d KB, send errors %d, acks %d, heartbeat ok %d fail %d, control conns %d",
                projection == null ? "not set" : (projection ? "ON" : "off"), frames, packets, bytesOut / 1024, udpErrors, acks, hbOk, hbFail, ctlConns);
    }

    private void drawLoop() {
        try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY); } catch (Exception ignored) {}
        long statT = SystemClock.uptimeMillis(), statF = 0, slow = 0;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        int[] bars = {Color.WHITE, Color.YELLOW, Color.CYAN, Color.GREEN, Color.MAGENTA, Color.RED, Color.BLUE, Color.BLACK};
        long next = SystemClock.uptimeMillis();
        while (running) {
            Canvas c = null;
            try {
                c = input.lockHardwareCanvas();
                long n = frames;
                int bw = W / bars.length;
                for (int i = 0; i < bars.length; i++) { p.setColor(bars[i]); c.drawRect(i * bw, 0, (i + 1) * bw, H * 0.55f, p); }
                p.setColor(Color.rgb(20, 20, 30)); c.drawRect(0, H * 0.55f, W, H, p);
                p.setColor(Color.WHITE); p.setTextSize(30); p.setFakeBoldText(true);
                c.drawText("SAGE TEST", 16, H * 0.55f + 40, p);
                p.setTextSize(22); p.setFakeBoldText(false);
                c.drawText("frame " + n + "   " + fps + " fps", 16, H * 0.55f + 72, p);
                c.drawText(new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(new java.util.Date()), 16, H * 0.55f + 100, p);
                float x = (n * 12) % W; p.setColor(Color.rgb(255, 140, 0));
                c.drawCircle(x, H * 0.55f + 125, 10, p);
                frames++;
            } catch (Exception e) {
                L.i("Draw error: " + e); SystemClock.sleep(500);
            } finally {
                if (c != null) try { input.unlockCanvasAndPost(c); } catch (Exception ignored) {}
            }
            long nowT = SystemClock.uptimeMillis();
            if (nowT - next > 60) slow++;
            if (nowT - statT >= 10_000) {
                android.os.PowerManager pm = (android.os.PowerManager) appCtx.getSystemService(android.content.Context.POWER_SERVICE);
                L.i(String.format(java.util.Locale.US, "Video: %.1f fps over 10 s, %d late frames, screen %s", (frames - statF) * 1000.0 / (nowT - statT), slow, pm.isInteractive() ? "on" : "OFF"));
                statT = nowT; statF = frames; slow = 0;
            }
            next += 1000 / Math.max(1, fps);
            long wait = next - SystemClock.uptimeMillis();
            if (wait > 0) SystemClock.sleep(wait); else next = SystemClock.uptimeMillis();
        }
        try { codec.signalEndOfInputStream(); } catch (Exception ignored) {}
    }

    private void drainLoop() {
        try { android.os.Process.setThreadPriority(-8); } catch (Exception ignored) {}
        MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();
        byte[] tmp = new byte[256 * 1024];
        while (running) {
            int idx;
            try { idx = codec.dequeueOutputBuffer(bi, 100_000); }
            catch (Exception e) {
                if (running) L.i("Video: drainLoop exited with error: " + e.getClass().getSimpleName() + ": " + e.getMessage());
                break;
            }
            if (idx < 0) continue;
            ByteBuffer ob = codec.getOutputBuffer(idx);
            int len = Math.min(bi.size, tmp.length);
            if (ob != null && len > 0) {
                ob.position(bi.offset); ob.get(tmp, 0, len);
                if ((bi.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                    cv.packetize(tmp, len, 0);
                    L.i("Video: got SPS and PPS (" + len + " B)");
                } else {
                    boolean key = (bi.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
                    long nowMs = SystemClock.elapsedRealtime();
                    if (nowMs - winStart >= 1000) { winStart = nowMs; winFrames = 0; }
                    // Safety net only: the pacer already feeds exactly fps. Never send more than fps + 3 frames in any second.
                    if (holdUntilKey && !key) { dropped++; codec.releaseOutputBuffer(idx, false); continue; }
                    if (winFrames >= fps + 3) {
                        dropped++;
                        if (!holdUntilKey) {
                            holdUntilKey = true;
                            try { android.os.Bundle rb = new android.os.Bundle(); rb.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0); codec.setParameters(rb); } catch (Exception ignored) {}
                            if (dropped < 20 || dropped % 100 == 0) L.i("Safety: frame rate over limit, dropped frames until the next keyframe (" + dropped + " dropped so far)");
                        }
                        codec.releaseOutputBuffer(idx, false);
                        continue;
                    }
                    holdUntilKey = false;
                    winFrames++; lastSendMs = nowMs;
                    if (key) { keyframes++; if (len > maxKfBytes) maxKfBytes = len; if (keyframes <= 3) L.i("Video: keyframe " + keyframes + ", " + len + " bytes"); }
                    outFrames++;
                    long ts = Math.max(lastTs + 1, SystemClock.elapsedRealtime());
                    lastTs = ts;
                    java.util.List<byte[]> pk = cv.packetize(tmp, len, ts);
                    for (int k = 0; k < pk.size() && running; k++) {
                        byte[] p = pk.get(k);
                        try {
                            videoSock.send(new DatagramPacket(p, p.length, dst, VIDEO_PORT));
                            bytesOut += p.length; packets++; consecutiveUdpErr = 0;
                        } catch (Exception e) {
                            udpErrors++; consecutiveUdpErr++;
                            if (udpErrors <= 3 || udpErrors % 200 == 0) L.i("UDP send error #" + udpErrors + ": " + e.getMessage());
                            String msg = e.getMessage() == null ? "" : e.getMessage();
                            if (consecutiveUdpErr >= 5 && (msg.contains("ENETUNREACH") || msg.contains("ENONET") || msg.contains("unreachable"))) {
                                triggerNetLost("UDP " + msg + " x" + consecutiveUdpErr);
                            }
                        }
                        if (pk.size() > 2 && k + 1 < pk.size()) java.util.concurrent.locks.LockSupport.parkNanos(pk.size() > 12 ? 900_000L : 450_000L);
                    }
                }
            }
            codec.releaseOutputBuffer(idx, false);
            if ((bi.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
        }
    }

    private void ackLoop() {
        try {
            ackSock = new DatagramSocket(null);
            ackSock.setReuseAddress(true);
            ackSock.bind(new InetSocketAddress(ACK_PORT));
            byte[] buf = new byte[2048];
            while (running) {
                DatagramPacket dp = new DatagramPacket(buf, buf.length);
                ackSock.receive(dp);
                acks++;
                if (acks <= 5) L.i("UDP " + ACK_PORT + " rx from " + dp.getAddress().getHostAddress() + " (" + dp.getLength() + " B): " + L.hex(buf, 0, Math.min(32, dp.getLength())));
            }
        } catch (Exception e) { if (running) L.i("Ack listener stopped: " + e.getMessage()); }
    }

    private void controlLoop() {
        try {
            controlServer = new ServerSocket();
            controlServer.setReuseAddress(true);
            controlServer.bind(new InetSocketAddress(CONTROL_PORT));
            while (running) {
                Socket s = controlServer.accept();
                ctlConns++;
                if (ctlConns > 1) fallbackCheck("cluster reconnected to us");
                L.i("TCP " + CONTROL_PORT + ": cluster connected from " + s.getInetAddress().getHostAddress());
                new Thread(() -> readLog(s, "TCP " + CONTROL_PORT, 3), "ctl-read").start();
            }
        } catch (Exception e) { if (running) L.i("Control listener stopped: " + e.getMessage()); }
    }

    private void readLog(Socket s, String tag, int maxShown) {
        try (Socket sock = s; InputStream in = sock.getInputStream()) {
            byte[] b = new byte[512]; int n, shown = 0;
            while (running && (n = in.read(b)) > 0) {
                lastCtlRxMs = SystemClock.elapsedRealtime();
                if (shown < maxShown) {
                    L.i(tag + " rx " + n + " B: " + L.hex(b, 0, Math.min(48, n)));
                } else if (n >= 19) {
                    // Log only when non-counter bytes change (ignore rolling seq bytes 6 and 19)
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < Math.min(n, 22); i++) {
                        if (i == 6 || i == 19) continue;
                        sb.append(String.format(java.util.Locale.US, "%02X", b[i] & 0xFF));
                    }
                    String sig = sb.toString();
                    if (lastCtlSig.isEmpty()) {
                        lastCtlSig = sig;
                    } else if (!sig.equals(lastCtlSig)) {
                        lastCtlSig = sig;
                        L.i(tag + " status changed (" + n + " B): " + L.hex(b, 0, Math.min(24, n)));
                    }
                }
                shown++;
            }
            L.i(tag + ": closed by cluster after " + shown + " frames");
        } catch (Exception e) { if (running) L.i(tag + ": " + e.getMessage()); }
    }

    /** Every 0.75 s: open TCP to the cluster's port 2000, send one heartbeat frame, wait 250 ms, close. */
    private void heartbeatLoop() {
        int fails = 0, beats = 0;
        while (running) {
            Boolean proj = beats < 3 ? null : Boolean.TRUE;
            if (beats == 3) {
                projection = Boolean.TRUE;
                projOn = true;
                L.i("Heartbeat: asking the cluster to show our video (projection ON), route frames on, fresh keyframe");
                if (pacer != null && (!aaActive || AaReceiver.videoLive())) {
                    introTriggered = true;
                    pacer.triggerIntro(350);
                }
                if (onProjection != null) onProjection.run();
                try { android.os.Bundle b = new android.os.Bundle(); b.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0); codec.setParameters(b); } catch (Exception ignored) {}
            }
            byte[] f = ClusterVideo.heartbeat(rollSeq++, frameSeq++, proj);
            try {
                beat(f, 2000, 250);
                hbOk++; fails = 0; beats++;
                if (hbOk <= 2) L.i("Heartbeat sent: " + L.hex(f));
                SystemClock.sleep(750);
            } catch (Exception e) {
                hbFail++; fails++;
                String msg = e.getMessage() == null ? "" : e.getMessage();
                if (fails == 4) fallbackCheck("heartbeat failed 4 times in a row");
                if (fails <= 2 || fails == 6) L.i("Heartbeat failed (" + fails + " in a row): " + msg);
                if (fails >= 2 && lastCtlRxMs > 0 && SystemClock.elapsedRealtime() - lastCtlRxMs > 12_000L) {
                    triggerNetLost("heartbeat failed " + fails + "x and TCP 4444 silent >12 s");
                } else if (fails >= 6 && (msg.contains("ENONET") || msg.contains("ENETUNREACH") || msg.contains("not on the network"))) {
                    triggerNetLost("heartbeat " + msg + " x" + fails);
                }
                SystemClock.sleep(850);
            }
        }
        for (int i = 0; i < 2; i++) {
            try { beat(ClusterVideo.heartbeat(rollSeq++, frameSeq++, Boolean.FALSE), 450, i == 0 ? 80 : 110); } catch (Exception ignored) {}
        }
        projection = Boolean.FALSE;
        L.i("Heartbeat: sent projection OFF");
    }

    private void beat(byte[] f, int connectMs, long holdMs) throws Exception {
        Socket s = new Socket();
        try {
            net.bindSocket(s);
            s.connect(new InetSocketAddress(CLUSTER_IP, HEARTBEAT_PORT), connectMs);
            s.getOutputStream().write(f);
            s.getOutputStream().flush();
            SystemClock.sleep(holdMs);
        } finally { try { s.close(); } catch (Exception ignored) {} }
    }
}
