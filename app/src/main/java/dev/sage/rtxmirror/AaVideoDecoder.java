package dev.sage.rtxmirror;

import android.graphics.ImageFormat;
import android.media.Image;
import android.media.ImageReader;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.util.Locale;

/**
 * Decodes Android Auto H.264 Annex-B frames via MediaCodec onto a Surface.
 * In Phase 1, if no external Surface is provided, it drains frames into an ImageReader Surface
 * so the real Surface decode path is verified without needing a GL context or stalling BufferQueue.
 */
final class AaVideoDecoder {
    private static final int DEFAULT_W = 800, DEFAULT_H = 480;

    private final Surface externalSurface;
    private ImageReader sinkReader;
    private HandlerThread sinkThread;
    private Surface activeSurface;

    private MediaCodec codec;
    private byte[] cachedConfig;
    private boolean started = false;
    private boolean released = false;

    private int videoW = DEFAULT_W, videoH = DEFAULT_H;
    private String cropDesc = "";
    private long rxBytes = 0, rxFrames = 0, decodedFrames = 0, keyframes = 0, droppedInput = 0, errors = 0;
    private long lastLogMs = 0, lastRxFrames = 0, lastDecoded = 0, lastBytes = 0;
    private boolean loggedFirstConfig = false, loggedFirstFrame = false;

    AaVideoDecoder(Surface targetSurface) {
        this.externalSurface = targetSurface;
    }

    int getWidth() { return videoW; }
    int getHeight() { return videoH; }
    long getDecodedFrames() { return decodedFrames; }
    long getRxFrames() { return rxFrames; }
    long getDroppedInput() { return droppedInput; }

    synchronized void start() {
        if (released || codec != null) return;
        try {
            if (externalSurface != null) {
                activeSurface = externalSurface;
            } else {
                sinkThread = new HandlerThread("aa-sink");
                sinkThread.start();
                sinkReader = ImageReader.newInstance(DEFAULT_W, DEFAULT_H, ImageFormat.PRIVATE, 3);
                sinkReader.setOnImageAvailableListener(r -> {
                    try (Image img = r.acquireLatestImage()) {
                        // Drain immediately so MediaCodec BufferQueue never stalls in Phase 1.
                    } catch (Exception ignored) {}
                }, new Handler(sinkThread.getLooper()));
                activeSurface = sinkReader.getSurface();
            }
            Exception lastErr = null;
            int maxTries = externalSurface != null ? 4 : 1;
            for (int attempt = 1; attempt <= maxTries; attempt++) {
                try {
                    initCodec(DEFAULT_W, DEFAULT_H);
                    lastErr = null;
                    break;
                } catch (Exception e) {
                    lastErr = e;
                    try { if (codec != null) { codec.release(); } } catch (Exception ignored) {}
                    codec = null;
                    started = false;
                    if (attempt < maxTries) {
                        L.i("AA video: decoder init attempt " + attempt + " failed (" + e.getClass().getSimpleName() + "), retrying...");
                        try { Thread.sleep(250); } catch (InterruptedException ie) { break; }
                    }
                }
            }
            if (lastErr != null) throw lastErr;
            lastLogMs = SystemClock.elapsedRealtime();
        } catch (Exception e) {
            errors++;
            L.i("AA video: decoder init failed: " + e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    private void initCodec(int w, int h) throws Exception {
        MediaFormat fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h);
        fmt.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
        codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        codec.configure(fmt, activeSurface, null, 0);
        codec.start();
        started = true;
        L.i("AA video: decoder " + codec.getName() + " started (" + w + "x" + h + ", surface=" + (externalSurface != null ? "external" : "dummy") + ")");
        if (cachedConfig != null) {
            queue(cachedConfig, 0, cachedConfig.length, 0, MediaCodec.BUFFER_FLAG_CODEC_CONFIG);
        }
    }

    synchronized void feedConfig(byte[] data, int off, int len) {
        if (released || len <= 0) return;
        cachedConfig = new byte[len];
        System.arraycopy(data, off, cachedConfig, 0, len);
        rxBytes += len;
        if (!loggedFirstConfig) {
            loggedFirstConfig = true;
            L.i("AA video: got codec config (SPS/PPS, " + len + " B)");
        }
        if (!started) start();
        queue(data, off, len, 0, MediaCodec.BUFFER_FLAG_CODEC_CONFIG);
        drain();
    }

    synchronized void feedFrame(byte[] data, int off, int len, long ptsUs) {
        if (released || len <= 0) return;
        rxFrames++;
        rxBytes += len;
        if (isIdr(data, off, len)) keyframes++;
        if (!started) start();
        queue(data, off, len, ptsUs, 0);
        drain();
        maybeLogStats();
    }

    private void queue(byte[] data, int off, int len, long ptsUs, int flags) {
        if (!started || codec == null) return;
        try {
            int inIdx = codec.dequeueInputBuffer(5000);
            if (inIdx < 0) {
                droppedInput++;
                return;
            }
            ByteBuffer ib = codec.getInputBuffer(inIdx);
            if (ib == null || ib.capacity() < len) {
                droppedInput++;
                codec.queueInputBuffer(inIdx, 0, 0, 0, 0);
                return;
            }
            ib.clear();
            ib.put(data, off, len);
            codec.queueInputBuffer(inIdx, 0, len, ptsUs, flags);
        } catch (Exception e) {
            errors++;
            if (errors <= 3 || errors % 50 == 0) L.i("AA video: queue error #" + errors + ": " + e.getMessage());
        }
    }

    private void drain() {
        if (!started || codec == null) return;
        MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();
        while (true) {
            int idx;
            try {
                idx = codec.dequeueOutputBuffer(bi, 0);
            } catch (Exception e) {
                errors++;
                break;
            }
            if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                MediaFormat of = codec.getOutputFormat();
                int w = of.containsKey(MediaFormat.KEY_WIDTH) ? of.getInteger(MediaFormat.KEY_WIDTH) : videoW;
                int h = of.containsKey(MediaFormat.KEY_HEIGHT) ? of.getInteger(MediaFormat.KEY_HEIGHT) : videoH;
                if (of.containsKey("crop-left") && of.containsKey("crop-right")
                        && of.containsKey("crop-top") && of.containsKey("crop-bottom")) {
                    int cl = of.getInteger("crop-left"), cr = of.getInteger("crop-right");
                    int ct = of.getInteger("crop-top"), cb = of.getInteger("crop-bottom");
                    videoW = cr - cl + 1;
                    videoH = cb - ct + 1;
                    cropDesc = " (buf " + w + "x" + h + ", crop " + cl + "," + ct + "-" + cr + "," + cb + ")";
                } else {
                    videoW = w;
                    videoH = h;
                    cropDesc = "";
                }
                L.i("AA video: output format " + videoW + "x" + videoH + cropDesc);
                continue;
            }
            if (idx < 0) break;
            boolean render = bi.size > 0 && activeSurface != null;
            if (render) {
                decodedFrames++;
                if (!loggedFirstFrame) {
                    loggedFirstFrame = true;
                    L.i("AA video: first decoded frame (" + videoW + "x" + videoH + ")");
                }
            }
            try {
                codec.releaseOutputBuffer(idx, render);
            } catch (Exception e) {
                errors++;
                break;
            }
        }
    }

    private void maybeLogStats() {
        long now = SystemClock.elapsedRealtime();
        long dt = now - lastLogMs;
        if (dt < 5000) return;
        double sec = dt / 1000.0;
        double rxFps = (rxFrames - lastRxFrames) / sec;
        double decFps = (decodedFrames - lastDecoded) / sec;
        double kbps = (rxBytes - lastBytes) * 8.0 / 1000.0 / sec;
        L.i(String.format(Locale.US,
                "AA video: %dx%d | rx %.1f fps | dec %.1f fps | %.0f kbps | keys %d | drop %d | err %d",
                videoW, videoH, rxFps, decFps, kbps, keyframes, droppedInput, errors));
        lastLogMs = now;
        lastRxFrames = rxFrames;
        lastDecoded = decodedFrames;
        lastBytes = rxBytes;
    }

    private static boolean isIdr(byte[] b, int off, int len) {
        int end = off + Math.min(len, 256);
        for (int i = off; i < end - 4; i++) {
            if (b[i] == 0 && b[i + 1] == 0) {
                int nalOff = b[i + 2] == 1 ? i + 3 : (b[i + 2] == 0 && b[i + 3] == 1 ? i + 4 : -1);
                if (nalOff >= 0 && nalOff < end) {
                    int type = b[nalOff] & 0x1F;
                    if (type == 5) return true;
                    i = nalOff;
                }
            }
        }
        return false;
    }

    synchronized void release() {
        released = true;
        started = false;
        if (codec != null) {
            try { codec.stop(); } catch (Exception ignored) {}
            try { codec.release(); } catch (Exception ignored) {}
            codec = null;
        }
        if (sinkReader != null) {
            try { sinkReader.close(); } catch (Exception ignored) {}
            sinkReader = null;
        }
        if (sinkThread != null) {
            try { sinkThread.quitSafely(); } catch (Exception ignored) {}
            sinkThread = null;
        }
        activeSurface = null;
    }
}
