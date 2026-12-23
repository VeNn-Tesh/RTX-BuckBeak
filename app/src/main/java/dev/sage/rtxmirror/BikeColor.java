package dev.sage.rtxmirror;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;

import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

/**
 * Official TVS Apache RTX 300 color lineup (5 launched configurator colors).
 * Provides aligned 880x617 cutouts, shared glowing red tyre masks, and full dynamic
 * UI theme tokens so the entire app adapts to the rider's bike color.
 */
public final class BikeColor {
    private BikeColor() {}

    public static final class Opt {
        public final String id, name, asset;
        public final int swatch;      // solid paint swatch dot
        public final int glowRgb;     // ambient studio spotlight behind bike
        public final int glowA;       // spotlight peak alpha (0..255)
        public final int accent;      // primary button / pill / Rides card bottom
        public final int accentHi;    // highlight text / fuel bar / Rides card top
        public final int accentText;  // readable text ON TOP of accent (dark on Pearl White!)
        public final int pulseTop;    // Pulse card gradient top
        public final int pulseBot;    // Pulse card gradient bottom
        public final int pulseStroke; // Pulse card border
        public final int splashMain;  // liquid paint splash primary color
        public final int splashHi;    // liquid paint splash glossy highlight

        Opt(String id, String name, String asset, int swatch, int glowRgb, int glowA,
            int accent, int accentHi, int accentText,
            int pulseTop, int pulseBot, int pulseStroke,
            int splashMain, int splashHi) {
            this.id = id; this.name = name; this.asset = asset;
            this.swatch = swatch; this.glowRgb = glowRgb; this.glowA = glowA;
            this.accent = accent; this.accentHi = accentHi; this.accentText = accentText;
            this.pulseTop = pulseTop; this.pulseBot = pulseBot; this.pulseStroke = pulseStroke;
            this.splashMain = splashMain; this.splashHi = splashHi;
        }
    }

    public static final Opt[] ALL = {
            new Opt("blue", "Metallic Blue", "bike.png",
                    Color.rgb(34, 96, 198), Color.rgb(64, 132, 245), 92,
                    Color.rgb(24, 92, 214), Color.rgb(64, 132, 245), Color.WHITE,
                    Color.rgb(36, 46, 64), Color.rgb(18, 23, 32), Color.rgb(62, 82, 114),
                    Color.rgb(28, 102, 224), Color.rgb(96, 165, 250)),
            new Opt("green", "Viper Green", "bike_green.png",
                    Color.rgb(104, 118, 42), Color.rgb(142, 168, 56), 90,
                    Color.rgb(78, 110, 36), Color.rgb(138, 182, 68), Color.WHITE,
                    Color.rgb(40, 48, 34), Color.rgb(20, 24, 18), Color.rgb(78, 96, 60),
                    Color.rgb(94, 128, 42), Color.rgb(168, 206, 86)),
            new Opt("white", "Pearl White", "bike_white.png",
                    Color.rgb(232, 236, 242), Color.rgb(208, 220, 240), 90,
                    Color.rgb(218, 225, 236), Color.rgb(242, 246, 252), Color.rgb(16, 20, 28),
                    Color.rgb(46, 52, 62), Color.rgb(24, 28, 34), Color.rgb(96, 106, 122),
                    Color.rgb(226, 232, 242), Color.rgb(255, 255, 255)),
            new Opt("black", "Lightning Black", "bike_black.png",
                    Color.rgb(42, 46, 54), Color.rgb(150, 166, 192), 100,
                    Color.rgb(62, 71, 86), Color.rgb(134, 150, 174), Color.WHITE,
                    Color.rgb(44, 48, 56), Color.rgb(22, 24, 29), Color.rgb(86, 94, 108),
                    Color.rgb(48, 56, 68), Color.rgb(112, 126, 148)),
            new Opt("bronze", "Tarn Bronze", "bike_bronze.png",
                    Color.rgb(138, 104, 66), Color.rgb(192, 150, 98), 94,
                    Color.rgb(138, 100, 60), Color.rgb(206, 158, 98), Color.WHITE,
                    Color.rgb(48, 42, 34), Color.rgb(24, 21, 17), Color.rgb(104, 88, 66),
                    Color.rgb(152, 112, 68), Color.rgb(224, 180, 122)),
    };

    private static final String PREF_KEY = "bike_color";
    private static final String PREF_PICKED = "bike_color_picked";
    private static final Map<String, Bitmap> bikeCache = new HashMap<>();
    private static Bitmap rearGlowCache, frontGlowCache;
    private static boolean glowTried;

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("p", Context.MODE_PRIVATE);
    }

    public static boolean hasPicked(Context c) {
        return c != null && sp(c).getBoolean(PREF_PICKED, false);
    }

    public static int index(Context c) {
        if (c == null) return 0;
        String id = sp(c).getString(PREF_KEY, "blue");
        for (int i = 0; i < ALL.length; i++) if (ALL[i].id.equals(id)) return i;
        return 0;
    }

    public static Opt current(Context c) {
        return ALL[index(c)];
    }

    public static void save(Context c, int idx) {
        int clamped = ((idx % ALL.length) + ALL.length) % ALL.length;
        sp(c).edit().putString(PREF_KEY, ALL[clamped].id).putBoolean(PREF_PICKED, true).apply();
    }

    public static synchronized Bitmap bitmap(Context c, Opt o) {
        Bitmap bm = bikeCache.get(o.asset);
        if (bm != null && !bm.isRecycled()) return bm;
        try (InputStream is = c.getApplicationContext().getAssets().open(o.asset)) {
            bm = BitmapFactory.decodeStream(is);
            if (bm != null) bikeCache.put(o.asset, bm);
        } catch (Exception ignored) {
            bm = null;
        }
        return bm;
    }

    public static synchronized Bitmap rearGlow(Context c) {
        loadGlows(c);
        return rearGlowCache;
    }

    public static synchronized Bitmap frontGlow(Context c) {
        loadGlows(c);
        return frontGlowCache;
    }

    private static void loadGlows(Context c) {
        if (glowTried || c == null) return;
        glowTried = true;
        try (InputStream is = c.getApplicationContext().getAssets().open("tyre_glow_rear.png")) {
            rearGlowCache = BitmapFactory.decodeStream(is);
        } catch (Exception ignored) {}
        try (InputStream is = c.getApplicationContext().getAssets().open("tyre_glow_front.png")) {
            frontGlowCache = BitmapFactory.decodeStream(is);
        } catch (Exception ignored) {}
    }
}
