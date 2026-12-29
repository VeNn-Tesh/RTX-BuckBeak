package dev.sage.rtxmirror;

import android.content.Context;
import android.content.SharedPreferences;

/** Home plus up to three more saved places, kept on the phone. */
public final class Places {
    private Places() {}
    public static final int SLOTS = 4;
    public static final String[] DEFAULT = {"Home", "Place 2", "Place 3", "Place 4"};

    public static final class P { public int slot; public String name; public double lat, lon; public boolean set; }

    private static SharedPreferences sp(Context c) { return c.getSharedPreferences("p", Context.MODE_PRIVATE); }

    public static P get(Context c, int i) {
        SharedPreferences p = sp(c);
        P x = new P();
        x.slot = i;
        x.name = p.getString("place" + i + "_name", DEFAULT[i]);
        x.set = p.contains("place" + i + "_lat");
        if (x.set) {
            try {
                x.lat = Double.parseDouble(p.getString("place" + i + "_lat", "0"));
                x.lon = Double.parseDouble(p.getString("place" + i + "_lon", "0"));
            } catch (NumberFormatException e) { x.set = false; }
        }
        return x;
    }

    public static void save(Context c, int i, String name, double lat, double lon) {
        sp(c).edit().putString("place" + i + "_name", name == null || name.trim().isEmpty() ? DEFAULT[i] : name.trim())
                .putString("place" + i + "_lat", String.valueOf(lat)).putString("place" + i + "_lon", String.valueOf(lon)).apply();
        L.i("Places: saved slot " + (i + 1));
    }

    public static void rename(Context c, int i, String name) {
        sp(c).edit().putString("place" + i + "_name", name == null || name.trim().isEmpty() ? DEFAULT[i] : name.trim()).apply();
    }

    /** Swaps two slots (drag to reorder in Settings). Home stays in slot 0. */
    public static void swap(Context c, int a, int b) {
        if (a == b || a == 0 || b == 0) return;
        P x = get(c, a), y = get(c, b);
        clear(c, a); clear(c, b);
        if (y.set) save(c, a, y.name, y.lat, y.lon);
        if (x.set) save(c, b, x.name, x.lat, x.lon);
    }

    public static void clear(Context c, int i) {
        sp(c).edit().remove("place" + i + "_name").remove("place" + i + "_lat").remove("place" + i + "_lon").apply();
    }
}
