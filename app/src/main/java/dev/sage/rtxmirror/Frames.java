package dev.sage.rtxmirror;

import java.nio.charset.StandardCharsets;

/**
 * Cluster BLE frames, from our protocol notes:
 * 20 bytes, phone to cluster starts 0x5B, cluster to phone starts 0x5A, ends 0xFF.
 * Middle bytes are XORed with 0xEA. Whether the type byte (index 1) is scrambled
 * is not confirmed, so we detect it from incoming frames.
 */
public final class Frames {
    public static final int LEN = 20;
    public static final int XOR = 0xEA;
    /** Index of the checksum byte. Checksum = 0xFF minus the sum of bytes 0 to 17 (decoded), found from your first log. */
    public static final int CHK = 18;

    public static int checksum(byte[] decoded) {
        int sum = 0;
        for (int i = 0; i < CHK; i++) sum += decoded[i] & 0xFF;
        return (~sum) & 0xFF;
    }

    public static boolean checksumOk(byte[] decoded) {
        return decoded.length == LEN && checksum(decoded) == (decoded[CHK] & 0xFF);
    }
    public static final int[] CLUSTER_TYPES = {0x10, 0x11, 0x12, 0x16, 0x18, 0x29};

    /** Index of the first scrambled byte: 2 = type byte is plain, 1 = type is scrambled too. */
    public static volatile int scrambleFrom = 2;
    public static volatile boolean scrambleKnown = false;

    private static boolean isKnown(int t) {
        for (int k : CLUSTER_TYPES) if (k == t) return true;
        return false;
    }

    public static final class Decoded {
        public int type = -1;
        public byte[] body; // decoded full frame
        public String mode;
    }

    public static Decoded decode(byte[] raw) {
        Decoded d = new Decoded();
        if (raw == null || raw.length < 3) return d;
        int plainType = raw[1] & 0xFF;
        int xType = plainType ^ XOR;
        int from;
        if (isKnown(plainType)) { from = 2; d.mode = "type plain"; }
        else if (isKnown(xType)) { from = 1; d.mode = "type scrambled"; }
        else { from = scrambleFrom; d.mode = "type unknown, using from=" + from; }
        if (d.mode.startsWith("type ")) { scrambleFrom = from; scrambleKnown = !d.mode.contains("unknown"); }
        byte[] b = raw.clone();
        int end = (b[b.length - 1] & 0xFF) == 0xFF ? b.length - 1 : b.length;
        for (int i = from; i < end; i++) b[i] = (byte) (b[i] ^ XOR);
        d.body = b;
        d.type = b[1] & 0xFF;
        return d;
    }

    /** Printable ASCII between the type byte and the end marker. */
    public static String ascii(byte[] body) {
        StringBuilder s = new StringBuilder();
        for (int i = 2; i < CHK; i++) {
            int c = body[i] & 0xFF;
            if (c >= 0x21 && c <= 0x7E) s.append((char) c);
        }
        return s.toString();
    }

    /** Character classes only, so the log never holds the password itself. */
    public static String shape(byte[] body) {
        StringBuilder s = new StringBuilder();
        for (int i = 2; i < CHK; i++) {
            int c = body[i] & 0xFF;
            if (c == 0) s.append('0');
            else if (Character.isLetter(c) && c < 0x80) s.append('a');
            else if (c >= '0' && c <= '9') s.append('d');
            else if (c >= 0x21 && c <= 0x7E) s.append('s');
            else s.append('x');
        }
        return s.toString();
    }

    public static byte[] build(int type, byte[] payload) {
        byte[] f = new byte[LEN];
        f[0] = 0x5B;
        f[1] = (byte) type;
        int n = payload == null ? 0 : Math.min(payload.length, CHK - 2);
        if (n > 0) System.arraycopy(payload, 0, f, 2, n);
        f[CHK] = (byte) checksum(f);
        f[LEN - 1] = (byte) 0xFF;
        for (int i = scrambleFrom; i < LEN - 1; i++) f[i] = (byte) (f[i] ^ XOR);
        return f;
    }

    private static byte[] scramble(byte[] f) {
        for (int i = 2; i < f.length - 1; i++) f[i] = (byte) (f[i] ^ XOR);
        return f;
    }

    /** Init frame (type 0x7E). Keeps handshake flags f[2]=2, f[7]=1; uses rider's saved birthday (defaults to 8 Jan, VeNn's birthday). No checksum. */
    public static byte[] initDate(android.content.Context ctx) {
        int day = 8, month = 1;
        if (ctx != null) {
            android.content.SharedPreferences p = ctx.getSharedPreferences("p", android.content.Context.MODE_PRIVATE);
            int d = p.getInt("bday_day", 0);
            int m = p.getInt("bday_month", 0);
            if (d >= 1 && d <= 31 && m >= 1 && m <= 12) {
                day = d;
                month = m;
            }
        }
        byte[] f = new byte[LEN];
        f[0] = 0x5B; f[1] = 0x7E; f[2] = 2; f[3] = (byte) day; f[4] = (byte) month; f[7] = 1; f[19] = (byte) 0xFF;
        return scramble(f);
    }

    /** Rider name frame (type 0x52), up to 17 ASCII chars. No checksum. */
    public static byte[] initRider(String name) {
        byte[] f = new byte[LEN];
        f[0] = 0x5B; f[1] = 0x52;
        byte[] n = ascii(name);
        System.arraycopy(n, 0, f, 2, Math.min(n.length, 17));
        f[19] = (byte) 0xFF;
        return scramble(f);
    }

    /** Keepalive (type 0x4A): battery level, signal bars, 12 h clock and date. battery < 0 = unknown. No checksum. */
    public static byte[] keepalive(int batteryPct, int signalBars, int callFlag) {
        java.util.Calendar c = java.util.Calendar.getInstance();
        int h = c.get(java.util.Calendar.HOUR); if (h == 0) h = 12;
        int batt = batteryPct < 0 ? 5 : Math.max(0, Math.min(5, (batteryPct + 19) / 20));
        int bars = Math.max(0, Math.min(4, signalBars));
        byte[] f = new byte[LEN];
        f[0] = 0x5B; f[1] = 0x4A;
        f[2] = (byte) ((bars << 4) | batt);
        f[3] = 120;
        f[6] = (byte) h; f[7] = (byte) c.get(java.util.Calendar.MINUTE); f[8] = (byte) c.get(java.util.Calendar.SECOND);
        f[9] = (byte) (c.get(java.util.Calendar.AM_PM) == java.util.Calendar.PM ? 1 : 0);
        f[11] = 4;
        f[12] = (byte) c.get(java.util.Calendar.DAY_OF_MONTH);
        f[13] = (byte) (c.get(java.util.Calendar.MONTH) + 1);
        f[14] = (byte) Math.max(0, Math.min(99, c.get(java.util.Calendar.YEAR) - 2000));
        f[15] = (byte) callFlag;
        f[19] = (byte) 0xFF;
        return scramble(f);
    }

    /**
     * Navigation frame (header 0x5A 0x4E): tells the cluster a route is active, which opens its navigation screen.
     * maneuver code, metres to next turn, metres remaining, ETA minutes, active flag byte. Has a checksum.
     */
    public static byte[] nav(int maneuver, int nextM, int remainM, int etaMin, int active) {
        nextM = Math.max(0, Math.min(65535, nextM));
        etaMin = Math.max(0, Math.min(65535, etaMin));
        remainM = Math.max(0, Math.min(16777215, remainM));
        byte[] f = new byte[LEN];
        f[0] = 0x5A; f[1] = 0x4E;
        f[2] = (byte) (nextM >> 8); f[3] = (byte) nextM;
        f[4] = (byte) (etaMin >> 8); f[5] = (byte) etaMin;
        f[6] = (byte) (remainM >> 16); f[7] = (byte) (remainM >> 8); f[8] = (byte) remainM;
        f[9] = (byte) maneuver; f[10] = 1; f[11] = (byte) active;
        f[CHK] = (byte) checksum(f);
        f[19] = (byte) 0xFF;
        return scramble(f);
    }

    public static byte[] navOff() {
        byte[] f = new byte[LEN];
        f[0] = 0x5A; f[1] = 0x4E; f[10] = 1;
        f[CHK] = (byte) checksum(f);
        f[19] = (byte) 0xFF;
        return scramble(f);
    }

    /** Text frame (caller name 0x43, music title 0x62, artist 0x63, album 0x61): up to 17 ASCII chars. No checksum. */
    public static byte[] text(int type, String s, boolean phone) {
        String t = s == null ? "" : s.trim();
        if (phone && t.startsWith("+91") && t.length() > 10) t = t.substring(3).trim();
        StringBuilder b = new StringBuilder();
        for (char ch : t.toCharArray()) b.append(ch >= ' ' && ch < 127 ? ch : ' ');
        byte[] a = ascii(b.toString().replaceAll("\\s+", " ").trim());
        byte[] f = new byte[LEN];
        f[0] = 0x5B; f[1] = (byte) type;
        System.arraycopy(a, 0, f, 2, Math.min(a.length, 17));
        f[19] = (byte) 0xFF;
        return scramble(f);
    }

    /** Music playback state (0x60): state 0 paused, 1 playing, 254 idle; volume %, duration and position in seconds. No checksum. */
    public static byte[] musicState(int state, int volPct, int durS, int posS) {
        durS = Math.max(0, Math.min(3599, durS)); posS = Math.max(0, Math.min(3599, posS));
        byte[] f = new byte[LEN];
        f[0] = 0x5B; f[1] = 0x60; f[3] = (byte) state; f[4] = 1;
        f[5] = (byte) (durS / 60); f[6] = (byte) (durS % 60); f[7] = (byte) Math.max(0, Math.min(100, volPct));
        f[12] = (byte) (posS / 60); f[13] = (byte) (posS % 60);
        f[19] = (byte) 0xFF;
        return scramble(f);
    }

    public static byte[] ascii(String s) { return s.getBytes(StandardCharsets.US_ASCII); }
}
