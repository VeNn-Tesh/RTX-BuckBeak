package dev.sage.rtxmirror;

import android.content.Context;

import java.io.DataInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.security.KeyStore;
import java.security.cert.X509Certificate;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLEngineResult;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Android Auto mode, step 1 (v0.38 test): can BuckBeak act as a car screen with OUR OWN certificate?
 * Connects to Android Auto's developer "head unit server" on this phone (localhost:5277), exchanges versions,
 * runs the TLS handshake with a self made certificate (assets/aa_hu.p12, made by Sage, not taken from anyone),
 * sends "auth complete" and waits for the phone's first encrypted message. The log says how far it got.
 * Frame: channel(1) flags(1) length(2, big endian) [total length(4) on a first fragment] payload; payload starts with a 2 byte message id.
 */
public final class AaProbe {
    private AaProbe() {}
    public static volatile String status = "Not tested yet.";
    private static volatile boolean running = false;

    private static final int F_BULK = 0x03, F_ENC = 0x08;

    public static void run(Context c, Runnable done) {
        if (running) return;
        running = true;
        Context app = c.getApplicationContext();
        new Thread(() -> {
            try { probe(app); }
            catch (Exception e) { say("Stopped: " + e.getClass().getSimpleName() + " " + e.getMessage()); }
            finally { running = false; if (done != null) done.run(); }
        }, "aa-probe").start();
    }

    private static void say(String s) { status = s; L.i("AA test: " + s); }

    private static void probe(Context app) throws Exception {
        say("Connecting to the Android Auto head unit server on this phone...");
        try (Socket s = new Socket()) {
            try { s.connect(new InetSocketAddress("127.0.0.1", 5277), 3000); }
            catch (Exception e) { say("No head unit server. In Android Auto: tap Version 10 times, then ⋮ > Start head unit server. Then test again."); return; }
            s.setSoTimeout(8000);
            InputStream in = s.getInputStream(); OutputStream out = s.getOutputStream();
            DataInputStream din = new DataInputStream(in);

            // 1. version
            send(out, 0, F_BULK, msg(0x0001, new byte[]{0, 1, 0, 1}));
            byte[][] f = read(din);
            int id = id(f[1]);
            if (id != 0x0002) { say("Unexpected first reply, message 0x" + Integer.toHexString(id)); return; }
            ByteBuffer vb = ByteBuffer.wrap(f[1], 2, f[1].length - 2);
            int maj = vb.getShort() & 0xFFFF, min = vb.getShort() & 0xFFFF, st = vb.remaining() >= 2 ? vb.getShort() : 0;
            say("Android Auto answered: protocol " + maj + "." + min + (st == 0 ? ", versions match" : ", version status " + st) + ". Starting the security handshake...");

            // 2. TLS, we are the client, with our own certificate
            KeyStore ks = KeyStore.getInstance("PKCS12");
            try (InputStream k = app.getAssets().open("identity_pw.p12")) { ks.load(k, "buckbeak".toCharArray()); }
            KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(ks, "buckbeak".toCharArray());
            final X509Certificate[] phoneCert = {null};
            TrustManager tm = new X509TrustManager() {
                public void checkClientTrusted(X509Certificate[] ch, String a) {}
                public void checkServerTrusted(X509Certificate[] ch, String a) { if (ch != null && ch.length > 0) phoneCert[0] = ch[0]; }
                public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            };
            SSLContext ctx = SSLContext.getInstance("TLSv1.2");
            ctx.init(kmf.getKeyManagers(), new TrustManager[]{tm}, null);
            SSLEngine eng = ctx.createSSLEngine();
            eng.setUseClientMode(true);
            eng.beginHandshake();
            ByteBuffer netIn = ByteBuffer.allocate(64 * 1024), app0 = ByteBuffer.allocate(64 * 1024), netOut = ByteBuffer.allocate(64 * 1024);
            int rounds = 0;
            while (rounds++ < 40) {
                SSLEngineResult.HandshakeStatus hs = eng.getHandshakeStatus();
                if (hs == SSLEngineResult.HandshakeStatus.FINISHED || hs == SSLEngineResult.HandshakeStatus.NOT_HANDSHAKING) break;
                if (hs == SSLEngineResult.HandshakeStatus.NEED_TASK) { Runnable t; while ((t = eng.getDelegatedTask()) != null) t.run(); continue; }
                if (hs == SSLEngineResult.HandshakeStatus.NEED_WRAP) {
                    netOut.clear();
                    eng.wrap(ByteBuffer.allocate(0), netOut);
                    netOut.flip();
                    byte[] b = new byte[netOut.remaining()]; netOut.get(b);
                    if (b.length > 0) send(out, 0, F_BULK, msg(0x0003, b));
                    continue;
                }
                if (hs == SSLEngineResult.HandshakeStatus.NEED_UNWRAP) {
                    if (netIn.position() == 0) {
                        byte[][] r = read(din);
                        int rid = id(r[1]);
                        if (rid != 0x0003) { say("Handshake interrupted by message 0x" + Integer.toHexString(rid) + " " + hex(r[1], 12)); return; }
                        netIn.put(r[1], 2, r[1].length - 2);
                    }
                    netIn.flip();
                    SSLEngineResult res = eng.unwrap(netIn, app0);
                    netIn.compact();
                    if (res.getStatus() == SSLEngineResult.Status.BUFFER_UNDERFLOW) {
                        byte[][] r = read(din);
                        netIn.put(r[1], 2, r[1].length - 2);
                    }
                    if (res.getStatus() == SSLEngineResult.Status.CLOSED) { say("Android Auto closed the handshake (it refused our certificate)."); return; }
                }
            }
            if (phoneCert[0] != null) L.i("AA test: phone certificate issuer: " + phoneCert[0].getIssuerX500Principal().getName());
            say("Handshake done (" + eng.getSession().getProtocol() + "). Telling Android Auto we are ready...");

            // 3. auth complete, protobuf {status: 0}
            send(out, 0, F_BULK, msg(0x0004, new byte[]{0x08, 0x00}));

            // 4. what does the phone do next?
            for (int i = 0; i < 4; i++) {
                byte[][] r;
                try { r = read(din); } catch (java.net.SocketTimeoutException te) { say("Android Auto went quiet after the handshake (probably refused our certificate)."); return; }
                int flags = r[0][1] & 0xFF;
                byte[] p = r[1];
                if ((flags & F_ENC) != 0) {
                    ByteBuffer src = ByteBuffer.wrap(p); ByteBuffer dst = ByteBuffer.allocate(64 * 1024);
                    eng.unwrap(src, dst); dst.flip();
                    p = new byte[dst.remaining()]; dst.get(p);
                }
                int mid = id(p);
                L.i("AA test: phone sent channel " + r[0][0] + " message 0x" + Integer.toHexString(mid) + ((flags & F_ENC) != 0 ? " (encrypted)" : "") + " " + hex(p, 16));
                if (mid == 0x0005) { say("SUCCESS: Android Auto accepted BuckBeak as a car screen and asked which screens we have. Android Auto mode is possible with our own certificate."); return; }
                if (mid == 0x000f || mid == 0x0010) { say("Android Auto said bye (message 0x" + Integer.toHexString(mid) + "): our certificate was refused."); return; }
            }
            say("Got replies but no screen request. Share the log with Sage.");
        }
    }

    private static int id(byte[] p) { return p.length < 2 ? -1 : ((p[0] & 0xFF) << 8) | (p[1] & 0xFF); }

    private static byte[] msg(int id, byte[] body) {
        byte[] b = new byte[2 + body.length];
        b[0] = (byte) (id >> 8); b[1] = (byte) id;
        System.arraycopy(body, 0, b, 2, body.length);
        return b;
    }

    private static void send(OutputStream out, int ch, int flags, byte[] payload) throws Exception {
        byte[] h = {(byte) ch, (byte) flags, (byte) (payload.length >> 8), (byte) payload.length};
        out.write(h); out.write(payload); out.flush();
    }

    /** Reads one whole message (joins fragments). Returns {header[ch,flags], payload}. */
    private static byte[][] read(DataInputStream in) throws Exception {
        java.io.ByteArrayOutputStream all = new java.io.ByteArrayOutputStream();
        int ch, flags;
        while (true) {
            ch = in.readUnsignedByte(); flags = in.readUnsignedByte();
            int len = in.readUnsignedShort();
            int type = flags & 0x03;
            if (type == 1) in.readInt(); // first fragment carries the total size
            byte[] b = new byte[len]; in.readFully(b);
            all.write(b);
            if (type == 3 || type == 2) break;
        }
        return new byte[][]{new byte[]{(byte) ch, (byte) flags}, all.toByteArray()};
    }

    private static String hex(byte[] b, int n) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < Math.min(n, b.length); i++) s.append(String.format("%02x", b[i] & 0xFF));
        return s.toString();
    }
}
