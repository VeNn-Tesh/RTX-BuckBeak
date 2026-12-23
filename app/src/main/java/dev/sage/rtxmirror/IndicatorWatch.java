package dev.sage.rtxmirror;

import android.content.Context;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.os.SystemClock;

/**
 * The RTX 300 indicator does not beep, so this reminds the rider when one is left on:
 * lit for 15 s or more AND 200 m or more travelled since it came on (so waiting at a signal never triggers it).
 * Then a beep through the phone audio (the helmet headset when connected), "Indicator still on" if voice is on,
 * and a flashing banner on the cluster map, repeated every 15 s until it goes off. Hazard lights are ignored.
 */
public final class IndicatorWatch {
    private IndicatorWatch() {}

    static final long ON_MS = 15_000, REPEAT_MS = 15_000;
    static final double MIN_M = 200;

    private static long onSince = 0, lastRemind = 0;
    private static double metres = 0;
    /** True while the cluster banner should flash. */
    public static volatile boolean banner = false;
    private static ToneGenerator tone;
    /** While the Settings test runs, the half second check must not hide the banner. */
    private static volatile long testUntil = 0;

    public static boolean enabled(Context c) { return c.getSharedPreferences("p", Context.MODE_PRIVATE).getBoolean("ind_remind", true); }

    /** Called every half second while the bike is sending data. */
    static void tick(Context c) {
        long now = SystemClock.elapsedRealtime();
        if (!enabled(c) || !Bike.indicatorOn()) {
            if (onSince > 0 && lastRemind > 0) L.i("Indicator: off after a reminder");
            onSince = 0; lastRemind = 0; metres = 0;
            banner = SystemClock.elapsedRealtime() < testUntil;
            return;
        }
        if (onSince == 0) { onSince = now; metres = 0; }
        if (Bike.speedKmh > 0) metres += Bike.speedKmh / 3.6 * 0.5;
        if (now - onSince < ON_MS || metres < MIN_M || Bike.speedKmh < 5) return;
        banner = true;
        if (lastRemind == 0 || now - lastRemind >= REPEAT_MS) {
            lastRemind = now;
            L.i("Indicator: still on after " + (now - onSince) / 1000 + " s and " + Math.round(metres) + " m, reminding");
            DataLog.get(c).event("indicator", "left on " + Math.round(metres) + " m, side code " + Bike.indSide);
            beep();
            Voice.say("Indicator still on");
        }
    }

    /** Also used by the Settings test button. */
    public static void beep() {
        try {
            if (tone == null) tone = new ToneGenerator(AudioManager.STREAM_MUSIC, 100);
            tone.startTone(ToneGenerator.TONE_PROP_BEEP2, 600);
        } catch (Exception e) { L.i("Indicator: beep failed " + e.getMessage()); }
    }

    /** Settings test: flash the banner for 6 s and beep once. */
    public static void test() {
        L.i("Indicator: test beep and banner for 6 s");
        testUntil = SystemClock.elapsedRealtime() + 6000;
        banner = true; beep();
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> { if (onSince == 0 || lastRemind == 0) banner = false; }, 6100);
    }
}
