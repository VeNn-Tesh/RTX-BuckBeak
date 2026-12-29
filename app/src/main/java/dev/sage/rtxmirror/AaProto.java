package dev.sage.rtxmirror;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/** Minimal protobuf wire encoder/decoder for Android Auto control & video messages (no external runtime). */
final class AaProto {
    private AaProto() {}

    static final class Writer {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        Writer varint(int field, long value) {
            writeTag(field, 0);
            writeVarint(value);
            return this;
        }

        Writer bool(int field, boolean value) {
            return varint(field, value ? 1L : 0L);
        }

        Writer bytes(int field, byte[] value) {
            if (value == null) return this;
            writeTag(field, 2);
            writeVarint(value.length);
            out.write(value, 0, value.length);
            return this;
        }

        Writer str(int field, String value) {
            if (value == null) return this;
            return bytes(field, value.getBytes(StandardCharsets.UTF_8));
        }

        Writer msg(int field, Writer nested) {
            return bytes(field, nested.build());
        }

        byte[] build() {
            return out.toByteArray();
        }

        private void writeTag(int field, int wireType) {
            writeVarint(((long) field << 3) | (wireType & 0x07));
        }

        private void writeVarint(long v) {
            while ((v & ~0x7FL) != 0) {
                out.write((int) ((v & 0x7FL) | 0x80L));
                v >>>= 7;
            }
            out.write((int) v);
        }
    }

    /** Reads the first varint value matching {@code targetField}, or {@code def} if absent. */
    static long readVarint(byte[] buf, int off, int len, int targetField, long def) {
        int i = off, end = off + len;
        while (i < end) {
            long[] tag = nextVarint(buf, i, end);
            if (tag == null) break;
            int field = (int) (tag[0] >>> 3);
            int wire = (int) (tag[0] & 0x07);
            i = (int) tag[1];
            if (wire == 0) {
                long[] val = nextVarint(buf, i, end);
                if (val == null) break;
                if (field == targetField) return val[0];
                i = (int) val[1];
            } else if (wire == 2) {
                long[] slen = nextVarint(buf, i, end);
                if (slen == null || slen[0] < 0 || slen[1] + slen[0] > end) break;
                i = (int) slen[1] + (int) slen[0];
            } else if (wire == 5) {
                i += 4;
            } else if (wire == 1) {
                i += 8;
            } else {
                break;
            }
        }
        return def;
    }

    /** Reads the first UTF-8 string matching {@code targetField}, or {@code null} if absent. */
    static String readString(byte[] buf, int off, int len, int targetField) {
        int i = off, end = off + len;
        while (i < end) {
            long[] tag = nextVarint(buf, i, end);
            if (tag == null) break;
            int field = (int) (tag[0] >>> 3);
            int wire = (int) (tag[0] & 0x07);
            i = (int) tag[1];
            if (wire == 0) {
                long[] val = nextVarint(buf, i, end);
                if (val == null) break;
                i = (int) val[1];
            } else if (wire == 2) {
                long[] slen = nextVarint(buf, i, end);
                if (slen == null) break;
                int start = (int) slen[1];
                int n = (int) slen[0];
                if (n < 0 || start + n > end) break;
                if (field == targetField) return new String(buf, start, n, StandardCharsets.UTF_8);
                i = start + n;
            } else if (wire == 5) {
                i += 4;
            } else if (wire == 1) {
                i += 8;
            } else {
                break;
            }
        }
        return null;
    }

    /** Reads the first length-delimited byte range (sub-message or raw bytes) matching {@code targetField}. */
    static byte[] readBytes(byte[] buf, int off, int len, int targetField) {
        int i = off, end = off + len;
        while (i < end) {
            long[] tag = nextVarint(buf, i, end);
            if (tag == null) break;
            int field = (int) (tag[0] >>> 3);
            int wire = (int) (tag[0] & 0x07);
            i = (int) tag[1];
            if (wire == 0) {
                long[] val = nextVarint(buf, i, end);
                if (val == null) break;
                i = (int) val[1];
            } else if (wire == 2) {
                long[] slen = nextVarint(buf, i, end);
                if (slen == null) break;
                int start = (int) slen[1];
                int n = (int) slen[0];
                if (n < 0 || start + n > end) break;
                if (field == targetField) {
                    byte[] copy = new byte[n];
                    System.arraycopy(buf, start, copy, 0, n);
                    return copy;
                }
                i = start + n;
            } else if (wire == 5) {
                i += 4;
            } else if (wire == 1) {
                i += 8;
            } else {
                break;
            }
        }
        return null;
    }

    private static long[] nextVarint(byte[] buf, int pos, int end) {
        long res = 0;
        int shift = 0;
        while (pos < end && shift < 64) {
            int b = buf[pos++] & 0xFF;
            res |= (long) (b & 0x7F) << shift;
            if ((b & 0x80) == 0) return new long[]{res, pos};
            shift += 7;
        }
        return null;
    }
}
