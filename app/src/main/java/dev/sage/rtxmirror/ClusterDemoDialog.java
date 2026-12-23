package dev.sage.rtxmirror;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Interactive full-screen mockup of the TVS Apache RTX 300 cluster matching the real
 * bike layout (Music left / AVG+Coolant right) and showing our vertical RPM edge strip,
 * big 1-decimal floating stat pill, INDICATOR ON banner, and full 6-row Recent Calls list.
 */
final class ClusterDemoDialog {
    private ClusterDemoDialog() {}

    private static final String[] DEMO_CONTACTS = {"Mom", "Dad", "Aarav", "Riya", "Service Center", "Garage"};

    static void show(Activity a) {
        Dialog dlg = new Dialog(a, android.R.style.Theme_DeviceDefault_NoActionBar);
        float dp = a.getResources().getDisplayMetrics().density;
        Handler h = new Handler(Looper.getMainLooper());

        ScrollView sv = new ScrollView(a);
        sv.setBackgroundColor(Color.rgb(8, 10, 14));
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(d(dp, 14), d(dp, 16), d(dp, 14), d(dp, 28));
        sv.addView(col);

        LinearLayout hdr = new LinearLayout(a);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout tcol = new LinearLayout(a);
        tcol.setOrientation(LinearLayout.VERTICAL);
        tcol.addView(label(a, "RTX 300 Cluster Demo", 22, true, Color.WHITE));
        tcol.addView(label(a, "Matches the real cluster layout · settings save live", 12, false, Color.rgb(150, 160, 176)));
        hdr.addView(tcol, new LinearLayout.LayoutParams(0, -2, 1f));
        hdr.addView(pill(a, dp, "Close", Color.rgb(42, 48, 60), v -> dlg.dismiss()));
        col.addView(hdr);

        final int[] rpmSide = {AaHud.rpmSide(a)};
        final int[] statType = {AaHud.statType(a)};
        final int[] pos = {AaHud.position(a)};
        final int[] introMode = {ClusterIntro.mode(a)};
        final long[] introStart = {0L}; // >0 while previewing intro
        final boolean[] st = {false, false, true, false}; // 0: ind, 1: callList, 2: music, 3: confirm
        final int[] callIdx = {0};
        final long startMs = SystemClock.elapsedRealtime();

        ClusterCanvas canvas = new ClusterCanvas(a, rpmSide, statType, pos, st, callIdx, introMode, introStart, startMs);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, -2);
        clp.topMargin = d(dp, 16);
        col.addView(canvas, clp);

        // Startup intro animation selector + Preview button
        col.addView(spacedLabel(a, dp, "Startup intro animation (By VeNn)"));
        LinearLayout rIntro = row(a, dp);
        final Button[] introBtn = new Button[1];
        introBtn[0] = togglePill(a, dp, "Intro: " + ClusterIntro.NAMES[introMode[0]], introMode[0] != ClusterIntro.MODE_OFF, v -> {
            new AlertDialog.Builder(a)
                    .setTitle("Startup intro animation")
                    .setSingleChoiceItems(ClusterIntro.NAMES, introMode[0], (dd, which) -> {
                        introMode[0] = which;
                        ClusterIntro.setMode(a, which);
                        introBtn[0].setText("Intro: " + ClusterIntro.NAMES[which]);
                        styleToggle(introBtn[0], dp, which != ClusterIntro.MODE_OFF);
                        if (which != ClusterIntro.MODE_OFF) introStart[0] = SystemClock.uptimeMillis();
                        canvas.invalidate();
                        dd.dismiss();
                    })
                    .setNegativeButton("Cancel", null)
                    .show();
        });
        rIntro.addView(introBtn[0], weight(dp, 0));
        rIntro.addView(pill(a, dp, "Preview intro", Color.rgb(185, 42, 46), v -> {
            if (introMode[0] == ClusterIntro.MODE_OFF) {
                introMode[0] = ClusterIntro.MODE_SWEEP;
                ClusterIntro.setMode(a, ClusterIntro.MODE_SWEEP);
                introBtn[0].setText("Intro: " + ClusterIntro.NAMES[ClusterIntro.MODE_SWEEP]);
                styleToggle(introBtn[0], dp, true);
            }
            introStart[0] = SystemClock.uptimeMillis();
            canvas.invalidate();
        }), weight(dp, 8));
        col.addView(rIntro);

        // Vertical RPM edge bar
        col.addView(spacedLabel(a, dp, "Vertical RPM edge bar"));
        LinearLayout rRpm = row(a, dp);
        Button[] rpmBtns = new Button[3];
        for (int i = 0; i < 3; i++) {
            final int s = i;
            rpmBtns[i] = togglePill(a, dp, AaHud.RPM_POS_NAMES[i], rpmSide[0] == s, v -> {
                rpmSide[0] = s;
                AaHud.setRpmSide(a, s);
                for (int j = 0; j < 3; j++) styleToggle(rpmBtns[j], dp, j == s);
                canvas.invalidate();
            });
            rRpm.addView(rpmBtns[i], weight(dp, i == 0 ? 0 : 6));
        }
        col.addView(rRpm);

        // Big floating stat picker
        col.addView(spacedLabel(a, dp, "Big floating stat widget"));
        LinearLayout rStat = row(a, dp);
        final Button[] statBtn = new Button[1];
        statBtn[0] = togglePill(a, dp, "Stat: " + AaHud.STAT_NAMES[statType[0]], statType[0] != AaHud.STAT_NONE, v -> {
            new AlertDialog.Builder(a)
                    .setTitle("Choose floating stat")
                    .setSingleChoiceItems(AaHud.STAT_NAMES, statType[0], (dd, which) -> {
                        statType[0] = which;
                        AaHud.setStatType(a, which);
                        statBtn[0].setText("Stat: " + AaHud.STAT_NAMES[which]);
                        styleToggle(statBtn[0], dp, which != AaHud.STAT_NONE);
                        canvas.invalidate();
                        dd.dismiss();
                    })
                    .setNegativeButton("Cancel", null)
                    .show();
        });
        rStat.addView(statBtn[0], weight(dp, 0));
        col.addView(rStat);

        LinearLayout rPos = row(a, dp);
        Button[] posBtns = new Button[3];
        for (int i = 0; i < 3; i++) {
            final int p = i;
            posBtns[i] = togglePill(a, dp, AaHud.POS_NAMES[i], pos[0] == p, v -> {
                pos[0] = p;
                AaHud.setPosition(a, p);
                for (int j = 0; j < 3; j++) styleToggle(posBtns[j], dp, j == p);
                canvas.invalidate();
            });
            rPos.addView(posBtns[i], weight(dp, i == 0 ? 0 : 6));
        }
        col.addView(rPos);

        // Alert & bar toggles
        col.addView(spacedLabel(a, dp, "Test cluster alerts & bars"));
        LinearLayout r2 = row(a, dp);
        final Button[] bInd = new Button[1], bMus = new Button[1], bCall = new Button[1];
        bInd[0] = togglePill(a, dp, "Indicator banner", st[0], v -> {
            st[0] = !st[0];
            styleToggle(bInd[0], dp, st[0]);
            canvas.invalidate();
        });
        bMus[0] = togglePill(a, dp, "Music bar", st[2], v -> {
            st[2] = !st[2];
            styleToggle(bMus[0], dp, st[2]);
            canvas.invalidate();
        });
        r2.addView(bInd[0], weight(dp, 0));
        r2.addView(bMus[0], weight(dp, 8));
        col.addView(r2);

        LinearLayout r3 = row(a, dp);
        final LinearLayout callKeyRow = row(a, dp);
        callKeyRow.setVisibility(View.GONE);
        bCall[0] = togglePill(a, dp, "Call list (6 names)", st[1], v -> {
            st[1] = !st[1];
            st[3] = false;
            callIdx[0] = 0;
            styleToggle(bCall[0], dp, st[1]);
            callKeyRow.setVisibility(st[1] ? View.VISIBLE : View.GONE);
            canvas.invalidate();
        });
        r3.addView(bCall[0], weight(dp, 0));
        col.addView(r3);

        callKeyRow.addView(pill(a, dp, "Green / Return (Call)", Color.rgb(24, 138, 72), v -> {
            if (st[3]) {
                st[3] = false; st[1] = false;
                styleToggle(bCall[0], dp, false);
                callKeyRow.setVisibility(View.GONE);
            } else st[3] = true;
            canvas.invalidate();
        }), weight(dp, 0));
        callKeyRow.addView(pill(a, dp, "Red / ENT (Next / Close)", Color.rgb(185, 42, 46), v -> {
            if (st[3] || callIdx[0] + 1 >= DEMO_CONTACTS.length) {
                st[3] = false; st[1] = false;
                styleToggle(bCall[0], dp, false);
                callKeyRow.setVisibility(View.GONE);
            } else callIdx[0]++;
            canvas.invalidate();
        }), weight(dp, 8));
        col.addView(callKeyRow);

        sv.setOnApplyWindowInsetsListener((v, ins) -> {
            android.graphics.Insets sb = ins.getInsets(WindowInsets.Type.systemBars());
            v.setPadding(0, sb.top, 0, sb.bottom);
            return WindowInsets.CONSUMED;
        });

        final boolean[] open = {true};
        Runnable tick = new Runnable() {
            @Override public void run() {
                if (!open[0]) return;
                canvas.invalidate();
                h.postDelayed(this, 120);
            }
        };
        dlg.setOnDismissListener(x -> { open[0] = false; h.removeCallbacks(tick); });
        dlg.setContentView(sv, new ViewGroup.LayoutParams(-1, -1));
        dlg.show();
        h.post(tick);
    }

    private static final class ClusterCanvas extends View {
        private final int[] rpmSide, statType, pos, callIdx, introMode;
        private final long[] introStart;
        private final boolean[] st;
        private final long startMs;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint t = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private final Typeface bold = Typeface.create(Typeface.DEFAULT, Typeface.BOLD);
        private final SimpleDateFormat clk = new SimpleDateFormat("HH mm", Locale.US);

        ClusterCanvas(Context c, int[] rpmSide, int[] statType, int[] pos, boolean[] st, int[] callIdx,
                      int[] introMode, long[] introStart, long startMs) {
            super(c);
            this.rpmSide = rpmSide; this.statType = statType; this.pos = pos;
            this.st = st; this.callIdx = callIdx; this.introMode = introMode; this.introStart = introStart; this.startMs = startMs;
        }

        @Override protected void onMeasure(int wSpec, int hSpec) {
            int w = MeasureSpec.getSize(wSpec);
            setMeasuredDimension(w, Math.round(w * 0.64f));
        }

        @Override protected void onDraw(Canvas cv) {
            int W = getWidth(), H = getHeight();
            float s = W / 420f;
            long now = SystemClock.elapsedRealtime();
            double sec = (now - startMs) / 1000.0;

            int speed = Math.max(0, (int) Math.round(36 + 24 * Math.sin(sec * 0.55)));
            int gear = speed < 10 ? 1 : speed < 22 ? 2 : speed < 34 ? 3 : speed < 48 ? 4 : 5;
            int rpm = (int) Math.round(2200 + 4600 * (0.5 + 0.5 * Math.sin(sec * 0.7)));
            int avg = 21 + (int) Math.round(4 * Math.sin(sec * 0.25));

            p.setStyle(Paint.Style.FILL);
            p.setColor(Color.rgb(16, 18, 22));
            cv.drawRoundRect(new RectF(0, 0, W, H), 16 * s, 16 * s, p);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1.5f * s); p.setColor(Color.rgb(55, 62, 74));
            cv.drawRoundRect(new RectF(1, 1, W - 1, H - 1), 16 * s, 16 * s, p);
            p.setStyle(Paint.Style.FILL);

            float pad = 10 * s;
            float sx0 = pad, sy0 = pad, sw = W - pad * 2, sh = H - pad * 2;
            float topH = 22 * s, botH = 54 * s;
            float bodyY = sy0 + topH, bodyH = sh - topH - botH;

            p.setColor(Color.rgb(11, 15, 22));
            cv.drawRoundRect(new RectF(sx0, sy0, sx0 + sw, sy0 + sh), 8 * s, 8 * s, p);

            // Top status bar
            t.setTypeface(bold); t.setTextSize(10.5f * s); t.setColor(Color.WHITE); t.setTextAlign(Paint.Align.LEFT);
            cv.drawText(clk.format(new Date()), sx0 + 8 * s, sy0 + 15 * s, t);
            t.setTextAlign(Paint.Align.RIGHT); t.setColor(Color.rgb(180, 195, 215));
            cv.drawText("BT   WiFi   88%", sx0 + sw - 8 * s, sy0 + 15 * s, t);

            // Left pane: AA map
            float leftW = sw * 0.56f;
            RectF aaRect = new RectF(sx0 + 2 * s, bodyY, sx0 + leftW - 2 * s, bodyY + bodyH);
            cv.save();
            Path clip = new Path();
            clip.addRoundRect(aaRect, 6 * s, 6 * s, Path.Direction.CW);
            cv.clipPath(clip);
            drawAaMap(cv, aaRect, s, speed, gear, rpm, avg, now);
            cv.restore();

            // Right pane: Native TVS dash
            RectF dashRect = new RectF(sx0 + leftW + 2 * s, bodyY, sx0 + sw - 2 * s, bodyY + bodyH);
            drawNativeDash(cv, dashRect, s, speed, gear);

            // Bottom strip (matches real bike: Music LEFT 50%, AVG + COOLANT RIGHT 50%)
            float by = bodyY + bodyH + 3 * s;
            p.setColor(Color.rgb(20, 24, 30));
            cv.drawRect(sx0 + 2 * s, by, sx0 + sw - 2 * s, sy0 + sh - 2 * s, p);
            float halfW = (sw - 4 * s) * 0.50f;
            float colW = halfW * 0.5f;
            float mx0 = sx0 + 4 * s, mw = halfW - 6 * s;
            r.set(mx0, by + 4 * s, mx0 + mw, sy0 + sh - 6 * s);
            p.setColor(Color.rgb(30, 37, 48));
            cv.drawRoundRect(r, 6 * s, 6 * s, p);
            p.setShader(new LinearGradient(mx0 + 5 * s, r.top + 5 * s, mx0 + 36 * s, r.bottom - 5 * s,
                    Color.rgb(59, 130, 246), Color.rgb(147, 51, 234), Shader.TileMode.CLAMP));
            cv.drawRoundRect(new RectF(mx0 + 6 * s, r.top + 6 * s, mx0 + 36 * s, r.bottom - 6 * s), 5 * s, 5 * s, p);
            p.setShader(null);
            t.setTextAlign(Paint.Align.LEFT);
            t.setTextSize(10.5f * s); t.setColor(Color.WHITE);
            cv.drawText(st[2] ? "Gazab" : "No music", mx0 + 44 * s, r.top + 18 * s, t);
            t.setTextSize(8.5f * s); t.setColor(Color.rgb(165, 178, 198));
            cv.drawText(st[2] ? "Playing · YT Music" : "Hold Ret x2: Calls", mx0 + 44 * s, r.top + 31 * s, t);
            float rx0 = sx0 + halfW + 4 * s;
            t.setTextAlign(Paint.Align.CENTER);
            t.setTextSize(7.5f * s); t.setColor(Color.rgb(155, 165, 180));
            cv.drawText("AVG FUEL ECO.", rx0 + colW * 0.5f, by + 16 * s, t);
            t.setTextSize(11.5f * s); t.setColor(Color.WHITE);
            cv.drawText(avg + ".4 km/l", rx0 + colW * 0.5f, by + 33 * s, t);
            t.setTextSize(7.5f * s); t.setColor(Color.rgb(155, 165, 180));
            cv.drawText("COOLANT TEMP.", rx0 + colW * 1.5f, by + 16 * s, t);
            t.setTextSize(12 * s); t.setColor(Color.WHITE);
            cv.drawText("86 °C", rx0 + colW * 1.5f, by + 33 * s, t);
        }

        private void drawAaMap(Canvas cv, RectF box, float s, int speed, int gear, int rpm, int avg, long now) {
            p.setColor(Color.rgb(20, 30, 44));
            cv.drawRect(box, p);
            p.setColor(Color.rgb(34, 48, 68));
            p.setStrokeWidth(1.5f * s);
            for (int i = 1; i < 6; i++) {
                float gx = box.left + box.width() * i / 6f;
                float gy = box.top + box.height() * i / 5f;
                cv.drawLine(gx, box.top, gx - 12 * s, box.bottom, p);
                cv.drawLine(box.left, gy, box.right, gy + 8 * s, p);
            }
            p.setStyle(Paint.Style.STROKE);
            p.setColor(Color.rgb(56, 189, 248));
            p.setStrokeWidth(5f * s); p.setStrokeCap(Paint.Cap.ROUND);
            Path rt = new Path();
            rt.moveTo(box.left + box.width() * 0.42f, box.bottom);
            rt.lineTo(box.left + box.width() * 0.48f, box.top + box.height() * 0.54f);
            rt.lineTo(box.left + box.width() * 0.62f, box.top + box.height() * 0.25f);
            cv.drawPath(rt, p);
            p.setStyle(Paint.Style.FILL);
            // Search / turn pill
            p.setColor(Color.rgb(16, 100, 88));
            cv.drawRoundRect(new RectF(box.left + 16 * s, box.top + 6 * s, box.right - 16 * s, box.top + 32 * s), 7 * s, 7 * s, p);
            t.setTextAlign(Paint.Align.LEFT); t.setTextSize(10f * s); t.setColor(Color.WHITE);
            cv.drawText("↑  40 m · DK Sandu Marg", box.left + 24 * s, box.top + 23 * s, t);
            // ETA strip
            p.setColor(0xDD11161E);
            cv.drawRoundRect(new RectF(box.left + 16 * s, box.bottom - 22 * s, box.right - 16 * s, box.bottom - 5 * s), 6 * s, 6 * s, p);
            t.setTextSize(8.5f * s); t.setColor(Color.rgb(74, 222, 128));
            cv.drawText("8 min  ·  2.5 km  ·  ETA 22:23", box.left + 22 * s, box.bottom - 10.5f * s, t);

            float sc = box.width() / 416f;
            // Vertical RPM edge bar
            if (rpmSide[0] != AaHud.RPM_OFF) {
                float rw = AaHud.RPM_W_PX * sc;
                float rh = box.height() - 10 * s;
                float rx = (rpmSide[0] == AaHud.RPM_LEFT) ? (box.left + 4 * s) : (box.right - rw - 4 * s);
                boolean bp = (now / 180) % 2 == 0;
                cv.save();
                cv.translate(rx, box.top + 5 * s);
                cv.scale(sc, rh / AaHud.RPM_H_PX);
                AaHud.drawRpmStrip(cv, 0, 0, AaHud.RPM_W_PX, AaHud.RPM_H_PX, getContext(), rpm, bp);
                cv.restore();
            }

            // Big 1-decimal floating stat pill
            if (statType[0] != AaHud.STAT_NONE) {
                String[] lv = AaHud.demoStatValue(statType[0], speed, gear, avg);
                float sw = AaHud.STAT_W_PX * sc;
                float sh = AaHud.STAT_H_PX * sc;
                float rightPad = (rpmSide[0] == AaHud.RPM_RIGHT) ? (AaHud.RPM_W_PX * sc + 10 * s) : 6 * s;
                float sx = box.right - sw - rightPad;
                float sy = (pos[0] == AaHud.POS_TOP_RIGHT) ? (box.top + 36 * s)
                        : (pos[0] == AaHud.POS_BOT_RIGHT) ? (box.bottom - sh - (st[0] ? 50 * s : 26 * s))
                        : (box.centerY() - sh / 2f);
                cv.save();
                cv.translate(sx, sy);
                cv.scale(sc, sc);
                AaHud.drawStatPill(cv, 0, 0, AaHud.STAT_W_PX, AaHud.STAT_H_PX, lv[0], lv[1]);
                cv.restore();
            }

            if (st[0]) {
                boolean lit = (now / 400) % 2 == 0;
                float bw = box.width() - 32 * s, bh = 22 * s;
                float bx = box.centerX() - bw / 2f, by = box.bottom - bh - 26 * s;
                p.setColor(lit ? Color.rgb(255, 170, 0) : 0xE6101318);
                cv.drawRoundRect(new RectF(bx, by, bx + bw, by + bh), 6 * s, 6 * s, p);
                t.setTextAlign(Paint.Align.CENTER); t.setTextSize(11 * s);
                t.setColor(lit ? Color.BLACK : Color.rgb(255, 170, 0));
                cv.drawText("INDICATOR ON", box.centerX(), by + 15 * s, t);
            }

            if (st[1]) {
                float lsc = Math.min(sc, (box.height() - 16 * s) / AaHud.listHeightFor(DEMO_CONTACTS.length));
                float lw = AaHud.LIST_W_PX * lsc;
                float lh = AaHud.listHeightFor(DEMO_CONTACTS.length) * lsc;
                String hint = st[3] ? ("Calling " + DEMO_CONTACTS[callIdx[0]] + "... any key cancels") : "\u21a9 = call   Red = next / close";
                cv.save();
                cv.translate(box.centerX() - lw / 2f, box.centerY() - lh / 2f);
                cv.scale(lsc, lsc);
                AaHud.drawCallList(cv, 0, 0, AaHud.LIST_W_PX, AaHud.listHeightFor(DEMO_CONTACTS.length),
                        "RECENT CALLS", DEMO_CONTACTS, callIdx[0], st[3], hint);
                cv.restore();
            }

            // Live startup intro animation preview over the AA pane
            if (introStart[0] > 0 && introMode[0] != ClusterIntro.MODE_OFF) {
                long el = SystemClock.uptimeMillis() - introStart[0];
                if (el < ClusterIntro.DURATION_MS) {
                    float tNorm = Math.max(0f, Math.min(1f, el / (float) ClusterIntro.DURATION_MS));
                    ClusterIntro.draw(cv, box.left, box.top, box.width(), box.height(),
                            introMode[0], tNorm, getContext(), true);
                    postInvalidateOnAnimation();
                } else {
                    introStart[0] = 0;
                }
            }
        }

        private void drawNativeDash(Canvas cv, RectF box, float s, int speed, int gear) {
            p.setShader(new LinearGradient(box.left, box.top, box.right, box.bottom,
                    Color.rgb(92, 118, 36), Color.rgb(36, 42, 48), Shader.TileMode.CLAMP));
            cv.drawRoundRect(box, 6 * s, 6 * s, p);
            p.setShader(null);
            t.setTextAlign(Paint.Align.LEFT); t.setTextSize(10 * s); t.setColor(Color.WHITE);
            cv.drawText("TOUR", box.left + 8 * s, box.top + 16 * s, t);
            t.setTextAlign(Paint.Align.CENTER); t.setTextSize(42 * s); t.setColor(Color.WHITE);
            cv.drawText(String.valueOf(speed), box.centerX(), box.centerY() + 6 * s, t);
            t.setTextSize(9 * s); t.setColor(Color.rgb(220, 230, 215));
            cv.drawText("km/h", box.centerX(), box.centerY() + 19 * s, t);
            t.setTextSize(20 * s); t.setColor(Color.rgb(74, 222, 128));
            cv.drawText(gear == 0 ? "N" : String.valueOf(gear), box.centerX(), box.bottom - 26 * s, t);
        }
    }

    private static TextView label(Context c, String txt, float sp, boolean bold, int col) {
        TextView tv = new TextView(c);
        tv.setText(txt); tv.setTextSize(sp); tv.setTextColor(col);
        if (bold) tv.setTypeface(Typeface.DEFAULT_BOLD);
        return tv;
    }

    private static TextView spacedLabel(Context c, float dp, String txt) {
        TextView tv = label(c, txt, 12, true, Color.rgb(180, 190, 206));
        tv.setPadding(d(dp, 2), d(dp, 12), 0, d(dp, 4));
        return tv;
    }

    private static LinearLayout row(Context c, float dp) {
        LinearLayout ll = new LinearLayout(c);
        ll.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = d(dp, 6);
        ll.setLayoutParams(lp);
        return ll;
    }

    private static LinearLayout.LayoutParams weight(float dp, int leftMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.leftMargin = d(dp, leftMarginDp);
        return lp;
    }

    private static Button pill(Context c, float dp, String txt, int bgCol, View.OnClickListener click) {
        Button b = new Button(c);
        b.setText(txt); b.setAllCaps(false); b.setTextSize(13f); b.setTextColor(Color.WHITE);
        b.setPadding(d(dp, 10), d(dp, 10), d(dp, 10), d(dp, 10));
        b.setMinHeight(0); b.setMinimumHeight(0);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgCol); bg.setCornerRadius(d(dp, 12));
        b.setBackground(bg);
        b.setOnClickListener(click);
        return b;
    }

    private static Button togglePill(Context c, float dp, String txt, boolean on, View.OnClickListener click) {
        Button b = pill(c, dp, txt, on ? Color.rgb(24, 92, 214) : Color.rgb(28, 32, 40), click);
        styleToggle(b, dp, on);
        return b;
    }

    private static void styleToggle(Button b, float dp, boolean on) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(on ? Color.rgb(24, 92, 214) : Color.rgb(28, 32, 40));
        bg.setCornerRadius(d(dp, 12));
        bg.setStroke(d(dp, 1), on ? Color.rgb(80, 145, 255) : Color.rgb(52, 58, 70));
        b.setBackground(bg);
    }

    private static int d(float dp, int v) { return Math.round(v * dp); }
}
