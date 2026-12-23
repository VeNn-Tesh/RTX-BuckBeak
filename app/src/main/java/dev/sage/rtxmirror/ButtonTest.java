package dev.sage.rtxmirror;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Discovery tools for the handlebar buttons (v0.30), on the Settings tab.
 * Records every button related message from the bike, and can send a fake call or a fake song to the cluster's own screens.
 * Touches no real calls or music.
 */
public final class ButtonTest {
    private ButtonTest() {}

    private static final Handler h = new Handler(Looper.getMainLooper());
    private static final ArrayDeque<String> events = new ArrayDeque<>();
    private static int last10b11 = 0;
    public static volatile String status = "";

    // dummy call list drawn in our cluster pane
    public static volatile boolean listShown = false;
    public static volatile int sel = 0;
    public static volatile String lastCode = "";
    public static final String[] DUMMY = {"Test Contact 1", "Test Contact 2", "Test Contact 3", "Test Contact 4", "Test Contact 5", "Test Contact 6"};

    // fake call state
    private static boolean callRunning = false;
    private static boolean musicRunning = false;
    public static boolean testBusy() { return musicRunning || callRunning; }

    public static synchronized List<String> events() { return new ArrayList<>(events); }

    private static synchronized void add(String s) {
        String t = new java.text.SimpleDateFormat("HH:mm:ss", Locale.US).format(new java.util.Date());
        events.addFirst(t + "  " + s);
        while (events.size() > 30) events.removeLast();
        L.i("Buttons: " + s);
        if (RtxApp.ctx != null) DataLog.get(RtxApp.ctx).event("button", s);
    }

    /** Called for every frame from the bike. */
    public static void onFrame(int type, byte[] body) {
        if (body == null || body.length < 20) return;
        if (type == 0x6B) {
            String hex = String.format(Locale.US, "%02X %02X %02X %02X", body[2] & 255, body[3] & 255, body[4] & 255, body[5] & 255);
            lastCode = "0x6B " + hex;
            add("media button frame 0x6B, bytes 2..5: " + hex);
            if (listShown) sel = (sel + 1) % DUMMY.length; // any press moves the test list until we know the codes
            else if (!musicRunning) Calls.onMedia(body[2] & 255);
            return;
        }
        if (type == 0x10) {
            int b = body[11] & 255;
            if (b != last10b11) {
                last10b11 = b;
                if (b != 0) {
                    String m = b == 1 ? " (return/accept)" : b == 2 ? " (ENT/reject)" : "";
                    String ctxNote = (!callRunning && !Calls.busy()) ? " [idle]" : "";
                    lastCode = "0x10 b11 = " + b + m + ctxNote;
                    add("call switch byte 0x10 b11 = " + b + m + ctxNote);
                    if (callRunning && (b == 1 || b == 2)) onCallSwitch(b == 1);
                    else if (b == 1 || b == 2) Calls.onSwitch(b);
                }
            }
            return;
        }
        watch(type, body);
        boolean known = type == 0x11 || type == 0x12 || type == 0x16 || type == 0x18 || type == 0x29 || type == 0x5F || type == 0x80 || type == 0xCD;
        if (!known) add(String.format(Locale.US, "new frame type 0x%02X: %s", type, L.hex(body)));
    }

    private static Ble ble(Context c) { return Link.get(c).ble; }

    // ---------------- fake call ----------------
    public static void startCall(Context c) {
        Ble b = ble(c);
        if (!b.isReady()) { status = "Connect to the bike first"; return; }
        callRunning = true;
        status = "Ringing: Test Caller. Press the handlebar buttons now.";
        add("test call started (ringing, name Test Caller)");
        b.callFlag = 0;
        ring(c, 0);
    }

    private static void ring(Context c, int n) {
        if (!callRunning) return;
        Ble b = ble(c);
        if (b.callFlag != 0) return; // answered
        if (n >= 25) { endCall(c, "no answer after 25 s"); return; }
        b.send(Frames.text(0x43, "Test Caller", true), n < 2 ? "test caller name 0x43" : null);
        h.postDelayed(() -> ring(c, n + 1), 1000);
    }

    private static void onCallSwitch(boolean accept) {
        Context c = RtxApp.ctx;
        if (c == null) return;
        Ble b = ble(c);
        if (accept) {
            status = "Accepted from the handlebar. Call screen shows ACTIVE for 8 s.";
            b.send(Frames.text(0x43, "Test Caller", true), "test caller name 0x43");
            b.callFlag = 1;
            h.postDelayed(() -> endCall(c, "test call finished"), 8000);
        } else endCall(c, "rejected from the handlebar");
    }

    public static void endCall(Context c, String why) {
        if (!callRunning) return;
        callRunning = false;
        Ble b = ble(c);
        b.callFlag = 2;
        status = "Call ended: " + why;
        add("test call ended (" + why + ")");
        h.postDelayed(() -> b.callFlag = 0, 3000);
    }

    // ---------------- fake song ----------------
    public static void startMusic(Context c) {
        Ble b = ble(c);
        if (!b.isReady()) { status = "Connect to the bike first"; return; }
        musicRunning = true;
        status = "Sending a test song for 60 s. Press the handlebar buttons now.";
        add("test music started");
        music(c, 0);
    }

    private static void music(Context c, int n) {
        Ble b = ble(c);
        if (!musicRunning || !b.isReady()) return;
        if (n >= 30) { stopMusic(c); return; }
        b.send(Frames.musicState(1, 60, 200, 20 + n * 2), n < 1 ? "test music state 0x60" : null);
        b.send(Frames.text(0x62, "Test Song", false), n < 1 ? "test title 0x62" : null);
        b.send(Frames.text(0x63, "BuckBeak", false), n < 1 ? "test artist 0x63" : null);
        h.postDelayed(() -> music(c, n + 1), 2000);
    }

    public static void stopMusic(Context c) {
        if (!musicRunning) return;
        musicRunning = false;
        ble(c).send(Frames.musicState(254, 60, 0, 0), "test music idle");
        status = "Test song stopped";
        add("test music stopped");
    }

    public static void toggleList() {
        listShown = !listShown; sel = 0;
        status = listShown ? "Test call list is on the cluster map. Press buttons to see if it moves." : "Test call list hidden";
        add(listShown ? "test call list shown on the cluster" : "test call list hidden");
    }

    // ---------------- watch every changing byte (v0.31) ----------------
    public static volatile boolean watchAll = false;
    private static final java.util.Map<Integer, byte[]> lastBody = new java.util.HashMap<>();
    private static final java.util.Map<Integer, java.util.ArrayDeque<Long>> flips = new java.util.HashMap<>();
    private static final java.util.Set<Integer> noisy = new java.util.HashSet<>();

    /** Bytes that change all the time while riding or idling (speed, odo, throttle, rpm, temp, volts, checksum): skipped. */
    private static boolean busy(int type, int i) {
        if (i == 18 || i == 19 || i < 2) return true;
        if (type == 0x10) return i == 2 || (i >= 3 && i <= 5) || i == 10 || i == 16 || i == 17 || i == 11;
        if (type == 0x18) return i == 8 || i == 11;
        if (type == 0x12) return (i >= 3 && i <= 4) || (i >= 8 && i <= 11);
        return false;
    }

    private static void watch(int type, byte[] b) {
        if (!watchAll || type == 0x29) return;
        byte[] prev = lastBody.put(type, b.clone());
        if (prev == null) return;
        long now = System.currentTimeMillis();
        for (int i = 0; i < Math.min(prev.length, b.length); i++) {
            if (prev[i] == b[i] || busy(type, i)) continue;
            int key = (type << 8) | i;
            if (noisy.contains(key)) continue;
            java.util.ArrayDeque<Long> q = flips.computeIfAbsent(key, k -> new java.util.ArrayDeque<>());
            q.addLast(now);
            while (!q.isEmpty() && now - q.peekFirst() > 10_000) q.removeFirst();
            if (q.size() > 8) { noisy.add(key); add(String.format(Locale.US, "0x%02X b%d keeps changing on its own (blinker or timer?), now ignored", type, i)); continue; }
            add(String.format(Locale.US, "0x%02X b%d: %d -> %d (bits %s -> %s)", type, i, prev[i] & 255, b[i] & 255, bits(prev[i]), bits(b[i])));
        }
    }

    private static String bits(byte v) { String s = Integer.toBinaryString(v & 255); return "00000000".substring(s.length()) + s; }

    public static void setWatch(boolean on) {
        watchAll = on;
        synchronized (ButtonTest.class) { lastBody.clear(); flips.clear(); noisy.clear(); }
        status = on ? "Watching every change. Press one button or switch at a time, about 3 s apart." : "Watching stopped";
        add(on ? "watch all changes ON" : "watch all changes OFF");
    }

    public static synchronized void clear() { events.clear(); lastCode = ""; status = ""; }
}
