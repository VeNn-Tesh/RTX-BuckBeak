package dev.sage.rtxmirror;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.transition.AutoTransition;
import android.transition.TransitionManager;
import android.transition.TransitionSet;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.animation.DecelerateInterpolator;
import android.widget.*;

/**
 * Four tabs at the bottom:
 * Dash (connect + essential vitals), Rides (summary, live data, trip list), Parked (your bike pin), Settings (set and forget).
 */
public final class MainActivity extends Activity {
    private static final int BG = Color.rgb(5, 6, 8), CARD = Color.rgb(13, 15, 18),
            RED = Color.rgb(228, 38, 43),
            TXT = Color.rgb(242, 244, 247), DIM = Color.rgb(140, 147, 157), GOOD = Color.rgb(54, 208, 122), CHIP = Color.rgb(28, 32, 39),
            CELL = Color.rgb(21, 24, 29);
    // Live bike-matched theme colors (updated smoothly via PaintSplashView when bike color changes)
    private int ACCENT = Color.rgb(24, 92, 214), ACCENT_HI = Color.rgb(64, 132, 245), ACCENT_TEXT = Color.WHITE;
    private FrameLayout rootShell;
    private final java.util.List<Runnable> themeUpdaters = new java.util.ArrayList<>();
    private final java.util.Set<Button> trackedChips = new java.util.LinkedHashSet<>();
    private final java.util.Set<Button> trackedBigButtons = new java.util.LinkedHashSet<>();

    private final Handler h = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;
    private Link link;
    private DataLog dl;
    private int ticks = 0, tab = 0;

    private final ScrollView[] pages = new ScrollView[3];
    private Fx.Pills tabBar;
    private Fx.ToastStack toasts;
    private String alertSig = "";

    // Insights (Pulse + vitals)
    private PulseView pulse;
    private Fx.Odo odoRoll;
    private TextView stateTitle, stateDetail, odoV, rangeV, fuelV, battV, sinceRefuelV, sinceRefuelNoteV, avgSinceRefuelV, tankV, lastRefuelDateV, lastRefuelInfoV, tempV, kmplV, asOfV;
    private String refuelStatsSig = "";
    private long refuelStatsAt = 0;
    private volatile boolean refuelBusy = false;
    private LinearLayout alertCard, alertList, placeRow;
    private String placeSig = "";
    private LinearLayout placesBox;
    private TextView fpsInfo, olaInfo, mirrorInfo, aaInfo, guideInfo;
    private final Button[] navSrcBtns = new Button[2];
    private TextView navSdkInfo;
    private Button fps9, fps15, mirrorBtn, pocketBtn, aaBtn, demoBtn;
    private final Button[] clusterModeBtns = new Button[3];
    private LinearLayout aaControlsBox, legacyMapsBox, mapNavCard;
    private final Button[] aaDpiBtns = new Button[4];
    private static final int[] AA_DPIS = {120, 160, 190, 220};
    private AaMapCard aaMapCard;
    private TextView serviceInfo, btnStatus, btnEvents, tempInfo, callsInfo, modeV, tyreV, tyreInfo;
    private Button connectBtn;
    // Rides
    private TextView totKm, totInfo, chipOdo, chipRange, chipKmpl, chipFuel;
    private final TextView[] vit = new TextView[14];
    private LinearLayout rideList;
    private RideCalendarView rideCal;
    private String lastCalSig = "";
    // Parked
    private TextView parkInfo;
    // Settings
    private TextView autoInfo, dataInfo, logView, bikeColorNameV;
    private View[] bikeColorDots;
    private Button autoBtn, bgGpsBtn;
    private TextView bgGpsInfo;
    private TextView navTitle, navDetail;
    private Button navSearchBtn, navMapsBtn;
    private Fx.HoldButton navStopBtn;
    private LinearLayout searchBox, searchResults;
    private EditText searchField;
    private final Button[] themeBtns = new Button[4];
    private final Button[] lookBtns = new Button[ClusterStyle.LOOK_IDS.length];
    private final String[] themes = {"bike", "auto", "day", "night"};
    private ScrollView logScroll;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        requestPermissions(new String[]{Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.NEARBY_WIFI_DEVICES, Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.ACCESS_FINE_LOCATION}, 1);
        prefs = getSharedPreferences("p", MODE_PRIVATE);
        link = Link.get(this);
        dl = DataLog.get(this);
        BikeColor.Opt initColor = BikeColor.current(this);
        ACCENT = initColor.accent;
        ACCENT_HI = initColor.accentHi;
        ACCENT_TEXT = initColor.accentText;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        FrameLayout content = new FrameLayout(this);
        root.addView(content, new LinearLayout.LayoutParams(-1, 0, 1f));

        pages[0] = page(content, this::buildInsights);
        pages[1] = page(content, this::buildMap);
        pages[2] = page(content, this::buildSettings);

        LinearLayout bar = new LinearLayout(this);
        bar.setBackgroundColor(Color.rgb(10, 12, 15));
        bar.setPadding(dp(8), dp(8), dp(8), dp(8));
        tabBar = new Fx.Pills(this, new String[]{"Insights", "Map", "Settings"}, ACCENT, ACCENT_TEXT, TXT, this::showTab);
        bar.addView(tabBar, new LinearLayout.LayoutParams(-1, -2));
        root.addView(bar, new LinearLayout.LayoutParams(-1, -2));
        FrameLayout shell = new FrameLayout(this);
        rootShell = shell;
        shell.addView(root, new FrameLayout.LayoutParams(-1, -1));
        toasts = new Fx.ToastStack(this, Color.rgb(34, 38, 48), TXT);
        shell.addView(toasts, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        // Android 15 draws apps edge to edge: pad by the status bar and gesture bar so nothing hides under them.
        root.setOnApplyWindowInsetsListener((v, ins) -> {
            android.graphics.Insets sb = ins.getInsets(WindowInsets.Type.systemBars());
            content.setPadding(0, sb.top, 0, 0);
            toasts.setTranslationY(sb.top);
            bar.setPadding(dp(8), dp(8), dp(8), dp(8) + sb.bottom);
            return WindowInsets.CONSUMED;
        });
        setContentView(shell);
        Fx.squashAll(content);
        link.setListener(this::refresh);
        Nav.setListener(() -> h.post(this::refresh));
        handleShare(getIntent());
        AutoConnect.observe(this);
        showTab(0);
        tick();
        if (SetupWizardDialog.shouldShow(this)) {
            h.postDelayed(() -> {
                if (!isFinishing() && !isDestroyed()) {
                    SetupWizardDialog.show(this, () -> {
                        if (!BikeColor.hasPicked(this) && !isFinishing() && !isDestroyed()) {
                            BikeColorDialog.show(this, true, this::selectBikeColorWithSplash);
                        }
                    });
                }
            }, 400);
        } else if (!BikeColor.hasPicked(this)) {
            h.postDelayed(() -> {
                if (!isFinishing() && !isDestroyed()) {
                    BikeColorDialog.show(this, true, this::selectBikeColorWithSplash);
                }
            }, 450);
        } else {
            h.postDelayed(() -> OtaUpdater.checkAsync(this, false), 2500);
        }
    }

    private interface Builder { void build(LinearLayout col); }

    private ScrollView page(FrameLayout parent, Builder b) {
        ScrollView sv = new ScrollView(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(16), dp(12), dp(16), dp(24));
        sv.addView(col);
        b.build(col);
        parent.addView(sv, new FrameLayout.LayoutParams(-1, -1));
        sv.setVisibility(View.GONE);
        return sv;
    }

    private void showTab(int k) {
        tab = k;
        for (int i = 0; i < 3; i++) pages[i].setVisibility(i == k ? View.VISIBLE : View.GONE);
        tabBar.select(k, true);
        if (Fx.on(this)) { pages[k].setAlpha(0f); pages[k].setTranslationY(dp(8)); pages[k].animate().alpha(1f).translationY(0).setDuration(200).start(); }
        if (k == 0) fillRides();
        if (aaMapCard != null) aaMapCard.sync(k == 1);
        refresh();
    }

    // ---------------- Dash ----------------
    private void buildInsights(LinearLayout col) {
        LinearLayout head = new LinearLayout(this);
        head.addView(text("RTX ", 30, true, RED));
        head.addView(text("BuckBeak", 30, true, TXT));
        col.addView(head);
        col.addView(text("v" + OtaUpdater.currentVersion(this) + "  ·  TVS Apache RTX 300 companion", 12, false, DIM));

        // Warnings: only shown when something needs attention
        alertCard = card(col);
        GradientDrawable ab = new GradientDrawable(); ab.setColor(Color.rgb(44, 16, 19)); ab.setCornerRadius(dp(20)); ab.setStroke(dp(1), RED);
        alertCard.setBackground(ab);
        alertList = new LinearLayout(this); alertList.setOrientation(LinearLayout.VERTICAL);
        alertCard.addView(alertList);
        alertCard.setVisibility(View.GONE);

        // Connect / state
        LinearLayout c1 = card(col);
        stateTitle = text("", 22, true, TXT); c1.addView(stateTitle);
        stateDetail = text("", 14, false, DIM); c1.addView(stateDetail);
        connectBtn = bigButton("Connect", v -> {
            if (link.active) link.stop("you tapped Stop"); else link.start("you tapped Connect");
            refresh();
        });
        c1.addView(connectBtn);

        // PULSE: the bike as the dashboard (color-matched gradient + subtle depth shadow so the bike pops)
        LinearLayout pc = card(col);
        final Runnable paintPulseCard = () -> {
            BikeColor.Opt co = BikeColor.current(this);
            GradientDrawable pulseBg = new GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{co.pulseTop, co.pulseBot});
            pulseBg.setCornerRadius(dp(22));
            pulseBg.setStroke(dp(1), co.pulseStroke);
            pc.setBackground(pulseBg);
        };
        paintPulseCard.run();
        themeUpdaters.add(paintPulseCard);
        pc.setElevation(dp(10));
        pc.addView(text("Pulse", 20, true, TXT));
        pc.addView(text("Everything the bike is telling us · hold bike to change color", 12, false, Color.rgb(168, 177, 192)));
        pulse = new PulseView(this);
        pulse.setOnColorHoldListener(() -> BikeColorDialog.show(this, false, this::selectBikeColorWithSplash));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(-1, -2); plp.topMargin = dp(6);
        pc.addView(pulse, plp);
        LinearLayout orow = new LinearLayout(this); orow.setGravity(Gravity.CENTER); orow.setPadding(0, dp(4), 0, 0);
        orow.addView(text("ODO  ", 12, false, DIM));
        odoRoll = new Fx.Odo(this); odoRoll.setTextSize(24); odoRoll.setTextColor(TXT); odoRoll.setTypeface(Typeface.create("monospace", Typeface.BOLD));
        odoRoll.setText("-- km"); orow.addView(odoRoll);
        pc.addView(orow);
        LinearLayout nums = expandable(pc, "All numbers", null, false);
        asOfV = text("", 12, false, DIM); nums.addView(asOfV);
        GridLayout g = grid(nums);
        odoV = cell(g, 0, "ODO");
        rangeV = cell(g, 1, "Range");
        fuelV = cell(g, 2, "Fuel");
        battV = cell(g, 3, "Battery");
        tempV = cell(g, 4, "Engine temp (beta)");
        kmplV = cell(g, 5, "Avg mileage");
        modeV = cell(g, 6, "Riding mode");
        tyreV = cell(g, 7, "Tyres F / R");
        modeV.setOnClickListener(v -> {
            if (Bike.modeRaw < 9) { toast("Turn the bike on first"); return; }
            Bike.modeShift = (Bike.modeShift + 1) % 4;
            prefs.edit().putInt("mode_shift", Bike.modeShift).apply();
            toast("Now showing " + Bike.modeName() + ". Tap again until it matches your dash.");
            refresh();
        });

        // RIDES: month summary + list (gradient adapts to bike color!)
        LinearLayout rc = card(col);
        LinearLayout sum = new LinearLayout(this);
        sum.setOrientation(LinearLayout.VERTICAL);
        sum.setPadding(dp(18), dp(16), dp(18), dp(16));
        final TextView ridesHdr = text("Rides", 22, true, ACCENT_TEXT);
        sum.addView(ridesHdr);
        totKm = new Fx.Odo(this); totKm.setTextSize(40); totKm.setTextColor(ACCENT_TEXT); totKm.setTypeface(Typeface.DEFAULT_BOLD);
        totKm.setText("0 km"); sum.addView(totKm);
        totInfo = text("", 14, true, ACCENT_TEXT); sum.addView(totInfo);
        final Runnable paintRidesCard = () -> {
            int darkBottom = Color.rgb(
                    Math.round(Color.red(ACCENT) * 0.56f),
                    Math.round(Color.green(ACCENT) * 0.56f),
                    Math.round(Color.blue(ACCENT) * 0.56f));
            GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{ACCENT_HI, ACCENT, darkBottom});
            bg.setCornerRadius(dp(18));
            sum.setBackground(bg);
            int txtOn = ACCENT_TEXT;
            int subOn = Color.argb(215, Color.red(txtOn), Color.green(txtOn), Color.blue(txtOn));
            ridesHdr.setTextColor(txtOn);
            totKm.setTextColor(txtOn);
            totInfo.setTextColor(subOn);
        };
        paintRidesCard.run();
        themeUpdaters.add(paintRidesCard);
        rc.addView(sum);
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout chips = new LinearLayout(this);
        chips.setPadding(0, dp(8), 0, 0);
        hs.addView(chips);
        chipOdo = pill(chips); chipRange = pill(chips); chipKmpl = pill(chips); chipFuel = pill(chips);
        sum.addView(hs);
        LinearLayout live = expandable(rc, "Live bike data", null, false);
        String[] names = {"Speed", "RPM", "Throttle", "Fuel", "Battery", "Range", "Trip", "Trip time", "Avg speed", "Top speed", "Avg mileage", "This ride", "Gear", "Tyres F / R"};
        GridLayout g2 = grid(live);
        for (int i = 0; i < names.length; i++) vit[i] = cell(g2, i, names[i]);
        rc.addView(section("RECENT RIDES"));
        rideList = new LinearLayout(this);
        rideList.setOrientation(LinearLayout.VERTICAL);
        rc.addView(rideList);

        // PARKED pin
        LinearLayout pk = card(col);
        pk.addView(text("Parked pin", 18, true, TXT));
        parkInfo = text("", 15, false, TXT); pk.addView(parkInfo);
        pk.addView(bigButton("Walk to my bike", v -> {
            String la = prefs.getString("park_lat", null), lo = prefs.getString("park_lon", null);
            if (la == null) { toast("No parked spot saved yet"); return; }
            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=" + la + "," + lo + "&mode=w"))); }
            catch (Exception e) { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("geo:" + la + "," + lo + "?q=" + la + "," + lo + "(My bike)"))); }
        }));
        LinearLayout rpk = row(pk);
        rpk.addView(chip("Save my spot now", v -> saveSpotNow()), weight());
        rpk.addView(chip("Save as a place", v -> {
            String la = prefs.getString("park_lat", null), lo = prefs.getString("park_lon", null);
            if (la == null) { toast("No parked spot saved yet"); return; }
            try { askSaveSlot(Double.parseDouble(la), Double.parseDouble(lo), null); }
            catch (Exception e) { toast("Saved spot looks corrupted"); }
        }), weight());
        pk.addView(text("The spot saves itself when the bike link ends (ignition off).", 12, false, DIM));

        // REFUELLING
        LinearLayout rf = card(col);
        rf.addView(text("Refuelling", 18, true, TXT));
        LinearLayout rfg = row(rf);
        LinearLayout sr = new LinearLayout(this); sr.setOrientation(LinearLayout.VERTICAL);
        sr.addView(text("Since refuel", 11, false, DIM)); sinceRefuelV = text("--", 17, true, TXT); sr.addView(sinceRefuelV);
        sinceRefuelNoteV = text("", 10, false, DIM); sinceRefuelNoteV.setVisibility(View.GONE); sr.addView(sinceRefuelNoteV);
        rfg.addView(sr, weight());
        LinearLayout asr = new LinearLayout(this); asr.setOrientation(LinearLayout.VERTICAL);
        asr.addView(text("Avg since refuel", 11, false, DIM)); avgSinceRefuelV = text("--", 17, true, GOOD); asr.addView(avgSinceRefuelV);
        rfg.addView(asr, weight());
        LinearLayout ltk = new LinearLayout(this); ltk.setOrientation(LinearLayout.VERTICAL);
        ltk.addView(text("Last tank", 11, false, DIM)); tankV = text("--", 17, true, TXT); ltk.addView(tankV);
        rfg.addView(ltk, weight());

        LinearLayout lrb = new LinearLayout(this);
        lrb.setOrientation(LinearLayout.VERTICAL);
        lrb.setPadding(dp(12), dp(10), dp(12), dp(10));
        GradientDrawable lrBg = new GradientDrawable();
        lrBg.setColor(CELL);
        lrBg.setCornerRadius(dp(14));
        lrBg.setStroke(dp(1), Color.rgb(34, 40, 50));
        lrb.setBackground(lrBg);
        LinearLayout.LayoutParams lrlp = new LinearLayout.LayoutParams(-1, -2);
        lrlp.topMargin = dp(10);
        LinearLayout lrTop = new LinearLayout(this);
        lrTop.setGravity(Gravity.CENTER_VERTICAL);
        lrTop.addView(text("Last refuel", 11, true, Color.rgb(250, 204, 21)), new LinearLayout.LayoutParams(0, -2, 1f));
        lastRefuelDateV = text("None yet", 11, false, DIM);
        lrTop.addView(lastRefuelDateV);
        lrb.addView(lrTop);
        lastRefuelInfoV = text("No refuel logged yet.", 13, false, TXT);
        lastRefuelInfoV.setPadding(0, dp(3), 0, 0);
        lrb.addView(lastRefuelInfoV);
        rf.addView(lrb, lrlp);

        LinearLayout rr = row(rf);
        rr.addView(chip("Log refuel", v -> askNumber("Log refuel", "Litres from the receipt (optional, used for km/L per tank)", n -> {
                Fx.busy((Button) v, "Saving...");
                dl.logRefuel(n, m -> h.post(() -> { refuelStatsSig = ""; Fx.done((Button) v, true, "Logged"); toast(m); refresh(); }));
            }, true)), weight());
        rf.addView(text("Refuels are also detected on their own when the fuel level jumps.", 12, false, DIM));
    }

    // ---------------- Map ----------------
    private void buildMap(LinearLayout col) {
        col.addView(text("Map", 26, true, TXT));

        LinearLayout cs = card(col);
        cs.addView(text("Cluster", 18, true, TXT));
        LinearLayout rcs = row(cs);
        rcs.addView(chip("Refresh cluster", v -> {
            if (link.active) { link.refreshCluster("user tapped Refresh cluster"); toast("Refreshing cluster link (keeping ride open)..."); }
            else toast("Not connected right now.");
            refresh();
        }), weight());
        rcs.addView(chip("Release cluster", v -> {
            if (link.active) { link.stop("you tapped Release cluster"); toast("Cluster released. BuckBeak grabs it again on the next ignition."); }
            else toast("Not connected right now.");
            refresh();
        }), weight());
        cs.addView(text("Refresh cluster resets a stuck/blank TFT without splitting your ride. Release cluster hands the bike back until next ignition.", 12, false, DIM));

        aaMapCard = new AaMapCard(this, this::openAaCrop);
        LinearLayout.LayoutParams aaLp = new LinearLayout.LayoutParams(-1, -2);
        aaLp.topMargin = dp(14);
        col.addView(aaMapCard.view(), aaLp);

        mapNavCard = card(col);
        LinearLayout cn = mapNavCard;
        navTitle = text("Where to?", 18, true, TXT); cn.addView(navTitle);
        cn.setClickable(true);
        cn.setOnClickListener(v -> openMap(null, -1));
        navDetail = text("", 14, false, DIM); cn.addView(navDetail);
        HorizontalScrollView phs = new HorizontalScrollView(this);
        phs.setHorizontalScrollBarEnabled(false);
        placeRow = new LinearLayout(this);
        placeRow.setPadding(0, dp(8), 0, 0);
        phs.addView(placeRow);
        cn.addView(phs);
        buildSearchBox(cn);
        LinearLayout rn = row(cn);
        navSearchBtn = chip("Search", v -> openSearch());
        rn.addView(navSearchBtn, weight());
        navMapsBtn = chip("Open Google Maps", v -> {
            Intent i = getPackageManager().getLaunchIntentForPackage("com.google.android.apps.maps");
            if (i != null) startActivity(i); else toast("Google Maps is not installed");
        });
        rn.addView(navMapsBtn, weight());
        navStopBtn = holdChip("Hold to end route", () -> { Nav.stop("you held End route"); toast("Route ended"); refresh(); });
        rn.addView(navStopBtn, weight());
    }

    /** Modern accordion section: bike-themed reveal pill, divider, smooth slide/fade animation. */
    private LinearLayout expandable(LinearLayout parent, String title, String sub, boolean open) {
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(8), dp(8), dp(4), dp(8));
        GradientDrawable hbg = new GradientDrawable();
        hbg.setCornerRadius(dp(14));
        header.setBackground(hbg);

        LinearLayout tcol = new LinearLayout(this);
        tcol.setOrientation(LinearLayout.VERTICAL);
        tcol.setPadding(dp(2), 0, dp(10), 0);
        tcol.addView(text(title, 16, true, TXT));
        if (sub != null) tcol.addView(text(sub, 12, false, DIM));
        header.addView(tcol, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView chev = text("\u25be", 20, true, Color.WHITE);
        chev.setGravity(Gravity.CENTER);
        chev.setIncludeFontPadding(false);
        GradientDrawable cbg = new GradientDrawable();
        cbg.setShape(GradientDrawable.OVAL);
        chev.setBackground(cbg);
        chev.setRotation(open ? 180 : 0);
        header.addView(chev, new LinearLayout.LayoutParams(dp(38), dp(38)));
        parent.addView(header);

        View divider = new View(this);
        divider.setBackgroundColor(Color.rgb(34, 44, 56));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, dp(1));
        dlp.topMargin = dp(8);
        dlp.bottomMargin = dp(8);
        divider.setVisibility(open ? View.VISIBLE : View.GONE);
        parent.addView(divider, dlp);

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setVisibility(open ? View.VISIBLE : View.GONE);
        parent.addView(body);

        final Runnable paintHeader = () -> {
            boolean show = body.getVisibility() == View.VISIBLE;
            int ar = Color.red(ACCENT_HI), ag = Color.green(ACCENT_HI), ab = Color.blue(ACCENT_HI);
            int openBg = ACCENT;
            int closedBg = Color.argb(46, ar, ag, ab);
            int closedStroke = Color.argb(135, ar, ag, ab);
            int headerOpenBg = Color.argb(26, ar, ag, ab);
            int headerOpenStroke = Color.argb(62, ar, ag, ab);
            hbg.setColor(show ? headerOpenBg : Color.TRANSPARENT);
            hbg.setStroke(dp(1), show ? headerOpenStroke : Color.TRANSPARENT);
            cbg.setColor(show ? openBg : closedBg);
            cbg.setStroke(dp(2), show ? ACCENT_HI : closedStroke);
            chev.setTextColor(show ? ACCENT_TEXT : ACCENT_HI);
        };
        paintHeader.run();
        themeUpdaters.add(paintHeader);

        header.setClickable(true);
        header.setOnClickListener(v -> {
            boolean show = body.getVisibility() != View.VISIBLE;
            if (Fx.on(this)) {
                ViewGroup sceneRoot = parent.getParent() instanceof ViewGroup ? (ViewGroup) parent.getParent() : parent;
                AutoTransition tr = new AutoTransition();
                tr.setOrdering(TransitionSet.ORDERING_TOGETHER);
                tr.setDuration(240);
                tr.setInterpolator(new DecelerateInterpolator(1.6f));
                TransitionManager.beginDelayedTransition(sceneRoot, tr);
            }
            body.setVisibility(show ? View.VISIBLE : View.GONE);
            divider.setVisibility(show ? View.VISIBLE : View.GONE);
            paintHeader.run();
            if (Fx.on(this)) {
                chev.animate().rotation(show ? 180 : 0).setDuration(220).setInterpolator(new DecelerateInterpolator()).start();
                Fx.buzz(v);
            } else {
                chev.setRotation(show ? 180 : 0);
            }
        });
        final Runnable[] setter = new Runnable[2];
        setter[0] = () -> { body.setVisibility(View.VISIBLE); divider.setVisibility(View.VISIBLE); chev.setRotation(180); paintHeader.run(); };
        setter[1] = () -> { body.setVisibility(View.GONE); divider.setVisibility(View.GONE); chev.setRotation(0); paintHeader.run(); };
        lastExpandSetter = setter;
        return body;
    }

    private Runnable[] lastExpandSetter;
    private static final class SettingCard {
        final View card;
        final String keywords;
        final Runnable open, close;
        SettingCard(View card, String keywords, Runnable open, Runnable close) {
            this.card = card; this.keywords = keywords.toLowerCase(java.util.Locale.ROOT);
            this.open = open; this.close = close;
        }
    }
    private final java.util.List<SettingCard> settingCards = new java.util.ArrayList<>();
    private final java.util.List<TextView> settingSections = new java.util.ArrayList<>();

    private LinearLayout registerSettingCard(LinearLayout col, String title, String sub, String keywords) {
        LinearLayout c = card(col);
        LinearLayout body = expandable(c, title, sub, false);
        Runnable[] s = lastExpandSetter;
        settingCards.add(new SettingCard(c, title + " " + (sub == null ? "" : sub) + " " + keywords,
                s != null ? s[0] : () -> {}, s != null ? s[1] : () -> {}));
        return body;
    }

    private void buildBikeThresholdsCard(LinearLayout parent) {
        final TextView[] summary = new TextView[6];
        for (int i = 0; i < 6; i++) summary[i] = text("", 13, true, ACCENT_HI);
        final Runnable refreshThresholds = () -> {
            float tLow = prefs.getFloat("tyre_low_psi", Alerts.TYRE_LOW_PSI);
            int fLow = prefs.getInt("fuel_low_km", Alerts.FUEL_LOW_KM);
            int tempLim = prefs.getInt("temp_limit", 110);
            float cLow = prefs.getFloat("charge_low_v", (float) Alerts.CHARGE_LOW);
            float bLow = prefs.getFloat("batt_low_v", (float) Alerts.BATT_LOW);
            float sAt = prefs.getFloat("service_at", 0);
            summary[0].setText(String.format(java.util.Locale.US, "%.0f psi", tLow));
            summary[1].setText(fLow + " km");
            summary[2].setText(tempLim + " °C");
            summary[3].setText(String.format(java.util.Locale.US, "%.1f V", cLow));
            summary[4].setText(String.format(java.util.Locale.US, "%.1f V", bLow));
            summary[5].setText(sAt > 0 ? String.format(java.util.Locale.US, "%.0f km", sAt) : "Not set");
        };
        parent.addView(text("Tap any row to change when BuckBeak warns you on the Dash.", 12, false, DIM));
        parent.addView(thresholdRow("Low tyre pressure", "Warn below (front or rear)", summary[0], () ->
                askNumber("Low tyre pressure", "Warn when a tyre drops below this PSI (10 to 45)", n -> {
                    if (n < 10 || n > 45) { toast("Use a number between 10 and 45"); return; }
                    prefs.edit().putFloat("tyre_low_psi", (float) n).apply(); refreshThresholds.run(); refresh();
                })));
        parent.addView(thresholdRow("Low fuel range", "Warn when range falls below", summary[1], () ->
                askNumber("Low fuel range", "Warn below this many km remaining (10 to 150)", n -> {
                    if (n < 10 || n > 150) { toast("Use a number between 10 and 150"); return; }
                    prefs.edit().putInt("fuel_low_km", (int) Math.round(n)).apply(); refreshThresholds.run(); refresh();
                })));
        parent.addView(thresholdRow("Engine heat alert", "Warn when coolant reaches", summary[2], () ->
                askNumber("Engine heat alert", "Warn at or above this °C (85 to 130)", n -> {
                    if (n < 85 || n > 130) { toast("Use a number between 85 and 130"); return; }
                    prefs.edit().putInt("temp_limit", (int) Math.round(n)).apply(); refreshThresholds.run(); refresh();
                })));
        parent.addView(thresholdRow("Weak charging voltage", "While riding above 2500 rpm", summary[3], () ->
                askNumber("Weak charging voltage", "Warn if average riding voltage is below this V (11.5 to 14.0). Dash can read ~0.4 V lower than battery terminals.", n -> {
                    if (n < 11.5 || n > 14.0) { toast("Use a number between 11.5 and 14.0"); return; }
                    prefs.edit().putFloat("charge_low_v", (float) n).apply(); refreshThresholds.run(); refresh();
                }, true)));
        parent.addView(thresholdRow("Low resting battery", "Before engine start", summary[4], () ->
                askNumber("Low resting battery", "Warn if resting voltage before start is below this V (10.5 to 13.0)", n -> {
                    if (n < 10.5 || n > 13.0) { toast("Use a number between 10.5 and 13.0"); return; }
                    prefs.edit().putFloat("batt_low_v", (float) n).apply(); refreshThresholds.run(); refresh();
                }, true)));
        parent.addView(thresholdRow("Next service ODO", "Warns 300 km before due", summary[5], () ->
                askNumber("Next service", "ODO reading (km) when the next service is due. Enter 0 to turn off.", n -> {
                    if (n > 0) { prefs.edit().putFloat("service_at", (float) n).apply(); toast("Saved. Dash warns you 300 km before."); }
                    else { prefs.edit().remove("service_at").apply(); toast("Service reminder off"); }
                    refreshThresholds.run(); refresh();
                }, true)));
        LinearLayout rReset = row(parent);
        rReset.addView(chip("Reset thresholds to defaults", v -> {
            prefs.edit().remove("tyre_low_psi").remove("fuel_low_km").remove("temp_limit")
                    .remove("charge_low_v").remove("batt_low_v").apply();
            refreshThresholds.run();
            refresh();
            toast("Alert thresholds reset to defaults");
        }), weight());
        refreshThresholds.run();
    }

    private LinearLayout thresholdRow(String title, String sub, TextView valView, Runnable onTap) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(10), dp(10), dp(10), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.rgb(24, 29, 37));
        bg.setCornerRadius(dp(12));
        r.setBackground(bg);
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.addView(text(title, 13, true, TXT));
        left.addView(text(sub, 11, false, DIM));
        r.addView(left, new LinearLayout.LayoutParams(0, -2, 1f));
        r.addView(valView);
        r.setClickable(true);
        r.setOnClickListener(v -> onTap.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(6);
        r.setLayoutParams(lp);
        return r;
    }

    /** Refreshes last refuel details and avg km/L since last refuel asynchronously (cached by count/15 s). */
    private void refreshRefuelDetails() {
        if (avgSinceRefuelV == null || lastRefuelDateV == null || lastRefuelInfoV == null || refuelBusy) return;
        final double gpsKmNow = dl.kmSinceRefuel();
        final double odoNow = dl.odoEstimate();
        String sig = dl.count("rides") + "|" + dl.count("refuels") + "|" + Math.round(gpsKmNow * 2) + "|" + Math.round(odoNow);
        long now = System.currentTimeMillis();
        if (sig.equals(refuelStatsSig) && now - refuelStatsAt < 15_000) return;
        refuelStatsSig = sig;
        refuelStatsAt = now;
        refuelBusy = true;
        new Thread(() -> {
            try {
                java.util.List<DataLog.Refuel> rfs = dl.refuels(1);
                DataLog.Refuel last = rfs.isEmpty() ? null : rfs.get(0);
                double k = prefs.getFloat("fuel_k", -1);
                if (k <= 0) {
                    Analysis.Cal cal = Analysis.calibrate(dl);
                    Analysis.saveCal(prefs, cal);
                    k = cal.k;
                }
                long fromT = last != null ? last.t : 0L;
                Analysis.Stats s = Analysis.scan(dl.getReadableDatabase(), fromT, Long.MAX_VALUE, false);
                double eco = Analysis.kmpl(s.km, s.load, k);
                if (eco <= 0 && s.avgKmpl > 0) eco = s.avgKmpl;
                if (eco <= 0 && Bike.avgKmpl > 0 && last == null) eco = Bike.avgKmpl;
                final double fEco = eco;
                final double odoAt = last != null ? (last.odoKm > 0 ? last.odoKm : dl.odoNear(last.t)) : -1;
                final boolean useOdo = last != null && odoNow > 0 && odoAt > 0 && odoNow >= odoAt
                        && (odoNow - odoAt) > gpsKmNow + 1.0 && (odoNow - odoAt) < 2000;
                final double shownSince = useOdo ? (odoNow - odoAt) : gpsKmNow;
                final String noteSince = useOdo ? String.format(java.util.Locale.US, "%.1f km logged", gpsKmNow) : "";
                final String dateTxt;
                final String infoTxt;
                if (last == null) {
                    dateTxt = "None yet";
                    infoTxt = "No refuel logged yet. Tap Log refuel or wait for auto-detection.";
                } else {
                    String dt = new java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.ENGLISH).format(new java.util.Date(last.t));
                    dateTxt = last.auto ? dt + " · Auto" : dt;
                    StringBuilder sb = new StringBuilder();
                    if (last.litres > 0) {
                        double price = last.pricePerL > 0 ? last.pricePerL : dl.defaultFuelPrice();
                        double total = last.litres * price;
                        sb.append(String.format(java.util.Locale.US, "%.2f L · ₹%.0f", last.litres, total));
                        if (last.pricePerL <= 0) sb.append(" (est.)");
                    } else if (last.fuelBefore >= 0 && last.fuelAfter >= 0) {
                        sb.append("Fuel ").append(last.fuelBefore).append("% → ").append(last.fuelAfter).append("%");
                    } else {
                        sb.append("Refuel recorded");
                    }
                    if (odoAt > 0) {
                        sb.append(String.format(java.util.Locale.US, " · at %.1f km", odoAt));
                    }
                    if (last.station != null && !last.station.isEmpty()) {
                        sb.append("\n").append(last.station);
                    } else if (last.litres <= 0) {
                        sb.append(" · Add litres in Rides → day page");
                    }
                    infoTxt = sb.toString();
                }
                h.post(() -> {
                    sinceRefuelV.setText(String.format(java.util.Locale.US, "%.1f km", shownSince));
                    if (sinceRefuelNoteV != null) {
                        sinceRefuelNoteV.setText(noteSince);
                        sinceRefuelNoteV.setVisibility(noteSince.isEmpty() ? View.GONE : View.VISIBLE);
                    }
                    avgSinceRefuelV.setText(fEco > 0 ? String.format(java.util.Locale.US, "%.1f km/L", fEco) : "--");
                    lastRefuelDateV.setText(dateTxt);
                    lastRefuelInfoV.setText(infoTxt);
                });
            } catch (Throwable ignored) {
            } finally {
                refuelBusy = false;
            }
        }).start();
    }

    private TextView settingsSection(LinearLayout col, String label) {
        TextView tv = text(label.toUpperCase(java.util.Locale.US), 11, true, Color.rgb(122, 132, 148));
        tv.setLetterSpacing(0.12f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(18);
        lp.leftMargin = dp(4);
        col.addView(tv, lp);
        return tv;
    }

    private void fillRides() {
        if (rideList == null) return;
        String sig = dl.count("rides") + "|" + dl.count("refuels");
        if (rideCal == null) {
            rideList.removeAllViews();
            rideCal = new RideCalendarView(this, dl, this::showReport);
            rideList.addView(rideCal.view(), new LinearLayout.LayoutParams(-1, -2));
            lastCalSig = sig;
            rideCal.reload();
        } else if (!sig.equals(lastCalSig)) {
            lastCalSig = sig;
            rideCal.reload();
        }
    }

    @SuppressWarnings("unused")
    private void fillRidesLegacy() {
        if (rideList == null) return;
        rideList.removeAllViews();
        java.util.List<DataLog.Ride> rides = dl.rides(30);
        if (rides.isEmpty()) {
            LinearLayout c = card(rideList);
            c.addView(text("No rides yet. Each time the bike link runs and you move more than 200 m, a ride is saved here.", 14, false, DIM));
            return;
        }
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("dd MMM · hh:mm a", java.util.Locale.ENGLISH);
        for (DataLog.Ride r : rides) {
            FrameLayout wrap = new FrameLayout(this);
            LinearLayout.LayoutParams wl = new LinearLayout.LayoutParams(-1, -2); wl.topMargin = dp(14);
            rideList.addView(wrap, wl);
            Fx.SwipeUnder under = new Fx.SwipeUnder(this, "Delete", "Rename");
            wrap.addView(under, new FrameLayout.LayoutParams(-1, -1));
            LinearLayout holder = new LinearLayout(this); holder.setOrientation(LinearLayout.VERTICAL);
            wrap.addView(holder, new FrameLayout.LayoutParams(-1, -2));
            LinearLayout c = card(holder);
            ((LinearLayout.LayoutParams) c.getLayoutParams()).topMargin = 0;
            LinearLayout top = new LinearLayout(this);
            LinearLayout left = new LinearLayout(this); left.setOrientation(LinearLayout.VERTICAL);
            left.addView(text(r.title == null ? "Ride" : r.title, 20, true, TXT));
            left.addView(text(f.format(new java.util.Date(r.t)), 14, false, DIM));
            top.addView(left, new LinearLayout.LayoutParams(0, -2, 1f));
            TextView km = text(String.format(java.util.Locale.US, "%.1f km", r.km), 15, true, TXT);
            km.setPadding(dp(12), dp(6), dp(12), dp(6));
            GradientDrawable kb = new GradientDrawable(); kb.setColor(ACCENT); kb.setCornerRadius(dp(16));
            km.setBackground(kb);
            top.addView(km, new LinearLayout.LayoutParams(-2, -2));
            c.addView(top);
            long mins = Math.max(1, (r.endT - r.t) / 60000);
            double avg = r.movingS > 0 ? r.km / (r.movingS / 3600.0) : 0;
            c.addView(text(mins + " min    Top " + r.top + " km/h    Avg " + Math.round(avg) + " km/h", 14, false, TXT));
            String extra = "Max RPM " + r.maxRpm + (r.fuelL > 0 ? String.format(java.util.Locale.US, "    %.2f L used    %.1f km/L", r.fuelL, r.km / r.fuelL) : "");
            c.addView(text(extra, 14, false, RED));
            TextView more = text("Tap for the ride report", 12, false, DIM);
            c.setClickable(true);
            c.addView(more);
            Fx.swipe(c, under, () -> showReport(r), toLeft -> {
                if (toLeft) {
                    Fx.collapse(wrap, true, () -> {
                        dl.hideRide(r.t, true);
                        rideList.removeView(wrap);
                        toast("Ride removed from the list", "Undo", () -> { dl.hideRide(r.t, false); fillRides(); });
                    });
                } else {
                    c.animate().translationX(0).setDuration(220).start();
                    under.setAlpha(0);
                    EditText e = new EditText(this); e.setSingleLine(true); e.setText(r.title == null ? "" : r.title);
                    LinearLayout box = new LinearLayout(this); box.setPadding(dp(20), dp(8), dp(20), 0);
                    box.addView(e, new LinearLayout.LayoutParams(-1, -2));
                    new AlertDialog.Builder(this).setTitle("Rename ride").setView(box)
                            .setPositiveButton("Save", (d, w) -> { dl.renameRide(r.t, e.getText().toString().trim()); fillRides(); })
                            .setNegativeButton("Cancel", null).show();
                }
            });
        }
        if (rides.size() > 0) rideList.addView(text("Swipe a ride left, then tap the red Delete button to remove it. Swipe right to rename.", 12, false, DIM));
    }

    private static final String[] GEAR_NAMES = {"Neutral / clutch", "1st", "2nd", "3rd", "4th", "5th", "6th"};

    private RideMapView reportRideMap;
    private static final int CHIP_BAR = Color.rgb(110, 120, 140);

    private String hm(double sec) {
        long m = Math.round(sec / 60);
        return m >= 60 ? (m / 60) + " h " + (m % 60) + " min" : m + " min";
    }

    /** One labelled horizontal bar. frac 0..1 */
    private void bar(LinearLayout parent, String label, double frac, String val, int color) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, dp(5), 0, dp(5));
        TextView l = text(label, 13, false, DIM);
        r.addView(l, new LinearLayout.LayoutParams(dp(110), -2));
        LinearLayout track = new LinearLayout(this);
        GradientDrawable tb = new GradientDrawable(); tb.setColor(CELL); tb.setCornerRadius(dp(6));
        track.setBackground(tb);
        View fill = new View(this);
        GradientDrawable fb = new GradientDrawable(); fb.setColor(color); fb.setCornerRadius(dp(6));
        fill.setBackground(fb);
        float fr = (float) Math.max(0.02, Math.min(1, frac));
        track.addView(fill, new LinearLayout.LayoutParams(0, dp(14), fr));
        track.addView(new View(this), new LinearLayout.LayoutParams(0, dp(14), 1 - fr));
        r.addView(track, new LinearLayout.LayoutParams(0, dp(14), 1f));
        TextView v = text(val, 13, true, TXT);
        v.setGravity(Gravity.END);
        r.addView(v, new LinearLayout.LayoutParams(dp(70), -2));
        parent.addView(r);
    }

    /** Full screen report for one ride. */
    private void showReport(DataLog.Ride r) {
        android.app.Dialog d = new android.app.Dialog(this, android.R.style.Theme_DeviceDefault_NoActionBar);
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(BG);
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        sv.addView(outer);
        FrameLayout mapSlot = new FrameLayout(this);
        mapSlot.setVisibility(View.GONE);
        outer.addView(mapSlot, new LinearLayout.LayoutParams(-1, dp(300)));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(16), dp(12), dp(16), dp(32));
        outer.addView(col);
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(text(r.title == null ? "Ride" : r.title, 24, true, TXT), new LinearLayout.LayoutParams(0, -2, 1f));
        Button closeBtn = chip("Close", v -> d.dismiss());
        top.addView(closeBtn);
        col.addView(top);
        col.addView(text(new java.text.SimpleDateFormat("EEE d MMM, h:mm a", java.util.Locale.ENGLISH).format(new java.util.Date(r.t)), 14, false, DIM));
        LinearLayout wait = card(col);
        wait.addView(text("Reading the ride...", 15, false, DIM));
        d.setContentView(sv);
        d.setOnDismissListener(x -> {
            RideMapView m = reportRideMap;
            reportRideMap = null;
            if (m != null) m.destroy();
        });
        sv.setOnApplyWindowInsetsListener((v, ins) -> {
            android.graphics.Insets sb = ins.getInsets(WindowInsets.Type.systemBars());
            v.setPadding(0, sb.top, 0, sb.bottom);
            return WindowInsets.CONSUMED;
        });
        d.show();
        new Thread(() -> {
            Analysis.Stats s = Analysis.scan(dl.getReadableDatabase(), r.t, r.endT, true);
            int[] ecoBand = Analysis.ecoSpeedBand(dl);
            double k = prefs.getFloat("fuel_k", -1);
            String src = prefs.getString("fuel_k_src", "");
            if (k <= 0) { Analysis.Cal c = Analysis.calibrate(dl); Analysis.saveCal(prefs, c); k = c.k; src = c.source; }
            final double fk = k; final String fsrc = src;
            h.post(() -> {
                col.removeView(wait);
                if (s.route.size() >= 2 && d.isShowing()) {
                    RideMapView rmv = new RideMapView(this, s.route, ecoBand, false, true, d::dismiss, () -> RideMapView.openFullscreen(this, s.route, ecoBand));
                    reportRideMap = rmv;
                    mapSlot.removeAllViews();
                    mapSlot.addView(rmv.view(), new FrameLayout.LayoutParams(-1, -1));
                    mapSlot.setVisibility(View.VISIBLE);
                    closeBtn.setVisibility(View.GONE);
                }
                drawReport(col, r, s, fk, fsrc);
            });
        }).start();
    }

    private void drawReport(LinearLayout col, DataLog.Ride r, Analysis.Stats s, double k, String src) {
        java.util.Locale us = java.util.Locale.US;
        LinearLayout c1 = card(col);
        c1.addView(text("Summary", 18, true, TXT));
        GridLayout g = grid(c1);
        cell(g, 0, "Distance").setText(String.format(us, "%.1f km", r.km));
        cell(g, 1, "Time").setText(hm((r.endT - r.t) / 1000.0));
        cell(g, 2, "Moving").setText(hm(r.movingS));
        cell(g, 3, "Waiting").setText(s.n > 0 ? hm(s.idleS) : "--");
        cell(g, 4, "Avg speed").setText(r.movingS > 0 ? Math.round(r.km / (r.movingS / 3600.0)) + " km/h" : "--");
        cell(g, 5, "Top speed").setText(r.top + " km/h");
        if (s.n < 20) { c1.addView(text("No detailed samples for this ride.", 13, false, DIM)); return; }

        addCharts(col, r);

        LinearLayout f = card(col);
        f.addView(text("Fuel (estimated)", 18, true, TXT));
        double litres = k > 0 ? s.load * k : -1;
        if (litres > 0) {
            f.addView(text(String.format(us, "About %.2f L used, %.0f km/L", litres, r.km / litres), 16, true, GOOD));
            double[] kg = new double[7]; double bg = 0;
            for (int i = 1; i <= 6; i++) { kg[i] = s.gearKm[i] >= 0.5 ? Analysis.kmpl(s.gearKm[i], s.gearLoad[i], k) : -1; bg = Math.max(bg, kg[i]); }
            for (int i = 1; i <= 6; i++) if (kg[i] > 0) bar(f, GEAR_NAMES[i], kg[i] / Math.max(1, bg), String.format(us, "%.0f km/L", kg[i]), ACCENT_HI);
            f.addView(text(src, 12, false, DIM));
        } else f.addView(text("Not enough data to estimate yet.", 13, false, DIM));

        LinearLayout gc = card(col);
        gc.addView(text("Gears", 18, true, TXT));
        double gt = 0; for (double x : s.gearS) gt += x;
        for (int i = 1; i <= 6; i++) if (s.gearS[i] > 0) bar(gc, GEAR_NAMES[i], s.gearS[i] / gt, Math.round(100 * s.gearS[i] / gt) + "%", CHIP_BAR);

        LinearLayout ec = card(col);
        ec.addView(text("Engine", 18, true, TXT));
        double bt = 0; for (double x : s.rpmBandS) bt += x;
        for (int i = 0; i < s.rpmBandS.length; i++) if (s.rpmBandS[i] > 0)
            bar(ec, Analysis.RPM_BANDS[i], s.rpmBandS[i] / bt, Math.round(100 * s.rpmBandS[i] / bt) + "%", i >= 3 ? RED : CHIP_BAR);
        ec.addView(text("Highest RPM " + s.maxRpm, 14, false, TXT));
        if (s.tempMax > 0) ec.addView(text("Engine temp (beta): " + s.tempStart + " °C at the start, highest " + s.tempMax + " °C", 14, false, TXT));
        double rv = s.runVolts();
        if (rv > 0) ec.addView(text(String.format(us, "Charging: %.1f V while riding (%s)", rv, rv < Alerts.CHARGE_LOW ? "weak" : rv > Alerts.CHARGE_HIGH ? "too high" : "healthy"), 14, false, TXT));
    }

    // Colour-coded time-series charts for a ride report (speed, rpm, gear, fuel, tyre).
    private void addCharts(LinearLayout col, DataLog.Ride r) {
        java.util.ArrayList<Float> sp = new java.util.ArrayList<>(), rp = new java.util.ArrayList<>(),
                fu = new java.util.ArrayList<>(), ge = new java.util.ArrayList<>(), ty = new java.util.ArrayList<>();
        try (android.database.Cursor c = dl.getReadableDatabase().rawQuery(
                "SELECT speed,rpm,fuel_pct,gear,tyre_r FROM samples WHERE t>=? AND t<=? ORDER BY t",
                new String[]{String.valueOf(r.t), String.valueOf(r.endT)})) {
            int n = c.getCount(), step = Math.max(1, n / 160), i = 0;
            while (c.moveToNext()) {
                if (i++ % step != 0) continue;
                sp.add((float) c.getInt(0));
                rp.add((float) c.getInt(1));
                fu.add((float) c.getInt(2));
                ge.add((float) c.getInt(3));
                ty.add((float) c.getDouble(4));
            }
        } catch (Exception e) { return; }
        if (sp.size() < 4) return;

        LinearLayout cc = card(col);
        cc.addView(text("Charts", 18, true, TXT));
        addChart(cc, "Speed", "km/h", arr(sp), "speed");
        addChart(cc, "RPM", "rpm", arr(rp), "rpm");
        if (max(ge) > 0) addChart(cc, "Gear", "N - 6", arr(ge), "gear");
        addChart(cc, "Fuel", "%", arr(fu), "fuel");
        if (max(ty) > 0) addChart(cc, "Rear tyre", "psi", arr(ty), "tyre");
    }

    private void addChart(LinearLayout parent, String title, String unit, float[] data, String type) {
        if (data == null || data.length < 2) return;
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setPadding(0, dp(12), 0, dp(2));
        head.addView(text(title, 14, true, TXT), new LinearLayout.LayoutParams(0, -2, 1f));
        head.addView(text(unit, 11, false, DIM));
        parent.addView(head);
        ChartView cv = new ChartView(this);
        cv.set(data, type);
        parent.addView(cv, new LinearLayout.LayoutParams(-1, dp(84)));
    }

    private static float[] arr(java.util.ArrayList<Float> l) {
        float[] a = new float[l.size()];
        for (int i = 0; i < a.length; i++) a[i] = l.get(i);
        return a;
    }

    private static float max(java.util.ArrayList<Float> l) {
        float m = 0; for (float v : l) if (v > m) m = v; return m;
    }

    @SuppressWarnings("MissingPermission")
    private void saveSpotNow() {
        android.location.LocationManager lm = getSystemService(android.location.LocationManager.class);
        if (lm == null) { toast("GPS unavailable on this device"); return; }
        try {
            toast("Getting your location...");
            lm.getCurrentLocation(android.location.LocationManager.GPS_PROVIDER, null, getMainExecutor(), loc -> {
                if (loc == null) { toast("No GPS fix. Try again outdoors."); return; }
                prefs.edit().putString("park_lat", String.valueOf(loc.getLatitude())).putString("park_lon", String.valueOf(loc.getLongitude()))
                        .putLong("park_t", System.currentTimeMillis()).apply();
                toast("Spot saved (" + Math.round(loc.getAccuracy()) + " m accuracy)");
                refresh();
            });
        } catch (SecurityException e) { toast("Allow Location for this app first"); }
        catch (IllegalArgumentException e) { toast("GPS provider not available"); }
    }

    private void buildBikeColorRow(LinearLayout parent) {
        bikeColorNameV = text("", 14, true, TXT);
        parent.addView(bikeColorNameV);
        LinearLayout sw = new LinearLayout(this);
        sw.setGravity(Gravity.CENTER_VERTICAL);
        sw.setPadding(0, dp(10), 0, dp(6));
        bikeColorDots = new View[BikeColor.ALL.length];
        for (int i = 0; i < BikeColor.ALL.length; i++) {
            final int fi = i;
            View dot = new View(this);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(34), dp(34));
            dlp.rightMargin = dp(12);
            dot.setOnClickListener(v -> {
                BikeColor.save(this, fi);
                if (Fx.on(this)) Fx.buzz(v);
                selectBikeColorWithSplash(BikeColor.ALL[fi]);
                toast("Bike color: " + BikeColor.ALL[fi].name);
            });
            bikeColorDots[i] = dot;
            sw.addView(dot, dlp);
        }
        parent.addView(sw);
        LinearLayout rb = row(parent);
        rb.addView(chip("Open color carousel", v -> BikeColorDialog.show(this, false, this::selectBikeColorWithSplash)), weight());
        updateBikeColorUi();
    }

    private void selectBikeColorWithSplash(BikeColor.Opt opt) {
        if (opt == null) return;
        if (rootShell != null && Fx.on(this)) {
            final PaintSplashView splash = new PaintSplashView(this, opt.splashMain, opt.splashHi,
                    () -> applyThemeNow(opt),
                    () -> {});
            rootShell.addView(splash, new FrameLayout.LayoutParams(-1, -1));
            // Remove view cleanly right after animation ends
            h.postDelayed(() -> {
                if (rootShell != null) rootShell.removeView(splash);
            }, 2280);
            splash.play();
        } else {
            applyThemeNow(opt);
        }
    }

    private void applyThemeNow(BikeColor.Opt opt) {
        ACCENT = opt.accent;
        ACCENT_HI = opt.accentHi;
        ACCENT_TEXT = opt.accentText;
        if (tabBar != null) tabBar.setColors(ACCENT, ACCENT_TEXT);
        if (pulse != null) pulse.setBikeColor(opt, false);
        for (Runnable r : themeUpdaters) r.run();
        for (Button b : trackedBigButtons) {
            if (b != connectBtn) {
                b.setTextColor(ACCENT_TEXT);
                if (b.getBackground() instanceof GradientDrawable) ((GradientDrawable) b.getBackground()).setColor(ACCENT);
            }
        }
        for (Button b : trackedChips) {
            Object tag = b.getTag();
            if (tag instanceof Boolean) styleChip(b, (Boolean) tag);
        }
        if (callsInfo != null) callsInfo.setTextColor(ACCENT_HI);
        if (btnStatus != null) btnStatus.setTextColor(ACCENT_HI);
        updateBikeColorUi();
        refresh();
    }

    private void updateBikeColorUi() {
        if (bikeColorNameV == null || bikeColorDots == null) return;
        int cur = BikeColor.index(this);
        bikeColorNameV.setText(BikeColor.ALL[cur].name);
        for (int i = 0; i < bikeColorDots.length; i++) {
            boolean active = (i == cur);
            GradientDrawable db = new GradientDrawable();
            db.setShape(GradientDrawable.OVAL);
            db.setColor(BikeColor.ALL[i].swatch);
            db.setStroke(dp(active ? 3 : 1), active ? Color.WHITE : Color.argb(90, 255, 255, 255));
            bikeColorDots[i].setBackground(db);
        }
    }

    // ---------------- Settings ----------------
    private void buildSettings(LinearLayout col) {
        col.addView(text("Settings", 26, true, TXT));

        // Search box: calm 6-card view when empty; hides non-matching cards & auto-expands matches when typing.
        android.widget.EditText searchBox = new android.widget.EditText(this);
        searchBox.setHint("Search settings (e.g. dpi, tyre, battery, birthday, log)");
        searchBox.setHintTextColor(DIM);
        searchBox.setTextColor(TXT);
        searchBox.setTextSize(14);
        searchBox.setSingleLine(true);
        searchBox.setPadding(dp(14), dp(10), dp(14), dp(10));
        GradientDrawable sbg = new GradientDrawable();
        sbg.setColor(Color.rgb(22, 26, 34));
        sbg.setCornerRadius(dp(14));
        sbg.setStroke(dp(1), Color.rgb(44, 52, 64));
        searchBox.setBackground(sbg);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
        slp.topMargin = dp(8);
        slp.bottomMargin = dp(6);
        col.addView(searchBox, slp);
        settingCards.clear();
        settingSections.clear();

        // 1. My Bike
        settingSections.add(settingsSection(col, "My Bike"));
        LinearLayout cProfile = registerSettingCard(col, "Appearance & Profile", "Bike color, birthday, auto connect",
                "color paint theme carousel blue green white black bronze birthday dash greeting auto connect pair bike gps location background wake ignition");
        buildBikeColorRow(cProfile);
        View pDiv1 = new View(this); pDiv1.setBackgroundColor(Color.rgb(34, 44, 56));
        LinearLayout.LayoutParams pd1 = new LinearLayout.LayoutParams(-1, dp(1)); pd1.topMargin = dp(10); pd1.bottomMargin = dp(10);
        cProfile.addView(pDiv1, pd1);
        LinearLayout rbday = row(cProfile);
        final Button[] bdayBtn = new Button[1];
        bdayBtn[0] = chip(birthdayLabel(), v -> pickBirthday(() -> bdayBtn[0].setText(birthdayLabel())));
        rbday.addView(bdayBtn[0], weight());
        cProfile.addView(text("Required because your cluster reads this date to wish you Happy Birthday on the dash. If left blank it will wish you on my birthday.", 12, false, DIM));
        View pDiv2 = new View(this); pDiv2.setBackgroundColor(Color.rgb(34, 44, 56));
        LinearLayout.LayoutParams pd2 = new LinearLayout.LayoutParams(-1, dp(1)); pd2.topMargin = dp(10); pd2.bottomMargin = dp(8);
        cProfile.addView(pDiv2, pd2);
        autoInfo = text("", 13, false, DIM); cProfile.addView(autoInfo);
        LinearLayout r2 = row(cProfile);
        r2.addView(chip("Pair bike", v -> AutoConnect.associate(this)), weight());
        autoBtn = chip("", v -> { AutoConnect.setEnabled(this, !prefs.getBoolean("auto", true)); refresh(); });
        r2.addView(autoBtn, weight());
        bgGpsInfo = text("", 13, false, DIM); cProfile.addView(bgGpsInfo);
        LinearLayout r2b = row(cProfile);
        bgGpsBtn = chip("Allow GPS for auto start", v -> {
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, 2); return;
            }
            toast("On the next screen choose: Allow all the time");
            requestPermissions(new String[]{Manifest.permission.ACCESS_BACKGROUND_LOCATION}, 3);
        });
        r2b.addView(bgGpsBtn, weight());

        LinearLayout cAlerts = registerSettingCard(col, "Bike Alerts & Thresholds", "Tyre PSI, fuel, heat, battery, service",
                "tyre pressure psi fuel range km engine heat coolant temp temperature battery charging voltage odo service reminder alerts thresholds");
        buildBikeThresholdsCard(cAlerts);

        // 2. Cluster & Riding
        settingSections.add(settingsSection(col, "Cluster & Riding"));
        LinearLayout cmode = registerSettingCard(col, "Cluster Display", "AA, intro, RPM bar, DPI, FPS",
                "android auto aa buckbeak map intro pre-flight rpm bar strip stat pill widget odo range temp dpi 120 160 190 220 keyboard fps 9 15 eta bar cluster screen mode");
        LinearLayout rmode = row(cmode);
        clusterModeBtns[0] = chip("Android Auto", v -> {
            if (Mirror.active()) Mirror.stop(this);
            AaReceiver.setEnabled(this, true);
            prefs.edit().putBoolean("data_only", false).apply();
            toast("Android Auto mode ON");
            if (link.state == Link.State.MIRRORING) link.restartVideo("mode: Android Auto");
            refresh();
        });
        clusterModeBtns[1] = chip("BuckBeak map", v -> {
            AaReceiver.setEnabled(this, false);
            prefs.edit().putBoolean("data_only", false).putBoolean("guide_mode", false).apply();
            toast("BuckBeak map mode ON");
            if (link.state == Link.State.MIRRORING) link.restartVideo("mode: BuckBeak map");
            refresh();
        });
        clusterModeBtns[2] = chip("Data only", v -> {
            AaReceiver.setEnabled(this, false);
            prefs.edit().putBoolean("data_only", true).apply();
            toast("Data only. Restart bike link to apply.");
            refresh();
        });
        rmode.addView(clusterModeBtns[0], weight());
        rmode.addView(clusterModeBtns[1], weight());
        rmode.addView(clusterModeBtns[2], weight());

        aaControlsBox = new LinearLayout(this);
        aaControlsBox.setOrientation(LinearLayout.VERTICAL);
        aaControlsBox.setPadding(0, dp(8), 0, 0);
        cmode.addView(aaControlsBox);
        aaInfo = text(AaReceiver.summary(), 13, true, TXT);
        aaControlsBox.addView(aaInfo);
        LinearLayout raa = row(aaControlsBox);
        raa.addView(chip("Edit crop (live AA)", v -> openAaCrop()), weight());
        aaBtn = chip("Start AA test", v -> {
            if (AaReceiver.activePacer != null) {
                link.restartVideo("user tapped restart AA");
                toast("Restarting Android Auto...");
                return;
            }
            if (AaReceiver.running) AaReceiver.stop();
            else AaReceiver.start(this, () -> h.post(this::refresh));
            refresh();
        });
        raa.addView(aaBtn, weight());
        LinearLayout raa2 = row(aaControlsBox);
        raa2.addView(chip("AA settings", v -> {
            try {
                Intent i = new Intent("com.google.android.projection.gearhead.SETTINGS");
                i.setPackage("com.google.android.projection.gearhead");
                startActivity(i);
            } catch (Exception e) {
                Intent i = getPackageManager().getLaunchIntentForPackage("com.google.android.projection.gearhead");
                if (i != null) startActivity(i); else toast("Android Auto not found");
            }
        }), weight());
        raa2.addView(chip("Cluster Demo", v -> ClusterDemoDialog.show(this)), weight());

        aaControlsBox.addView(text("Startup intro animation (By VeNn):", 12, false, DIM));
        LinearLayout rwIntro = row(aaControlsBox);
        final Button[] introPickBtn = new Button[1];
        introPickBtn[0] = chip("Intro: " + ClusterIntro.NAMES[ClusterIntro.mode(this)], v -> {
            new AlertDialog.Builder(this)
                    .setTitle("Startup intro (By VeNn)")
                    .setSingleChoiceItems(ClusterIntro.NAMES, ClusterIntro.mode(this), (dd, which) -> {
                        ClusterIntro.setMode(this, which);
                        introPickBtn[0].setText("Intro: " + ClusterIntro.NAMES[which]);
                        styleChip(introPickBtn[0], which != ClusterIntro.MODE_OFF);
                        dd.dismiss();
                    })
                    .setNegativeButton("Cancel", null)
                    .show();
        });
        styleChip(introPickBtn[0], ClusterIntro.mode(this) != ClusterIntro.MODE_OFF);
        rwIntro.addView(introPickBtn[0], weight());
        rwIntro.addView(chip("Preview intro", v -> ClusterDemoDialog.show(this)), weight());

        aaControlsBox.addView(text("Vertical RPM edge bar:", 12, false, DIM));
        LinearLayout rwRpm = row(aaControlsBox);
        Button[] rpmSideBtns = new Button[3];
        for (int i = 0; i < 3; i++) {
            final int s = i;
            rpmSideBtns[i] = chip(AaHud.RPM_POS_NAMES[i], v -> {
                AaHud.setRpmSide(this, s);
                for (int j = 0; j < 3; j++) styleChip(rpmSideBtns[j], j == s);
            });
            styleChip(rpmSideBtns[i], AaHud.rpmSide(this) == s);
            rwRpm.addView(rpmSideBtns[i], weight());
        }

        aaControlsBox.addView(text("Big floating stat widget (1 decimal):", 12, false, DIM));
        LinearLayout rwStat = row(aaControlsBox);
        final Button[] statPickBtn = new Button[1];
        statPickBtn[0] = chip("Stat: " + AaHud.STAT_NAMES[AaHud.statType(this)], v -> {
            new AlertDialog.Builder(this)
                    .setTitle("Choose floating stat")
                    .setSingleChoiceItems(AaHud.STAT_NAMES, AaHud.statType(this), (dd, which) -> {
                        AaHud.setStatType(this, which);
                        statPickBtn[0].setText("Stat: " + AaHud.STAT_NAMES[which]);
                        styleChip(statPickBtn[0], which != AaHud.STAT_NONE);
                        dd.dismiss();
                    })
                    .setNegativeButton("Cancel", null)
                    .show();
        });
        styleChip(statPickBtn[0], AaHud.statType(this) != AaHud.STAT_NONE);
        rwStat.addView(statPickBtn[0], weight());
        LinearLayout rwp = row(aaControlsBox);
        Button[] wPosBtns = new Button[3];
        for (int i = 0; i < 3; i++) {
            final int p = i;
            wPosBtns[i] = chip(AaHud.POS_NAMES[i], v -> {
                AaHud.setPosition(this, p);
                for (int j = 0; j < 3; j++) styleChip(wPosBtns[j], j == p);
            });
            styleChip(wPosBtns[i], AaHud.position(this) == p);
            rwp.addView(wPosBtns[i], weight());
        }

        aaControlsBox.addView(text("Layout DPI (160 dpi recommended for AA touch keyboard; 190/220 dpi hides on-screen keyboard; turn OFF Taskbar widgets in AA settings):", 12, false, DIM));
        LinearLayout rdpi = row(aaControlsBox);
        for (int i = 0; i < AA_DPIS.length; i++) {
            final int d = AA_DPIS[i];
            aaDpiBtns[i] = chip(d + " dpi", v -> {
                AaReceiver.setDpi(this, d);
                toast("AA DPI set to " + d + ". Reconnect AA to apply.");
                if (link.state == Link.State.MIRRORING && AaReceiver.enabled(this)) link.restartVideo("AA dpi changed");
                refresh();
            });
            rdpi.addView(aaDpiBtns[i], weight());
        }

        CheckBox etaBar = new CheckBox(this);
        etaBar.setText("Keep cluster ETA bar on in AA mode (required to open map pane)");
        etaBar.setTextColor(TXT);
        etaBar.setChecked(prefs.getBoolean("show_cluster_eta", true));
        etaBar.setOnCheckedChangeListener((x, on) -> {
            prefs.edit().putBoolean("show_cluster_eta", on).apply();
            toast(on ? "Cluster ETA bar ON (uses live AA nav when routing)" : "Cluster ETA bar OFF (may close map pane)");
        });
        aaControlsBox.addView(etaBar);

        // Frame rate applies to all streaming modes (9 fps recommended for battery & bike stability)
        TextView mshTop = text("Cluster frame rate", 14, true, TXT);
        mshTop.setPadding(0, dp(10), 0, 0);
        cmode.addView(mshTop);
        LinearLayout rf = row(cmode);
        fps9 = chip("9 fps (recommended)", v -> { prefs.edit().putInt("fps", 9).apply(); refresh(); toast("9 fps from the next start"); });
        fps15 = chip("15 fps (experimental)", v -> { prefs.edit().putInt("fps", 15).putBoolean("fps_fell_back", false).apply(); refresh(); toast("15 fps experimental — auto-reverts to 9 fps if cluster drops."); });
        rf.addView(fps9, weight()); rf.addView(fps15, weight());
        fpsInfo = text("", 12, false, DIM); cmode.addView(fpsInfo);

        LinearLayout cm = registerSettingCard(col, "Calls, Music & Safety", "Handlebar controls, voice, indicator",
                "calls music handlebar controls permissions phone notification access whatsapp call list return button voice prompts helmet indicator reminder beep banner tyre psi");
        cm.addView(text("Music: hold Down = play/pause instantly, hold ENT = next, hold Return = previous.\nCall list: hold Return twice (within 8 s) to open recent calls on the cluster call bar. Green/back calls (3 s countdown), Red/ENT moves next and closes after the last.\nReal calls: Green/back answers, Red/ENT rejects or hangs up.", 13, false, DIM));
        callsInfo = text("", 13, true, ACCENT_HI); cm.addView(callsInfo);
        LinearLayout rm1 = row(cm);
        rm1.addView(chip("Allow phone access", v -> requestPermissions(Calls.PERMS, 7)), weight());
        rm1.addView(chip("Allow notification access", v -> {
            toast("Turn on RTX BuckBeak in the list, then come back");
            startActivity(new android.content.Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
        }), weight());
        CheckBox cc = new CheckBox(this); cc.setText("Calls on the cluster"); cc.setTextColor(TXT);
        cc.setChecked(prefs.getBoolean("calls_on", true));
        cc.setOnCheckedChangeListener((x, on) -> prefs.edit().putBoolean("calls_on", on).apply());
        cm.addView(cc);
        CheckBox mc = new CheckBox(this); mc.setText("Music on the cluster"); mc.setTextColor(TXT);
        mc.setChecked(prefs.getBoolean("music_on", true));
        mc.setOnCheckedChangeListener((x, on) -> prefs.edit().putBoolean("music_on", on).apply());
        cm.addView(mc);
        CheckBox rc = new CheckBox(this); rc.setText("Single Return tap opens Call list (experimental)"); rc.setTextColor(TXT);
        rc.setChecked(prefs.getBoolean("ret_opens_calls", true));
        rc.setOnCheckedChangeListener((x, on) -> prefs.edit().putBoolean("ret_opens_calls", on).apply());
        cm.addView(rc);
        LinearLayout rm2 = row(cm);
        rm2.addView(chip("Open the menu now", v -> { Calls.openMenu(); toast("Look at the cluster call bar"); }), weight());
        rm2.addView(chip("Open call list now", v -> { Calls.openListNow(); toast("Look at the cluster call bar"); }), weight());

        View safetyDiv = new View(this); safetyDiv.setBackgroundColor(Color.rgb(34, 44, 56));
        LinearLayout.LayoutParams sdlp = new LinearLayout.LayoutParams(-1, dp(1)); sdlp.topMargin = dp(10); sdlp.bottomMargin = dp(8);
        cm.addView(safetyDiv, sdlp);
        CheckBox vc = new CheckBox(this); vc.setText("Voice prompts in helmet (turns, heat, fuel)"); vc.setTextColor(TXT);
        vc.setChecked(prefs.getBoolean("voice", false));
        vc.setOnCheckedChangeListener((x, on) -> { prefs.edit().putBoolean("voice", on).apply(); if (on) Voice.say("Voice prompts on"); });
        cm.addView(vc);
        CheckBox ir = new CheckBox(this); ir.setText("Indicator left-on reminder (15 s & 200 m)"); ir.setTextColor(TXT);
        ir.setChecked(prefs.getBoolean("ind_remind", true));
        ir.setOnCheckedChangeListener((x, on) -> prefs.edit().putBoolean("ind_remind", on).apply());
        cm.addView(ir);
        LinearLayout ri = row(cm);
        ri.addView(chip("Test indicator beep & banner", v -> { IndicatorWatch.test(); toast("Listen, and look at the cluster"); }), weight());
        // Hidden legacy refs kept non-null so refresh() never throws
        serviceInfo = text("", 12, false, DIM); serviceInfo.setVisibility(View.GONE);
        tyreInfo = text("", 12, false, DIM); tyreInfo.setVisibility(View.GONE);

        // 3. Data & Support
        settingSections.add(settingsSection(col, "Data & Support"));
        LinearLayout c6 = registerSettingCard(col, "Data & Updates", "Export rides, OTA updates, setup wizard",
                "export zip ride data csv backup update ota github version setup wizard share log diagnostics");
        dataInfo = text("", 13, false, DIM); c6.addView(dataInfo);
        LinearLayout r6 = row(c6);
        r6.addView(chip("Export data (one zip)", v -> {
            Button b = (Button) v;
            Fx.busy(b, "Exporting...");
            dl.exportCsv(m -> h.post(() -> { Fx.done(b, !m.startsWith("Export failed"), m.startsWith("Export failed") ? "Failed" : "Saved"); toast(m); }));
        }), weight());
        r6.addView(chip("Check for updates", v -> OtaUpdater.checkAsync(this, true)), weight());
        LinearLayout r6b = row(c6);
        r6b.addView(chip("Setup wizard", v -> SetupWizardDialog.show(this, this::refresh)), weight());
        r6b.addView(chip("Share log", v -> shareLog((Button) v)), weight());
        c6.addView(text("Installed: v" + OtaUpdater.currentVersion(this) + "  ·  Updates install from GitHub Releases without wiping your rides.", 12, false, DIM));

        LinearLayout c7 = registerSettingCard(col, "Advanced & Legacy", "Demo, button test, logs, old map modes",
                "advanced legacy tools diagnostics cluster demo battery unrestricted show log aa tls probe removed rides forget bike animations fx button test engine temp calibration theme ola maps mirror google nav sdk saved places rpm shift bar");
        LinearLayout rDemo = row(c7);
        demoBtn = chip("Open cluster demo", v -> ClusterDemoDialog.show(this));
        styleChip(demoBtn, true);
        rDemo.addView(demoBtn, weight());
        rDemo.addView(chip("Battery: Unrestricted", v -> startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())))), weight());
        LinearLayout r7b = row(c7);
        r7b.addView(chip("Show log", v -> logScroll.setVisibility(logScroll.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE)), weight());
        r7b.addView(chip("AA TLS probe", v -> {
            if (AaReceiver.running || AaReceiver.activePacer != null) {
                toast("Stop AA first (or release cluster) before running TLS probe");
                return;
            }
            AaProbe.run(this, () -> runOnUiThread(() ->
                    new AlertDialog.Builder(this).setTitle("AA TLS Test").setMessage(AaProbe.status).setPositiveButton("OK", null).show()));
        }), weight());
        LinearLayout r7c = row(c7);
        r7c.addView(chip("Show removed rides again", v -> { int n = dl.unhideAll(); toast(n == 0 ? "No removed rides" : n + " rides are back in the list"); fillRides(); }), weight());
        r7c.addView(holdChip("Hold to forget bike", () -> {
            if (link.active) { toast("Stop the link first, then hold again"); return; }
            prefs.edit().remove("bike_mac").remove("bssid").apply();
            toast("Forgotten. Next Connect scans for the bike again.");
        }), weight());
        c7.addView(check("Animations in the app and the day/night wipe", "fx"));

        LinearLayout cb = expandable(c7, "Handlebar button test", null, false);
        cb.addView(text("Bike parked, ignition on, app connected. Try each test, press every handlebar button slowly, then tap Share log. Nothing here touches your real calls or music.", 13, false, DIM));
        LinearLayout rb1 = row(cb);
        rb1.addView(chip("Test call screen", v -> { ButtonTest.startCall(this); refresh(); }), weight());
        rb1.addView(chip("End test call", v -> { ButtonTest.endCall(this, "you tapped End"); refresh(); }), weight());
        LinearLayout rb2 = row(cb);
        rb2.addView(chip("Test music screen", v -> { ButtonTest.startMusic(this); refresh(); }), weight());
        rb2.addView(chip("Stop test music", v -> { ButtonTest.stopMusic(this); refresh(); }), weight());
        LinearLayout rb3 = row(cb);
        rb3.addView(chip("Test call list on map", v -> { ButtonTest.toggleList(); refresh(); }), weight());
        rb3.addView(chip("Clear", v -> { ButtonTest.clear(); refresh(); }), weight());
        LinearLayout rb4 = row(cb);
        rb4.addView(chip("Watch all changes: OFF", v -> {
            ButtonTest.setWatch(!ButtonTest.watchAll);
            ((Button) v).setText(ButtonTest.watchAll ? "Watch all changes: ON" : "Watch all changes: OFF");
            styleChip((Button) v, ButtonTest.watchAll);
            refresh();
        }), weight());
        btnStatus = text("", 14, true, ACCENT_HI); cb.addView(btnStatus);
        btnEvents = text("No button presses seen yet.", 12, false, TXT);
        btnEvents.setTypeface(Typeface.MONOSPACE);
        cb.addView(btnEvents);

        LinearLayout ct = expandable(c7, "Engine temp check", null, false);
        tempInfo = text("", 13, false, DIM); ct.addView(tempInfo);
        LinearLayout rt = row(ct);
        rt.addView(chip("My dash shows...", v -> {
            if (Bike.tempRaw <= 0 || !Bike.live()) { toast("Turn the bike on and connect first"); return; }
            final int raw = Bike.tempRaw;
            askNumber("Coolant temp on the dash", "Type the number your dash shows right now (bike sends " + raw + ")", n -> {
                int off = raw - (int) Math.round(n);
                Bike.tempOffset = off;
                prefs.edit().putInt("temp_offset", off).apply();
                L.i("Temp: dash " + Math.round(n) + " C at raw " + raw + ", offset now " + off);
                DataLog.get(this).event("temp_cal", "dash " + Math.round(n) + " raw " + raw);
                toast("Saved. App now matches your dash.");
                refresh();
            });
        }), weight());

        logView = text("", 10, false, DIM);
        logView.setTypeface(Typeface.MONOSPACE); logView.setTextIsSelectable(true);
        logScroll = new ScrollView(this);
        logScroll.addView(logView);
        logScroll.setVisibility(View.GONE);
        c7.addView(logScroll, new LinearLayout.LayoutParams(-1, dp(320)));

        // Legacy / alternative map options tucked inside Advanced & Legacy so top-level Settings stays calm (6 cards).
        legacyMapsBox = expandable(c7, "Other map modes (legacy)", "Theme, Ola Maps, Mirror, Nav SDK", false);

        searchBox.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(android.text.Editable s) {
                String q = s == null ? "" : s.toString().trim().toLowerCase(java.util.Locale.ROOT);
                boolean searching = q.length() >= 2;
                for (TextView sec : settingSections) sec.setVisibility(searching ? View.GONE : View.VISIBLE);
                for (SettingCard sc : settingCards) {
                    if (!searching) {
                        sc.card.setVisibility(View.VISIBLE);
                        sc.close.run();
                    } else if (sc.keywords.contains(q)) {
                        sc.card.setVisibility(View.VISIBLE);
                        sc.open.run();
                    } else {
                        sc.card.setVisibility(View.GONE);
                    }
                }
            }
        });
        LinearLayout c3 = expandable(legacyMapsBox, "Cluster map theme", null, false);
        c3.addView(text("Follow bike switches exactly when your cluster does (it waits 10 s so a passing shadow does not flip it). Sun switches at sunset from your GPS. Day and Night lock it.", 13, false, DIM));
        LinearLayout r3 = row(c3);
        String[] labels = {"Follow bike", "Sun", "Day", "Night"};
        for (int i = 0; i < 4; i++) {
            final String t = themes[i];
            themeBtns[i] = chip(labels[i], v -> { prefs.edit().putString("theme", t).apply(); refresh(); });
            r3.addView(themeBtns[i], weight());
        }
        TextView mlh = text("Map look", 15, true, TXT); mlh.setPadding(0, dp(14), 0, 0); c3.addView(mlh);
        c3.addView(text("Used on the cluster and on the phone map. Day and night still follow the theme above. Route first, BuckBeak and Minimal are always dark.", 12, false, DIM));
        LinearLayout lk1 = row(c3), lk2 = row(c3);
        for (int i = 0; i < ClusterStyle.LOOK_IDS.length; i++) {
            final String id = ClusterStyle.LOOK_IDS[i];
            lookBtns[i] = chip(ClusterStyle.LOOK_NAMES[i], v -> { prefs.edit().putString("map_look", id).apply(); refresh(); toast("Map look: " + ((Button) v).getText() + ". The cluster changes within 5 s."); });
            (i < 4 ? lk1 : lk2).addView(lookBtns[i], weight());
        }
        CheckBox gauges = check("Fuel and volt gauges on the cluster", "hud_gauges");
        c3.addView(gauges);
        c3.addView(check("RPM shift bar on the cluster", "hud_rpm"));

        LinearLayout co = expandable(legacyMapsBox, "Better search and traffic (Ola Maps)", null, false);
        co.addView(text("OpenStreetMap misses many Indian shops. With a free Ola Maps key, search and shared Google Maps places look in Ola's Indian map first, and routes use Ola's live traffic for a truer arrival time. The key stays on this phone only.", 13, false, DIM));
        olaInfo = text("", 13, true, TXT); co.addView(olaInfo);
        LinearLayout ro = row(co);
        ro.addView(chip("Paste key", v -> {
            EditText e = new EditText(this); e.setSingleLine(true); e.setHint("Ola Maps API key");
            android.content.ClipboardManager cbm = getSystemService(android.content.ClipboardManager.class);
            if (cbm != null && cbm.hasPrimaryClip() && cbm.getPrimaryClip().getItemCount() > 0) {
                CharSequence clip = cbm.getPrimaryClip().getItemAt(0).getText();
                if (clip != null && clip.toString().trim().length() >= 20 && !clip.toString().contains(" ")) e.setText(clip.toString().trim());
            }
            LinearLayout box = new LinearLayout(this); box.setPadding(dp(20), dp(8), dp(20), 0);
            box.addView(e, new LinearLayout.LayoutParams(-1, -2));
            new AlertDialog.Builder(this).setTitle("Ola Maps key").setView(box)
                    .setPositiveButton("Save", (d, w) -> { prefs.edit().putString("ola_key", e.getText().toString().trim()).apply(); toast("Key saved. Try a search."); refresh(); })
                    .setNegativeButton("Cancel", null).show();
        }), weight());
        ro.addView(chip("Get a free key", v -> startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://maps.olakrutrim.com/")))), weight());
        LinearLayout ro2 = row(co);
        ro2.addView(holdChip("Hold to remove key", () -> { prefs.edit().remove("ola_key").apply(); toast("Key removed. Free search only."); refresh(); }), weight());

        LinearLayout cmi = expandable(legacyMapsBox, "Mirror phone (experimental)", null, false);
        cmi.addView(text("Sends the phone screen (for example Google Maps navigation) to the cluster instead of our map. The phone must stay ON and UNLOCKED: Android stops screen sharing when the phone locks. The app keeps the screen on, dimmed. Uses more battery and heat. Our own map is still the one that works with the screen off.", 13, false, DIM));
        mirrorInfo = text("", 13, true, TXT); cmi.addView(mirrorInfo);
        LinearLayout rmi = row(cmi);
        mirrorBtn = chip("Start mirroring", v -> {
            if (Mirror.active()) { Mirror.stop(this); refresh(); return; }
            if (link.state != Link.State.MIRRORING) { toast("Connect to the bike first, then start mirroring"); return; }
            android.media.projection.MediaProjectionManager pm = getSystemService(android.media.projection.MediaProjectionManager.class);
            startActivityForResult(pm.createScreenCaptureIntent(), 42);
        });
        rmi.addView(mirrorBtn, weight());
        rmi.addView(chip("Lock now", v -> {
            if (!PocketLock.allowed(this)) { toast("Allow Display over other apps first (button below)"); return; }
            if (!Mirror.active()) { toast("Start mirroring first"); return; }
            toast("Locking in 3 s. Hold two fingers 2 s to unlock.");
            h.postDelayed(() -> PocketLock.lock("you tapped Lock now"), 3000);
        }), weight());
        cmi.addView(text("Pocket lock: while mirroring, the screen ignores all touches once the phone is in your pocket (proximity sensor, after 2 s), or 3 s after Lock now. It is invisible, so the cluster still shows the map. Unlock: hold two fingers on the screen for 2 s.", 12, false, DIM));
        CheckBox pl = check("Pocket lock while mirroring", "pocket_lock");
        cmi.addView(pl);
        pocketBtn = chip("Allow Display over other apps", v -> startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName()))));
        cmi.addView(pocketBtn);
        LinearLayout rmi2 = row(cmi);
        String[] ys = {"Top", "Middle", "Lower"}; float[] yv = {0.3f, 0.5f, 0.65f};
        for (int i = 0; i < 3; i++) {
            final float y = yv[i];
            rmi2.addView(chip(ys[i] + " part", v -> { prefs.edit().putFloat("mirror_y", y).apply(); toast("Shows the " + ((Button) v).getText().toString().toLowerCase() + " of the screen" + (Mirror.active() ? ". Restarting the video." : "")); if (Mirror.active()) link.restartVideo("crop changed"); }), weight());
        }

        LinearLayout cguide = expandable(legacyMapsBox, "Navigation source", null, false);
        cguide.addView(text("BuckBeak routing uses our own map with Ola traffic. Google Maps guide shows Google's turns and ETA (its two wheeler route, live traffic and voice) on our cluster map: start navigation in Google Maps, then lock the phone. Needs notification access (the Calls and music card).", 13, false, DIM));
        guideInfo = text("", 13, true, TXT); cguide.addView(guideInfo);
        LinearLayout rg = row(cguide);
        navSrcBtns[0] = chip("BuckBeak routing", v -> { prefs.edit().putBoolean("guide_mode", false).apply(); refresh(); });
        navSrcBtns[1] = chip("Google Maps guide", v -> {
            if (!MediaWatch.enabled(this)) { toast("Turn on notification access first (Calls and music card)"); return; }
            prefs.edit().putBoolean("guide_mode", true).apply();
            toast("Start navigation in Google Maps, then lock the phone.");
            refresh();
        });
        rg.addView(navSrcBtns[0], weight()); rg.addView(navSrcBtns[1], weight());
        rg.addView(chip("Open Google Maps", v -> {
            Intent i = getPackageManager().getLaunchIntentForPackage("com.google.android.apps.maps");
            if (i != null) startActivity(i); else toast("Google Maps is not installed");
        }), weight());
        CheckBox dataOnly = check("Data only: log the bike and leave the cluster to another app", "data_only");
        dataOnly.setChecked(prefs.getBoolean("data_only", false));
        dataOnly.setOnCheckedChangeListener((x, on) -> { prefs.edit().putBoolean("data_only", on).apply(); toast(on ? "Data only. Restart the bike link to apply." : "BuckBeak will show its map on the cluster again. Restart the bike link."); });
        cguide.addView(dataOnly);

        LinearLayout cns = expandable(legacyMapsBox, "Google navigation on the cluster (test)", null, false);
        cns.addView(text("Draws Google's own two wheeler navigation on the cluster with the phone screen off, using the Navigation SDK and your own Google Maps Platform key (billing on; Google gives 1,000 free trips a month). The key stays on this phone. No borrowed certificate.\n1. Paste your key, then Connect and accept Google's terms.\n2. Set a destination.\n3. Turn on 'Show on cluster', then start the bike link.", 13, false, DIM));
        navSdkInfo = text(GoogleNav.status, 13, true, TXT); cns.addView(navSdkInfo);
        LinearLayout rn1 = row(cns);
        rn1.addView(chip("Paste Google key", v -> {
            EditText e = new EditText(this); e.setSingleLine(true); e.setHint("Google Maps Platform key");
            android.content.ClipboardManager cbm = getSystemService(android.content.ClipboardManager.class);
            if (cbm != null && cbm.hasPrimaryClip() && cbm.getPrimaryClip().getItemCount() > 0) {
                CharSequence clip = cbm.getPrimaryClip().getItemAt(0).getText();
                if (clip != null && clip.toString().trim().length() >= 20 && !clip.toString().trim().contains(" ")) e.setText(clip.toString().trim());
            }
            new AlertDialog.Builder(this).setTitle("Google Maps key").setView(e)
                    .setPositiveButton("Save", (d, w) -> { prefs.edit().putString("nav_key", e.getText().toString().trim()).apply(); navSdkInfo.setText("Key saved. Tap Connect."); })
                    .setNegativeButton("Cancel", null).show();
        }), weight());
        rn1.addView(chip("Get a key", v -> startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://console.cloud.google.com/google/maps-apis/api-list")))), weight());
        LinearLayout rn2 = row(cns);
        rn2.addView(chip("Connect (accept terms)", v -> {
            navSdkInfo.setText("Connecting...");
            GoogleNav.connect(this, (ok, msg) -> h.post(() -> navSdkInfo.setText(msg)));
        }), weight());
        final EditText dest = new EditText(this); dest.setSingleLine(true); dest.setHint("Destination (place name or lat,lng)");
        cns.addView(dest);
        LinearLayout rn3 = row(cns);
        rn3.addView(chip("Set destination (2W)", v -> {
            String q = dest.getText().toString().trim();
            if (q.isEmpty()) { toast("Type a destination"); return; }
            if (!GoogleNav.ready()) { toast("Tap Connect first"); return; }
            navSdkInfo.setText("Finding " + q + "...");
            new Thread(() -> {
                double[] ll = resolveDest(q);
                h.post(() -> {
                    if (ll == null) { navSdkInfo.setText("Couldn't find that place. Try lat,lng."); return; }
                    GoogleNav.setDest(ll[0], ll[1], q, (ok, msg) -> h.post(() -> navSdkInfo.setText(msg)));
                });
            }).start();
        }), weight());
        CheckBox navOn = check("Show Google nav on the cluster (next bike link start)", "nav_sdk");
        navOn.setChecked(prefs.getBoolean("nav_sdk", false));
        navOn.setOnCheckedChangeListener((x, on) -> { prefs.edit().putBoolean("nav_sdk", on).apply(); toast(on ? "Google nav will show on the cluster. Set a destination, then start the bike link." : "Back to BuckBeak's own map on the cluster."); });
        cns.addView(navOn);

        LinearLayout cp = expandable(legacyMapsBox, "Saved places", null, false);
        cp.addView(text("Home plus three more. They show as one tap buttons on Dash. Save them from a destination preview, the Parked tab, or here.", 13, false, DIM));
        placesBox = new LinearLayout(this); placesBox.setOrientation(LinearLayout.VERTICAL);
        cp.addView(placesBox);
        LinearLayout rp = row(cp);
        rp.addView(chip("Save where I am now", v -> {
            double[] me = Nav.here();
            if (me == null) { toast("No location yet. Try outdoors."); return; }
            askSaveSlot(me[0], me[1], null);
        }), weight());

        LinearLayout c4 = expandable(legacyMapsBox, "RPM shift bar", null, false);
        c4.addView(text("Green, then yellow, then red, then blinking red.", 13, false, DIM));
        LinearLayout r4 = row(c4);
        EditText yel = num(prefs.getInt("rpm_yellow", 5000)), red = num(prefs.getInt("rpm_red", 6000)), blk = num(prefs.getInt("rpm_blink", 6500));
        r4.addView(labelled("Yellow from", yel), weight());
        r4.addView(labelled("Red from", red), weight());
        r4.addView(labelled("Blink from", blk), weight());
        LinearLayout r4b = row(c4);
        r4b.addView(chip("Save RPM points", v -> {
            try {
                int y = Integer.parseInt(yel.getText().toString().trim()), rr = Integer.parseInt(red.getText().toString().trim()), bb = Integer.parseInt(blk.getText().toString().trim());
                if (!(y < rr && rr <= bb)) { toast("Keep yellow below red, and red at or below blink"); return; }
                prefs.edit().putInt("rpm_yellow", y).putInt("rpm_red", rr).putInt("rpm_blink", bb).apply();
                toast("Saved. The cluster updates at once.");
            } catch (NumberFormatException e) { toast("Numbers only"); }
        }), weight());
        legacyMapsBox.addView(check("Live map (untick for the test picture)", "map"));
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        AutoConnect.onResult(this, req, res, data);
        if (req == 42) {
            if (res == RESULT_OK && data != null) {
                startForegroundService(new Intent(this, StreamService.class).setAction("mirror").putExtra("code", res).putExtra("data", data));
                toast("Mirroring the phone. Open Google Maps and keep the phone unlocked.");
            } else toast("Screen sharing was not allowed");
        }
        refresh();
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        handleShare(i);
    }

    /** A place shared from Google Maps (Share > RTX BuckBeak). */
    private void handleShare(Intent i) {
        if (i == null || !Intent.ACTION_SEND.equals(i.getAction())) return;
        String text = i.getStringExtra(Intent.EXTRA_TEXT), subj = i.getStringExtra(Intent.EXTRA_SUBJECT);
        i.setAction(null);
        if (text == null) return;
        showTab(0);
        toast("Finding the shared place...");
        L.i("Nav: place shared from another app");
        new Thread(() -> {
            try {
                java.util.List<Nav.Place> ps = Nav.fromShare(subj, text);
                h.post(() -> preview(ps, 0));
            } catch (Exception e) {
                L.i("Nav: could not read the shared place (" + e.getMessage() + ")");
                h.post(() -> toast(e.getMessage() != null && e.getMessage().contains("150 km")
                        ? "That place isn't in OpenStreetMap near you, and Google's link could not be opened." : "Could not find a location in that link. Try Search instead."));
            }
        }).start();
    }

    /** Phone map follows the same day/night rule as the cluster, and dark-only looks stay dark. */
    private boolean mapNight() {
        String look = ClusterStyle.look(this);
        if (ClusterStyle.alwaysDark(look)) return true;
        String mode = prefs.getString("theme", "bike");
        Boolean bd = Bike.bikeDark();
        boolean sun = ClusterStyle.isNight(Bike.lat, Bike.lon, System.currentTimeMillis());
        return mode.equals("night") || (mode.equals("auto") && sun) || (mode.equals("bike") && (bd != null ? bd : sun));
    }

    private static String lineJson(double[] la, double[] lo) {
        StringBuilder g = new StringBuilder("{\"type\":\"Feature\",\"properties\":{},\"geometry\":{\"type\":\"LineString\",\"coordinates\":[");
        for (int i = 0; la != null && i < la.length; i++) { if (i > 0) g.append(','); g.append(String.format(java.util.Locale.US, "[%.6f,%.6f]", lo[i], la[i])); }
        return g.append("]}}").toString();
    }

    private void preview(java.util.List<Nav.Place> ps, int idx) { openMap(ps, idx); }

    /**
     * Full screen map. Opened by tapping the Where to? card, or after a search or share.
     * With a place picked it plans the route first and shows it (distance, time with traffic, first turns) before you tap Go.
     * While riding it shows the route and where you are. Long press moves the pin.
     */
    private void openMap(java.util.List<Nav.Place> start, int startIdx) {
        org.maplibre.android.MapLibre.getInstance(getApplicationContext());
        final android.app.Dialog d = new android.app.Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(BG);
        org.maplibre.android.maps.MapView mv = new org.maplibre.android.maps.MapView(this);
        mv.onCreate(null); mv.onStart(); mv.onResume();
        root.addView(mv, new FrameLayout.LayoutParams(-1, -1));

        // Everything sits in a bottom panel, in thumb reach and away from the camera cutout:
        // search results (when searching), then the search row, then the place or route details.
        LinearLayout sheet = new LinearLayout(this); sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setPadding(dp(16), dp(12), dp(16), dp(16));
        GradientDrawable sb = new GradientDrawable(); sb.setColor(CARD); sb.setCornerRadii(new float[]{dp(22), dp(22), dp(22), dp(22), 0, 0, 0, 0}); sheet.setBackground(sb);
        sheet.setElevation(dp(10));
        ScrollView resScroll = new ScrollView(this);
        LinearLayout res = new LinearLayout(this); res.setOrientation(LinearLayout.VERTICAL);
        res.setPadding(0, 0, 0, dp(6));
        resScroll.addView(res);
        resScroll.setVisibility(View.GONE);
        sheet.addView(resScroll, new LinearLayout.LayoutParams(-1, dp(300)));
        LinearLayout top = new LinearLayout(this); top.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable tb = new GradientDrawable(); tb.setColor(CELL); tb.setCornerRadius(dp(22)); top.setBackground(tb);
        top.setPadding(dp(4), dp(2), dp(4), dp(2));
        EditText q = new EditText(this);
        q.setHint("Search a shop, place or area"); q.setSingleLine(true);
        q.setTextColor(TXT); q.setHintTextColor(DIM); q.setBackground(null);
        q.setPadding(dp(12), dp(10), dp(8), dp(10));
        q.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        top.addView(q, new LinearLayout.LayoutParams(0, -2, 1f));
        Button back = chip("✕", v -> d.dismiss());
        top.addView(back, new LinearLayout.LayoutParams(dp(48), dp(44)));
        sheet.addView(top, new LinearLayout.LayoutParams(-1, -2));
        TextView title = text("", 19, true, TXT); title.setPadding(0, dp(10), 0, 0); sheet.addView(title);
        TextView detail = text("", 14, false, DIM); sheet.addView(detail);
        TextView turns = text("", 13, false, TXT); sheet.addView(turns);
        LinearLayout btns = row(sheet);
        root.addView(sheet, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        // keyboard pushes the panel up instead of covering it
        if (d.getWindow() != null) {
            d.getWindow().setDecorFitsSystemWindows(false);
            d.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
        }
        Button meBtn = chip("◎", null);
        FrameLayout.LayoutParams mbl = new FrameLayout.LayoutParams(dp(52), dp(52), Gravity.END | Gravity.BOTTOM);
        mbl.rightMargin = dp(12);
        root.addView(meBtn, mbl);
        sheet.addOnLayoutChangeListener((v, l1, t1, r1, b1, l2, t2, r2, b2) -> {
            int want = (b1 - t1) + dp(12);
            if (mbl.bottomMargin != want) { mbl.bottomMargin = want; meBtn.post(() -> meBtn.setLayoutParams(mbl)); }
        });
        root.setOnApplyWindowInsetsListener((v, ins) -> {
            android.graphics.Insets bars = ins.getInsets(WindowInsets.Type.systemBars());
            android.graphics.Insets ime = ins.getInsets(WindowInsets.Type.ime());
            sheet.setPadding(dp(16), dp(12), dp(16), dp(16) + Math.max(bars.bottom, ime.bottom));
            return ins;
        });

        final java.util.List<Nav.Place>[] list = new java.util.List[]{start};
        final int[] sel = {start != null ? startIdx : -1};
        final double[] pos = {Double.NaN, Double.NaN};
        final String[] pname = {null};
        final Nav.Route[] planned = {null};
        final int[] planSeq = {0};
        final org.maplibre.android.maps.MapLibreMap[] mm = {null};
        final boolean night = mapNight();
        final ClusterStyle.RouteLook rl = ClusterStyle.route(ClusterStyle.look(this), night);

        final Runnable[] fit = new Runnable[1];
        final Runnable[] draw = new Runnable[1];
        draw[0] = () -> {
            org.maplibre.android.maps.MapLibreMap m = mm[0];
            if (m == null || m.getStyle() == null) return;
            org.maplibre.android.style.sources.GeoJsonSource rs = m.getStyle().getSourceAs("route");
            org.maplibre.android.style.sources.GeoJsonSource ps = m.getStyle().getSourceAs("pts");
            Nav.Route r = planned[0] != null ? planned[0] : (sel[0] < 0 && Nav.active() ? Nav.route : null);
            if (rs != null) rs.setGeoJson(r == null ? "{\"type\":\"FeatureCollection\",\"features\":[]}" : lineJson(r.lats(), r.lons()));
            double[] dest = !Double.isNaN(pos[0]) ? pos : (Nav.active() ? new double[]{Nav.destLat, Nav.destLon} : null);
            if (ps != null) ps.setGeoJson(dest != null ? pinsJson(dest, Nav.here()) : pinsJson(Nav.here() != null ? Nav.here() : new double[]{0, 0}, null).replace("\"dest\"", Nav.here() != null ? "\"me\"" : "\"none\""));
        };
        fit[0] = () -> {
            org.maplibre.android.maps.MapLibreMap m = mm[0];
            if (m == null) return;
            double[] me = Nav.here();
            org.maplibre.android.geometry.LatLngBounds.Builder bb = new org.maplibre.android.geometry.LatLngBounds.Builder();
            int n = 0;
            Nav.Route r = planned[0] != null ? planned[0] : (sel[0] < 0 && Nav.active() ? Nav.route : null);
            if (r != null) { double[] la = r.lats(), lo = r.lons(); for (int i = 0; i < la.length; i += Math.max(1, la.length / 60)) { bb.include(new org.maplibre.android.geometry.LatLng(la[i], lo[i])); n++; } }
            if (!Double.isNaN(pos[0])) { bb.include(new org.maplibre.android.geometry.LatLng(pos[0], pos[1])); n++; }
            if (me != null && (n == 0 || Nav.dist(me[0], me[1], Double.isNaN(pos[0]) ? me[0] : pos[0], Double.isNaN(pos[0]) ? me[1] : pos[1]) < 60000)) { bb.include(new org.maplibre.android.geometry.LatLng(me[0], me[1])); n++; }
            if (n >= 2) {
                org.maplibre.android.geometry.LatLngBounds b = bb.build();
                mv.post(() -> { try { m.animateCamera(org.maplibre.android.camera.CameraUpdateFactory.newLatLngBounds(b, dp(50), dp(70), dp(50), Math.max(dp(80), sheet.getHeight() + dp(30))), 600); } catch (Exception ignored) {} });
            } else {
                double[] c = !Double.isNaN(pos[0]) ? pos : me;
                if (c != null) m.animateCamera(org.maplibre.android.camera.CameraUpdateFactory.newLatLngZoom(new org.maplibre.android.geometry.LatLng(c[0], c[1]), 15), 600);
            }
        };

        final Runnable[] showSheet = new Runnable[1];
        final Runnable[] planIt = new Runnable[1];
        planIt[0] = () -> {
            planned[0] = null;
            final int seq = ++planSeq[0];
            double[] me = Nav.here();
            if (me == null) { detail.setText(detail.getText() + "\nNo GPS fix yet, so the route is planned when you tap Go."); return; }
            turns.setText("Finding the route...");
            final double tla = pos[0], tlo = pos[1];
            new Thread(() -> {
                try {
                    Nav.Route r = Nav.plan(me[0], me[1], tla, tlo);
                    h.post(() -> {
                        if (seq != planSeq[0] || !d.isShowing()) return;
                        planned[0] = r;
                        StringBuilder t = new StringBuilder(String.format(java.util.Locale.US, "%.1f km  ·  about %d min  ·  %s", r.km(), r.minutes(), r.src));
                        java.util.List<String> ft = r.firstTurns(3);
                        for (int i = 0; i < ft.size(); i++) t.append("\n").append(i + 1).append(". ").append(ft.get(i));
                        turns.setText(t.toString());
                        turns.setTextColor(TXT);
                        draw[0].run(); fit[0].run();
                    });
                } catch (Exception x) {
                    L.i("Map: route preview failed (" + x.getMessage() + ")");
                    h.post(() -> { if (seq == planSeq[0]) { turns.setText("Could not plan a route right now. You can still tap Go."); turns.setTextColor(DIM); } });
                }
            }).start();
        };

        showSheet[0] = () -> {
            btns.removeAllViews();
            turns.setTextColor(TXT);
            if (!Double.isNaN(pos[0])) {
                java.util.List<Nav.Place> l = list[0];
                Nav.Place p = l != null && sel[0] >= 0 && sel[0] < l.size() ? l.get(sel[0]) : null;
                title.setText(pname[0] == null ? "Dropped pin" : pname[0]);
                String area = p == null ? "" : p.area.replace("\n", "  ·  ");
                detail.setText((area.isEmpty() ? "" : area + "\n") + (l != null && l.size() > 1 ? "Match " + (sel[0] + 1) + " of " + l.size() + ".  " : "") + "Wrong spot? Long press the right one.");
                Button go = chip("Go", v -> {
                    Nav.go(pname[0], pos[0], pos[1], planned[0]);
                    toast("Route to " + (pname[0] == null ? "the pin" : pname[0]) + " started");
                    d.dismiss(); refresh();
                });
                ((GradientDrawable) go.getBackground()).setColor(ACCENT); go.setTextColor(Color.WHITE);
                btns.addView(go, weight());
                if (l != null && l.size() > 1) btns.addView(chip("Other matches", v -> {
                    res.removeAllViews();
                    for (int i = 0; i < l.size(); i++) res.addView(resultRow(l.get(i), i, k -> { sel[0] = k; Nav.Place pk = l.get(k); pos[0] = pk.lat; pos[1] = pk.lon; pname[0] = pk.name; resScroll.setVisibility(View.GONE); showSheet[0].run(); planIt[0].run(); draw[0].run(); fit[0].run(); }));
                    resScroll.setVisibility(View.VISIBLE);
                }), weight());
                btns.addView(chip("Save", v -> askSaveSlot(pos[0], pos[1], pname[0] == null ? "Pinned place" : pname[0])), weight());
            } else if (Nav.active()) {
                title.setText(Nav.destName);
                Nav.Route r = Nav.route;
                if (Nav.arrived) detail.setText("You have arrived.");
                else if (r == null) detail.setText(Nav.status);
                else detail.setText(Nav.fmtDist(Nav.remainM) + " to go, about " + Nav.etaMin + " min (" + r.src + ")");
                turns.setText(r == null || Nav.arrived ? "" : "Next: " + Nav.nextText + " in " + Nav.fmtDist(Nav.nextM));
                btns.addView(holdChip("Hold to end route", () -> { Nav.stop("you held End route"); toast("Route ended"); planned[0] = null; draw[0].run(); showSheet[0].run(); refresh(); }), weight());
            } else {
                title.setText("Where to?");
                detail.setText("Search above, share a place from Google Maps, or long press the map to drop a pin.");
                turns.setText("");
            }
        };

        final Runnable[] runSearchM = new Runnable[1];
        runSearchM[0] = () -> {
            String qq = q.getText().toString().trim();
            if (qq.isEmpty()) return;
            getSystemService(android.view.inputmethod.InputMethodManager.class).hideSoftInputFromWindow(q.getWindowToken(), 0);
            res.removeAllViews(); res.addView(Fx.skeleton(this, 3, CELL)); resScroll.setVisibility(View.VISIBLE);
            new Thread(() -> {
                try {
                    java.util.List<Nav.Place> found = Nav.search(qq);
                    h.post(() -> {
                        res.removeAllViews();
                        if (found.isEmpty()) { res.addView(text("Nothing found for \"" + qq + "\". Try fewer words, or share the place from Google Maps.", 14, false, DIM)); return; }
                        list[0] = found;
                        for (int i = 0; i < found.size(); i++) res.addView(resultRow(found.get(i), i, k -> {
                            sel[0] = k; Nav.Place pk = found.get(k); pos[0] = pk.lat; pos[1] = pk.lon; pname[0] = pk.name;
                            resScroll.setVisibility(View.GONE); showSheet[0].run(); planIt[0].run(); draw[0].run(); fit[0].run();
                        }));
                        Fx.stagger(res, 0);
                    });
                } catch (Exception x) {
                    h.post(() -> { res.removeAllViews(); res.addView(text("Search failed. Check mobile data.", 14, false, RED)); });
                }
            }).start();
        };
        q.setOnEditorActionListener((tv, id, ev) -> { runSearchM[0].run(); return true; });
        q.setOnFocusChangeListener((v, has) -> { if (!has && res.getChildCount() == 0) resScroll.setVisibility(View.GONE); });
        meBtn.setOnClickListener(v -> {
            double[] me = Nav.here();
            if (me == null || mm[0] == null) { toast("No GPS fix yet"); return; }
            mm[0].animateCamera(org.maplibre.android.camera.CameraUpdateFactory.newLatLngZoom(new org.maplibre.android.geometry.LatLng(me[0], me[1]), 16), 500);
        });

        if (start != null && startIdx >= 0 && startIdx < start.size()) {
            Nav.Place p = start.get(startIdx);
            pos[0] = p.lat; pos[1] = p.lon; pname[0] = p.name;
        }
        showSheet[0].run();

        mv.getMapAsync(m -> {
            mm[0] = m;
            m.getUiSettings().setAttributionEnabled(false); m.getUiSettings().setLogoEnabled(false);
            m.setStyle(new org.maplibre.android.maps.Style.Builder().fromJson(ClusterStyle.json(night, ClusterStyle.look(this))), st -> {
                try {
                    st.addSource(new org.maplibre.android.style.sources.GeoJsonSource("route"));
                    if (rl.glow) st.addLayer(new org.maplibre.android.style.layers.LineLayer("route-glow", "route").withProperties(
                            org.maplibre.android.style.layers.PropertyFactory.lineColor(rl.line),
                            org.maplibre.android.style.layers.PropertyFactory.lineOpacity(0.35f),
                            org.maplibre.android.style.layers.PropertyFactory.lineWidth(rl.casingWidth + 10f),
                            org.maplibre.android.style.layers.PropertyFactory.lineBlur(6f),
                            org.maplibre.android.style.layers.PropertyFactory.lineCap(org.maplibre.android.style.layers.Property.LINE_CAP_ROUND)));
                    st.addLayer(new org.maplibre.android.style.layers.LineLayer("route-casing", "route").withProperties(
                            org.maplibre.android.style.layers.PropertyFactory.lineColor(rl.casing),
                            org.maplibre.android.style.layers.PropertyFactory.lineWidth(rl.casingWidth),
                            org.maplibre.android.style.layers.PropertyFactory.lineCap(org.maplibre.android.style.layers.Property.LINE_CAP_ROUND),
                            org.maplibre.android.style.layers.PropertyFactory.lineJoin(org.maplibre.android.style.layers.Property.LINE_JOIN_ROUND)));
                    st.addLayer(new org.maplibre.android.style.layers.LineLayer("route-line", "route").withProperties(
                            org.maplibre.android.style.layers.PropertyFactory.lineColor(rl.line),
                            org.maplibre.android.style.layers.PropertyFactory.lineWidth(rl.width),
                            org.maplibre.android.style.layers.PropertyFactory.lineCap(org.maplibre.android.style.layers.Property.LINE_CAP_ROUND),
                            org.maplibre.android.style.layers.PropertyFactory.lineJoin(org.maplibre.android.style.layers.Property.LINE_JOIN_ROUND)));
                    st.addSource(new org.maplibre.android.style.sources.GeoJsonSource("pts"));
                    st.addLayer(new org.maplibre.android.style.layers.CircleLayer("pts", "pts").withProperties(
                            org.maplibre.android.style.layers.PropertyFactory.circleRadius(9f),
                            org.maplibre.android.style.layers.PropertyFactory.circleStrokeWidth(3f),
                            org.maplibre.android.style.layers.PropertyFactory.circleStrokeColor(Color.WHITE),
                            org.maplibre.android.style.layers.PropertyFactory.circleOpacity(
                                    org.maplibre.android.style.expressions.Expression.match(org.maplibre.android.style.expressions.Expression.get("k"),
                                            org.maplibre.android.style.expressions.Expression.literal(1f),
                                            org.maplibre.android.style.expressions.Expression.stop("none", 0f))),
                            org.maplibre.android.style.layers.PropertyFactory.circleStrokeOpacity(
                                    org.maplibre.android.style.expressions.Expression.match(org.maplibre.android.style.expressions.Expression.get("k"),
                                            org.maplibre.android.style.expressions.Expression.literal(1f),
                                            org.maplibre.android.style.expressions.Expression.stop("none", 0f))),
                            org.maplibre.android.style.layers.PropertyFactory.circleColor(
                                    org.maplibre.android.style.expressions.Expression.match(
                                            org.maplibre.android.style.expressions.Expression.get("k"),
                                            org.maplibre.android.style.expressions.Expression.color(RED),
                                            org.maplibre.android.style.expressions.Expression.stop("me", org.maplibre.android.style.expressions.Expression.color(ACCENT))))));
                } catch (Exception e) { L.i("Map screen: " + e.getMessage()); }
                draw[0].run(); fit[0].run();
            });
            m.addOnMapLongClickListener(ll -> {
                pos[0] = ll.getLatitude(); pos[1] = ll.getLongitude();
                if (pname[0] == null) pname[0] = null;
                Fx.buzz(mv);
                L.i("Map: pin moved by hand");
                showSheet[0].run(); planIt[0].run(); draw[0].run();
                return true;
            });
            if (!Double.isNaN(pos[0])) planIt[0].run();
        });

        // while riding, keep the sheet and your position fresh
        final Runnable tickR = new Runnable() {
            @Override public void run() {
                if (!d.isShowing()) return;
                if (Double.isNaN(pos[0])) { showSheet[0].run(); draw[0].run(); }
                h.postDelayed(this, 2000);
            }
        };
        d.setContentView(root);
        d.setOnDismissListener(x -> { h.removeCallbacks(tickR); try { mv.onPause(); mv.onStop(); mv.onDestroy(); } catch (Exception ignored) {} });
        d.show();
        h.postDelayed(tickR, 2000);
    }

    private interface Picked { void pick(int k); }

    private View resultRow(Nav.Place p, int k, Picked cb) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.VERTICAL);
        r.setPadding(dp(10), dp(9), dp(10), dp(9));
        GradientDrawable rb = new GradientDrawable(); rb.setColor(CELL); rb.setCornerRadius(dp(14));
        r.setBackground(rb);
        r.addView(text(p.name, 16, true, TXT));
        String sub = p.area.replace("\n", "  ·  ") + (p.distM >= 0 ? "  ·  " + Nav.fmtDist((int) p.distM) : "");
        if (!sub.trim().isEmpty()) r.addView(text(sub, 12, false, DIM));
        r.setOnClickListener(v -> cb.pick(k));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2); lp.topMargin = dp(6);
        r.setLayoutParams(lp);
        return r;
    }

    private static String pinsJson(double[] pos, double[] me) {
        StringBuilder g = new StringBuilder("{\"type\":\"FeatureCollection\",\"features\":[");
        g.append(String.format(java.util.Locale.US, "{\"type\":\"Feature\",\"properties\":{\"k\":\"dest\"},\"geometry\":{\"type\":\"Point\",\"coordinates\":[%f,%f]}}", pos[1], pos[0]));
        if (me != null) g.append(String.format(java.util.Locale.US, ",{\"type\":\"Feature\",\"properties\":{\"k\":\"me\"},\"geometry\":{\"type\":\"Point\",\"coordinates\":[%f,%f]}}", me[1], me[0]));
        return g.append("]}").toString();
    }

    /** Pick a slot (Home, Place 2..4) and a name, then save. */
    private void askSaveSlot(double lat, double lon, String suggested) {
        String[] items = new String[Places.SLOTS];
        for (int i = 0; i < Places.SLOTS; i++) {
            Places.P x = Places.get(this, i);
            items[i] = (i == 0 ? "Home" : "Slot " + (i + 1)) + (x.set ? "  (replace " + x.name + ")" : "  (empty)");
        }
        new AlertDialog.Builder(this).setTitle("Save as").setItems(items, (d, w) -> {
            if (w == 0) { Places.save(this, 0, "Home", lat, lon); toast("Saved as Home"); refresh(); return; }
            EditText e = new EditText(this);
            e.setSingleLine(true);
            e.setText(suggested == null ? "" : suggested);
            e.setHint("Name, for example Office");
            LinearLayout box = new LinearLayout(this); box.setPadding(dp(20), dp(8), dp(20), 0);
            box.addView(e, new LinearLayout.LayoutParams(-1, -2));
            new AlertDialog.Builder(this).setTitle("Name this place").setView(box)
                    .setPositiveButton("Save", (d2, w2) -> { Places.save(this, w, e.getText().toString(), lat, lon); toast("Saved"); refresh(); })
                    .setNegativeButton("Cancel", null).show();
        }).setNegativeButton("Cancel", null).show();
    }

    /** Rebuilds the one tap place buttons (Dash) and the list in Settings, only when something changed. */
    private void fillPlaces() {
        StringBuilder sig = new StringBuilder();
        Places.P[] all = new Places.P[Places.SLOTS];
        for (int i = 0; i < Places.SLOTS; i++) { all[i] = Places.get(this, i); sig.append(all[i].set).append(all[i].name).append(all[i].lat).append('|'); }
        if (sig.toString().equals(placeSig)) return;
        placeSig = sig.toString();
        placeRow.removeAllViews();
        for (Places.P x : all) {
            if (!x.set) continue;
            Button b = chip((x.slot == 0 ? "⌂ " : "★ ") + x.name, v -> {
                if (Nav.active()) { toast("End the current route first"); return; }
                Nav.go(x.name, x.lat, x.lon); toast("Route to " + x.name); refresh();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2); lp.rightMargin = dp(6);
            b.setPadding(dp(14), 0, dp(14), 0);
            placeRow.addView(b, lp);
        }
        ((View) placeRow.getParent()).setVisibility(placeRow.getChildCount() > 0 ? View.VISIBLE : View.GONE);
        placesBox.removeAllViews();
        for (Places.P x : all) {
            FrameLayout wrap = new FrameLayout(this);
            LinearLayout.LayoutParams wl = new LinearLayout.LayoutParams(-1, -2); wl.topMargin = dp(6);
            placesBox.addView(wrap, wl);
            Fx.SwipeUnder under = new Fx.SwipeUnder(this, "Remove", "Rename");
            if (x.set) wrap.addView(under, new FrameLayout.LayoutParams(-1, -1));
            LinearLayout r = new LinearLayout(this);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(dp(12), dp(8), dp(8), dp(8));
            GradientDrawable rb = new GradientDrawable(); rb.setColor(CELL); rb.setCornerRadius(dp(14)); r.setBackground(rb);
            wrap.addView(r, new FrameLayout.LayoutParams(-1, -2));
            TextView t = text((x.slot == 0 ? "⌂ Home" : "★ Slot " + (x.slot + 1)) + ": " + (x.set ? x.name : "empty"), 14, x.set, x.set ? TXT : DIM);
            r.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
            if (x.slot > 0) r.addView(text("≡", 20, true, DIM)); // drag handle hint
            if (!x.set) continue;
            final Runnable rename = () -> {
                EditText e = new EditText(this); e.setSingleLine(true); e.setText(x.name);
                LinearLayout box = new LinearLayout(this); box.setPadding(dp(20), dp(8), dp(20), 0);
                box.addView(e, new LinearLayout.LayoutParams(-1, -2));
                new AlertDialog.Builder(this).setTitle("Rename").setView(box)
                        .setPositiveButton("Save", (d, w) -> { Places.rename(this, x.slot, e.getText().toString()); placeSig = ""; refresh(); })
                        .setNegativeButton("Cancel", null).show();
            };
            View.OnTouchListener sw = Fx.swipe(r, under, () -> toast(x.slot == 0 ? "Swipe left, then tap Remove. Swipe right to rename." : "Swipe left, then tap Remove. Swipe right to rename. Long press and drag to reorder."), left -> {
                if (left) {
                    Fx.collapse(wrap, true, () -> {
                        Places.clear(this, x.slot);
                        placeSig = ""; refresh();
                        toast(x.name + " removed", "Undo", () -> { Places.save(this, x.slot, x.name, x.lat, x.lon); placeSig = ""; refresh(); });
                    });
                } else { r.animate().translationX(0).setDuration(200).start(); under.setAlpha(0); rename.run(); }
            });
            if (x.slot > 0) dragLift(wrap, r, x.slot, sw);
        }
        placesBox.addView(text("Swipe a place left, then tap Remove (with Undo). Swipe right to rename. Long press a ★ place and drag it up or down to reorder.", 12, false, DIM));
    }

    /** Long press lifts a saved place (a little bigger, with a shadow); drag it up or down and let go to swap slots. */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private void dragLift(View wrap, View row, int slot, View.OnTouchListener swipe) {
        final float[] y0 = {0};
        final boolean[] lifted = {false};
        final Runnable lift = () -> {
            lifted[0] = true;
            Fx.buzz(row);
            row.setTranslationX(0);
            wrap.bringToFront();
            wrap.animate().scaleX(1.03f).scaleY(1.03f).translationZ(dp(10)).setDuration(150).start();
        };
        android.view.GestureDetector gd = new android.view.GestureDetector(this, new android.view.GestureDetector.SimpleOnGestureListener() {
            @Override public void onLongPress(android.view.MotionEvent e) { y0[0] = e.getRawY(); lift.run(); }
        });
        row.setOnTouchListener((v, e) -> {
            gd.onTouchEvent(e);
            if (!lifted[0]) return swipe.onTouch(v, e);
            v.getParent().requestDisallowInterceptTouchEvent(true);
            int act = e.getActionMasked();
            if (act == android.view.MotionEvent.ACTION_MOVE) { wrap.setTranslationY(e.getRawY() - y0[0]); return true; }
            if (act == android.view.MotionEvent.ACTION_UP || act == android.view.MotionEvent.ACTION_CANCEL) {
                lifted[0] = false;
                v.setPressed(false);
                float dy = wrap.getTranslationY();
                int step = Math.round(dy / Math.max(1, wrap.getHeight() + dp(6)));
                int target = Math.max(1, Math.min(Places.SLOTS - 1, slot + step));
                wrap.animate().scaleX(1f).scaleY(1f).translationZ(0).translationY(0).setDuration(180).withEndAction(() -> {
                    if (target != slot) { Places.swap(this, slot, target); placeSig = ""; refresh(); toast("Moved to slot " + (target + 1)); }
                }).start();
            }
            return true;
        });
    }

    /** The inline search: it grows out of the Search chip, shows grey rows while it looks, then the places. */
    private void buildSearchBox(LinearLayout parent) {
        searchBox = new LinearLayout(this);
        searchBox.setOrientation(LinearLayout.VERTICAL);
        searchBox.setVisibility(View.GONE);
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        searchField = new EditText(this);
        searchField.setHint("Shop, place, road or area");
        searchField.setSingleLine(true);
        searchField.setTextColor(TXT); searchField.setHintTextColor(DIM);
        searchField.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        GradientDrawable fb = new GradientDrawable(); fb.setColor(CELL); fb.setCornerRadius(dp(18));
        searchField.setBackground(fb);
        searchField.setPadding(dp(14), dp(10), dp(14), dp(10));
        searchField.setOnEditorActionListener((tv, id, ev) -> { runSearch(); return true; });
        top.addView(searchField, new LinearLayout.LayoutParams(0, -2, 1f));
        Button close = chip("✕", v -> closeSearch());
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(dp(48), dp(44)); cl.leftMargin = dp(6);
        top.addView(close, cl);
        searchBox.addView(top);
        searchResults = new LinearLayout(this);
        searchResults.setOrientation(LinearLayout.VERTICAL);
        searchResults.setPadding(dp(4), dp(6), dp(4), 0);
        searchBox.addView(searchResults);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2); lp.topMargin = dp(8);
        parent.addView(searchBox, lp);
    }

    private void openSearch() {
        if (searchBox.getVisibility() == View.VISIBLE) { searchField.requestFocus(); return; }
        searchResults.removeAllViews();
        searchBox.setVisibility(View.VISIBLE);
        if (Fx.on(this)) {
            searchBox.setPivotX(0); searchBox.setPivotY(0);
            searchBox.setScaleX(0.35f); searchBox.setAlpha(0f);
            searchBox.animate().scaleX(1f).alpha(1f).setDuration(260).setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
        }
        searchField.requestFocus();
        android.view.inputmethod.InputMethodManager im = getSystemService(android.view.inputmethod.InputMethodManager.class);
        searchField.postDelayed(() -> im.showSoftInput(searchField, 0), 120);
    }

    private void closeSearch() {
        android.view.inputmethod.InputMethodManager im = getSystemService(android.view.inputmethod.InputMethodManager.class);
        im.hideSoftInputFromWindow(searchField.getWindowToken(), 0);
        if (!Fx.on(this)) { searchBox.setVisibility(View.GONE); return; }
        searchBox.animate().scaleX(0.35f).alpha(0f).setDuration(200).withEndAction(() -> { searchBox.setVisibility(View.GONE); searchBox.setScaleX(1f); searchBox.setAlpha(1f); }).start();
    }

    private void runSearch() {
        String q = searchField.getText().toString().trim();
        if (q.isEmpty()) return;
        android.view.inputmethod.InputMethodManager im = getSystemService(android.view.inputmethod.InputMethodManager.class);
        im.hideSoftInputFromWindow(searchField.getWindowToken(), 0);
        searchResults.removeAllViews();
        searchResults.addView(Fx.skeleton(this, 3, CELL));
        new Thread(() -> {
            try {
                java.util.List<Nav.Place> res = Nav.search(q);
                h.post(() -> showResults(q, res));
            } catch (Exception x) {
                L.i("Nav: search failed (" + x.getMessage() + ")");
                h.post(() -> { searchResults.removeAllViews(); searchResults.addView(text("Search failed. Check mobile data.", 14, false, RED)); });
            }
        }).start();
    }

    private void showResults(String q, java.util.List<Nav.Place> res) {
        searchResults.removeAllViews();
        if (res.isEmpty()) {
            searchResults.addView(text("Nothing found for \"" + q + "\". Try fewer words, or share the place from Google Maps."
                    + (Nav.olaKey().isEmpty() ? " Adding an Ola Maps key in Settings finds far more Indian shops." : ""), 14, false, DIM));
            return;
        }
        for (int i = 0; i < res.size(); i++) {
            final int k = i;
            Nav.Place p = res.get(i);
            LinearLayout r = new LinearLayout(this);
            r.setOrientation(LinearLayout.VERTICAL);
            r.setPadding(dp(10), dp(9), dp(10), dp(9));
            GradientDrawable rb = new GradientDrawable(); rb.setColor(CELL); rb.setCornerRadius(dp(14));
            r.setBackground(rb);
            r.addView(text(p.name, 16, true, TXT));
            String sub = p.area.replace("\n", "  ·  ") + (p.distM >= 0 ? "  ·  " + Nav.fmtDist((int) p.distM) : "");
            if (!sub.trim().isEmpty()) r.addView(text(sub, 12, false, DIM));
            r.setOnClickListener(v -> { closeSearch(); preview(res, k); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2); lp.topMargin = dp(6);
            searchResults.addView(r, lp);
        }
        Fx.stagger(searchResults, 0);
    }

    private void askSearch() {
        EditText e = new EditText(this);
        e.setHint("Place, road or area");
        e.setSingleLine(true);
        LinearLayout box = new LinearLayout(this);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(e, new LinearLayout.LayoutParams(-1, -2));
        new AlertDialog.Builder(this).setTitle("Where to?").setView(box)
                .setPositiveButton("Search", (d, w) -> {
                    String q = e.getText().toString().trim();
                    if (q.isEmpty()) return;
                    toast("Searching...");
                    new Thread(() -> {
                        try {
                            java.util.List<Nav.Place> res = Nav.search(q);
                            h.post(() -> pickPlace(q, res));
                        } catch (Exception x) {
                            L.i("Nav: search failed (" + x.getMessage() + ")");
                            h.post(() -> toast("Search failed. Check mobile data."));
                        }
                    }).start();
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void pickPlace(String q, java.util.List<Nav.Place> res) {
        if (res.isEmpty()) { toast("Nothing found for \"" + q + "\". Try Google Maps and Share."); return; }
        String[] items = new String[res.size()];
        for (int i = 0; i < items.length; i++) {
            Nav.Place p = res.get(i);
            items[i] = p.label() + (p.distM >= 0 ? "  ·  " + Nav.fmtDist((int) p.distM) : "");
        }
        new AlertDialog.Builder(this).setTitle("Pick the place")
                .setItems(items, (d, w) -> preview(res, w))
                .setNegativeButton("Cancel", null).show();
    }

    @Override protected void onResume() {
        super.onResume();
        // The app is on screen now, so Android lets the running link use GPS. Upgrade it, and it keeps GPS after you lock the phone.
        if (link.active) {
            try { startForegroundService(new Intent(this, StreamService.class).setAction("gps")); } catch (Exception ignored) {}
        }
        if (aaMapCard != null) aaMapCard.sync(tab == 1);
    }

    @Override protected void onPause() {
        if (aaMapCard != null) aaMapCard.sync(false);
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (aaMapCard != null) aaMapCard.onDestroy();
        if (rideCal != null) rideCal.destroy();
        link.setListener(null);
        h.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private void openAaCrop() {
        if (aaMapCard != null) aaMapCard.setSuppressed(true);
        AaCropDialog.show(this, () -> {
            if (aaMapCard != null) aaMapCard.setSuppressed(false);
            refresh();
        });
    }

    private void tick() { refresh(); ticks++; if (tab == 0 && ticks % 15 == 0) fillRides(); h.postDelayed(this::tick, 1000); }

    private void refresh() {
        if (stateTitle == null) return;
        // Dash
        String t;
        switch (link.state) {
            case MIRRORING: t = "Mirroring"; break;
            case WIFI: t = "Joining WiFi"; break;
            case BLUETOOTH: t = "Connecting"; break;
            case SEARCHING: t = "Searching"; break;
            default: t = "Not connected";
        }
        stateTitle.setText(t);
        if (Guide.active()) {
            navTitle.setText("Google Maps guide");
            navDetail.setText(Guide.arrived ? "Arriving." :
                    (Guide.nextText.isEmpty() ? "Following Google Maps." : "Next: " + Guide.nextText)
                    + (Guide.nextM > 0 ? " in " + Nav.fmtDist(Guide.nextM) : "")
                    + "\n" + (Guide.remainM > 0 ? Nav.fmtDist(Guide.remainM) + " to go, " : "") + (Guide.etaMin > 0 ? "about " + Guide.etaMin + " min" : ""));
            navSearchBtn.setVisibility(View.GONE); navMapsBtn.setVisibility(View.VISIBLE); navStopBtn.setVisibility(View.GONE);
        } else if (Nav.active()) {
            navTitle.setText(Nav.destName);
            String d;
            if (Nav.arrived) d = "You have arrived.";
            else if (Nav.route == null) d = Nav.status;
            else d = "Next: " + Nav.nextText + " in " + Nav.fmtDist(Nav.nextM) + "\n" + Nav.fmtDist(Nav.remainM) + " to go, about " + Nav.etaMin + " min\nTap to see the route on the map";
            navDetail.setText(d);
            navSearchBtn.setVisibility(View.GONE); navMapsBtn.setVisibility(View.GONE); navStopBtn.setVisibility(View.VISIBLE);
        } else {
            navTitle.setText("Where to?");
            navDetail.setText("Tap here to open the map. For new places, share from Google Maps (Share, then RTX BuckBeak) or search.");
            navSearchBtn.setVisibility(View.VISIBLE); navMapsBtn.setVisibility(View.VISIBLE); navStopBtn.setVisibility(View.GONE);
        }
        stateTitle.setTextColor(link.state == Link.State.MIRRORING ? GOOD : TXT);
        stateDetail.setText(link.detail.isEmpty() ? (AutoConnect.enabled(this) ? "Auto connect is on. Just turn the bike on." : "Turn the bike on, then tap Connect.") : link.detail);
        connectBtn.setText(link.active ? "Stop" : "Connect");
        connectBtn.setTextColor(link.active ? Color.WHITE : ACCENT_TEXT);
        ((GradientDrawable) connectBtn.getBackground()).setColor(link.active ? RED : ACCENT);
        double odo = dl.odoEstimate();
        // Bike on: live values. Bike off: the last good values from before the ignition went off.
        boolean live = Bike.live();
        long snapT = prefs.getLong("snap_t", 0);
        if (live) asOfV.setText("Live from the bike");
        else if (snapT > 0) asOfV.setText("Bike off. Last values from " + new java.text.SimpleDateFormat("d MMM, h:mm a", java.util.Locale.ENGLISH).format(new java.util.Date(snapT)));
        else asOfV.setText("Turn the bike on once and the values stay here after you switch off.");
        int range = live && Bike.rangeKm > 0 ? Bike.rangeKm : (live ? -1 : prefs.getInt("snap_range", -1));
        int fuel = live && Bike.fuelPct > 0 ? Bike.fuelPct : (live ? -1 : prefs.getInt("snap_fuel", -1));
        double volts = live ? Bike.volts : prefs.getFloat("snap_volts", -1);
        int temp = live ? Bike.tempC() : prefs.getInt("snap_temp", -1);
        int kmpl = live && Bike.avgKmpl > 0 ? Bike.avgKmpl : prefs.getInt("snap_kmpl", -1);
        odoV.setText(odo < 0 ? "Turn bike on" : String.format(java.util.Locale.US, "%.1f km", odo));
        rangeV.setText(range <= 0 ? "--" : range + " km");
        fuelV.setText(fuel <= 0 ? "--" : fuel + "%");
        battV.setText(volts <= 0 ? "--" : Bike.n(volts, 1) + " V");
        tempV.setText(temp <= 0 ? "--" : temp + " °C");
        modeV.setText(Bike.modeName());
        double tf = Bike.tyrePsi(0), tr = Bike.tyrePsi(1);
        boolean tLive = tf > 0 || tr > 0;
        if (tf <= 0) tf = prefs.getFloat("snap_tf", -1);
        if (tr <= 0) tr = prefs.getFloat("snap_tr", -1);
        tyreV.setText(tyreText(tf, tr));
        float tLow = prefs.getFloat("tyre_low_psi", Alerts.TYRE_LOW_PSI);
        tyreV.setTextColor((tf > 0 && tf < tLow) || (tr > 0 && tr < tLow) ? RED : tLive ? TXT : DIM);
        if (pulse != null) pulse.setVitals(
                fuel > 0 ? fuel : 0,
                (int) Math.round(tf > 0 ? tf : 999), (int) Math.round(tr > 0 ? tr : 999), Math.round(tLow),
                temp > 0 ? temp : 0, (float) (volts > 0 ? volts : 0), range > 0 ? range : 0);
        if (odoRoll != null) odoRoll.setText(odo < 0 ? "-- km" : String.format(java.util.Locale.US, "%.1f km", odo));
        if (tyreInfo != null) tyreInfo.setText(String.format(java.util.Locale.US, "Low pressure alert below %.0f psi. Tap to change.", tLow)
                + tyreDetail(0, "Front") + tyreDetail(1, "Rear"));
        kmplV.setText(kmpl <= 0 ? "--" : kmpl + " km/L");
        int vc = live ? TXT : DIM;
        for (TextView tv : new TextView[]{rangeV, fuelV, battV, tempV, kmplV}) tv.setTextColor(vc);
        tempV.setTextColor(live && temp >= prefs.getInt("temp_limit", 110) ? RED : vc);

        // Warnings
        java.util.List<Alerts.A> al = Alerts.now(this);
        StringBuilder asg = new StringBuilder();
        for (Alerts.A a : al) asg.append(a.key).append(a.urgent).append('|');
        if (!asg.toString().equals(alertSig)) {
            java.util.Set<String> before = new java.util.HashSet<>(java.util.Arrays.asList(alertSig.split("\\|")));
            alertSig = asg.toString();
            alertList.removeAllViews();
            long d = 0;
            for (Alerts.A a : al) {
                TextView at = text((a.urgent ? "⚠ " : "• ") + a.text, 15, a.urgent, a.urgent ? Color.rgb(255, 120, 120) : TXT);
                at.setPadding(0, dp(3), 0, dp(3));
                at.setTag(a.key);
                alertList.addView(at);
                if (!before.contains(a.key + a.urgent)) { Fx.appear(at, d); d += 80; }
            }
            boolean show = !al.isEmpty();
            if (show && alertCard.getVisibility() != View.VISIBLE) Fx.appear(alertCard, 0);
            alertCard.setVisibility(show ? View.VISIBLE : View.GONE);
        } else {
            // same alerts: refresh the numbers in place (range, psi...) without animating
            for (int i = 0; i < al.size() && i < alertList.getChildCount(); i++) {
                Alerts.A a = al.get(i);
                ((TextView) alertList.getChildAt(i)).setText((a.urgent ? "⚠ " : "• ") + a.text);
            }
        }
        fillPlaces();
        float sAt = prefs.getFloat("service_at", 0);
        serviceInfo.setText(sAt <= 0 ? "Not set. Enter the ODO reading for your next service, and Dash reminds you 300 km before."
                : String.format(java.util.Locale.US, "Next service at %.0f km%s", sAt, odo > 0 ? String.format(java.util.Locale.US, " (%.0f km to go)", sAt - odo) : ""));
        double tk = ticks % 10 == 0 || tankV.getText().length() == 0 ? dl.lastTankKmpl() : Double.NaN;
        if (!Double.isNaN(tk)) tankV.setText(tk < 0 ? "--" : String.format(java.util.Locale.US, "%.1f km/L", tk));
        refreshRefuelDetails();

        // Rides
        if (tab == 0 || ticks % 10 == 0) {
            double[] tot = dl.rideTotals();
            totKm.setText(String.format(java.util.Locale.US, "%.1f km", tot[0] + dl.rideKmNow()));
            totInfo.setText((long) tot[1] + " trips     Best top: " + (int) tot[2] + " km/h");
        }
        chipOdo.setText(odo < 0 ? "ODO --" : String.format(java.util.Locale.US, "ODO %.1f km", odo));
        chipRange.setText("Range " + (range <= 0 ? "--" : range + " km"));
        chipKmpl.setText(kmpl <= 0 ? "-- km/L" : kmpl + " km/L");
        chipFuel.setText("Fuel " + (fuel <= 0 ? "--" : fuel + "%"));
        boolean f = Bike.fresh();
        vit[0].setText(f ? Bike.n(Bike.speedKmh) + " km/h" : "--");
        vit[1].setText(f ? Bike.n(Bike.rpm) : "--");
        vit[2].setText(f && Bike.throttlePct >= 0 ? Bike.throttlePct + "%" : "--");
        vit[3].setText(Bike.fuelPct < 0 ? "--" : Bike.fuelPct + "%");
        vit[4].setText(Bike.volts < 0 ? "--" : Bike.n(Bike.volts, 1) + " V");
        vit[5].setText(Bike.rangeKm <= 0 ? "--" : Bike.rangeKm + " km");
        vit[6].setText(Bike.tripKm < 0 ? "--" : Bike.n(Bike.tripKm, 1) + " km");
        vit[7].setText(Bike.tripMin < 0 ? "--" : (Bike.tripMin / 60) + "h " + (Bike.tripMin % 60) + "m");
        vit[8].setText(Bike.avgSpeedKmh < 0 ? "--" : Bike.avgSpeedKmh + " km/h");
        vit[9].setText(Bike.topSpeedKmh < 0 ? "--" : Bike.topSpeedKmh + " km/h");
        vit[10].setText(Bike.avgKmpl <= 0 ? "--" : Bike.avgKmpl + " km/L");
        vit[11].setText(String.format(java.util.Locale.US, "%.1f km", dl.rideKmNow()));
        vit[12].setText(f ? Bike.gearName() : "--");
        vit[13].setText(tyreText(Bike.tyrePsi(0), Bike.tyrePsi(1)));

        // Parked
        long pt = prefs.getLong("park_t", 0);
        parkInfo.setText(pt == 0 ? "No spot saved yet." :
                "Saved " + new java.text.SimpleDateFormat("d MMM, h:mm a", java.util.Locale.ENGLISH).format(new java.util.Date(pt)));

        // Settings
        String mac = AutoConnect.pairedMac(this);
        boolean on = prefs.getBoolean("auto", true);
        autoInfo.setText(mac == null ? "Not set up. Turn the bike on, tap Pair bike, and pick your bike in the Android dialog."
                : (on ? "On. The app starts by itself when your bike turns on." : "Paired but switched off."));
        autoBtn.setText(on ? "Auto connect: ON" : "Auto connect: OFF");
        autoBtn.setEnabled(mac != null);
        boolean bg = checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED;
        bgGpsInfo.setText(bg ? "GPS works when the app starts by itself. ✓"
                : "When the app starts by itself, Android blocks GPS unless location is set to \"Allow all the time\". Without it the map waits until you open the app.");
        bgGpsBtn.setVisibility(bg ? View.GONE : View.VISIBLE);
        if (fps9 != null) {
            int fpsPref = prefs.getInt("fps", 9);
            boolean fell = prefs.getBoolean("fps_fell_back", false);
            styleChip(fps9, fpsPref < 15 || fell); styleChip(fps15, fpsPref >= 15 && !fell);
            fpsInfo.setText(fell ? "15 fps was too much for the cluster on " + new java.text.SimpleDateFormat("d MMM, h:mm a", java.util.Locale.ENGLISH).format(new java.util.Date(prefs.getLong("fps_fell_back_t", 0))) + ", so it went back to 9. Tap 15 to try again."
                    : fpsPref >= 15 ? "15 fps: smoother, a little more battery. If the cluster struggles, the app switches back to 9 by itself." : "9 fps: tested on many rides with the screen off.");
            String k = Nav.olaKeyStored();
            int used = Nav.olaCallsThisMonth();
            olaInfo.setText(k.isEmpty() ? "No key yet: free OpenStreetMap search and routing only." : "Key saved (ending " + k.substring(Math.max(0, k.length() - 4)) + "). Ola Maps is used first for search and traffic aware routes.\n"
                    + String.format(java.util.Locale.US, "This month: %,d of 80,000 calls", used) + (Nav.olaCapped() ? ". Limit reached, using the free services until the 1st." : " (the app stops at 80,000 so you never pass the free 100,000)."));
            olaInfo.setTextColor(k.isEmpty() ? DIM : GOOD);
            mirrorInfo.setText(Mirror.active() ? "Mirroring the phone screen now." : "Off. Our own map is on the cluster.");
            mirrorInfo.setTextColor(Mirror.active() ? GOOD : DIM);
            mirrorBtn.setText(Mirror.active() ? "Stop mirroring" : "Start mirroring");
            if (aaInfo != null) {
                float[] cr = AaReceiver.loadCrop(this);
                int dNow = AaReceiver.dpi(this);
                String cropTxt = AaReceiver.isDefaultCrop(cr) ? "Default crop"
                        : String.format(java.util.Locale.US, "Custom crop (%d×%d)", Math.round(cr[2] * AaReceiver.VIDEO_W), Math.round(cr[3] * AaReceiver.VIDEO_H));
                aaInfo.setText(AaReceiver.summary() + "\nCrop: " + cropTxt + " · " + dNow + " dpi");
                aaInfo.setTextColor(AaReceiver.running ? GOOD : DIM);
                for (int i = 0; i < AA_DPIS.length; i++) {
                    if (aaDpiBtns[i] != null) styleChip(aaDpiBtns[i], AA_DPIS[i] == dNow);
                }
            }
            if (aaBtn != null) aaBtn.setText(AaReceiver.running ? "Stop AA test" : "Start AA test");
            if (aaMapCard != null) aaMapCard.sync(tab == 1);
            boolean aaOn = AaReceiver.enabled(this);
            boolean dataOnlyOn = prefs.getBoolean("data_only", false);
            if (clusterModeBtns[0] != null) {
                styleChip(clusterModeBtns[0], aaOn && !dataOnlyOn);
                styleChip(clusterModeBtns[1], !aaOn && !dataOnlyOn);
                styleChip(clusterModeBtns[2], dataOnlyOn);
            }
            if (aaControlsBox != null) aaControlsBox.setVisibility(aaOn && !dataOnlyOn ? View.VISIBLE : View.GONE);
            if (mapNavCard != null) mapNavCard.setVisibility(aaOn ? View.GONE : View.VISIBLE);
            pocketBtn.setVisibility(PocketLock.allowed(this) ? View.GONE : View.VISIBLE);
            boolean gm = prefs.getBoolean("guide_mode", false);
            styleChip(navSrcBtns[0], !gm); styleChip(navSrcBtns[1], gm);
            guideInfo.setText(!gm ? "BuckBeak routing. Tap Where to? to search and set a route."
                    : Guide.active() ? "Google Maps is guiding. Its turns and ETA are on the cluster." + (prefs.getBoolean("data_only", false) ? " (Data only: our map is off.)" : "")
                    : (MediaWatch.enabled(this) ? "Google Maps guide is on. Start navigation in Google Maps; its guidance will appear here." : "Turn on notification access first (Calls and music card)."));
            guideInfo.setTextColor(Guide.active() ? GOOD : (gm ? ACCENT_HI : DIM));
        }
        String th = prefs.getString("theme", "bike");
        for (int i = 0; i < 4; i++) styleChip(themeBtns[i], themes[i].equals(th));
        String lkNow = ClusterStyle.look(this);
        for (int i = 0; i < lookBtns.length; i++) if (lookBtns[i] != null) styleChip(lookBtns[i], ClusterStyle.LOOK_IDS[i].equals(lkNow));
        if (tab == 2 && (ticks % 10 == 0 || dataInfo.getText().length() == 0))
            dataInfo.setText(dl.count("samples") + " samples, " + dl.count("rides") + " rides and " + dl.count("frames") + " raw frames saved on this phone.");
        if (logScroll.getVisibility() == View.VISIBLE) logView.setText(L.all());
        if (tab == 2) {
            btnStatus.setText(ButtonTest.status);
            callsInfo.setText("Phone access: " + (Calls.phoneAllowed(this) ? "allowed" : "not yet") + "\nNotification access (song names, WhatsApp calls): " + (MediaWatch.enabled(this) ? "on" : "off"));
            tempInfo.setText(Bike.tempRaw > 0 ? "Bike sends " + Bike.tempRaw + ", app shows " + Bike.tempC() + " °C (offset " + Bike.tempOffset + "). If your dash differs, tap below and type the dash number."
                    : "Turn the bike on, then compare the app's engine temp with your dash. Offset now " + Bike.tempOffset + ".");
            java.util.List<String> ev = ButtonTest.events();
            btnEvents.setText(ev.isEmpty() ? "No button presses seen yet." : android.text.TextUtils.join("\n", ev.subList(0, Math.min(12, ev.size()))));
        }
    }

    /** Shares the saved log of the last 3 days as one text file (falls back to this session's text). */
    private void shareLog(Button b) {
        Fx.busy(b, "Saving...");
        dl.saveLogFile((uri, msg) -> h.post(() -> {
            Fx.done(b, true, uri != null ? "Saved" : "This session");
            Intent i = new Intent(Intent.ACTION_SEND);
            i.putExtra(Intent.EXTRA_SUBJECT, "RTX BuckBeak log");
            if (uri != null) {
                i.setType("text/plain");
                i.putExtra(Intent.EXTRA_STREAM, uri);
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                toast(msg);
            } else {
                String all = L.all();
                if (all.length() > 400_000) all = all.substring(all.length() - 400_000);
                i.setType("text/plain");
                i.putExtra(Intent.EXTRA_TEXT, all);
            }
            startActivity(Intent.createChooser(i, "Share log"));
        }));
    }

    private static String tyreText(double f, double r) {
        if (f <= 0 && r <= 0) return "--";
        return (f > 0 ? String.format(java.util.Locale.US, "%.1f", f) : "--") + " / " + (r > 0 ? String.format(java.util.Locale.US, "%.1f", r) : "--") + " psi";
    }

    private static String tyreDetail(int i, String name) {
        if (Bike.tyrePsi(i) <= 0) return "";
        StringBuilder b = new StringBuilder("\n" + name + ": " + String.format(java.util.Locale.US, "%.1f psi (%d kPa)", Bike.tyrePsi(i), Bike.tyreKpa[i]));
        if (Bike.tyreTempC[i] > -999) b.append(", ").append(Bike.tyreTempC[i]).append(" °C");
        if (Bike.tyreBattV[i] > 0) b.append(String.format(java.util.Locale.US, ", sensor battery %.1f V", Bike.tyreBattV[i]));
        return b.toString();
    }

    private interface Num { void got(double n); }

    private void askNumber(String title, String hint, Num cb) { askNumber(title, hint, cb, false); }

    private void askNumber(String title, String hint, Num cb, boolean optional) {
        EditText e = new EditText(this);
        e.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        e.setHint(optional ? "Leave empty if unknown" : "");
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        TextView hv = new TextView(this); hv.setText(hint);
        box.addView(hv); box.addView(e);
        new AlertDialog.Builder(this).setTitle(title).setView(box)
                .setPositiveButton("Save", (d, w) -> {
                    String s = e.getText().toString().trim();
                    if (s.isEmpty()) { if (optional) cb.got(-1); return; }
                    try { cb.got(Double.parseDouble(s)); } catch (NumberFormatException x) { toast("Numbers only"); }
                })
                .setNegativeButton("Cancel", null).show();
    }

    // ---- small UI helpers ----
    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private TextView text(String s, int sp, boolean bold, int color) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(sp); t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private TextView section(String s) {
        TextView t = text(s, 13, true, DIM);
        t.setLetterSpacing(0.08f);
        t.setPadding(dp(4), dp(22), 0, 0);
        return t;
    }

    /** Turn a typed destination into lat/lon: accepts "lat,lng" directly, else geocodes the name. */
    private double[] resolveDest(String q) {
        try {
            if (q.contains(",")) {
                String[] p = q.split(",");
                if (p.length == 2) {
                    double la = Double.parseDouble(p[0].trim()), lo = Double.parseDouble(p[1].trim());
                    if (la >= -90 && la <= 90 && lo >= -180 && lo <= 180) return new double[]{la, lo};
                }
            }
        } catch (Exception ignored) {}
        try {
            java.util.List<android.location.Address> r = new android.location.Geocoder(this).getFromLocationName(q, 1);
            if (r != null && !r.isEmpty()) return new double[]{r.get(0).getLatitude(), r.get(0).getLongitude()};
        } catch (Exception ignored) {}
        return null;
    }

    private LinearLayout card(LinearLayout parent) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(16), dp(14), dp(16), dp(14));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CARD); bg.setCornerRadius(dp(20));
        bg.setStroke(dp(1), Color.rgb(38, 42, 50));
        c.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(14);
        parent.addView(c, lp);
        return c;
    }

    private GridLayout grid(LinearLayout parent) {
        GridLayout g = new GridLayout(this);
        g.setColumnCount(parent == null ? 3 : 2);
        parent.addView(g);
        return g;
    }

    private TextView cell(GridLayout g, int i, String name) {
        int cols = g.getColumnCount();
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setPadding(dp(12), dp(10), dp(12), dp(10));
        GradientDrawable bg = new GradientDrawable(); bg.setColor(CELL); bg.setCornerRadius(dp(14));
        cell.setBackground(bg);
        cell.addView(text(name, 12, false, DIM));
        TextView v = new Fx.Odo(this);
        v.setText("--"); v.setTextSize(20); v.setTextColor(TXT); v.setTypeface(Typeface.DEFAULT_BOLD);
        cell.addView(v);
        GridLayout.LayoutParams lp = new GridLayout.LayoutParams(GridLayout.spec(i / cols), GridLayout.spec(i % cols, 1f));
        lp.width = 0;
        lp.setMargins(dp(4), dp(4), dp(4), dp(4));
        g.addView(cell, lp);
        return v;
    }

    private TextView pill(LinearLayout parent) {
        TextView t = text("", 14, true, Color.WHITE);
        t.setPadding(dp(12), dp(6), dp(12), dp(6));
        GradientDrawable bg = new GradientDrawable(); bg.setColor(0x33000000); bg.setCornerRadius(dp(16));
        t.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.rightMargin = dp(8);
        parent.addView(t, lp);
        return t;
    }

    private LinearLayout row(LinearLayout parent) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setPadding(0, dp(8), 0, 0);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setClipChildren(false); r.setClipToPadding(false);
        parent.addView(r, new LinearLayout.LayoutParams(-1, -2));
        return r;
    }

    private LinearLayout.LayoutParams weight() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.setMargins(dp(3), 0, dp(3), 0);
        return lp;
    }

    private Button bigButton(String s, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s); b.setAllCaps(false); b.setTextSize(18); b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(ACCENT_TEXT);
        GradientDrawable bg = new GradientDrawable(); bg.setColor(ACCENT); bg.setCornerRadius(dp(28));
        b.setBackground(bg);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(56));
        lp.topMargin = dp(12);
        b.setLayoutParams(lp);
        trackedBigButtons.add(b);
        return b;
    }

    private Button chip(String s, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s); b.setAllCaps(false); b.setTextSize(13);
        // one line, same height everywhere; long names shrink to fit instead of wrapping and clipping
        b.setSingleLine(true); b.setMaxLines(1);
        b.setPadding(dp(8), 0, dp(8), 0);
        b.setMinHeight(dp(46)); b.setMinimumHeight(dp(46));
        b.setAutoSizeTextTypeUniformWithConfiguration(9, 13, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        b.setOnClickListener(l);
        styleChip(b, false);
        return b;
    }

    private void styleChip(Button b, boolean selected) {
        b.setTag(selected);
        trackedChips.add(b);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(selected ? ACCENT : CHIP); bg.setCornerRadius(dp(18));
        if (selected && ACCENT == Color.rgb(62, 71, 86)) bg.setStroke(dp(1), Color.rgb(120, 134, 156));
        b.setBackground(bg);
        b.setTextColor(selected ? ACCENT_TEXT : TXT);
    }

    private CheckBox check(String label, String key) {
        CheckBox c = new CheckBox(this); c.setText(label); c.setTextColor(TXT);
        c.setChecked(prefs.getBoolean(key, true));
        c.setOnCheckedChangeListener((x, on) -> prefs.edit().putBoolean(key, on).apply());
        return c;
    }

    private EditText num(int v) {
        EditText e = new EditText(this);
        e.setInputType(InputType.TYPE_CLASS_NUMBER);
        e.setText(String.valueOf(v)); e.setTextColor(TXT); e.setGravity(Gravity.CENTER);
        return e;
    }

    private LinearLayout labelled(String label, View v) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.addView(text(label, 11, false, DIM));
        l.addView(v, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));
        return l;
    }

    private void toast(String s) {
        if (toasts != null) toasts.show(s); else Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    private void toast(String s, String action, Runnable act) { if (toasts != null) toasts.show(s, action, act); else toast(s); }

    /** A chip that only acts when held about 1.2 s, with the soft red fill. A plain tap explains itself. */
    private Fx.HoldButton holdChip(String label, Runnable act) {
        Fx.HoldButton b = new Fx.HoldButton(this);
        b.setText(label); b.setAllCaps(false); b.setTextSize(13);
        styleChip(b, false);
        b.setTextColor(Color.rgb(255, 150, 150));
        b.setOnConfirm(act);
        b.setHint(() -> toast("Keep holding until the red fills the button"));
        return b;
    }

    private static final String[] MONTHS_SHORT = {"Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"};

    private String birthdayLabel() {
        int d = prefs.getInt("bday_day", 0);
        int m = prefs.getInt("bday_month", 0);
        if (d >= 1 && d <= 31 && m >= 1 && m <= 12) {
            return "Birthday on cluster: " + d + " " + MONTHS_SHORT[m - 1];
        }
        return "Birthday on cluster: Not set";
    }

    private void pickBirthday(Runnable onSaved) {
        int curD = prefs.getInt("bday_day", 1);
        int curM = prefs.getInt("bday_month", 1);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER);
        box.setPadding(dp(16), dp(8), dp(16), dp(8));

        android.widget.NumberPicker dayP = new android.widget.NumberPicker(this);
        dayP.setMinValue(1);
        dayP.setMaxValue(31);
        dayP.setValue(Math.max(1, Math.min(31, curD)));

        android.widget.NumberPicker monP = new android.widget.NumberPicker(this);
        monP.setMinValue(1);
        monP.setMaxValue(12);
        monP.setDisplayedValues(MONTHS_SHORT);
        monP.setValue(Math.max(1, Math.min(12, curM)));

        box.addView(dayP);
        View sp = new View(this);
        box.addView(sp, new LinearLayout.LayoutParams(dp(20), 1));
        box.addView(monP);

        new AlertDialog.Builder(this)
                .setTitle("Birthday for cluster greeting")
                .setMessage("Your cluster uses this date to wish you Happy Birthday on the dash. If left blank it will wish you on my birthday.")
                .setView(box)
                .setPositiveButton("Save", (dlg, w) -> {
                    prefs.edit().putInt("bday_day", dayP.getValue()).putInt("bday_month", monP.getValue()).apply();
                    toast("Saved! Applies on the next bike connect.");
                    if (onSaved != null) onSaved.run();
                })
                .setNeutralButton("Clear", (dlg, w) -> {
                    prefs.edit().remove("bday_day").remove("bday_month").apply();
                    toast("Cleared — cluster will wish you on my birthday!");
                    if (onSaved != null) onSaved.run();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        if (code == 7) { Calls.init(this); refresh(); }
    }
}
