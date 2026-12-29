package dev.sage.rtxmirror;

import android.Manifest;
import android.app.PendingIntent;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.CallLog;
import android.provider.ContactsContract;
import android.telecom.TelecomManager;
import android.telephony.TelephonyCallback;
import android.telephony.TelephonyManager;
import android.view.KeyEvent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Calls and music through the cluster (v0.33).
 * Real calls use the cluster's call screen: back (return) = answer, ENT = reject or hang up.
 * Hold down: pauses music if playing, otherwise opens a menu on the call screen (Play music / Call list / Close).
 * In a menu ENT = next item, back = pick. Calling waits 3 s ("Calling X...") and any key cancels. 10 s untouched closes it.
 */
public final class Calls {
    private Calls() {}

    private static final Handler h = new Handler(Looper.getMainLooper());
    private static Context app;
    enum Phase { IDLE, RINGING, ACTIVE }
    private static volatile Phase phase = Phase.IDLE;
    private static volatile boolean whatsapp = false;
    private static volatile String name = "";
    private static PendingIntent waAnswer, waDecline, waHangup;
    private static boolean listening = false;
    private static TelephonyCallback cb; // kept so it is never garbage collected

    // on-cluster menu (uses the call screen because only that screen sends single presses)
    enum Ui { NONE, MENU, LIST, CONFIRM }
    private static volatile Ui ui = Ui.NONE;
    private static final List<String[]> items = new ArrayList<>(); // {label, action or number, person}
    private static int idx = 0;
    private static long touched = 0;
    private static long openedAt = 0;
    private static long lastCloseMs = 0;
    private static final long MAX_UI_MS = 30_000;
    private static volatile String[] dialing;

    private static android.content.SharedPreferences sp() { return app.getSharedPreferences("p", Context.MODE_PRIVATE); }
    public static boolean callsOn() { return app != null && sp().getBoolean("calls_on", true); }
    public static boolean musicOn() { return app != null && sp().getBoolean("music_on", true); }

    public static boolean has(Context c, String p) { return c.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED; }
    public static final String[] PERMS = {Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_CALL_LOG,
            Manifest.permission.READ_CONTACTS, Manifest.permission.ANSWER_PHONE_CALLS, Manifest.permission.CALL_PHONE};
    public static boolean phoneAllowed(Context c) { for (String p : PERMS) if (!has(c, p)) return false; return true; }

    private static Ble ble() { return app == null ? null : Link.get(app).ble; }

    private static final class CallCb extends TelephonyCallback implements TelephonyCallback.CallStateListener {
        @Override public void onCallStateChanged(int state) { onPhoneState(state, null, "callback"); }
    }

    /** Starts listening for phone calls (needs Phone permission). Safe to call more than once. */
    public static void init(Context c) {
        app = c.getApplicationContext();
        startBar();
        if (listening || !has(app, Manifest.permission.READ_PHONE_STATE)) return;
        try {
            TelephonyManager tm = app.getSystemService(TelephonyManager.class);
            cb = new CallCb();
            tm.registerTelephonyCallback(app.getMainExecutor(), cb);
            listening = true;
            L.i("Calls: listening for phone calls");
        } catch (Exception e) { L.i("Calls: could not listen (" + e.getMessage() + ")"); }
    }

    /** From the callback, the PHONE_STATE broadcast (CallReceiver) or the dialer notification. Repeats are harmless. */
    static void onPhoneState(int state, String number, String from) { h.post(() -> handleState(state, number, from)); }

    private static void handleState(int state, String number, String from) {
        {
            if (state == TelephonyManager.CALL_STATE_RINGING) {
                if (phase == Phase.RINGING && !whatsapp) {
                    if (number != null && !number.isEmpty() && (name.isEmpty() || name.equals("Unknown"))) name = lookup(number);
                    return;
                }
                closeUi(false);
                whatsapp = false;
                name = number == null ? "Unknown" : lookup(number);
                phase = Phase.RINGING;
                L.i("Calls: incoming phone call (seen by " + from + ")");
                DataLog.get(app).event("call", "incoming");
                ring();
            } else if (state == TelephonyManager.CALL_STATE_OFFHOOK) {
                if (whatsapp) return;
                if (phase != Phase.ACTIVE) { phase = Phase.ACTIVE; L.i("Calls: call active (seen by " + from + ")"); showActive(); }
            } else if (state == TelephonyManager.CALL_STATE_IDLE) {
                if (!whatsapp && phase != Phase.IDLE) ended("phone call ended");
            }
        }
    }

    /** The dialer's call notification names the caller even for unsaved numbers. */
    static void dialerName(String who) {
        h.post(() -> {
            if (who == null || who.trim().isEmpty() || whatsapp) return;
            if (phase == Phase.IDLE) handleState(TelephonyManager.CALL_STATE_RINGING, null, "dialer notification");
            if (name.isEmpty() || name.equals("Unknown") || name.replaceAll("[^0-9]", "").length() >= 7) name = who.trim();
        });
    }

    // ---------------- what the cluster shows ----------------
    private static final Runnable ringer = new Runnable() {
        @Override public void run() {
            if (phase != Phase.RINGING && ui == Ui.NONE) return;
            Ble b = ble();
            long now = SystemClock.elapsedRealtime();
            if (ui != Ui.NONE && (now - touched > (ui == Ui.CONFIRM ? 3000 : 10_000) || (ui != Ui.CONFIRM && now - openedAt > MAX_UI_MS))) {
                if (ui == Ui.CONFIRM) { String[] d = dialing; closeUi(false); placeCall(d[1], d[2]); }
                else closeUi(true);
                return;
            }
            if (b != null && b.isReady() && callsOn()) {
                b.callFlag = 0;
                b.send(Frames.text(0x43, label(), true), null);
            }
            h.postDelayed(this, 1000);
        }
    };

    private static String label() {
        if (ui == Ui.CONFIRM) return "Calling " + dialing[2];
        if (ui != Ui.NONE) return items.get(idx)[0];
        return whatsapp ? "WA " + name : name;
    }

    private static void ring() { h.removeCallbacks(ringer); h.post(ringer); }

    private static void showActive() {
        h.removeCallbacks(ringer);
        Ble b = ble();
        if (b == null || !b.isReady() || !callsOn()) return;
        b.send(Frames.text(0x43, whatsapp ? "WA " + name : name, true), null);
        b.callFlag = 1;
    }

    private static void ended(String why) {
        phase = Phase.IDLE;
        lastCloseMs = SystemClock.elapsedRealtime();
        h.removeCallbacks(ringer);
        waAnswer = waDecline = waHangup = null;
        Ble b = ble();
        L.i("Calls: " + why);
        if (b == null) return;
        b.callFlag = 2;
        h.postDelayed(() -> { if (phase == Phase.IDLE && ui == Ui.NONE) b.callFlag = 0; }, 3000);
    }

    // ---------------- handlebar ----------------
    /** 0x10 byte 11 changed to 1 (back key) or 2 (ENT). */
    public static void onSwitch(int code) {
        if (app == null || (code != 1 && code != 2)) return;
        h.post(() -> {
            if (ui != Ui.NONE) { uiKey(code == 1); return; }
            if (phase == Phase.RINGING) { if (code == 1) accept(); else reject(); }
            else if (phase == Phase.ACTIVE && code == 2) hangUp();
            else if (phase == Phase.IDLE && code == 1 && callsOn()
                    && sp().getBoolean("ret_opens_calls", true)
                    && SystemClock.elapsedRealtime() - lastCloseMs > 800) {
                L.i("Calls: single Return tap opening call list (experimental)");
                openList();
            }
        });
    }

    @SuppressWarnings({"MissingPermission", "deprecation"})
    private static void accept() {
        L.i("Calls: answer from the handlebar");
        if (whatsapp) { fire(waAnswer, "answer"); return; }
        try { app.getSystemService(TelecomManager.class).acceptRingingCall(); }
        catch (Exception e) { L.i("Calls: could not answer (" + e.getMessage() + "). Allow Phone access in Settings."); }
    }

    private static void reject() { L.i("Calls: reject from the handlebar"); if (whatsapp) fire(waDecline, "decline"); else endPhone(); }

    private static void hangUp() { L.i("Calls: hang up from the handlebar"); if (whatsapp) fire(waHangup, "hang up"); else endPhone(); }

    @SuppressWarnings({"MissingPermission", "deprecation"})
    private static void endPhone() {
        try { app.getSystemService(TelecomManager.class).endCall(); }
        catch (Exception e) { L.i("Calls: could not end the call (" + e.getMessage() + ")"); }
    }

    private static void fire(PendingIntent pi, String what) {
        if (pi == null) { L.i("Calls: WhatsApp gave no " + what + " button"); return; }
        try { pi.send(); } catch (Exception e) { L.i("Calls: WhatsApp " + what + " failed (" + e.getMessage() + ")"); }
    }

    private static boolean playing() {
        if (MediaWatch.hasPlayer()) return MediaWatch.isPlaying();
        return app.getSystemService(AudioManager.class).isMusicActive();
    }

    private static long lastPrevMs = 0;
    private static final long DOUBLE_PREV_WINDOW_MS = 8000;

    /** 0x6B media key, sent after a long hold while the cluster music bar shows.
     *  Option A: Hold down = instant Play/Pause; Hold ENT = Next; Hold Return = Prev (x2 within 8s = Call Log). */
    public static void onMedia(int code) {
        if (app == null) return;
        h.post(() -> {
            switch (code) {
                case 2:
                    if (ui != Ui.NONE) { closeUi(true); break; }
                    if (phase != Phase.IDLE) break;
                    media(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, playing() ? "pause" : "play");
                    break;
                case 3:
                    if (ui == Ui.MENU && items.size() > 1) {
                        touched = SystemClock.elapsedRealtime();
                        idx = (idx + 1) % items.size();
                        sendLabel();
                    } else media(KeyEvent.KEYCODE_MEDIA_NEXT, "next");
                    break;
                case 4:
                    if (ui == Ui.MENU && items.size() > 1) {
                        touched = SystemClock.elapsedRealtime();
                        idx = (idx + items.size() - 1) % items.size();
                        sendLabel();
                        break;
                    }
                    long now = SystemClock.elapsedRealtime();
                    if (ui == Ui.NONE && phase == Phase.IDLE && callsOn() && lastPrevMs > 0 && now - lastPrevMs <= DOUBLE_PREV_WINDOW_MS) {
                        lastPrevMs = 0;
                        openList();
                        break;
                    }
                    lastPrevMs = now;
                    media(KeyEvent.KEYCODE_MEDIA_PREVIOUS, "previous");
                    break;
                default: L.i("Calls: unknown media code " + code);
            }
        });
    }

    private static boolean loggedNotifOff = false;

    private static void media(int key, String what) {
        if (!musicOn()) return;
        if (!MediaWatch.connected()) {
            if (!loggedNotifOff) {
                loggedNotifOff = true;
                L.i("Music: notification access is OFF — enable RTX BuckBeak in Android Notification access");
            }
        } else {
            loggedNotifOff = false;
        }
        L.i("Music: " + what + " from the handlebar");
        if (MediaWatch.control(key)) return;
        AudioManager am = app.getSystemService(AudioManager.class);
        am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, key));
        am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, key));
        h.postDelayed(MediaWatch::push, 600);
    }

    // ---------------- menu and call list ----------------
    public static void openMenu() {
        if (app == null) return;
        h.post(() -> {
            if (phase != Phase.IDLE || !callsOn()) return;
            items.clear();
            if (has(app, Manifest.permission.READ_CALL_LOG)) items.add(new String[]{"Call list", "list", ""});
            if (MediaWatch.hasPlayer()) items.add(new String[]{"Play music", "play", ""});
            if (items.isEmpty()) items.add(new String[]{"Play music", "play", ""});
            show(Ui.MENU);
            L.i("Calls: menu opened. back = choose, ENT/red = close, hold next = switch.");
        });
    }

    /** Direct entry point for testing the recent calls list from Settings. */
    public static void openListNow() {
        if (app == null) return;
        h.post(() -> {
            if (phase != Phase.IDLE || !callsOn()) return;
            openList();
        });
    }

    private static void show(Ui u) {
        ui = u;
        idx = 0;
        long now = SystemClock.elapsedRealtime();
        touched = now;
        openedAt = now;
        ring();
    }

    private static void openList() {
        if (!has(app, Manifest.permission.READ_CALL_LOG)) { L.i("Calls: allow Phone access in Settings to use the call list"); closeUi(true); return; }
        Map<String, String[]> seen = new LinkedHashMap<>();
        try (Cursor c = app.getContentResolver().query(CallLog.Calls.CONTENT_URI,
                new String[]{CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME}, null, null, CallLog.Calls.DATE + " DESC")) {
            while (c != null && c.moveToNext() && seen.size() < 6) {
                String num = c.getString(0);
                if (num == null || num.trim().isEmpty()) continue;
                String key = num.replaceAll("[^0-9]", "");
                if (key.length() > 10) key = key.substring(key.length() - 10);
                if (seen.containsKey(key)) continue;
                String nm = c.getString(1);
                String who = nm == null || nm.isEmpty() ? num.replace("+91", "") : nm;
                seen.put(key, new String[]{who, num, who});
            }
        } catch (Exception e) { L.i("Calls: could not read the call log (" + e.getMessage() + ")"); }
        items.clear();
        int total = seen.size();
        if (total == 0) {
            L.i("Calls: call log is empty");
            closeUi(true);
            return;
        }
        int n = 0;
        for (String[] raw : seen.values()) {
            n++;
            String label = n + "/" + total + " " + raw[2];
            items.add(new String[]{label, raw[1], raw[2]});
        }
        show(Ui.LIST);
        L.i("Calls: call list opened (" + total + " people). back = call, ENT/red = next (closes after last).");
    }

    private static void uiKey(boolean back) {
        if (ui == Ui.CONFIRM) { L.i("Calls: call cancelled"); closeUi(true); return; }
        if (ui == Ui.MENU) {
            if (!back) { // Red / ENT always dismisses immediately
                closeUi(true);
                return;
            }
            String[] it = items.get(idx);
            switch (it[1]) {
                case "play": closeUi(false); media(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, "play"); break;
                case "list": openList(); break;
                default: closeUi(true);
            }
            return;
        }
        if (ui == Ui.LIST) {
            if (!back) { // Red / ENT advances, then closes after the last contact
                if (idx + 1 >= items.size()) {
                    closeUi(true);
                    return;
                }
                touched = SystemClock.elapsedRealtime();
                idx++;
                sendLabel();
                return;
            }
            String[] it = items.get(idx);
            dialing = it;
            ui = Ui.CONFIRM;
            touched = SystemClock.elapsedRealtime();
            L.i("Calls: calling " + it[2] + " in 3 s, any key cancels");
            sendLabel();
        }
    }

    private static void sendLabel() {
        Ble b = ble();
        if (b != null && b.isReady()) b.send(Frames.text(0x43, label(), true), null);
    }

    private static void closeUi(boolean showEnded) {
        if (ui == Ui.NONE) return;
        ui = Ui.NONE;
        lastCloseMs = SystemClock.elapsedRealtime();
        h.removeCallbacks(ringer);
        Ble b = ble();
        L.i("Calls: menu closed");
        if (b == null) return;
        b.callFlag = 2;
        h.postDelayed(() -> {
            if (phase == Phase.IDLE && ui == Ui.NONE) {
                b.callFlag = 0;
                if (b.isReady()) b.send(Frames.text(0x43, "", false), null);
            }
        }, showEnded ? 1200 : 400);
    }

    @SuppressWarnings("MissingPermission")
    private static void placeCall(String number, String who) {
        try {
            name = who; whatsapp = false;
            app.getSystemService(TelecomManager.class).placeCall(Uri.fromParts("tel", number, null), null);
            L.i("Calls: calling from the call list");
            DataLog.get(app).event("call", "outgoing from the cluster");
        } catch (Exception e) { L.i("Calls: could not place the call (" + e.getMessage() + ")"); }
    }

    // ---------------- WhatsApp (from notification access) ----------------
    static void waIncoming(String who, PendingIntent answer, PendingIntent decline) {
        h.post(() -> {
            if (phase == Phase.RINGING && whatsapp && who.equals(name)) { waAnswer = answer; waDecline = decline; return; }
            closeUi(false);
            whatsapp = true; name = who; waAnswer = answer; waDecline = decline;
            phase = Phase.RINGING;
            L.i("Calls: incoming WhatsApp call");
            DataLog.get(app).event("call", "incoming WhatsApp");
            ring();
        });
    }

    static void waOngoing(String who, PendingIntent hang) {
        h.post(() -> {
            whatsapp = true; if (who != null && !who.isEmpty()) name = who; waHangup = hang;
            if (phase != Phase.ACTIVE) { phase = Phase.ACTIVE; showActive(); }
        });
    }

    static void waEnded() { h.post(() -> { if (whatsapp && phase != Phase.IDLE) ended("WhatsApp call ended"); }); }

    // ---------------- music bar keeper ----------------
    /** Keeps the cluster music bar up every 3 s so long presses reach the phone even with nothing playing. */
    private static final Runnable barKeeper = new Runnable() {
        @Override public void run() {
            h.postDelayed(this, 3000);
            if (app == null || !musicOn() || busy() || ButtonTest.testBusy()) return;
            Ble b = ble();
            if (b == null || !b.isReady()) return;
            if (MediaWatch.hasPlayer()) MediaWatch.push(); else MediaWatch.idleBar(b);
        }
    };
    private static boolean barStarted = false;
    public static void startBar() { if (!barStarted) { barStarted = true; h.postDelayed(barKeeper, 5000); } }

    private static String lookup(String number) {
        if (number == null || number.isEmpty()) return "Unknown";
        if (!has(app, Manifest.permission.READ_CONTACTS)) return number;
        try (Cursor c = app.getContentResolver().query(Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number)),
                new String[]{ContactsContract.PhoneLookup.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Exception ignored) {}
        return number;
    }

    // ---------------- for the map pane list ----------------
    public static boolean uiVisible() { return ui != Ui.NONE && callsOn(); }
    public static String uiTitle() { return ui == Ui.MENU ? "MENU" : "RECENT CALLS"; }
    public static synchronized String[] uiRows() {
        String[] out = new String[items.size()];
        for (int i = 0; i < out.length; i++) { String[] it = items.get(i); out[i] = it[2].isEmpty() ? it[0] : it[2]; }
        return out;
    }
    public static int uiIdx() { return idx; }
    public static boolean uiConfirm() { return ui == Ui.CONFIRM; }
    public static String uiHint() {
        String[] d = dialing;
        if (ui == Ui.CONFIRM && d != null && d.length > 2) return "Calling " + d[2] + "... any key cancels";
        return ui == Ui.MENU ? "\u21a9 = choose   Red = close" : "\u21a9 = call   Red = next / close";
    }

    public static boolean busy() { return phase != Phase.IDLE || ui != Ui.NONE; }
}
