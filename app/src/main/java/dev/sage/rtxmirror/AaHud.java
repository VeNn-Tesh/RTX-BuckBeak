package dev.sage.rtxmirror;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.SystemClock;

import java.util.Locale;

/**
 * Shared HUD overlays drawn over the Android Auto cluster video (416x320)
 * and inside ClusterDemoDialog:
 *  - Vertical full-height RPM edge strip (Off | Left edge | Right edge)
 *  - One large, high-contrast floating stat pill (1 decimal place where meaningful)
 *  - Full 6-row Recent Calls card (when Option A Call list is open)
 */
public final class AaHud {
    private AaHud() {}

    // Vertical RPM strip placement
    public static final int RPM_OFF = 0;
    public static final int RPM_LEFT = 1;
    public static final int RPM_RIGHT = 2;
    public static final String[] RPM_POS_NAMES = {"Off", "Left edge", "Right edge"};

    // Stat pill placement
    public static final int POS_TOP_RIGHT = 0;
    public static final int POS_MID_RIGHT = 1;
    public static final int POS_BOT_RIGHT = 2;
    public static final String[] POS_NAMES = {"Top-right", "Mid-right", "Bottom-right"};

    // Stat pill metric choices
    public static final int STAT_NONE = 0;
    public static final int STAT_AVG_FUEL = 1;
    public static final int STAT_INST_FUEL = 2;
    public static final int STAT_RANGE = 3;
    public static final int STAT_ODO = 4;
    public static final int STAT_TEMP = 5;
    public static final int STAT_BATT = 6;
    public static final int STAT_GEAR = 7;
    public static final int STAT_FUEL_PCT = 8;
    public static final int STAT_THROTTLE = 9;
    public static final int STAT_TYRES = 10;
    public static final int STAT_GPS_SPEED = 11;

    public static final String[] STAT_NAMES = {
            "None",
            "AVG fuel (km/L)",
            "Instant fuel (km/L)",
            "Range (km)",
            "ODO (km)",
            "Coolant temp (°C)",
            "Battery (V)",
            "Gear",
            "Fuel (%)",
            "Throttle (%)",
            "Tyres F/R (psi)",
            "GPS Speed (km/h)"
    };

    public static final int RPM_W_PX = 14;
    public static final int RPM_H_PX = 296;
    public static final int STAT_W_PX = 128;
    public static final int STAT_H_PX = 54;
    private static final int RPM_MAX = 9000;

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("p", Context.MODE_PRIVATE);
    }

    public static int rpmSide(Context c) { return c == null ? RPM_RIGHT : sp(c).getInt("aa_rpm_side", RPM_RIGHT); }
    public static void setRpmSide(Context c, int side) { sp(c).edit().putInt("aa_rpm_side", side).apply(); }

    public static int statType(Context c) { return c == null ? STAT_AVG_FUEL : sp(c).getInt("aa_stat_type", STAT_AVG_FUEL); }
    public static void setStatType(Context c, int t) { sp(c).edit().putInt("aa_stat_type", t).apply(); }

    public static int position(Context c) { return c == null ? POS_MID_RIGHT : sp(c).getInt("aa_w_pos", POS_MID_RIGHT); }
    public static void setPosition(Context c, int pos) { sp(c).edit().putInt("aa_w_pos", pos).apply(); }

    public static boolean anyRpm(Context c) { return rpmSide(c) != RPM_OFF; }
    public static boolean anyStat(Context c) { return statType(c) != STAT_NONE; }

    /** Returns {label, formattedValue} for the selected stat using live Bike state. */
    public static String[] statValue(int type) {
        switch (type) {
            case STAT_AVG_FUEL:
                return new String[]{"AVG km/L", Bike.avgKmpl > 0 ? String.format(Locale.US, "%.1f", (double) Bike.avgKmpl) : "--"};
            case STAT_INST_FUEL:
                return new String[]{"INST km/L", Bike.instKmpl > 0 ? String.format(Locale.US, "%.1f", (double) Bike.instKmpl) : "--"};
            case STAT_RANGE:
                return new String[]{"RANGE km", Bike.rangeKm >= 0 ? String.valueOf(Bike.rangeKm) : "--"};
            case STAT_ODO:
                return new String[]{"ODO km", Bike.odoRawKm > 0 ? String.format(Locale.US, "%.1f", Bike.odoRawKm) : "--"};
            case STAT_TEMP:
                return new String[]{"TEMP °C", Bike.tempRaw > 0 ? String.valueOf(Bike.tempC()) : "--"};
            case STAT_BATT:
                return new String[]{"BATTERY V", Bike.volts > 0 ? String.format(Locale.US, "%.1f", Bike.volts) : "--"};
            case STAT_GEAR:
                return new String[]{"GEAR", Bike.gearName()};
            case STAT_FUEL_PCT:
                return new String[]{"FUEL %", Bike.fuelPct >= 0 ? (Bike.fuelPct + "%") : "--"};
            case STAT_THROTTLE:
                return new String[]{"THROTTLE %", Bike.throttlePct >= 0 ? (Bike.throttlePct + "%") : "--"};
            case STAT_TYRES: {
                double f = Bike.tyrePsi(0), r = Bike.tyrePsi(1);
                String fs = f > 0 ? String.format(Locale.US, "%.0f", f) : "--";
                String rs = r > 0 ? String.format(Locale.US, "%.0f", r) : "--";
                return new String[]{"TYRES psi", fs + "/" + rs};
            }
            case STAT_GPS_SPEED:
                return new String[]{"GPS km/h", Bike.gpsKmh >= 0 ? String.format(Locale.US, "%.1f", Bike.gpsKmh) : "--"};
            default:
                return new String[]{"", ""};
        }
    }

    /** Formats a preview value for ClusterDemoDialog using simulated numbers. */
    public static String[] demoStatValue(int type, int speed, int gear, int avgKmpl) {
        switch (type) {
            case STAT_AVG_FUEL: return new String[]{"AVG km/L", String.format(Locale.US, "%.1f", (double) avgKmpl)};
            case STAT_INST_FUEL: return new String[]{"INST km/L", String.format(Locale.US, "%.1f", Math.max(12.0, avgKmpl + 4.2))};
            case STAT_RANGE: return new String[]{"RANGE km", "252"};
            case STAT_ODO: return new String[]{"ODO km", "205.2"};
            case STAT_TEMP: return new String[]{"TEMP °C", "86"};
            case STAT_BATT: return new String[]{"BATTERY V", "14.4"};
            case STAT_GEAR: return new String[]{"GEAR", gear == 0 ? "N" : String.valueOf(gear)};
            case STAT_FUEL_PCT: return new String[]{"FUEL %", "88%"};
            case STAT_THROTTLE: return new String[]{"THROTTLE %", Math.min(100, speed) + "%"};
            case STAT_TYRES: return new String[]{"TYRES psi", "31/32"};
            case STAT_GPS_SPEED: return new String[]{"GPS km/h", String.format(Locale.US, "%.1f", speed * 0.96)};
            default: return new String[]{"", ""};
        }
    }

    /** Renders the tall vertical RPM edge strip. */
    public static Bitmap renderRpmStrip(Context c, int rpm, boolean blinkPhase) {
        Bitmap bm = Bitmap.createBitmap(RPM_W_PX, RPM_H_PX, Bitmap.Config.ARGB_8888);
        drawRpmStrip(new Canvas(bm), 0, 0, RPM_W_PX, RPM_H_PX, c, rpm, blinkPhase);
        return bm;
    }

    public static void drawRpmStrip(Canvas cv, float x, float y, float w, float h,
                                    Context c, int rpm, boolean blinkPhase) {
        SharedPreferences p = c == null ? null : sp(c);
        int yellow = p == null ? 5000 : p.getInt("rpm_yellow", 5000);
        int red = p == null ? 6000 : p.getInt("rpm_red", 6000);
        int blink = p == null ? 6500 : p.getInt("rpm_blink", 6500);

        Paint pt = new Paint(Paint.ANTI_ALIAS_FLAG);
        float rad = w / 2f;
        RectF track = new RectF(x, y, x + w, y + h);
        pt.setStyle(Paint.Style.FILL);
        pt.setColor(0xC80E1218);
        cv.drawRoundRect(track, rad, rad, pt);
        pt.setStyle(Paint.Style.STROKE);
        pt.setStrokeWidth(1.2f);
        pt.setColor(0x55FFFFFF);
        cv.drawRoundRect(track, rad, rad, pt);
        pt.setStyle(Paint.Style.FILL);

        if (rpm > 0) {
            boolean showFill = rpm < blink || blinkPhase;
            if (showFill) {
                int col = rpm >= red ? Color.rgb(239, 68, 68)
                        : (rpm >= yellow ? Color.rgb(250, 204, 21) : Color.rgb(34, 197, 94));
                float frac = Math.max(0.03f, Math.min(1f, rpm / (float) RPM_MAX));
                float pad = 2f;
                float fh = (h - pad * 2) * frac;
                pt.setColor(col);
                cv.drawRoundRect(new RectF(x + pad, y + h - pad - fh, x + w - pad, y + h - pad), rad - 1f, rad - 1f, pt);
            }
        }

        // Shift point tick marks (yellow & red)
        pt.setColor(0xE6FFFFFF);
        for (int mark : new int[]{yellow, red}) {
            float frac = Math.max(0.05f, Math.min(0.95f, mark / (float) RPM_MAX));
            float ty = y + h - h * frac;
            cv.drawRect(x + 1f, ty - 1f, x + w - 1f, ty + 1f, pt);
        }
    }

    /** Signature for stat pill texture caching. */
    public static String statSig(Context c, int type) {
        if (type == STAT_NONE) return "";
        String[] lv = statValue(type);
        return type + "|" + lv[0] + "|" + lv[1] + "|" + position(c) + "|" + rpmSide(c);
    }

    public static Bitmap renderStatPill(String label, String value) {
        Bitmap bm = Bitmap.createBitmap(STAT_W_PX, STAT_H_PX, Bitmap.Config.ARGB_8888);
        drawStatPill(new Canvas(bm), 0, 0, STAT_W_PX, STAT_H_PX, label, value);
        return bm;
    }

    public static void drawStatPill(Canvas cv, float x, float y, float w, float h, String label, String value) {
        Paint pt = new Paint(Paint.ANTI_ALIAS_FLAG);
        RectF r = new RectF(x, y, x + w, y + h);
        pt.setStyle(Paint.Style.FILL);
        pt.setColor(0xD80D1117);
        cv.drawRoundRect(r, 12f, 12f, pt);
        pt.setStyle(Paint.Style.STROKE);
        pt.setStrokeWidth(1.4f);
        pt.setColor(0x52FFFFFF);
        cv.drawRoundRect(r, 12f, 12f, pt);
        pt.setStyle(Paint.Style.FILL);

        Paint txt = new Paint(Paint.ANTI_ALIAS_FLAG);
        txt.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        txt.setTextAlign(Paint.Align.CENTER);

        // Small crisp label on top
        txt.setTextSize(10f);
        txt.setColor(Color.rgb(168, 178, 194));
        cv.drawText(label == null ? "" : label, x + w / 2f, y + 15f, txt);

        // Big, sunlight-readable value
        String v = value == null ? "--" : value;
        float size = v.length() >= 6 ? 21f : (v.length() >= 5 ? 24f : 27f);
        txt.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        txt.setTextSize(size);
        txt.setColor(Color.WHITE);
        cv.drawText(v, x + w / 2f, y + h - 10f, txt);
    }

    /** Convenience signature for vertical RPM strip texture caching. */
    public static String rpmSig(Context c, int rpm) {
        int side = rpmSide(c);
        if (side == RPM_OFF) return "";
        int blink = c == null ? 6500 : sp(c).getInt("rpm_blink", 6500);
        boolean bp = rpm >= blink && (SystemClock.uptimeMillis() / 180) % 2 == 0;
        int bucket = rpm < 0 ? -1 : (rpm / 100) * 100;
        return side + "|" + bucket + "|" + (bp ? 1 : 0);
    }

    // ---------------- Full multi-row Call List / Menu overlay over AA ----------------
    public static final int LIST_W_PX = 336;

    public static int listHeightFor(int rowCount) {
        return 34 + 32 * Math.max(1, rowCount) + 26;
    }

    public static Bitmap renderCallList(String title, String[] rows, int sel, boolean confirm, String hint) {
        int h = listHeightFor(rows.length);
        Bitmap bm = Bitmap.createBitmap(LIST_W_PX, h, Bitmap.Config.ARGB_8888);
        drawCallList(new Canvas(bm), 0, 0, LIST_W_PX, h, title, rows, sel, confirm, hint);
        return bm;
    }

    public static void drawCallList(Canvas cv, float x, float y, float w, float h,
                                    String title, String[] rows, int sel, boolean confirm, String hint) {
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        RectF r = new RectF(x, y, x + w, y + h);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xF0101318);
        cv.drawRoundRect(r, 12f, 12f, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.5f);
        paint.setColor(confirm ? Color.rgb(34, 197, 94) : 0x55FFFFFF);
        cv.drawRoundRect(r, 12f, 12f, paint);
        paint.setStyle(Paint.Style.FILL);

        Paint txt = new Paint(Paint.ANTI_ALIAS_FLAG);
        txt.setTypeface(Typeface.DEFAULT_BOLD);
        txt.setTextAlign(Paint.Align.LEFT);
        txt.setTextSize(15f);
        txt.setColor(Color.rgb(239, 68, 68));
        cv.drawText(title == null ? "RECENT CALLS" : title, x + 14f, y + 22f, txt);

        float rowH = 32f;
        for (int i = 0; i < rows.length; i++) {
            float ry = y + 32f + rowH * i;
            boolean on = (i == sel);
            if (on) {
                r.set(x + 6f, ry, x + w - 6f, ry + rowH - 4f);
                paint.setColor(confirm ? Color.rgb(28, 156, 72) : Color.rgb(24, 92, 214));
                cv.drawRoundRect(r, 8f, 8f, paint);
            }
            txt.setTextSize(18f);
            txt.setColor(Color.WHITE);
            txt.setFakeBoldText(on);
            String label = rows[i] == null ? "" : rows[i];
            if (label.length() > 22) label = label.substring(0, 21) + "\u2026";
            cv.drawText(label, x + 16f, ry + 20.5f, txt);
            txt.setFakeBoldText(false);
        }

        txt.setTextSize(12.5f);
        txt.setColor(confirm ? Color.rgb(120, 235, 148) : Color.rgb(175, 184, 198));
        cv.drawText(hint == null ? "" : hint, x + 14f, y + h - 9f, txt);
    }
}
