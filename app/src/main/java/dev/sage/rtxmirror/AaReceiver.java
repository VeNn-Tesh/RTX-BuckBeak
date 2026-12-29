package dev.sage.rtxmirror;

import android.content.Context;
import android.view.Surface;

import java.net.SocketTimeoutException;
import java.util.Locale;

/**
 * Phase 1 Android Auto receiver:
 * Connects to Android Auto's developer head unit server (127.0.0.1:5277), performs version exchange
 * and TLS 1.2 client handshake with assets/identity_pw.p12, answers Service Discovery, Ping,
 * Channel Open, Video Setup, Video Focus, and Media Ack, and decodes incoming H.264 via MediaCodec.
 *
 * Not yet wired into GlPacer/Streamer/ClusterVideo (Phase 2).
 */
public final class AaReceiver {
    private AaReceiver() {}

    static final String HOST = "127.0.0.1";
    static final int PORT = 5277;
    static final String CERT_ASSET = "identity_pw.p12";
    static final String CERT_PASSWORD = "buckbeak";
    static final int VIDEO_W = 800;
    static final int VIDEO_H = 480;
    /** Default aspect-locked crop (416x320 inside 800x480): flush left, trims the RHD AA dock on the right. */
    static final float DEF_CW = (416f / 320f) / ((float) VIDEO_W / VIDEO_H); // 0.78
    static final float DEF_CH = 1.0f;
    static final float DEF_CX = 0.0f;
    static final float DEF_CY = 0.0f;

    /** Active GlPacer when streaming to the cluster, so crop edits apply live. */
    static volatile GlPacer activePacer;

    static boolean enabled(Context c) {
        return c.getSharedPreferences("p", Context.MODE_PRIVATE).getBoolean("aa_mode", true);
    }

    static void setEnabled(Context c, boolean on) {
        c.getSharedPreferences("p", Context.MODE_PRIVATE).edit().putBoolean("aa_mode", on).apply();
    }

    /** Display density advertised to Android Auto (160 dpi keeps AA's built-in on-screen keyboard usable on 800x480). */
    static int dpi(Context c) {
        return c.getSharedPreferences("p", Context.MODE_PRIVATE).getInt("aa_dpi", 160);
    }

    static void setDpi(Context c, int d) {
        c.getSharedPreferences("p", Context.MODE_PRIVATE).edit().putInt("aa_dpi", d).apply();
    }

    /** Top-down normalized crop {cx, cy, cw, ch} within the 800x480 AA frame. */
    static float[] loadCrop(Context c) {
        android.content.SharedPreferences p = c.getSharedPreferences("p", Context.MODE_PRIVATE);
        float cw = clamp(p.getFloat("aa_cw", DEF_CW), 0.25f, 1f);
        float ch = clamp(p.getFloat("aa_ch", DEF_CH), 0.25f, 1f);
        float cx = clamp(p.getFloat("aa_cx", DEF_CX), 0f, 1f - cw);
        float cy = clamp(p.getFloat("aa_cy", DEF_CY), 0f, 1f - ch);
        return new float[]{cx, cy, cw, ch};
    }

    static void saveCrop(Context c, float cx, float cy, float cw, float ch) {
        cw = clamp(cw, 0.25f, 1f);
        ch = clamp(ch, 0.25f, 1f);
        cx = clamp(cx, 0f, 1f - cw);
        cy = clamp(cy, 0f, 1f - ch);
        c.getSharedPreferences("p", Context.MODE_PRIVATE).edit()
                .putFloat("aa_cx", cx).putFloat("aa_cy", cy)
                .putFloat("aa_cw", cw).putFloat("aa_ch", ch)
                .apply();
        applyCropToPacer(activePacer, cx, cy, cw, ch);
    }

    static void resetCrop(Context c) {
        saveCrop(c, DEF_CX, DEF_CY, DEF_CW, DEF_CH);
    }

    static boolean isDefaultCrop(float[] r) {
        return Math.abs(r[0] - DEF_CX) < 0.01f && Math.abs(r[1] - DEF_CY) < 0.01f
                && Math.abs(r[2] - DEF_CW) < 0.01f && Math.abs(r[3] - DEF_CH) < 0.01f;
    }

    /** Converts top-down {cx, cy, cw, ch} to GlPacer's bottom-up OpenGL texture coordinates. */
    static void applyCropToPacer(GlPacer p, float cx, float cy, float cw, float ch) {
        if (p == null) return;
        p.cx = cx;
        p.cw = cw;
        p.ch = ch;
        p.cy = 1f - cy - ch;
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static volatile boolean nightSensorActive = false;
    private static volatile int lastNightSent = -1;

    private static boolean currentNightMode(Context c) {
        Boolean dark = Bike.bikeDark();
        if (dark != null) return dark;
        if (c != null) {
            int ui = c.getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
            if (ui == android.content.res.Configuration.UI_MODE_NIGHT_YES) return true;
            if (ui == android.content.res.Configuration.UI_MODE_NIGHT_NO) return false;
        }
        int hr = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY);
        return hr >= 18 || hr < 6;
    }

    private static void sendNightIfChanged(AaTransport tr, Context c, boolean force) {
        boolean isNight = currentNightMode(c);
        int code = isNight ? 1 : 0;
        if (!force && code == lastNightSent) return;
        lastNightSent = code;
        try {
            byte[] night = new AaProto.Writer()
                    .msg(10, new AaProto.Writer().bool(1, isNight))
                    .build();
            tr.sendEncrypted(CH_SENSOR, false, MSG_SENSOR_EVENT_IND, night);
            L.i("AA tx: night mode = " + (isNight ? "NIGHT" : "DAY") + (Bike.bikeDark() != null ? " (from bike)" : " (fallback)"));
        } catch (Exception e) {
            L.i("AA tx: night mode send failed: " + e.getMessage());
        }
    }

    // Channel layout advertised in Service Discovery Response
    private static final int CH_CONTROL = 0;
    private static final int CH_SENSOR = 1;
    private static final int CH_VIDEO = 2;
    private static final int CH_INPUT = 3;
    private static final int CH_AUDIO_GUIDANCE = 4;
    private static final int CH_AUDIO_SYSTEM = 5;
    private static final int CH_AUDIO_MEDIA = 6;
    private static final int CH_MIC = 7;
    private static final int CH_NAV = 8;

    // Common / control message IDs
    private static final int MSG_SVC_DISC_REQ = 0x0005;
    private static final int MSG_SVC_DISC_RESP = 0x0006;
    private static final int MSG_CH_OPEN_REQ = 0x0007;
    private static final int MSG_CH_OPEN_RESP = 0x0008;
    private static final int MSG_PING_REQ = 0x000B;
    private static final int MSG_PING_RESP = 0x000C;
    private static final int MSG_NAV_FOCUS_REQ = 0x000D;
    private static final int MSG_NAV_FOCUS_RESP = 0x000E;
    private static final int MSG_SHUTDOWN_REQ = 0x000F;
    private static final int MSG_SHUTDOWN_RESP = 0x0010;
    private static final int MSG_AUDIO_FOCUS_REQ = 0x0012;
    private static final int MSG_AUDIO_FOCUS_RESP = 0x0013;

    // Sensor message IDs
    private static final int MSG_SENSOR_START_REQ = 0x8001;
    private static final int MSG_SENSOR_START_RESP = 0x8002;
    private static final int MSG_SENSOR_EVENT_IND = 0x8003;

    // Video / media / mic message IDs
    private static final int MSG_MEDIA_WITH_TS = 0x0000;
    private static final int MSG_MEDIA_DATA = 0x0001;
    private static final int MSG_MEDIA_SETUP_REQ = 0x8000;
    private static final int MSG_MEDIA_START_IND = 0x8001;
    private static final int MSG_MEDIA_STOP_IND = 0x8002;
    private static final int MSG_MEDIA_SETUP_RESP = 0x8003;
    private static final int MSG_MEDIA_ACK = 0x8004;
    private static final int MSG_MIC_REQ = 0x8005;
    private static final int MSG_MIC_RESP = 0x8006;
    private static final int MSG_VIDEO_FOCUS_REQ = 0x8007;
    private static final int MSG_VIDEO_FOCUS_IND = 0x8008;

    private static final int MSG_INPUT_EVENT = 0x8001;
    private static final int MAX_UNACKED = 4;
    private static final java.util.concurrent.ExecutorService inputExec =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> new Thread(r, "aa-input"));

    public static final int SERVER_UNKNOWN = -1, SERVER_OFF = 0, SERVER_CONNECTING = 1, SERVER_LIVE = 2, SERVER_STUCK = 3;
    public static volatile int serverState = SERVER_UNKNOWN;
    private static volatile int consecutiveTimeouts = 0;

    public static volatile String status = "Stopped.";
    public static volatile boolean running = false;
    private static final Object sessionLock = new Object();
    private static volatile int sessionGen = 0;
    private static volatile long lastCloseMs = 0;
    private static final long MIN_RECONNECT_GAP_MS = 600;
    private static volatile Thread worker;
    private static volatile AaTransport activeTransport;
    private static volatile AaVideoDecoder activeDecoder;
    private static volatile Runnable onChange;

    private static volatile int sessionId = -1;
    private static final java.util.Map<Integer, Integer> audioSessions = new java.util.concurrent.ConcurrentHashMap<>();
    private static volatile long acksSent = 0, pings = 0;

    public static boolean videoLive() {
        AaVideoDecoder d = activeDecoder;
        boolean live = running && d != null && d.getDecodedFrames() > 0;
        if (live && serverState != SERVER_LIVE) {
            serverState = SERVER_LIVE;
            consecutiveTimeouts = 0;
        }
        return live;
    }

    /** Quick TCP probe to check if Android Auto's head unit server is listening on 127.0.0.1:5277. */
    public static boolean probeServer(int timeoutMs) {
        try (java.net.Socket s = new java.net.Socket()) {
            s.connect(new java.net.InetSocketAddress(HOST, PORT), timeoutMs);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    static void openAndroidAutoApp(Context c) {
        // Launch AA's DefaultSettingsActivity directly (Android 10+ has no launcher icon for gearhead).
        String[] activities = {
                "com.google.android.projection.gearhead.companion.settings.DefaultSettingsActivity",
                "com.google.android.projection.gearhead.companion.settings.SettingsActivity"
        };
        for (String cls : activities) {
            try {
                android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_VIEW);
                i.setComponent(new android.content.ComponentName("com.google.android.projection.gearhead", cls));
                i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                c.startActivity(i);
                return;
            } catch (Exception ignored) {}
        }
        try {
            android.content.Intent i = c.getPackageManager().getLaunchIntentForPackage("com.google.android.projection.gearhead");
            if (i != null) {
                i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                c.startActivity(i);
                return;
            }
        } catch (Exception ignored) {}
        try {
            android.content.Intent s = new android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.parse("package:com.google.android.projection.gearhead"));
            s.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(s);
        } catch (Exception e) {
            L.i("AA: could not open Android Auto (" + e.getMessage() + ")");
        }
    }

    static void openGoogleMaps(Context c) {
        try {
            android.content.Intent i = c.getPackageManager().getLaunchIntentForPackage("com.google.android.apps.maps");
            if (i != null) {
                i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                c.startActivity(i);
                return;
            }
        } catch (Exception ignored) {}
        try {
            android.content.Intent g = new android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("geo:0,0"));
            g.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(g);
        } catch (Exception e) {
            L.i("AA: could not open Google Maps (" + e.getMessage() + ")");
        }
    }

    public static void start(Context c, Runnable listener) {
        start(c, null, listener);
    }

    public static void start(Context c, Surface targetSurface, Runnable listener) {
        final int myGen;
        final long waitMs;
        final Thread prevWorker;
        final AaVideoDecoder prevDec;
        synchronized (sessionLock) {
            if (running) return;
            running = true;
            prevWorker = worker;
            prevDec = activeDecoder;
            activeDecoder = null;
            myGen = ++sessionGen;
            onChange = listener;
            sessionId = -1;
            audioSessions.clear();
            acksSent = 0;
            pings = 0;
            long sinceClose = android.os.SystemClock.elapsedRealtime() - lastCloseMs;
            waitMs = (lastCloseMs > 0 && sinceClose < MIN_RECONNECT_GAP_MS)
                    ? (MIN_RECONNECT_GAP_MS - sinceClose) : 0;
        }
        Context app = c.getApplicationContext();
        worker = new Thread(() -> {
            try {
                // Ensure the previous worker/decoder has completely released the shared Surface before starting.
                if (prevWorker != null && prevWorker != Thread.currentThread() && prevWorker.isAlive()) {
                    try { prevWorker.join(1200); } catch (InterruptedException ignored) {}
                }
                if (prevDec != null) {
                    try { prevDec.release(); } catch (Exception ignored) {}
                }
                if (waitMs > 0) {
                    say("Waiting briefly for Android Auto to reset...");
                    try { Thread.sleep(waitMs); } catch (InterruptedException ignored) {}
                }
                if (!running || myGen != sessionGen) return;
                runSession(app, targetSurface);
            } catch (Exception e) {
                if (running && myGen == sessionGen) {
                    if (e instanceof SocketTimeoutException) {
                        consecutiveTimeouts++;
                        if (consecutiveTimeouts >= 2) {
                            serverState = SERVER_STUCK;
                            say("AA server stuck — Stop & Start head unit server in AA dev settings.");
                        } else {
                            serverState = SERVER_CONNECTING;
                            say("Stopped: " + e.getClass().getSimpleName() + ": " + e.getMessage());
                        }
                    } else {
                        say("Stopped: " + e.getClass().getSimpleName() + ": " + e.getMessage());
                    }
                }
            } finally {
                AaVideoDecoder d;
                AaTransport t;
                Runnable cb;
                boolean isCurrent;
                synchronized (sessionLock) {
                    isCurrent = (myGen == sessionGen);
                    d = isCurrent ? activeDecoder : null;
                    t = isCurrent ? activeTransport : null;
                    if (isCurrent) {
                        activeDecoder = null;
                        activeTransport = null;
                        running = false;
                        lastCloseMs = android.os.SystemClock.elapsedRealtime();
                        AaNav.reset();
                        if (serverState == SERVER_LIVE) serverState = SERVER_CONNECTING;
                    }
                    cb = isCurrent ? onChange : null;
                }
                if (d != null) d.release();
                if (t != null) t.close();
                if (cb != null) cb.run();
            }
        }, "aa-receiver");
        worker.start();
    }

    private static void sendShutdownAndClose(AaTransport t) {
        if (t == null) return;
        try {
            t.sendEncrypted(CH_CONTROL, false, MSG_SHUTDOWN_REQ, new AaProto.Writer().varint(1, 1).build());
        } catch (Exception ignored) {}
        t.close();
        lastCloseMs = android.os.SystemClock.elapsedRealtime();
    }

    public static void stop() {
        final AaTransport t;
        final AaVideoDecoder d;
        final boolean wasActive;
        synchronized (sessionLock) {
            wasActive = running || activeTransport != null || activeDecoder != null || tOrAlive(worker);
            running = false;
            sessionGen++;
            t = activeTransport;
            activeTransport = null;
            d = activeDecoder;
            activeDecoder = null;
            if (wasActive) {
                serverState = SERVER_UNKNOWN;
                consecutiveTimeouts = 0;
            }
        }
        if (t != null || d != null) {
            new Thread(() -> {
                if (t != null) sendShutdownAndClose(t);
                if (d != null) d.release();
            }, "aa-stop").start();
        }
        if (wasActive) say("Stopped.");
    }

    public static void stopAndWait(long timeoutMs) {
        final Thread w;
        final AaTransport t;
        final AaVideoDecoder d;
        synchronized (sessionLock) {
            w = worker;
            boolean wasActive = running || tOrAlive(w) || activeTransport != null;
            if (!wasActive) return;
            running = false;
            sessionGen++;
            t = activeTransport;
            activeTransport = null;
            d = activeDecoder;
            activeDecoder = null;
            serverState = SERVER_UNKNOWN;
            consecutiveTimeouts = 0;
        }
        if (t != null) {
            Thread sd = new Thread(() -> sendShutdownAndClose(t), "aa-stop-sync");
            sd.start();
            try { sd.join(Math.min(400, timeoutMs)); } catch (InterruptedException ignored) {}
            try { t.close(); } catch (Exception ignored) {}
        }
        if (w != null && w != Thread.currentThread()) {
            try { w.join(timeoutMs); } catch (InterruptedException ignored) {}
        }
        if (d != null) d.release();
        lastCloseMs = android.os.SystemClock.elapsedRealtime();
        say("Stopped.");
    }

    private static boolean tOrAlive(Thread w) {
        return w != null && w.isAlive();
    }

    /** Forwards an Android MotionEvent from the phone's AA preview view into Android Auto (800x480). */
    static void sendTouchEvent(android.view.MotionEvent e, int viewW, int viewH) {
        final AaTransport tr = activeTransport;
        if (!running || tr == null || viewW <= 0 || viewH <= 0) return;
        final int actionMasked = e.getActionMasked();
        final int aaAction;
        switch (actionMasked) {
            case android.view.MotionEvent.ACTION_DOWN: aaAction = 0; break;
            case android.view.MotionEvent.ACTION_UP: aaAction = 1; break;
            case android.view.MotionEvent.ACTION_MOVE: aaAction = 2; break;
            case android.view.MotionEvent.ACTION_CANCEL: aaAction = 3; break;
            case android.view.MotionEvent.ACTION_POINTER_DOWN: aaAction = 5; break;
            case android.view.MotionEvent.ACTION_POINTER_UP: aaAction = 6; break;
            default: return;
        }
        final int count = e.getPointerCount();
        final int actionIndex = e.getActionIndex();
        final int[] xs = new int[count];
        final int[] ys = new int[count];
        final int[] ids = new int[count];
        for (int i = 0; i < count; i++) {
            xs[i] = Math.max(0, Math.min(VIDEO_W - 1, Math.round(e.getX(i) * VIDEO_W / viewW)));
            ys[i] = Math.max(0, Math.min(VIDEO_H - 1, Math.round(e.getY(i) * VIDEO_H / viewH)));
            ids[i] = e.getPointerId(i);
        }
        final long tsUs = android.os.SystemClock.elapsedRealtime() * 1000L;
        inputExec.execute(() -> {
            try {
                AaProto.Writer te = new AaProto.Writer();
                for (int i = 0; i < count; i++) {
                    te.msg(1, new AaProto.Writer()
                            .varint(1, xs[i])
                            .varint(2, ys[i])
                            .varint(3, ids[i]));
                }
                te.varint(2, actionIndex);
                te.varint(3, aaAction);
                byte[] report = new AaProto.Writer()
                        .varint(1, tsUs)
                        .msg(3, te)
                        .build();
                tr.sendEncrypted(CH_INPUT, false, MSG_INPUT_EVENT, report);
            } catch (Exception ignored) {}
        });
    }

    /** Sends a key tap (down + up) such as HOME (3) or BACK (4) into Android Auto. */
    static void sendKeyTap(int keycode) {
        final AaTransport tr = activeTransport;
        if (!running || tr == null) return;
        final long tsUs = android.os.SystemClock.elapsedRealtime() * 1000L;
        inputExec.execute(() -> {
            try {
                byte[] down = new AaProto.Writer()
                        .varint(1, tsUs)
                        .msg(4, new AaProto.Writer().msg(1, new AaProto.Writer()
                                .varint(1, keycode).bool(2, true).varint(3, 0)))
                        .build();
                tr.sendEncrypted(CH_INPUT, false, MSG_INPUT_EVENT, down);
                byte[] up = new AaProto.Writer()
                        .varint(1, tsUs + 20_000L)
                        .msg(4, new AaProto.Writer().msg(1, new AaProto.Writer()
                                .varint(1, keycode).bool(2, false).varint(3, 0)))
                        .build();
                tr.sendEncrypted(CH_INPUT, false, MSG_INPUT_EVENT, up);
            } catch (Exception ignored) {}
        });
    }

    public static String summary() {
        AaVideoDecoder d = activeDecoder;
        if (d == null) return status;
        return String.format(Locale.US, "%s\n%dx%d | rx %d | dec %d | acks %d | pings %d",
                status, d.getWidth(), d.getHeight(), d.getRxFrames(), d.getDecodedFrames(), acksSent, pings);
    }

    private static void say(String s) {
        status = s;
        L.i("AA rx: " + s);
        if (onChange != null) onChange.run();
    }

    private static void runSession(Context app, Surface targetSurface) throws Exception {
        serverState = SERVER_CONNECTING;
        say("Connecting to " + HOST + ":" + PORT + "...");
        AaTransport tr;
        try {
            tr = AaTransport.connect(HOST, PORT, 3000, 10_000);
        } catch (Exception e) {
            serverState = SERVER_OFF;
            consecutiveTimeouts = 0;
            say("No head unit server on " + HOST + ":" + PORT + ". In Android Auto dev settings: Start head unit server.");
            return;
        }
        activeTransport = tr;

        String ver = tr.exchangeVersion(1, 7);
        say("AA protocol " + ver + ". Starting TLS 1.2 handshake (" + CERT_ASSET + ")...");
        tr.handshake(app, CERT_ASSET, CERT_PASSWORD);
        if (!tr.getPeerIssuer().isEmpty()) {
            L.i("AA rx: phone cert issuer: " + tr.getPeerIssuer());
        }
        say("TLS done (" + tr.getProtocol() + "). Waiting for Service Discovery...");

        tr.setSoTimeout(5_000);
        AaVideoDecoder decoder = new AaVideoDecoder(targetSurface);
        activeDecoder = decoder;

        boolean ctlFlag = false;
        boolean sentProbePing = false;
        int idles = 0;
        int reqDpi = dpi(app);
        lastNightSent = -1;
        nightSensorActive = false;
        long lastNightCheckMs = 0;
        while (running) {
            long nowMs = android.os.SystemClock.elapsedRealtime();
            if (nightSensorActive && nowMs - lastNightCheckMs >= 1000) {
                lastNightCheckMs = nowMs;
                sendNightIfChanged(tr, app, false);
            }
            AaTransport.Message m;
            try {
                m = tr.readMessage();
                idles = 0;
            } catch (SocketTimeoutException te) {
                idles++;
                if (!sentProbePing) {
                    sentProbePing = true;
                    long ts = android.os.SystemClock.elapsedRealtime();
                    L.i("AA rx: idle 5 s, sending probe ping (ctl=" + ctlFlag + ")");
                    try {
                        tr.sendEncrypted(CH_CONTROL, ctlFlag, MSG_PING_REQ, new AaProto.Writer().varint(1, ts).build());
                    } catch (Exception e) {
                        L.i("AA rx: probe ping failed: " + e.getMessage());
                    }
                } else if (idles % 2 == 0) {
                    L.i("AA rx: read idle timeout (" + (idles * 5) + " s), still waiting...");
                }
                continue;
            }
            if (m.channel == CH_CONTROL && m.id == MSG_SVC_DISC_REQ) {
                ctlFlag = (m.flags & AaTransport.F_CTL) != 0;
            }
            handleMessage(tr, decoder, m, reqDpi);
        }
    }

    private static void handleMessage(AaTransport tr, AaVideoDecoder dec, AaTransport.Message m, int reqDpi) throws Exception {
        int ch = m.channel;
        int id = m.id;
        byte[] p = m.payload;
        boolean replyCtl = (m.flags & AaTransport.F_CTL) != 0;

        boolean isMediaStream = (id == MSG_MEDIA_WITH_TS || id == MSG_MEDIA_DATA)
                && (ch == CH_VIDEO || isAudioChannel(ch));
        if (!isMediaStream) {
            L.i(String.format(Locale.US, "AA in: ch=%d flags=0x%02X id=0x%04X len=%dB",
                    ch, m.flags & 0xFF, id, p.length));
        }

        if (ch == CH_CONTROL) {
            switch (id) {
                case MSG_SVC_DISC_REQ: {
                    String dev = AaProto.readString(p, 2, p.length - 2, 8);
                    L.i("AA rx: Service Discovery request" + (dev != null ? " from " + dev : "")
                            + " (mirroring ctl=" + replyCtl + ", dpi=" + reqDpi + ")");
                    byte[] sdr = buildServiceDiscoveryResponse(reqDpi);
                    L.i("AA tx: SDR hex (" + sdr.length + "B): " + L.hex(sdr, 0, Math.min(sdr.length, 96)));
                    tr.sendEncrypted(CH_CONTROL, replyCtl, MSG_SVC_DISC_RESP, sdr);
                    say("Service Discovery answered (800x480 @ " + reqDpi + " dpi).");
                    break;
                }
                case MSG_PING_REQ: {
                    pings++;
                    long ts = AaProto.readVarint(p, 2, p.length - 2, 1, 0L);
                    byte[] resp = new AaProto.Writer().varint(1, ts).build();
                    tr.sendEncrypted(CH_CONTROL, replyCtl, MSG_PING_RESP, resp);
                    if (pings <= 2 || pings % 20 == 0) L.i("AA rx: ping #" + pings + " replied");
                    break;
                }
                case MSG_PING_RESP: {
                    long ts = AaProto.readVarint(p, 2, p.length - 2, 1, 0L);
                    L.i("AA rx: got ping response! (ts=" + ts + ", ctl=" + replyCtl + ")");
                    break;
                }
                case MSG_NAV_FOCUS_REQ: {
                    long type = AaProto.readVarint(p, 2, p.length - 2, 1, 2L);
                    tr.sendEncrypted(CH_CONTROL, replyCtl, MSG_NAV_FOCUS_RESP, new AaProto.Writer().varint(1, type).build());
                    L.i("AA rx: nav focus granted (" + type + ")");
                    break;
                }
                case MSG_AUDIO_FOCUS_REQ: {
                    long reqType = AaProto.readVarint(p, 2, p.length - 2, 1, 1L);
                    // Report LOSS (3) so Android Auto keeps music & voice audio on the phone / Bluetooth (e.g. Meta glasses).
                    long state = reqType == 4 ? 4 : 3;
                    L.i("AA rx: audio focus req=" + reqType + " -> reply state=" + state + " (keep phone/BT audio)");
                    tr.sendEncrypted(CH_CONTROL, replyCtl, MSG_AUDIO_FOCUS_RESP, new AaProto.Writer().varint(1, state).build());
                    break;
                }
                case MSG_SHUTDOWN_REQ: {
                    long reason = AaProto.readVarint(p, 2, p.length - 2, 1, 0L);
                    L.i("AA rx: shutdown requested (reason=" + reason + ")");
                    try { tr.sendEncrypted(CH_CONTROL, replyCtl, MSG_SHUTDOWN_RESP, new byte[0]); } catch (Exception ignored) {}
                    say("Android Auto ended session (reason=" + reason + ").");
                    running = false;
                    break;
                }
                default:
                    L.i("AA rx: ch0 msg 0x" + Integer.toHexString(id) + " (" + (p.length - 2) + " B)");
                    break;
            }
            return;
        }

        // Channel Open Request can arrive on any advertised service channel
        if (id == MSG_CH_OPEN_REQ) {
            long svcId = AaProto.readVarint(p, 2, p.length - 2, 2, ch);
            L.i("AA rx: channel open ch=" + ch + " svc=" + svcId + " (ctl=" + replyCtl + ")");
            tr.sendEncrypted(ch, replyCtl, MSG_CH_OPEN_RESP, new AaProto.Writer().varint(1, 0).build());
            if (ch == CH_SENSOR) {
                byte[] drv = new AaProto.Writer()
                        .msg(13, new AaProto.Writer().varint(1, 0))
                        .build();
                tr.sendEncrypted(CH_SENSOR, false, MSG_SENSOR_EVENT_IND, drv);
            }
            return;
        }

        if (ch == CH_SENSOR) {
            if (id == MSG_SENSOR_START_REQ) {
                long type = AaProto.readVarint(p, 2, p.length - 2, 1, 0L);
                tr.sendEncrypted(CH_SENSOR, false, MSG_SENSOR_START_RESP, new AaProto.Writer().varint(1, 0).build());
                if (type == 13) {
                    byte[] drv = new AaProto.Writer()
                            .msg(13, new AaProto.Writer().varint(1, 0))
                            .build();
                    tr.sendEncrypted(CH_SENSOR, false, MSG_SENSOR_EVENT_IND, drv);
                } else if (type == 7) {
                    boolean parked = !Bike.fresh() || Bike.speedKmh < 2;
                    byte[] pb = new AaProto.Writer()
                            .msg(7, new AaProto.Writer().bool(1, parked))
                            .build();
                    tr.sendEncrypted(CH_SENSOR, false, MSG_SENSOR_EVENT_IND, pb);
                } else if (type == 10) {
                    nightSensorActive = true;
                    sendNightIfChanged(tr, RtxApp.ctx, true);
                }
                L.i("AA rx: sensor started type=" + type);
            }
            return;
        }

        if (ch == CH_VIDEO) {
            switch (id) {
                case MSG_MEDIA_SETUP_REQ: {
                    long codecType = AaProto.readVarint(p, 2, p.length - 2, 1, 0L);
                    L.i("AA rx: video setup request (codec=" + codecType + ")");
                    byte[] resp = new AaProto.Writer()
                            .varint(1, 2) // STATUS_READY
                            .varint(2, MAX_UNACKED)
                            .varint(3, 0) // configuration_indices: [0]
                            .build();
                    tr.sendEncrypted(CH_VIDEO, false, MSG_MEDIA_SETUP_RESP, resp);
                    dec.start();
                    sendVideoFocus(tr, 1, true);
                    say("Video channel ready, requested projection focus...");
                    break;
                }
                case MSG_VIDEO_FOCUS_REQ: {
                    long mode = AaProto.readVarint(p, 2, p.length - 2, 2, 1L);
                    L.i("AA rx: video focus request (mode=" + mode + ")");
                    sendVideoFocus(tr, 1, false);
                    break;
                }
                case MSG_MEDIA_START_IND: {
                    sessionId = (int) AaProto.readVarint(p, 2, p.length - 2, 1, 0L);
                    long cfgIdx = AaProto.readVarint(p, 2, p.length - 2, 2, 0L);
                    L.i("AA rx: video start session=" + sessionId + " cfg=" + cfgIdx);
                    say("Receiving H.264 video (session " + sessionId + ")...");
                    break;
                }
                case MSG_MEDIA_STOP_IND: {
                    L.i("AA rx: video stop");
                    say("Video stream paused by phone.");
                    break;
                }
                case MSG_MEDIA_DATA: {
                    if (p.length > 2) {
                        dec.feedConfig(p, 2, p.length - 2);
                    }
                    sendAck(tr, CH_VIDEO, sessionId);
                    break;
                }
                case MSG_MEDIA_WITH_TS: {
                    if (p.length > 10) {
                        long ptsUs = readBe64(p, 2);
                        dec.feedFrame(p, 10, p.length - 10, ptsUs);
                    }
                    sendAck(tr, CH_VIDEO, sessionId);
                    break;
                }
                default:
                    L.i("AA rx: video ch msg 0x" + Integer.toHexString(id) + " (" + (p.length - 2) + " B)");
                    break;
            }
            return;
        }

        if (isAudioChannel(ch)) {
            switch (id) {
                case MSG_MEDIA_SETUP_REQ: {
                    byte[] resp = new AaProto.Writer()
                            .varint(1, 2) // STATUS_READY
                            .varint(2, MAX_UNACKED)
                            .varint(3, 0)
                            .build();
                    tr.sendEncrypted(ch, false, MSG_MEDIA_SETUP_RESP, resp);
                    break;
                }
                case MSG_MEDIA_START_IND: {
                    int sid = (int) AaProto.readVarint(p, 2, p.length - 2, 1, 0L);
                    audioSessions.put(ch, sid);
                    break;
                }
                case MSG_MEDIA_DATA:
                case MSG_MEDIA_WITH_TS: {
                    Integer sid = audioSessions.get(ch);
                    if (sid != null) sendAck(tr, ch, sid);
                    break;
                }
                default:
                    break;
            }
            return;
        }

        if (ch == CH_MIC) {
            if (id == MSG_MEDIA_SETUP_REQ) {
                byte[] resp = new AaProto.Writer()
                        .varint(1, 2) // STATUS_READY
                        .varint(2, 1)
                        .varint(3, 0)
                        .build();
                tr.sendEncrypted(CH_MIC, false, MSG_MEDIA_SETUP_RESP, resp);
            } else if (id == MSG_MIC_REQ) {
                tr.sendEncrypted(CH_MIC, false, MSG_MIC_RESP,
                        new AaProto.Writer().varint(1, 0).varint(2, 0).build());
            }
            return;
        }

        if (ch == CH_NAV) {
            AaNav.onMessage(id, p, 2, Math.max(0, p.length - 2));
            return;
        }

        if (ch == CH_INPUT) {
            if (id == 0x8002) { // KeyBindingRequest -> KeyBindingResponse {status: 0}
                tr.sendEncrypted(CH_INPUT, false, 0x8003, new AaProto.Writer().varint(1, 0).build());
                L.i("AA rx: input key binding acknowledged");
            } else {
                L.i("AA rx: input ch msg 0x" + Integer.toHexString(id));
            }
        } else {
            L.i("AA rx: ch" + ch + " msg 0x" + Integer.toHexString(id) + " (" + (p.length - 2) + " B)");
        }
    }

    private static boolean isAudioChannel(int ch) {
        return ch == CH_AUDIO_GUIDANCE || ch == CH_AUDIO_SYSTEM || ch == CH_AUDIO_MEDIA;
    }

    private static void sendVideoFocus(AaTransport tr, int mode, boolean unsolicited) throws Exception {
        byte[] body = new AaProto.Writer()
                .varint(1, mode) // 1 = VIDEO_FOCUS_PROJECTED
                .bool(2, unsolicited)
                .build();
        tr.sendEncrypted(CH_VIDEO, false, MSG_VIDEO_FOCUS_IND, body);
    }

    private static void sendAck(AaTransport tr, int ch, int sid) throws Exception {
        if (sid < 0) return;
        byte[] body = new AaProto.Writer()
                .varint(1, sid)
                .varint(2, 1)
                .build();
        tr.sendEncrypted(ch, false, MSG_MEDIA_ACK, body);
        if (ch == CH_VIDEO) acksSent++;
    }

    private static AaProto.Writer audioSink(int streamType, int sampleRate, int bits, int channels) {
        return new AaProto.Writer()
                .varint(1, 1) // MEDIA_CODEC_AUDIO_PCM
                .varint(2, streamType)
                .msg(3, new AaProto.Writer()
                        .varint(1, sampleRate)
                        .varint(2, bits)
                        .varint(3, channels))
                .bool(5, true);
    }

    private static byte[] buildServiceDiscoveryResponse(int densityDpi) {
        // Sensor service: driving status (13) + parking brake (7, parked-only keyboard unlock) + night mode (10)
        AaProto.Writer sensorSvc = new AaProto.Writer()
                .msg(1, new AaProto.Writer().varint(1, 13))
                .msg(1, new AaProto.Writer().varint(1, 7))
                .msg(1, new AaProto.Writer().varint(1, 10));

        // Video sink service: H.264 BP (3), 800x480 (1), 30 fps (2)
        // Note: AAP only defines 30 or 60 fps in VideoFrameRateType; Phase 2 GlPacer paces down to 9 fps for the bike.
        AaProto.Writer videoCfg = new AaProto.Writer()
                .varint(1, 1)          // VIDEO_800x480
                .varint(2, 2)          // VIDEO_FPS_30
                .varint(3, 0)          // width_margin
                .varint(4, 0)          // height_margin
                .varint(5, densityDpi); // density (dpi)
        AaProto.Writer videoSvc = new AaProto.Writer()
                .varint(1, 3) // MEDIA_CODEC_VIDEO_H264_BP
                .msg(4, videoCfg)
                .bool(5, true) // available_while_in_call
                .varint(6, 0); // DISPLAY_TYPE_MAIN

        // Minimal input service (touchscreen + basic keys + SEARCH)
        AaProto.Writer inputSvc = new AaProto.Writer()
                .varint(1, 3)  // HOME
                .varint(1, 4)  // BACK
                .varint(1, 5)  // CALL
                .varint(1, 6)  // ENDCALL
                .varint(1, 19) // DPAD_UP
                .varint(1, 20) // DPAD_DOWN
                .varint(1, 21) // DPAD_LEFT
                .varint(1, 22) // DPAD_RIGHT
                .varint(1, 23) // DPAD_CENTER
                .varint(1, 84) // KEYCODE_SEARCH
                .msg(2, new AaProto.Writer()
                        .varint(1, 800)
                        .varint(2, 480)
                        .varint(3, 1));

        // Dummy mic source (16 kHz mono PCM)
        AaProto.Writer micSvc = new AaProto.Writer()
                .varint(1, 1) // MEDIA_CODEC_AUDIO_PCM
                .msg(2, new AaProto.Writer()
                        .varint(1, 16000)
                        .varint(2, 16)
                        .varint(3, 1));

        String appVer = RtxApp.ctx != null ? OtaUpdater.currentVersion(RtxApp.ctx) : "1.0-beta7";
        AaProto.Writer huInfo = new AaProto.Writer()
                .str(1, "TVS")
                .str(2, "Apache RTX 300")
                .str(3, "2026")
                .str(4, "rtx-buckbeak-moto")
                .str(5, "Sage")
                .str(6, "BuckBeak")
                .str(7, appVer)
                .str(8, appVer)
                .varint(9, 3); // vehicle_type = 3 (motorcycle / two-wheeler)

        AaProto.Writer navSvc = new AaProto.Writer()
                .varint(1, 1000) // minimum_interval_ms
                .varint(2, 2);   // InstrumentClusterType.ENUM (structured turn + distance + ETA)

        return new AaProto.Writer()
                .msg(1, new AaProto.Writer().varint(1, CH_SENSOR).msg(2, sensorSvc))
                .msg(1, new AaProto.Writer().varint(1, CH_VIDEO).msg(3, videoSvc))
                .msg(1, new AaProto.Writer().varint(1, CH_INPUT).msg(4, inputSvc))
                .msg(1, new AaProto.Writer().varint(1, CH_NAV).msg(8, navSvc))
                // Intentionally omit audio sink (4,5,6) and mic (7) so Android keeps routing
                // music, calls, and nav voice straight to Bluetooth (Meta glasses / helmet intercom).
                .str(2, "TVS")
                .str(3, "Apache RTX 300")
                .str(4, "2026")
                .str(5, "rtx-buckbeak-moto")
                .varint(6, 1) // RIGHT driver position
                .str(7, "Sage")
                .str(8, "BuckBeak")
                .str(9, appVer)
                .str(10, appVer)
                .bool(11, false)
                .bool(12, false)
                .msg(17, huInfo)
                .build();
    }

    private static long readBe64(byte[] b, int off) {
        long v = 0;
        for (int i = 0; i < 8; i++) v = (v << 8) | (b[off + i] & 0xFFL);
        return v;
    }
}
