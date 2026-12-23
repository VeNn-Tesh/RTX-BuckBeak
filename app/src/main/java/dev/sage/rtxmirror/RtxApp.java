package dev.sage.rtxmirror;

import android.app.Application;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Catches crashes: saves the log and the error, and shows them in the log on the next start. */
public final class RtxApp extends Application {
    public static volatile android.content.Context ctx;
    @Override public void onCreate() {
        super.onCreate();
        ctx = getApplicationContext();
        L.initDisk(this);
        String ver = "?"; try { ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception ignored) {}
        L.i("=== App started (v" + ver + ") ===");
        Bike.tempOffset = getSharedPreferences("p", MODE_PRIVATE).getInt("temp_offset", 25);
        Nav.init(this);
        Voice.init(this);
        Calls.init(this);
        android.content.SharedPreferences mp = getSharedPreferences("p", MODE_PRIVATE);
        // v0.35 reads the mode the way the TVS app does, so any old manual shift is cleared once
        if (!mp.getBoolean("mode_v35", false)) mp.edit().putInt("mode_shift", 0).putBoolean("mode_v35", true).apply();
        Bike.modeShift = mp.getInt("mode_shift", 0);
        // v0.36: the map follows the bike's own day/night by default (VeNn, 17 Dec)
        if (!mp.getBoolean("theme_v36", false)) mp.edit().putString("theme", "bike").putBoolean("theme_v36", true).apply();
        File f = new File(getFilesDir(), "crash.txt");
        if (f.exists()) {
            try {
                String s = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
                L.i("=== The previous session crashed. Its log and the error follow ===\n" + s + "\n=== end of previous session ===");
            } catch (Exception ignored) {}
            f.delete();
        }
        Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try {
                java.io.StringWriter sw = new java.io.StringWriter();
                e.printStackTrace(new java.io.PrintWriter(sw));
                String all = L.all();
                if (all.length() > 60_000) all = all.substring(all.length() - 60_000);
                String err = sw.toString().replaceAll("(?i)([0-9a-f]{2}:){4}([0-9a-f]{2}:[0-9a-f]{2})", "[Device]:$2");
                Files.write(f.toPath(), (all + "\nCRASH in thread " + t.getName() + ":\n" + err).getBytes(StandardCharsets.UTF_8));
            } catch (Throwable ignored) {}
            if (prev != null) prev.uncaughtException(t, e);
        });
    }
}
