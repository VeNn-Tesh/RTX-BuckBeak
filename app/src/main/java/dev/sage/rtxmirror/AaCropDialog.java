package dev.sage.rtxmirror;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/**
 * Full-width dark crop editor for Android Auto (800x480 -> 416x320 cluster window).
 * - If already streaming AA to the bike (AaReceiver.activePacer != null), mirrors GlPacer's live frame
 *   and updates the cluster crop in real time.
 * - If at home (no bike link), starts a temporary AA preview directly onto the TextureView surface
 *   so the user can preview Android Auto and adjust/save the crop before riding.
 */
final class AaCropDialog {
    private AaCropDialog() {}

    static void show(Activity a, Runnable onSaved) {
        final Dialog dlg = new Dialog(a, android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen);
        final Handler h = new Handler(Looper.getMainLooper());
        final float dp = a.getResources().getDisplayMetrics().density;
        final boolean usingActivePacer = (AaReceiver.activePacer != null);

        LinearLayout root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(10, 12, 16));
        root.setPadding((int) (12 * dp), (int) (24 * dp), (int) (12 * dp), (int) (24 * dp));

        // Header
        TextView title = new TextView(a);
        title.setText("Android Auto crop (416×320)");
        title.setTextColor(Color.WHITE);
        title.setTextSize(17);
        title.getPaint().setFakeBoldText(true);
        title.setGravity(Gravity.CENTER_HORIZONTAL);
        root.addView(title);

        TextView hint = new TextView(a);
        hint.setText(usingActivePacer
                ? "Live bike stream — drag to pan or drag corners to zoom"
                : "Drag the white box to pan or resize corners. Saves for the bike.");
        hint.setTextColor(Color.rgb(155, 162, 175));
        hint.setTextSize(12);
        hint.setGravity(Gravity.CENTER_HORIZONTAL);
        hint.setPadding(0, (int) (4 * dp), 0, (int) (12 * dp));
        root.addView(hint);

        // Centered 5:3 (800x480) preview stage
        FrameLayout stageWrap = new FrameLayout(a);
        LinearLayout.LayoutParams stageWrapLp = new LinearLayout.LayoutParams(-1, 0, 1f);
        root.addView(stageWrap, stageWrapLp);

        int screenW = a.getResources().getDisplayMetrics().widthPixels - (int) (24 * dp);
        int stageH = Math.round(screenW * ((float) AaReceiver.VIDEO_H / AaReceiver.VIDEO_W));
        FrameLayout stage = new FrameLayout(a);
        stage.setBackgroundColor(Color.rgb(20, 22, 28));
        FrameLayout.LayoutParams stageLp = new FrameLayout.LayoutParams(screenW, stageH, Gravity.CENTER);
        stageWrap.addView(stage, stageLp);

        TextureView tv = new TextureView(a);
        stage.addView(tv, new FrameLayout.LayoutParams(-1, -1));

        TextView waiting = new TextView(a);
        waiting.setText("Waiting for Android Auto...\nStart head unit server in AA settings if needed.");
        waiting.setTextColor(Color.rgb(210, 214, 220));
        waiting.setTextSize(13);
        waiting.setGravity(Gravity.CENTER);
        waiting.setPadding((int) (16 * dp), 0, (int) (16 * dp), 0);
        stage.addView(waiting, new FrameLayout.LayoutParams(-1, -1));

        AaCropOverlay overlay = new AaCropOverlay(a);
        float[] initial = AaReceiver.loadCrop(a);
        overlay.setCrop(initial[0], initial[1], initial[2], initial[3]);
        stage.addView(overlay, new FrameLayout.LayoutParams(-1, -1));

        // Bottom status + actions (mirrors reference layout)
        LinearLayout bar = new LinearLayout(a);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding((int) (4 * dp), (int) (14 * dp), (int) (4 * dp), (int) (4 * dp));
        root.addView(bar, new LinearLayout.LayoutParams(-1, -2));

        TextView dot = new TextView(a);
        dot.setText("● ");
        dot.setTextSize(13);
        bar.addView(dot);

        TextView label = new TextView(a);
        label.setTextSize(13);
        bar.addView(label, new LinearLayout.LayoutParams(0, -2, 1f));

        Runnable updateLabel = () -> {
            float[] r = overlay.getCrop();
            boolean def = AaReceiver.isDefaultCrop(r);
            int pw = Math.round(r[2] * AaReceiver.VIDEO_W);
            int ph = Math.round(r[3] * AaReceiver.VIDEO_H);
            dot.setTextColor(def ? Color.rgb(74, 222, 128) : Color.rgb(251, 191, 36));
            label.setTextColor(def ? Color.rgb(74, 222, 128) : Color.rgb(251, 191, 36));
            label.setText(def ? "Default crop" : String.format(Locale.US, "Custom (%d×%d)", pw, ph));
        };
        updateLabel.run();

        overlay.setListener((cx, cy, cw, ch) -> {
            AaReceiver.saveCrop(a, cx, cy, cw, ch);
            updateLabel.run();
        });

        Button resetBtn = pillButton(a, "Reset", Color.rgb(34, 38, 46), dp);
        resetBtn.setOnClickListener(v -> {
            AaReceiver.resetCrop(a);
            float[] d = AaReceiver.loadCrop(a);
            overlay.setCrop(d[0], d[1], d[2], d[3]);
            updateLabel.run();
        });
        bar.addView(resetBtn);

        View spacer = new View(a);
        bar.addView(spacer, new LinearLayout.LayoutParams((int) (8 * dp), 1));

        Button doneBtn = pillButton(a, "Done", Color.rgb(220, 50, 50), dp);
        doneBtn.setOnClickListener(v -> dlg.dismiss());
        bar.addView(doneBtn);

        // Quick AA settings button row
        Button aaSettingsBtn = pillButton(a, "Open Android Auto settings", Color.rgb(28, 32, 40), dp);
        aaSettingsBtn.setOnClickListener(v -> {
            try {
                Intent i = new Intent("com.google.android.projection.gearhead.SETTINGS");
                i.setPackage("com.google.android.projection.gearhead");
                a.startActivity(i);
            } catch (Exception e) {
                try {
                    Intent i = a.getPackageManager().getLaunchIntentForPackage("com.google.android.projection.gearhead");
                    if (i != null) a.startActivity(i);
                } catch (Exception ignored) {}
            }
        });
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(-2, -2);
        sbLp.gravity = Gravity.CENTER_HORIZONTAL;
        sbLp.topMargin = (int) (10 * dp);
        root.addView(aaSettingsBtn, sbLp);

        final Surface[] previewSurf = {null};
        final boolean[] startedPreview = {false};

        final Runnable poll = new Runnable() {
            @Override public void run() {
                if (!dlg.isShowing()) return;
                String s = AaReceiver.status;
                boolean hasVideo = AaReceiver.running && (s.contains("Receiving") || AaReceiver.activePacer != null);
                waiting.setVisibility(hasVideo ? View.GONE : View.VISIBLE);
                if (!hasVideo) waiting.setText(s);
                h.postDelayed(this, 400);
            }
        };

        tv.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override public void onSurfaceTextureAvailable(SurfaceTexture st, int width, int height) {
                st.setDefaultBufferSize(AaReceiver.VIDEO_W, AaReceiver.VIDEO_H);
                Surface s = new Surface(st);
                previewSurf[0] = s;
                GlPacer pacer = AaReceiver.activePacer;
                if (pacer != null) {
                    pacer.setPreviewSurface(s, width, height);
                } else {
                    startedPreview[0] = true;
                    AaReceiver.stopAndWait(1000);
                    AaReceiver.start(a, s, () -> h.post(poll));
                }
                h.post(poll);
            }

            @Override public void onSurfaceTextureSizeChanged(SurfaceTexture st, int width, int height) {
                GlPacer pacer = AaReceiver.activePacer;
                if (pacer != null && previewSurf[0] != null) {
                    pacer.setPreviewSurface(previewSurf[0], width, height);
                }
            }

            @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
                GlPacer pacer = AaReceiver.activePacer;
                if (pacer != null) pacer.setPreviewSurface(null, 0, 0);
                if (startedPreview[0]) {
                    startedPreview[0] = false;
                    AaReceiver.stopAndWait(800);
                }
                if (previewSurf[0] != null) {
                    previewSurf[0].release();
                    previewSurf[0] = null;
                }
                return true;
            }

            @Override public void onSurfaceTextureUpdated(SurfaceTexture st) {
                if (waiting.getVisibility() != View.GONE) waiting.setVisibility(View.GONE);
            }
        });

        dlg.setOnDismissListener(d -> {
            h.removeCallbacks(poll);
            GlPacer pacer = AaReceiver.activePacer;
            if (pacer != null) pacer.setPreviewSurface(null, 0, 0);
            if (startedPreview[0]) {
                startedPreview[0] = false;
                AaReceiver.stopAndWait(800);
            }
            if (previewSurf[0] != null) {
                previewSurf[0].release();
                previewSurf[0] = null;
            }
            if (onSaved != null) onSaved.run();
        });

        dlg.setContentView(root, new ViewGroup.LayoutParams(-1, -1));
        Window w = dlg.getWindow();
        if (w != null) w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        dlg.show();
    }

    private static Button pillButton(Activity a, String text, int bgColor, float dp) {
        Button b = new Button(a);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(13);
        b.setTextColor(Color.WHITE);
        b.setPadding((int) (16 * dp), (int) (8 * dp), (int) (16 * dp), (int) (8 * dp));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(999 * dp);
        b.setBackground(bg);
        return b;
    }
}
