package dev.sage.rtxmirror;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.HashMap;
import java.util.Map;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLEngineResult;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Android Auto Protocol (AAP) socket + framing + TLS 1.2 SSLEngine wrapper.
 * Handles per-frame encryption/decryption, multi-record unwrap loops, and fragment reassembly.
 */
final class AaTransport implements Closeable {
    static final int F_FIRST = 0x01;
    static final int F_LAST = 0x02;
    static final int F_BULK = 0x03;
    static final int F_CTL = 0x04;
    static final int F_ENC = 0x08;

    private static final int MAX_FRAG = 16384;

    static final class Message {
        final int channel;
        final int flags;
        final int id;
        final byte[] payload; // includes 2-byte big-endian message id at [0..1]

        Message(int channel, int flags, byte[] payload) {
            this.channel = channel;
            this.flags = flags;
            this.payload = payload;
            this.id = payload.length < 2 ? -1 : ((payload[0] & 0xFF) << 8) | (payload[1] & 0xFF);
        }
    }

    private final Socket socket;
    private final DataInputStream din;
    private final OutputStream out;
    private final Object sendLock = new Object();
    private final Map<Integer, ByteArrayOutputStream> reassembly = new HashMap<>();
    private final Map<Integer, Integer> reassemblyFlags = new HashMap<>();

    private SSLEngine engine;
    private ByteBuffer wrapBuf = ByteBuffer.allocate(32 * 1024);
    private ByteBuffer unwrapBuf = ByteBuffer.allocate(64 * 1024);
    private String protocol = "";
    private String peerIssuer = "";

    private AaTransport(Socket socket) throws IOException {
        this.socket = socket;
        this.socket.setTcpNoDelay(true);
        this.din = new DataInputStream(socket.getInputStream());
        this.out = socket.getOutputStream();
    }

    static AaTransport connect(String host, int port, int connectTimeoutMs, int soTimeoutMs) throws IOException {
        Socket s = new Socket();
        s.connect(new InetSocketAddress(host, port), connectTimeoutMs);
        s.setSoTimeout(soTimeoutMs);
        return new AaTransport(s);
    }

    void setSoTimeout(int ms) throws IOException {
        socket.setSoTimeout(ms);
    }

    String getProtocol() { return protocol; }
    String getPeerIssuer() { return peerIssuer; }

    /** Runs AAP version exchange (0x0001 -> 0x0002). Returns "maj.min (status N)". */
    String exchangeVersion(int reqMaj, int reqMin) throws Exception {
        sendRaw(0, F_BULK, withId(0x0001, new byte[]{
                (byte) (reqMaj >> 8), (byte) reqMaj,
                (byte) (reqMin >> 8), (byte) reqMin
        }));
        Message reply = readMessage();
        if (reply.id != 0x0002) {
            throw new IOException("Expected version reply 0x0002, got 0x" + Integer.toHexString(reply.id));
        }
        ByteBuffer vb = ByteBuffer.wrap(reply.payload, 2, reply.payload.length - 2);
        int maj = vb.remaining() >= 2 ? vb.getShort() & 0xFFFF : 0;
        int min = vb.remaining() >= 2 ? vb.getShort() & 0xFFFF : 0;
        int status = vb.remaining() >= 2 ? vb.getShort() : 0;
        if (status != 0) {
            throw new IOException("AA version mismatch: phone " + maj + "." + min + " status=" + status);
        }
        return maj + "." + min;
    }

    /** Performs TLS 1.2 client handshake over AAP message 0x0003 and sends Auth Complete (0x0004). */
    void handshake(Context app, String assetP12, String password) throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream k = app.getAssets().open(assetP12)) {
            ks.load(k, password.toCharArray());
        }
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, password.toCharArray());

        final X509Certificate[] phoneCert = {null};
        TrustManager tm = new X509TrustManager() {
            public void checkClientTrusted(X509Certificate[] ch, String a) {}
            public void checkServerTrusted(X509Certificate[] ch, String a) {
                if (ch != null && ch.length > 0) phoneCert[0] = ch[0];
            }
            public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        };

        SSLContext ctx = SSLContext.getInstance("TLSv1.2");
        ctx.init(kmf.getKeyManagers(), new TrustManager[]{tm}, null);
        engine = ctx.createSSLEngine();
        engine.setUseClientMode(true);
        engine.setEnabledProtocols(new String[]{"TLSv1.2"});
        engine.beginHandshake();

        ByteBuffer netIn = ByteBuffer.allocate(64 * 1024);
        ByteBuffer netOut = ByteBuffer.allocate(64 * 1024);
        ByteBuffer appEmpty = ByteBuffer.allocate(0);
        ByteBuffer appDiscard = ByteBuffer.allocate(64 * 1024);

        int rounds = 0;
        while (rounds++ < 64) {
            SSLEngineResult.HandshakeStatus hs = engine.getHandshakeStatus();
            if (hs == SSLEngineResult.HandshakeStatus.FINISHED
                    || hs == SSLEngineResult.HandshakeStatus.NOT_HANDSHAKING) {
                break;
            }
            if (hs == SSLEngineResult.HandshakeStatus.NEED_TASK) {
                Runnable task;
                while ((task = engine.getDelegatedTask()) != null) task.run();
                continue;
            }
            if (hs == SSLEngineResult.HandshakeStatus.NEED_WRAP) {
                netOut.clear();
                SSLEngineResult res = engine.wrap(appEmpty, netOut);
                if (res.getStatus() == SSLEngineResult.Status.BUFFER_OVERFLOW) {
                    netOut = ByteBuffer.allocate(Math.max(netOut.capacity() * 2, engine.getSession().getPacketBufferSize()));
                    continue;
                }
                netOut.flip();
                if (netOut.hasRemaining()) {
                    byte[] b = new byte[netOut.remaining()];
                    netOut.get(b);
                    sendRaw(0, F_BULK, withId(0x0003, b));
                }
                continue;
            }
            if (hs == SSLEngineResult.HandshakeStatus.NEED_UNWRAP) {
                if (netIn.position() == 0) {
                    Message r = readMessage();
                    if (r.id != 0x0003) {
                        throw new IOException("Handshake interrupted by 0x" + Integer.toHexString(r.id));
                    }
                    if (r.payload == null || r.payload.length < 2) throw new IOException("Short TLS frame");
                    netIn = ensureCapacity(netIn, r.payload.length - 2);
                    netIn.put(r.payload, 2, r.payload.length - 2);
                }
                netIn.flip();
                appDiscard.clear();
                SSLEngineResult res = engine.unwrap(netIn, appDiscard);
                netIn.compact();
                if (res.getStatus() == SSLEngineResult.Status.BUFFER_UNDERFLOW) {
                    Message r = readMessage();
                    if (r.id != 0x0003) {
                        throw new IOException("Handshake interrupted by 0x" + Integer.toHexString(r.id));
                    }
                    if (r.payload == null || r.payload.length < 2) throw new IOException("Short TLS frame");
                    netIn = ensureCapacity(netIn, r.payload.length - 2);
                    netIn.put(r.payload, 2, r.payload.length - 2);
                } else if (res.getStatus() == SSLEngineResult.Status.BUFFER_OVERFLOW) {
                    appDiscard = ByteBuffer.allocate(appDiscard.capacity() * 2);
                } else if (res.getStatus() == SSLEngineResult.Status.CLOSED) {
                    throw new IOException("AA closed TLS handshake (certificate refused)");
                }
            }
        }

        protocol = engine.getSession().getProtocol();
        if (phoneCert[0] != null) peerIssuer = phoneCert[0].getIssuerX500Principal().getName();
        sendRaw(0, F_BULK, withId(0x0004, new byte[]{0x08, 0x00}));
    }

    /** Reads one complete message, decrypting each encrypted frame and joining fragments per channel. */
    Message readMessage() throws IOException {
        while (true) {
            int ch = din.readUnsignedByte();
            int flags = din.readUnsignedByte();
            int len = din.readUnsignedShort();
            int type = flags & 0x03;
            if (type == F_FIRST) {
                din.readInt(); // total assembled plaintext length
            }
            byte[] raw = new byte[len];
            din.readFully(raw);

            byte[] data = (flags & F_ENC) != 0 ? decryptFrame(raw) : raw;

            if (type == F_BULK) {
                return new Message(ch, flags, data);
            }
            ByteArrayOutputStream acc = reassembly.get(ch);
            if (type == F_FIRST || acc == null) {
                acc = new ByteArrayOutputStream(Math.max(data.length, 4096));
                reassembly.put(ch, acc);
                reassemblyFlags.put(ch, flags);
            }
            acc.write(data, 0, data.length);
            if (type == F_LAST) {
                reassembly.remove(ch);
                Integer f0 = reassemblyFlags.remove(ch);
                return new Message(ch, f0 != null ? f0 : flags, acc.toByteArray());
            }
        }
    }

    /** Sends an encrypted message (fragmented if larger than MAX_FRAG). */
    void sendEncrypted(int ch, boolean isControl, int msgId, byte[] body) throws IOException {
        byte[] plain = withId(msgId, body);
        int baseFlags = (isControl ? F_CTL : 0) | F_ENC;
        synchronized (sendLock) {
            if (plain.length <= MAX_FRAG) {
                byte[] enc = encryptFrame(plain);
                int f = baseFlags | F_BULK;
                writeFrame(ch, f, -1, enc);
                if (msgId != 0x8004 && msgId != 0x000C && !(ch == 3 && msgId == 0x8001)) {
                    L.i(String.format(java.util.Locale.US,
                            "AA tx: ch=%d flags=0x%02X id=0x%04X plain=%dB enc=%dB",
                            ch, f, msgId, plain.length, enc.length));
                }
            } else {
                int total = plain.length;
                int off = 0;
                while (off < total) {
                    int chunkLen = Math.min(MAX_FRAG, total - off);
                    boolean first = (off == 0);
                    boolean last = (off + chunkLen >= total);
                    int fragType = first ? F_FIRST : (last ? F_LAST : 0);
                    byte[] chunk = new byte[chunkLen];
                    System.arraycopy(plain, off, chunk, 0, chunkLen);
                    byte[] enc = encryptFrame(chunk);
                    writeFrame(ch, baseFlags | fragType, first ? total : -1, enc);
                    off += chunkLen;
                }
            }
            out.flush();
        }
    }

    private void sendRaw(int ch, int flags, byte[] payload) throws IOException {
        synchronized (sendLock) {
            writeFrame(ch, flags, -1, payload);
            out.flush();
        }
    }

    private void writeFrame(int ch, int flags, int totalLenIfFirst, byte[] payload) throws IOException {
        out.write(ch & 0xFF);
        out.write(flags & 0xFF);
        out.write((payload.length >>> 8) & 0xFF);
        out.write(payload.length & 0xFF);
        if (totalLenIfFirst >= 0) {
            out.write((totalLenIfFirst >>> 24) & 0xFF);
            out.write((totalLenIfFirst >>> 16) & 0xFF);
            out.write((totalLenIfFirst >>> 8) & 0xFF);
            out.write(totalLenIfFirst & 0xFF);
        }
        out.write(payload);
    }

    private byte[] encryptFrame(byte[] plain) throws IOException {
        ByteBuffer src = ByteBuffer.wrap(plain);
        int need = Math.max(plain.length + 256, engine.getSession().getPacketBufferSize());
        if (wrapBuf.capacity() < need) wrapBuf = ByteBuffer.allocate(need);
        ByteArrayOutputStream outBytes = new ByteArrayOutputStream(need);
        while (src.hasRemaining()) {
            wrapBuf.clear();
            SSLEngineResult res = engine.wrap(src, wrapBuf);
            if (res.getStatus() == SSLEngineResult.Status.BUFFER_OVERFLOW) {
                wrapBuf = ByteBuffer.allocate(wrapBuf.capacity() * 2);
                continue;
            }
            if (res.getStatus() == SSLEngineResult.Status.CLOSED) {
                throw new IOException("TLS engine closed during wrap");
            }
            wrapBuf.flip();
            if (wrapBuf.hasRemaining()) {
                byte[] b = new byte[wrapBuf.remaining()];
                wrapBuf.get(b);
                outBytes.write(b, 0, b.length);
            }
        }
        return outBytes.toByteArray();
    }

    private byte[] decryptFrame(byte[] cipher) throws IOException {
        ByteBuffer src = ByteBuffer.wrap(cipher);
        int appSize = Math.max(cipher.length + 1024, engine.getSession().getApplicationBufferSize());
        if (unwrapBuf.capacity() < appSize) unwrapBuf = ByteBuffer.allocate(appSize);
        ByteArrayOutputStream outBytes = new ByteArrayOutputStream(cipher.length);
        while (src.hasRemaining()) {
            unwrapBuf.clear();
            SSLEngineResult res = engine.unwrap(src, unwrapBuf);
            if (res.getStatus() == SSLEngineResult.Status.BUFFER_OVERFLOW) {
                unwrapBuf = ByteBuffer.allocate(unwrapBuf.capacity() * 2);
                continue;
            }
            if (res.getStatus() == SSLEngineResult.Status.BUFFER_UNDERFLOW) {
                throw new IOException("Incomplete TLS record inside AAP frame (" + src.remaining() + " B left)");
            }
            if (res.getStatus() == SSLEngineResult.Status.CLOSED) {
                throw new IOException("TLS engine closed by peer");
            }
            unwrapBuf.flip();
            if (unwrapBuf.hasRemaining()) {
                byte[] b = new byte[unwrapBuf.remaining()];
                unwrapBuf.get(b);
                outBytes.write(b, 0, b.length);
            }
            if (res.bytesConsumed() == 0 && res.bytesProduced() == 0) break;
        }
        return outBytes.toByteArray();
    }

    private static byte[] withId(int id, byte[] body) {
        int n = body == null ? 0 : body.length;
        byte[] b = new byte[2 + n];
        b[0] = (byte) ((id >>> 8) & 0xFF);
        b[1] = (byte) (id & 0xFF);
        if (n > 0) System.arraycopy(body, 0, b, 2, n);
        return b;
    }

    private static ByteBuffer ensureCapacity(ByteBuffer buf, int extra) {
        if (buf.remaining() >= extra) return buf;
        ByteBuffer bigger = ByteBuffer.allocate(Math.max(buf.capacity() * 2, buf.position() + extra + 1024));
        buf.flip();
        bigger.put(buf);
        return bigger;
    }

    @Override public void close() {
        try { if (engine != null) engine.closeOutbound(); } catch (Exception ignored) {}
        try { socket.close(); } catch (Exception ignored) {}
    }
}
