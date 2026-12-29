package dev.sage.rtxmirror;

import android.app.Notification;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.view.KeyEvent;
import java.util.List;

/**
 * Runs only when you turn on Notification access for RTX BuckBeak.
 * Reads the playing song (YouTube Music, podcasts) for the cluster's music bar, and WhatsApp call notifications.
 * Nothing is stored or sent anywhere except the cluster.
 */
public final class MediaWatch extends NotificationListenerService {
    private static final Handler h = new Handler(Looper.getMainLooper());
    private static volatile MediaController current;
    private static MediaSessionManager msm;
    private static ComponentName me;
    private static volatile boolean connected = false;

    private final MediaSessionManager.OnActiveSessionsChangedListener sessionsListener = this::pick;

    @Override public void onListenerConnected() {
        connected = true;
        me = new ComponentName(this, MediaWatch.class);
        msm = getSystemService(MediaSessionManager.class);
        try {
            if (msm != null) {
                msm.removeOnActiveSessionsChangedListener(sessionsListener);
                msm.addOnActiveSessionsChangedListener(sessionsListener, me, h);
                pick(msm.getActiveSessions(me));
            }
        } catch (Exception e) { L.i("Music: could not read players (" + e.getMessage() + ")"); }
        L.i("Music: notification access on");
    }

    @Override public void onListenerDisconnected() {
        connected = false;
        try { if (msm != null) msm.removeOnActiveSessionsChangedListener(sessionsListener); } catch (Exception ignored) {}
        MediaController old = current;
        current = null;
        if (old != null) try { old.unregisterCallback(cb); } catch (Exception ignored) {}
    }

    private static final MediaController.Callback cb = new MediaController.Callback() {
        @Override public void onMetadataChanged(MediaMetadata m) { push(); }
        @Override public void onPlaybackStateChanged(PlaybackState s) { push(); }
    };

    private void pick(List<MediaController> list) {
        MediaController best = null;
        if (list != null) for (MediaController c : list) {
            if (c.getPackageName().equals("com.android.server.telecom")) continue;
            PlaybackState s = c.getPlaybackState();
            if (s != null && s.getState() == PlaybackState.STATE_PLAYING) { best = c; break; }
            if (best == null) best = c;
        }
        MediaController old = current;
        if (old != null && best != null && old.getSessionToken().equals(best.getSessionToken())) return;
        if (old != null) try { old.unregisterCallback(cb); } catch (Exception ignored) {}
        current = best;
        if (best != null) { best.registerCallback(cb, h); L.i("Music: following " + best.getPackageName()); }
        push();
    }

    private static String lastSig = "";

    /** Clears cached track signature after BLE reconnect so title and artist resend immediately. */
    static void resetCache() { lastSig = ""; }

    /** Sends the song, artist and play state to the cluster's music bar. */
    static void push() {
        Context a = RtxApp.ctx;
        if (a == null || !Calls.musicOn() || Link.get(a).dataOnly()) return;
        Ble b = Link.get(a).ble;
        if (!b.isReady()) return;
        MediaController c = current;
        if (c == null || c.getMetadata() == null) { idleBar(b); return; }
        MediaMetadata m = c.getMetadata();
        PlaybackState ps = c.getPlaybackState();
        boolean playing = ps != null && ps.getState() == PlaybackState.STATE_PLAYING;
        String title = s(m.getString(MediaMetadata.METADATA_KEY_TITLE));
        String artist = s(m.getString(MediaMetadata.METADATA_KEY_ARTIST));
        if (artist.isEmpty()) artist = s(m.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST));
        String album = s(m.getString(MediaMetadata.METADATA_KEY_ALBUM));
        int dur = (int) Math.max(0, m.getLong(MediaMetadata.METADATA_KEY_DURATION) / 1000);
        int pos = ps == null ? 0 : (int) Math.max(0, ps.getPosition() / 1000);
        AudioManager am = a.getSystemService(AudioManager.class);
        int vol = Math.round(100f * am.getStreamVolume(AudioManager.STREAM_MUSIC) / Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)));
        b.send(Frames.musicState(playing ? 1 : 0, vol, dur, pos), null);
        String sig = title + "|" + artist + "|" + album;
        if (!sig.equals(lastSig)) {
            b.send(Frames.text(0x62, title.isEmpty() ? "Unknown" : title, false), null);
            if (!artist.isEmpty()) b.send(Frames.text(0x63, artist, false), null);
            if (!album.isEmpty()) b.send(Frames.text(0x61, album, false), null);
            lastSig = sig;
        }
    }

    /** Nothing playing: keep the music bar up (paused) so long presses still reach the phone. */
    static void idleBar(Ble b) {
        b.send(Frames.musicState(0, 0, 0, 0), null);
        String sig = connected ? "idle" : "no_access";
        if (!lastSig.equals(sig)) {
            b.send(Frames.text(0x62, "No music", false), null);
            b.send(Frames.text(0x63, connected ? "Hold Ret x2: Calls" : "Allow notif access", false), null);
            lastSig = sig;
        }
    }

    static boolean connected() { return connected; }
    static boolean isPlaying() {
        MediaController c = current;
        return c != null && c.getPlaybackState() != null && c.getPlaybackState().getState() == PlaybackState.STATE_PLAYING;
    }

    static boolean hasPlayer() { return connected && current != null && current.getMetadata() != null; }

    private static String s(String v) { return v == null ? "" : v.trim(); }

    /** Play/pause, next, previous straight to the player. False if notification access is off. */
    static boolean control(int key) {
        MediaController c = current;
        if (!connected || c == null) return false;
        MediaController.TransportControls t = c.getTransportControls();
        switch (key) {
            case KeyEvent.KEYCODE_MEDIA_NEXT: t.skipToNext(); break;
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS: t.skipToPrevious(); break;
            default:
                PlaybackState s = c.getPlaybackState();
                if (s != null && s.getState() == PlaybackState.STATE_PLAYING) t.pause(); else t.play();
        }
        h.postDelayed(MediaWatch::push, 500);
        return true;
    }

    // ---------------- WhatsApp calls ----------------
    private static boolean isWa(String pkg) { return "com.whatsapp".equals(pkg) || "com.whatsapp.w4b".equals(pkg); }

    private static boolean isDialer(String p) {
        return p.equals("com.google.android.dialer") || p.equals("com.android.dialer") || p.equals("com.android.server.telecom")
                || p.equals("com.samsung.android.incallui") || p.equals("com.android.incallui");
    }

    @Override public void onNotificationPosted(StatusBarNotification sbn) {
        Notification n = sbn.getNotification();
        if (Guide.isNavPackage(sbn.getPackageName())) { Guide.onNotification(sbn); return; }
        if (isDialer(sbn.getPackageName()) && Notification.CATEGORY_CALL.equals(n.category)) {
            boolean ringing = n.fullScreenIntent != null; // incoming calls carry a full screen intent
            CharSequence t0 = n.extras.getCharSequence(Notification.EXTRA_TITLE);
            if (ringing && t0 != null) Calls.dialerName(t0.toString());
            return;
        }
        if (!isWa(sbn.getPackageName())) return;
        if (!Notification.CATEGORY_CALL.equals(n.category)) return;
        String who = "";
        CharSequence t = n.extras.getCharSequence(Notification.EXTRA_TITLE);
        if (t != null) who = t.toString();
        PendingIntent answer = null, decline = null, hang = null;
        if (n.actions != null) for (Notification.Action a : n.actions) {
            String l = a.title == null ? "" : a.title.toString().toLowerCase(java.util.Locale.ROOT);
            if (l.contains("answer") || l.contains("accept")) answer = a.actionIntent;
            else if (l.contains("decline") || l.contains("reject")) decline = a.actionIntent;
            else if (l.contains("hang") || l.contains("end")) hang = a.actionIntent;
        }
        if (answer != null || decline != null) Calls.waIncoming(who, answer, decline);
        else if (hang != null) Calls.waOngoing(who, hang);
    }

    @Override public void onNotificationRemoved(StatusBarNotification sbn) {
        if (Guide.isNavPackage(sbn.getPackageName())) { Guide.gone(sbn.getPackageName()); return; }
        if (!isWa(sbn.getPackageName())) return;
        if (Notification.CATEGORY_CALL.equals(sbn.getNotification().category)) Calls.waEnded();
    }

    public static boolean enabled(Context c) {
        String s = android.provider.Settings.Secure.getString(c.getContentResolver(), "enabled_notification_listeners");
        return s != null && s.contains(c.getPackageName());
    }
}
