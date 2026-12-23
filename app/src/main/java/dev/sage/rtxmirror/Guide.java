package dev.sage.rtxmirror;

import android.app.Notification;
import android.content.Context;
import android.os.Bundle;
import android.service.notification.StatusBarNotification;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Google Maps guide mode (v0.38): instead of our own routing, read Google Maps' live navigation notification
 * (next turn, distance, ETA) and show it on the cluster, over our own screen off map. This gives Google's two
 * wheeler route, traffic ETA and spoken directions with the phone locked, using only notification access.
 * Nothing is sent anywhere; the notification is read on the phone and drawn on the cluster.
 */
public final class Guide {
    private Guide() {}

    public static volatile boolean seen = false;
    private static volatile String lastRaw = "", lastShown = "";
    public static volatile int code = 87, nextM = 0, remainM = 0, etaMin = 0;
    public static volatile String nextText = "", dest = "";
    public static volatile boolean arrived = false;
    private static volatile long lastMs = 0;

    private static final long FRESH_MS = 15_000;

    public static boolean on(Context c) {
        return c != null && c.getSharedPreferences("p", Context.MODE_PRIVATE).getBoolean("guide_mode", false);
    }

    /** True when guide mode is on and Google Maps is actively navigating (a fresh notification). */
    public static boolean active() {
        Context a = RtxApp.ctx;
        return a != null && on(a) && seen && System.currentTimeMillis() - lastMs < FRESH_MS;
    }

    static boolean isNavPackage(String pkg) {
        return pkg != null && (pkg.equals("com.google.android.apps.maps") || pkg.startsWith("com.google.android.apps.mapslite"));
    }

    private static final Pattern DIST = Pattern.compile("(\\d+(?:[.,]\\d+)?)\\s*(km|m|mi|ft|miles|meters|metres)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern HRMIN = Pattern.compile("(?:(\\d+)\\s*h(?:r|ou?r?s?)?)?\\s*(?:(\\d+)\\s*min)", Pattern.CASE_INSENSITIVE);
    private static final Pattern HONLY = Pattern.compile("(\\d+)\\s*h(?:r|our)?s?\\b", Pattern.CASE_INSENSITIVE);

    /** Called for every Google Maps notification while guide mode is on. */
    static void onNotification(StatusBarNotification sbn) {
        try {
            Notification n = sbn.getNotification();
            if (n == null) return;
            boolean nav = "navigation".equals(n.category) || sbn.isOngoing();
            Bundle ex = n.extras;
            if (ex == null) return;
            String title = str(ex.getCharSequence(Notification.EXTRA_TITLE));
            String text = str(ex.getCharSequence(Notification.EXTRA_TEXT));
            String sub = str(ex.getCharSequence(Notification.EXTRA_SUB_TEXT));
            String big = str(ex.getCharSequence(Notification.EXTRA_BIG_TEXT));
            String info = str(ex.getCharSequence(Notification.EXTRA_INFO_TEXT));
            // Google Maps' driving notification often puts its text in a custom layout, not the standard fields.
            // If the standard fields are empty, pull any text out of its RemoteViews.
            if (title.isEmpty() && text.isEmpty() && sub.isEmpty() && big.isEmpty()) {
                String rv = fromViews(n);
                if (!rv.isEmpty()) { text = rv; }
            }
            String all = (title + " || " + text + " || " + sub + " || " + big + " || " + info);
            String raw = sbn.getPackageName() + " cat=" + n.category + " ongoing=" + sbn.isOngoing() + " | " + all;
            if (!raw.equals(lastRaw)) { lastRaw = raw; L.i("Guide: GMaps notif: " + (all.length() > 150 ? all.substring(0, 150) : all)); }
            if (!nav && !DIST.matcher(all).find()) return;

            String etaLine = pick(true, title, text, sub, big, info);
            String turnLine = pick(false, title, text, sub, big, info);

            int eta = minutesIn(etaLine.isEmpty() ? all : etaLine);
            int remain = (int) Math.round(distIn(etaLine));
            double nd = distIn(turnLine);
            String instr = clean(turnLine);

            String low = all.toLowerCase(Locale.ROOT);
            boolean arr = low.contains("arriv") || low.contains("you have reached")
                    || (instr.toLowerCase(Locale.ROOT).contains("destination") && nd <= 0);

            if (eta > 0) etaMin = eta;
            if (remain > 0) remainM = remain;
            if (nd >= 0) nextM = (int) Math.round(nd);
            if (!instr.isEmpty()) { nextText = instr; code = maneuver(instr); }
            arrived = arr;
            if (arr) { code = 34; nextM = 0; }
            dest = str(ex.getCharSequence(Notification.EXTRA_TITLE_BIG));
            seen = true;
            lastMs = System.currentTimeMillis();
            String shown = code + "|" + nextM + "|" + remainM + "|" + etaMin + "|" + nextText;
            if (!shown.equals(lastShown)) { lastShown = shown; L.i("Guide: next=" + (nextText.isEmpty() ? "?" : nextText) + " in " + nextM + " m, " + remainM + " m left, " + etaMin + " min" + (on(RtxApp.ctx) ? "" : " (guide mode OFF, not shown)")); }
        } catch (Exception e) { L.i("Guide: parse failed (" + e.getMessage() + ")"); }
    }

    static void gone(String pkg) {
        if (isNavPackage(pkg)) { seen = false; L.i("Guide: Google Maps navigation ended"); }
    }

    /** The ETA line has "min"; the turn line is the other one with a distance. */
    private static String pick(boolean wantEta, String... lines) {
        for (String s : lines) {
            if (s == null || s.isEmpty()) continue;
            boolean hasMin = s.toLowerCase(Locale.ROOT).contains("min");
            boolean hasDist = DIST.matcher(s).find();
            if (wantEta && hasMin) return s;
            if (!wantEta && hasDist && !hasMin) return s;
        }
        if (!wantEta) for (String s : lines) if (s != null && DIST.matcher(s).find()) return s;
        if (wantEta) for (String s : lines) if (s != null && s.toLowerCase(Locale.ROOT).contains("min")) return s;
        return "";
    }

    private static int minutesIn(String s) {
        if (s == null) return 0;
        Matcher m = HRMIN.matcher(s);
        if (m.find()) {
            int mins = m.group(2) == null ? 0 : Integer.parseInt(m.group(2));
            if (m.group(1) != null) mins += Integer.parseInt(m.group(1)) * 60;
            return mins;
        }
        Matcher ho = HONLY.matcher(s);
        if (ho.find()) return Integer.parseInt(ho.group(1)) * 60;
        return 0;
    }

    private static double distIn(String s) {
        if (s == null) return -1;
        Matcher m = DIST.matcher(s);
        if (!m.find()) return -1;
        double v = Double.parseDouble(m.group(1).replace(',', '.'));
        String u = m.group(2).toLowerCase(Locale.ROOT);
        if (u.startsWith("km")) return v * 1000;
        if (u.startsWith("mi")) return v * 1609.34;
        if (u.equals("ft")) return v * 0.3048;
        return v; // m / meters / metres
    }

    /** Strip a leading distance from the instruction text. */
    private static String clean(String s) {
        if (s == null) return "";
        return s.replaceAll("^\\s*\\d+(?:[.,]\\d+)?\\s*(?:km|m|mi|ft)\\b\\s*[-–·:]?\\s*", "").trim();
    }

    /** Map Google's wording to a cluster turn pictogram (reuses Nav's table). */
    private static int maneuver(String t) {
        String s = t.toLowerCase(Locale.ROOT);
        String type = s.contains("arriv") || s.contains("destination") ? "arrive"
                : s.contains("roundabout") || s.contains("rotary") || s.contains("traffic circle") ? "roundabout"
                : s.contains("keep") || s.contains("fork") ? "fork"
                : s.contains("ramp") || s.contains("exit") || s.contains("off ") ? "off ramp"
                : s.contains("merge") ? "merge" : "turn";
        String mod = s.contains("sharp left") ? "sharp left" : s.contains("sharp right") ? "sharp right"
                : s.contains("slight left") ? "slight left" : s.contains("slight right") ? "slight right"
                : s.contains("u-turn") || s.contains("u turn") || s.contains("make a u") ? "uturn"
                : s.contains("left") ? "left" : s.contains("right") ? "right" : "straight";
        return Nav.pictogram(type, mod);
    }

    /** Best effort: pull visible text strings out of a notification's custom RemoteViews. */
    private static String fromViews(Notification n) {
        android.widget.RemoteViews rv = n.bigContentView != null ? n.bigContentView : n.contentView != null ? n.contentView : n.headsUpContentView;
        if (rv == null) return "";
        java.util.ArrayList<String> out = new java.util.ArrayList<>();
        try {
            java.lang.reflect.Field af = android.widget.RemoteViews.class.getDeclaredField("mActions");
            af.setAccessible(true);
            Object actions = af.get(rv);
            if (actions instanceof java.util.List) {
                for (Object a : (java.util.List<?>) actions) {
                    java.lang.reflect.Field mf;
                    try { mf = a.getClass().getDeclaredField("methodName"); } catch (Exception e) { continue; }
                    mf.setAccessible(true);
                    Object mn = mf.get(a);
                    if (mn == null || !mn.toString().toLowerCase(Locale.ROOT).contains("text")) continue;
                    try {
                        java.lang.reflect.Field vf = a.getClass().getDeclaredField("value");
                        vf.setAccessible(true);
                        Object v = vf.get(a);
                        if (v instanceof CharSequence) { String t = v.toString().trim(); if (t.length() > 0 && t.length() < 80) out.add(t); }
                    } catch (Exception ignored) {}
                }
            }
        } catch (Exception e) { return ""; }
        return android.text.TextUtils.join("  ||  ", out);
    }

    private static String str(CharSequence c) { return c == null ? "" : c.toString().trim(); }
}
