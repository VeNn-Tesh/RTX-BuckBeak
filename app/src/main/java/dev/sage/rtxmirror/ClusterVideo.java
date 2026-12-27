package dev.sage.rtxmirror;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * The cluster's own RTP layout for H.264 (not standard RFC 6184):
 * - every NAL goes out as FU-A style chunks of up to 1024 data bytes, payload type 96, no marker bit
 * - P slices: chunk data is the slice without its 1 byte NAL header, FU header type 1, indicator 0x5C
 * - IDR: one blob = SPS body (no start code, no header) + 00000001 PPS + 00000001 IDR, FU type 7, indicator 0x7C
 * - SPS and PPS buffers are only remembered, not sent alone
 * - timestamp = milliseconds since boot, rising by at least 1 per frame
 */
public final class ClusterVideo {
    public static final int CHUNK = 1024;
    private int seq = new Random().nextInt(0xFFFF);
    private final int ssrc = new Random().nextInt();
    private byte[] spsBody = new byte[0], ppsAnnexB = new byte[0];

    public List<byte[]> packetize(byte[] b, int len, long ts) {
        List<byte[]> out = new ArrayList<>();
        int i = 0;
        while (i < len - 3) {
            int sc = startCode(b, len, i);
            if (sc == 0) { i++; continue; }
            int s = i + sc;
            if (s >= len) break;
            int type = b[s] & 0x1F;
            int end = nalEnd(b, len, s);
            if (type == 1) {
                if (s + 1 < end) chunks(slice(b, s + 1, end), false, ts, out);
            } else if (type == 5) {
                byte[] idr = annexB(b, s, end);
                byte[] blob = new byte[spsBody.length + ppsAnnexB.length + idr.length];
                System.arraycopy(spsBody, 0, blob, 0, spsBody.length);
                System.arraycopy(ppsAnnexB, 0, blob, spsBody.length, ppsAnnexB.length);
                System.arraycopy(idr, 0, blob, spsBody.length + ppsAnnexB.length, idr.length);
                chunks(blob, true, ts, out);
            } else if (type == 7) {
                spsBody = slice(b, Math.min(s + 1, end), end);
            } else if (type == 8) {
                ppsAnnexB = annexB(b, s, end);
            }
            i = end;
        }
        return out;
    }

    public boolean hasConfig() { return spsBody.length > 0 && ppsAnnexB.length > 0; }

    private void chunks(byte[] data, boolean key, long ts, List<byte[]> out) {
        if (data.length == 0) return;
        int n = (data.length + CHUNK - 1) / CHUNK;
        int indicator = (key ? 0x60 : 0x40) | 28;
        int ftype = key ? 7 : 1;
        int t = (int) ts;
        for (int k = 0; k < n; k++) {
            int off = k * CHUNK, m = Math.min(CHUNK, data.length - off);
            int se = (k == 0 ? 0x80 : 0) | (k == n - 1 ? 0x40 : 0);
            byte[] p = new byte[14 + m];
            p[0] = (byte) 0x80; p[1] = 96;
            p[2] = (byte) (seq >> 8); p[3] = (byte) seq; seq = (seq + 1) & 0xFFFF;
            p[4] = (byte) (t >> 24); p[5] = (byte) (t >> 16); p[6] = (byte) (t >> 8); p[7] = (byte) t;
            p[8] = (byte) (ssrc >> 24); p[9] = (byte) (ssrc >> 16); p[10] = (byte) (ssrc >> 8); p[11] = (byte) ssrc;
            p[12] = (byte) indicator; p[13] = (byte) (se | ftype);
            System.arraycopy(data, off, p, 14, m);
            out.add(p);
        }
    }

    private static int startCode(byte[] b, int len, int i) {
        if (i + 3 < len && b[i] == 0 && b[i + 1] == 0 && b[i + 2] == 0 && b[i + 3] == 1) return 4;
        if (i + 2 < len && b[i] == 0 && b[i + 1] == 0 && b[i + 2] == 1) return 3;
        return 0;
    }
    private static int nalEnd(byte[] b, int len, int i) {
        for (; i < len - 2; i++)
            if (b[i] == 0 && b[i + 1] == 0 && (b[i + 2] == 1 || (b[i + 2] == 0 && i + 3 < len && b[i + 3] == 1))) return i;
        return len;
    }
    private static byte[] slice(byte[] b, int s, int e) { byte[] r = new byte[Math.max(0, e - s)]; System.arraycopy(b, s, r, 0, r.length); return r; }
    private static byte[] annexB(byte[] b, int s, int e) {
        byte[] r = new byte[4 + Math.max(0, e - s)]; r[3] = 1; System.arraycopy(b, s, r, 4, r.length - 4); return r;
    }

    /** TCP 2000 heartbeat frame. projection: null = not set, TRUE = show our video, FALSE = stop. */
    public static byte[] heartbeat(int rollingSeq, int frameSeq, Boolean projection) {
        byte[] body = {2, 1, 0, 5, 'T', 'V', 'S', (byte) (rollingSeq >> 8), (byte) rollingSeq};
        if (projection != null) {
            byte[] ext = {5, 7, 0, 1, (byte) (projection ? 0xAA : 0x55)};
            byte[] nb = new byte[body.length + ext.length];
            System.arraycopy(body, 0, nb, 0, body.length);
            System.arraycopy(ext, 0, nb, body.length, ext.length);
            body = nb;
        }
        int sum = 0; for (byte x : body) sum += x;
        int total = body.length + 13;
        byte[] f = new byte[total];
        f[0] = 0x5A; f[1] = 0x5A; f[2] = (byte) (total >> 8); f[3] = (byte) total;
        f[4] = 0; f[5] = 4; f[6] = (byte) sum;
        f[7] = (byte) (frameSeq >> 8); f[8] = (byte) frameSeq; f[9] = 0; f[10] = 0;
        System.arraycopy(body, 0, f, 11, body.length);
        f[total - 2] = 0x5B; f[total - 1] = 0x5B;
        return f;
    }
}
