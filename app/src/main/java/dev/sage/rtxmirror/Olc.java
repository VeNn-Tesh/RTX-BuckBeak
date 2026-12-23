package dev.sage.rtxmirror;

/** Google Plus Codes (Open Location Code), written from the public spec. */
public final class Olc {
    private static final String A = "23456789CFGHJMPQRVWX";
    /** Centre of a full plus code, or null. */
    public static double[] decode(String code) {
        String c = code.toUpperCase().replace("+", "").replace("0", "");
        if (c.length() < 8) return null;
        double lat = -90, lng = -180, pv = 20;
        int i = 0;
        for (; i < Math.min(10, c.length()); i += 2) {
            int a = A.indexOf(c.charAt(i)), b = i + 1 < c.length() ? A.indexOf(c.charAt(i + 1)) : 0;
            if (a < 0 || b < 0) return null;
            lat += a * pv; lng += b * pv;
            if (i + 2 < Math.min(10, c.length())) pv /= 20;
        }
        double latS = pv, lngS = pv;
        for (; i < c.length(); i++) {
            int d = A.indexOf(c.charAt(i)); if (d < 0) return null;
            latS /= 5; lngS /= 4;
            lat += (d / 4) * latS; lng += (d % 4) * lngS;
        }
        return new double[]{lat + latS / 2, lng + lngS / 2};
    }
    /** Short code like "3WP6+7H5" made full using a nearby reference point. */
    public static double[] recover(String code, double refLat, double refLng) {
        code = code.toUpperCase();
        int plus = code.indexOf('+');
        if (plus < 0) return null;
        if (plus >= 8) return decode(code);
        int pad = 8 - plus;
        double res = Math.pow(20, 2 - pad / 2.0);
        // first `pad` characters of the reference's code
        double la = Math.min(89.999999, Math.max(-90, refLat)) + 90, lo = ((refLng + 180) % 360 + 360) % 360;
        StringBuilder pre = new StringBuilder();
        double pv = 20;
        while (pre.length() < pad) {
            int a = (int) Math.floor(la / pv), b = (int) Math.floor(lo / pv);
            la -= a * pv; lo -= b * pv;
            pre.append(A.charAt(a)).append(A.charAt(b));
            pv /= 20;
        }
        double[] c = decode(pre.substring(0, pad) + code);
        if (c == null) return null;
        double half = res / 2;
        if (refLat + half < c[0] && c[0] - res >= -90) c[0] -= res;
        else if (refLat - half > c[0] && c[0] + res <= 90) c[0] += res;
        if (refLng + half < c[1]) c[1] -= res;
        else if (refLng - half > c[1]) c[1] += res;
        return c;
    }
}
