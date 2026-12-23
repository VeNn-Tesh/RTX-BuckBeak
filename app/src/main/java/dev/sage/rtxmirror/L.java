package dev.sage.rtxmirror;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.util.ArrayList;
import java.util.List;

/** In-app log. Never write passwords or full MAC addresses here. */
public final class L {
    public interface Listener { void onLog(String all); }
    private static final StringBuilder buf = new StringBuilder();
    private static final List<Listener> listeners = new ArrayList<>();
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final long t0 = SystemClock.elapsedRealtime();
    private static final int MAX_CHARS = 200_000;

    // Saved log: one file per day in the app's private folder, the last 3 days kept (VeNn, 17 Dec)
    private static java.io.File dir;
    private static final java.util.concurrent.ExecutorService disk = java.util.concurrent.Executors.newSingleThreadExecutor();
    private static final java.text.SimpleDateFormat DAY = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US);
    private static final java.text.SimpleDateFormat CLOCK = new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US);
    public static final int KEEP_DAYS = 3;

    public static void initDisk(android.content.Context c) {
        dir = new java.io.File(c.getFilesDir(), "logs");
        dir.mkdirs();
        disk.execute(L::prune);
    }

    /** Removes the app's own log files older than KEEP_DAYS days. */
    private static void prune() {
        java.io.File[] fs = dir == null ? null : dir.listFiles();
        if (fs == null) return;
        long cut = System.currentTimeMillis() - KEEP_DAYS * 24L * 3600_000;
        for (java.io.File f : fs) if (f.lastModified() < cut) f.delete();
    }

    /** All saved log files, oldest first. */
    public static java.io.File[] savedFiles() {
        java.io.File[] fs = dir == null ? new java.io.File[0] : dir.listFiles();
        if (fs == null) return new java.io.File[0];
        java.util.Arrays.sort(fs, (a, b) -> a.getName().compareTo(b.getName()));
        return fs;
    }

    public static synchronized void i(String msg) {
        long t = SystemClock.elapsedRealtime() - t0;
        final String line = String.format(java.util.Locale.US, "%7.2f ", t / 1000.0) + msg;
        buf.append(line).append('\n');
        if (dir != null) {
            final long now = System.currentTimeMillis();
            disk.execute(() -> {
                java.util.Date d = new java.util.Date(now);
                try (java.io.FileWriter w = new java.io.FileWriter(new java.io.File(dir, "log-" + DAY.format(d) + ".txt"), true)) {
                    w.write(CLOCK.format(d)); w.write(' '); w.write(line); w.write('\n');
                } catch (Exception ignored) {}
            });
        }
        if (buf.length() > MAX_CHARS) buf.delete(0, buf.length() - MAX_CHARS);
        android.util.Log.i("RtxMirror", msg);
        final String all = buf.toString();
        main.post(() -> { for (Listener l : listeners) l.onLog(all); });
    }

    public static synchronized String all() { return buf.toString(); }
    public static synchronized void add(Listener l) { listeners.add(l); }
    public static synchronized void remove(Listener l) { listeners.remove(l); }

    public static String hex(byte[] b, int off, int len) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < len; i++) s.append(String.format("%02X ", b[off + i] & 0xFF));
        return s.toString().trim();
    }
    public static String hex(byte[] b) { return b == null ? "null" : hex(b, 0, b.length); }

    /** Keep only the last 2 bytes of a MAC address. */
    public static String mask(String mac) {
        if (mac == null || mac.length() < 5) return "[Device]";
        return "[Device]:" + mac.substring(mac.length() - 5);
    }
}
