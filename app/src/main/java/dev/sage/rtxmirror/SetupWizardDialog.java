package dev.sage.rtxmirror;

import android.Manifest;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * First-run slide-through setup wizard: Welcome -> Permissions -> Android Auto -> Done.
 * Shows a live green tick per requirement and deep-links to Android settings.
 * Skipped automatically for existing riders who already have a paired bike_mac.
 */
final class SetupWizardDialog {
    private static final String PREF_DONE = "wizard_done";

    static boolean shouldShow(Context c) {
        SharedPreferences p = c.getSharedPreferences("p", Context.MODE_PRIVATE);
        if (p.getBoolean(PREF_DONE, false)) return false;
        String mac = p.getString("bike_mac", null);
        if (mac != null && !mac.isEmpty()) {
            p.edit().putBoolean(PREF_DONE, true).apply();
            return false;
        }
        return true;
    }

    static void show(Activity a, Runnable onFinished) {
        new SetupWizardDialog(a, onFinished).open();
    }

    private final Activity a;
    private final Runnable onFinished;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final float dp;
    private Dialog dlg;
    private LinearLayout body;
    private TextView stepLabel, titleTv, subTv;
    private Button backBtn, nextBtn;
    private int step = 0;
    private boolean aaServerUp = false;
    private boolean aaManualOk = false;
    private Runnable refreshTick;

    private SetupWizardDialog(Activity a, Runnable onFinished) {
        this.a = a;
        this.onFinished = onFinished;
        this.dp = a.getResources().getDisplayMetrics().density;
    }

    private void open() {
        dlg = new Dialog(a);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dlg.setCancelable(false);

        BikeColor.Opt opt = BikeColor.current(a);
        int accent = opt.accent;
        LinearLayout root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(18), dp(20), dp(18));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.rgb(18, 21, 27));
        bg.setCornerRadius(dp(22));
        bg.setStroke(dp(1), Color.rgb(44, 50, 62));
        root.setBackground(bg);

        stepLabel = txt("", 11, true, Color.rgb(140, 150, 168));
        root.addView(stepLabel);

        titleTv = txt("", 21, true, Color.WHITE);
        titleTv.setPadding(0, dp(4), 0, dp(4));
        root.addView(titleTv);

        subTv = txt("", 13, false, Color.rgb(180, 188, 202));
        subTv.setPadding(0, 0, 0, dp(12));
        root.addView(subTv);

        ScrollView sv = new ScrollView(a);
        body = new LinearLayout(a);
        body.setOrientation(LinearLayout.VERTICAL);
        sv.addView(body);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, 0, 1f);
        slp.bottomMargin = dp(12);
        root.addView(sv, slp);

        LinearLayout nav = new LinearLayout(a);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        backBtn = pill("Back", Color.rgb(40, 45, 55), v -> {
            if (step > 0) { step--; render(); }
        });
        nextBtn = pill("Next", accent, v -> onNext());
        nextBtn.setTextColor(opt.accentText);
        nav.addView(backBtn, wt(0, 0.8f));
        nav.addView(nextBtn, wt(8, 1.4f));
        root.addView(nav, new LinearLayout.LayoutParams(-1, -2));

        dlg.setContentView(root);
        Window w = dlg.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int width = Math.round(a.getResources().getDisplayMetrics().widthPixels * 0.92f);
            int maxH = Math.round(a.getResources().getDisplayMetrics().heightPixels * 0.80f);
            w.setLayout(width, maxH);
        }
        dlg.setOnDismissListener(d -> {
            if (refreshTick != null) h.removeCallbacks(refreshTick);
        });
        render();
        dlg.show();
        refreshTick = new Runnable() {
            @Override public void run() {
                if (dlg == null || !dlg.isShowing()) return;
                if (step == 1) renderPerms();
                else if (step == 2 && !aaServerUp) probeAa();
                h.postDelayed(this, step == 2 ? 3000 : 1200);
            }
        };
        h.postDelayed(refreshTick, 1200);
    }

    private void onNext() {
        if (step == 1 && !permsMet()) return;
        if (step == 2 && !aaStepMet()) return;
        if (step < 3) {
            step++;
            render();
        } else {
            a.getSharedPreferences("p", Context.MODE_PRIVATE).edit().putBoolean(PREF_DONE, true).apply();
            dlg.dismiss();
            if (onFinished != null) onFinished.run();
        }
    }

    private void render() {
        body.removeAllViews();
        backBtn.setVisibility(step == 0 ? View.INVISIBLE : View.VISIBLE);
        stepLabel.setText("SETUP  ·  STEP " + (step + 1) + " OF 4");

        if (step == 0) {
            titleTv.setText("Welcome to RTX BuckBeak");
            subTv.setText("Quick 1-minute setup so Android Auto, calls, and ride logs work reliably on your TVS Apache RTX 300.");
            infoCard("1. Grant permissions", "Location, Notification access, and Battery Unrestricted keep the cluster link alive with the screen locked.");
            infoCard("2. Start AA Head Unit Server", "A one-time toggle inside Android Auto developer settings lets BuckBeak mirror Google Maps onto your cluster.");
            infoCard("3. Two-wheeler mode tip", "In Google Maps on your phone, pick two-wheeler mode before riding so you get bike routes and accurate ETAs.");
            nextBtn.setText("Get started");
            nextBtn.setEnabled(true);
            nextBtn.setAlpha(1f);
        } else if (step == 1) {
            titleTv.setText("Required permissions");
            subTv.setText("Each row turns green automatically when enabled. Come right back here after tapping a button.");
            renderPerms();
        } else if (step == 2) {
            titleTv.setText("Android Auto setup");
            subTv.setText("Android doesn't allow apps to flip this switch automatically. Follow these 3 steps once:");
            renderAaStep();
            probeAa();
        } else {
            titleTv.setText("You're ready to ride!");
            subTv.setText("Turn on your bike ignition, make sure TVS Connect is force-stopped, and tap Connect on the Insights tab.");
            infoCard("Tip: Search in Google Maps", "Use Google Maps on your phone to type a destination (pick two-wheeler mode). You can still pan, zoom, and tap route options in the BuckBeak preview.");
            infoCard("Restarting Android Auto", "If the map ever hangs, tap Restart AA once and wait a few seconds. Avoid double-tapping it.");
            nextBtn.setText("Finish");
            nextBtn.setEnabled(true);
            nextBtn.setAlpha(1f);
        }
    }

    private boolean hasPerm(String p) {
        return a.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasLocation() {
        return hasPerm(Manifest.permission.ACCESS_FINE_LOCATION);
    }

    private boolean hasBgLocation() {
        return hasPerm(Manifest.permission.ACCESS_BACKGROUND_LOCATION);
    }

    private boolean hasNotif() {
        return MediaWatch.enabled(a) || MediaWatch.connected();
    }

    private boolean hasBatteryOk() {
        try {
            PowerManager pm = a.getSystemService(PowerManager.class);
            return pm != null && pm.isIgnoringBatteryOptimizations(a.getPackageName());
        } catch (Exception e) {
            return false;
        }
    }

    private boolean permsMet() {
        // Only Location is hard-required; Notification access is optional so Restricted Settings never locks anyone out.
        return hasLocation();
    }

    private boolean aaStepMet() {
        return aaServerUp || aaManualOk;
    }

    private void renderPerms() {
        body.removeAllViews();
        permRow("Location (Allow all the time)",
                hasBgLocation() ? "Allowed all the time" : (hasLocation() ? "Allowed while using — recommend 'All the time'" : "Needed for GPS ride logs & WiFi join"),
                hasLocation(),
                hasBgLocation() ? "Open" : "Allow",
                () -> {
                    if (!hasLocation()) {
                        a.requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, 21);
                    } else {
                        openAppInfo();
                    }
                });
        permRow("Notification access (optional)",
                hasNotif()
                        ? "Enabled — handlebar music controls & WhatsApp call alerts active"
                        : "For music & WhatsApp alerts. You can skip this for now. If Android greys out the toggle: tap App info → ⋮ → Allow restricted settings.",
                hasNotif(),
                "Open",
                () -> safeStart(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)));
        if (!hasNotif()) {
            Button appInfoBtn = pill("Open App info (for Restricted settings)", Color.rgb(34, 42, 54), v -> openAppInfo());
            appInfoBtn.setTextSize(12);
            LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(-1, -2);
            alp.bottomMargin = dp(8);
            body.addView(appInfoBtn, alp);
        }
        permRow("Battery: Unrestricted",
                "Optional but strongly recommended so Android doesn't kill the link mid-ride",
                hasBatteryOk(),
                "Open",
                this::openAppInfo);
        boolean ok = permsMet();
        nextBtn.setText(ok ? (hasNotif() ? "Continue" : "Continue (skip notif)") : "Allow Location first");
        nextBtn.setEnabled(ok);
        nextBtn.setAlpha(ok ? 1f : 0.45f);
    }

    private void renderAaStep() {
        body.removeAllViews();
        if (aaServerUp) {
            statusPillRow("Head unit server", "Android Auto video is already live!", true);
        } else {
            infoCard("Start head unit server once",
                    "Android doesn't let apps verify this switch directly. Follow the steps below, then tick \"I started it\" to continue.");
        }

        infoCard("Steps inside Android Auto",
                "1. Scroll to the bottom and tap Version ~10 times to unlock Developer settings.\n"
                        + "2. Open the 3-dot menu (⋮) → Developer settings.\n"
                        + "3. Tap \"Start head unit server\".\n"
                        + "4. Optional: turn OFF Taskbar widgets for a cleaner cluster view.\n"
                        + "5. Tip: In Google Maps, pick two-wheeler mode.\n"
                        + "\nIf AA ever hangs later, toggle Stop → Start head unit server.");

        Button openAa = pill("Open Android Auto", BikeColor.current(a).accent, v -> AaReceiver.openAndroidAutoApp(a));
        openAa.setTextColor(BikeColor.current(a).accentText);
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(-1, -2);
        olp.topMargin = dp(8);
        body.addView(openAa, olp);

        Button openMaps = pill("Open Google Maps (pick 2-wheeler mode)", Color.rgb(34, 42, 54), v -> AaReceiver.openGoogleMaps(a));
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(-1, -2);
        mlp.topMargin = dp(8);
        body.addView(openMaps, mlp);

        CheckBox manual = new CheckBox(a);
        manual.setText("I started it (or I'll finish this near the bike)");
        manual.setTextColor(Color.rgb(220, 226, 238));
        manual.setTextSize(13f);
        manual.setChecked(aaManualOk);
        manual.setOnCheckedChangeListener((x, checked) -> {
            aaManualOk = checked;
            updateAaNext();
        });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, -2);
        clp.topMargin = dp(10);
        body.addView(manual, clp);
        updateAaNext();
    }

    private void updateAaNext() {
        boolean ok = aaStepMet();
        nextBtn.setText(ok ? "Continue" : "Tick 'I started it' above");
        nextBtn.setEnabled(ok);
        nextBtn.setAlpha(ok ? 1f : 0.45f);
    }

    private void probeAa() {
        // Never open a raw TCP socket to 127.0.0.1:5277 — bare connect/close wedges AA's single-slot server.
        // Only mark green automatically if AaReceiver already has an active live session.
        boolean live = AaReceiver.videoLive() || AaReceiver.serverState == AaReceiver.SERVER_LIVE;
        if (live && !aaServerUp) {
            aaServerUp = true;
            if (step == 2) renderAaStep();
        }
    }

    private void permRow(String title, String desc, boolean ok, String btnLabel, Runnable action) {
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(12), dp(12), dp(12), dp(12));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(ok ? Color.rgb(20, 38, 28) : Color.rgb(26, 30, 38));
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), ok ? Color.rgb(52, 168, 102) : Color.rgb(48, 54, 66));
        card.setBackground(bg);

        TextView tick = txt(ok ? "✓" : "○", 18, true, ok ? Color.rgb(74, 222, 128) : Color.rgb(120, 128, 142));
        tick.setPadding(0, 0, dp(10), 0);
        card.addView(tick);

        LinearLayout mid = new LinearLayout(a);
        mid.setOrientation(LinearLayout.VERTICAL);
        mid.addView(txt(title, 13.5f, true, Color.WHITE));
        mid.addView(txt(desc, 11.5f, false, Color.rgb(168, 176, 190)));
        card.addView(mid, new LinearLayout.LayoutParams(0, -2, 1f));

        Button b = pill(btnLabel, ok ? Color.rgb(38, 58, 46) : BikeColor.current(a).accent, v -> action.run());
        if (!ok) b.setTextColor(BikeColor.current(a).accentText);
        b.setTextSize(12);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-2, -2);
        blp.leftMargin = dp(8);
        card.addView(b, blp);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(8);
        body.addView(card, lp);
    }

    private void statusPillRow(String title, String desc, boolean ok) {
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(12), dp(10), dp(12), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(ok ? Color.rgb(20, 38, 28) : Color.rgb(42, 24, 24));
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), ok ? Color.rgb(52, 168, 102) : Color.rgb(220, 88, 88));
        card.setBackground(bg);

        TextView tick = txt(ok ? "✓" : "●", 16, true, ok ? Color.rgb(74, 222, 128) : Color.rgb(248, 113, 113));
        tick.setPadding(0, 0, dp(10), 0);
        card.addView(tick);

        LinearLayout mid = new LinearLayout(a);
        mid.setOrientation(LinearLayout.VERTICAL);
        mid.addView(txt(title, 13, true, Color.WHITE));
        mid.addView(txt(desc, 11.5f, false, Color.rgb(190, 196, 208)));
        card.addView(mid, new LinearLayout.LayoutParams(0, -2, 1f));

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(10);
        body.addView(card, lp);
    }

    private void infoCard(String title, String desc) {
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(12), dp(10), dp(12), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.rgb(25, 29, 37));
        bg.setCornerRadius(dp(14));
        card.setBackground(bg);
        card.addView(txt(title, 13.5f, true, Color.WHITE));
        TextView d = txt(desc, 12, false, Color.rgb(176, 184, 198));
        d.setPadding(0, dp(3), 0, 0);
        card.addView(d);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(8);
        body.addView(card, lp);
    }

    private void openAppInfo() {
        safeStart(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + a.getPackageName())));
    }

    private void safeStart(Intent i) {
        try { a.startActivity(i); } catch (Exception e) { L.i("Wizard: could not open settings (" + e.getMessage() + ")"); }
    }

    private TextView txt(String s, float sp, boolean bold, int color) {
        TextView t = new TextView(a);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.getPaint().setFakeBoldText(true);
        return t;
    }

    private Button pill(String s, int color, View.OnClickListener click) {
        Button b = new Button(a);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(13.5f);
        b.setTextColor(Color.WHITE);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setPadding(dp(12), dp(10), dp(12), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(12));
        b.setBackground(bg);
        b.setOnClickListener(click);
        return b;
    }

    private LinearLayout.LayoutParams wt(int leftDp, float w) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, w);
        lp.leftMargin = dp(leftDp);
        return lp;
    }

    private int dp(int v) {
        return Math.round(v * dp);
    }
}
