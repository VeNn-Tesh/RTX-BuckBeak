package dev.sage.rtxmirror;

/**
 * Our own map style for the small cluster screen: few layers, thick roads, big bold labels, strong contrast.
 * Uses OpenFreeMap's free vector tiles (OpenMapTiles schema) and fonts. Day and night palettes.
 */
public final class ClusterStyle {
    private ClusterStyle() {}

    public static final String FALLBACK_DAY = "https://tiles.openfreemap.org/styles/liberty";
    public static final String FALLBACK_NIGHT = "https://tiles.openfreemap.org/styles/dark";

    private static final class P {
        String bg, water, park, wood, building, minor, minorCase, major, majorCase, motorway, motorwayCase, rail, text, halo, place;
        double roadScale = 1; boolean minimal = false;
    }

    /** Map looks the rider can pick in Settings. Each has a day and a night palette plus its own route line. */
    public static final String[] LOOK_IDS = {"mix", "classic", "google", "route", "sun", "brand", "min"};
    public static final String[] LOOK_NAMES = {"Your mix", "Classic", "Google style", "Route first", "Sunlight", "BuckBeak", "Minimal"};

    public static String look(android.content.Context c) {
        String l = c.getSharedPreferences("p", android.content.Context.MODE_PRIVATE).getString("map_look", "mix");
        for (String x : LOOK_IDS) if (x.equals(l)) return l;
        return "mix";
    }

    /** How the route line and rider arrow are drawn for a look. */
    public static final class RouteLook {
        public int line, casing, arrow, arrowEdge; public float width, casingWidth; public boolean glow;
        RouteLook(int line, int casing, float width, float casingWidth, boolean glow, int arrow, int arrowEdge) {
            this.line = line; this.casing = casing; this.width = width; this.casingWidth = casingWidth; this.glow = glow; this.arrow = arrow; this.arrowEdge = arrowEdge;
        }
    }

    private static int c(String hex) { return android.graphics.Color.parseColor(hex); }

    public static RouteLook route(String look, boolean night) {
        switch (look) {
            case "classic": return night ? new RouteLook(c("#3CAAFF"), c("#0A1428"), 7, 11, false, c("#FF6E00"), c("#FFFFFF"))
                                         : new RouteLook(c("#146EE6"), c("#FFFFFF"), 7, 11, false, c("#FF6E00"), c("#FFFFFF"));
            case "google": return night ? new RouteLook(c("#4C8BF5"), c("#1A3A6B"), 11, 15, false, c("#4C8BF5"), c("#FFFFFF"))
                                        : new RouteLook(c("#1A73E8"), c("#1557B0"), 11, 15, false, c("#1A73E8"), c("#FFFFFF"));
            case "sun": return night ? new RouteLook(c("#2FD3FF"), c("#003A55"), 12, 17, true, c("#FFFFFF"), c("#2FD3FF"))
                                     : new RouteLook(c("#0038FF"), c("#000000"), 12, 17, false, c("#E4262B"), c("#000000"));
            case "brand": return new RouteLook(c("#E4262B"), c("#FFFFFF"), 11, 16, false, c("#FFFFFF"), c("#E4262B"));
            case "min": return new RouteLook(c("#3DFF8A"), c("#063A1C"), 13, 18, true, c("#FFFFFF"), c("#3DFF8A"));
            case "route": return new RouteLook(c("#2FD3FF"), c("#003A55"), 12, 17, true, c("#FFFFFF"), c("#2FD3FF"));
            default: // your mix: classic map, bold glowing route on top
                return night ? new RouteLook(c("#2FD3FF"), c("#003A55"), 12, 17, true, c("#FFFFFF"), c("#2FD3FF"))
                             : new RouteLook(c("#0A5BFF"), c("#FFFFFF"), 12, 17, true, c("#FFFFFF"), c("#0A5BFF"));
        }
    }

    private static P palette(String look, boolean night) {
        P p = new P();
        switch (look) {
            case "google":
                if (night) { p.bg = "#242F3E"; p.water = "#17263C"; p.park = "#263C3F"; p.wood = "#24383A"; p.building = "#2B3644";
                    p.minor = "#38414E"; p.minorCase = "#212A37"; p.major = "#4B5563"; p.majorCase = "#212A37"; p.motorway = "#746855"; p.motorwayCase = "#1F2835";
                    p.rail = "#2F3948"; p.text = "#9CA5B3"; p.halo = "#17263C"; p.place = "#D59563"; }
                else { p.bg = "#F1F3F4"; p.water = "#AADAFF"; p.park = "#C8E6C9"; p.wood = "#BFE0B0"; p.building = "#E3E3E3";
                    p.minor = "#FFFFFF"; p.minorCase = "#D5D8DC"; p.major = "#FFFFFF"; p.majorCase = "#C5C9CE"; p.motorway = "#FDE293"; p.motorwayCase = "#E8B84A";
                    p.rail = "#C0C4C8"; p.text = "#5F6368"; p.halo = "#FFFFFF"; p.place = "#3C4043"; }
                return p;
            case "route": routeFirst(p); return p;
            case "sun":
                if (night) { routeFirst(p); return p; }
                p.bg = "#FFFFFF"; p.water = "#4A9BE0"; p.park = "#9FD68A"; p.wood = "#8FCB78"; p.building = "#E4E4E4";
                p.minor = "#FFFFFF"; p.minorCase = "#222222"; p.major = "#FFE066"; p.majorCase = "#111111"; p.motorway = "#FFB347"; p.motorwayCase = "#111111";
                p.rail = "#777777"; p.text = "#000000"; p.halo = "#FFFFFF"; p.place = "#000000"; p.roadScale = 0.92;
                return p;
            case "brand":
                p.bg = "#1B1D21"; p.water = "#1E4E8C"; p.park = "#1F2B24"; p.wood = "#1D2822"; p.building = "#26292F";
                p.minor = "#3E434C"; p.minorCase = "#1B1D21"; p.major = "#D6DAE0"; p.majorCase = "#1B1D21"; p.motorway = "#F2F4F7"; p.motorwayCase = "#1B1D21";
                p.rail = "#33373E"; p.text = "#F2F4F7"; p.halo = "#000000"; p.place = "#9EA6B3"; p.roadScale = 0.82;
                return p;
            case "min":
                p.bg = "#14171C"; p.water = "#18324F"; p.park = "#14171C"; p.wood = "#14171C"; p.building = "#14171C";
                p.minor = "#2E3440"; p.minorCase = "#14171C"; p.major = "#3F4757"; p.majorCase = "#14171C"; p.motorway = "#556074"; p.motorwayCase = "#14171C";
                p.rail = "#14171C"; p.text = "#E6E9EE"; p.halo = "#000000"; p.place = "#14171C"; p.roadScale = 0.82; p.minimal = true;
                return p;
            default: return night ? night() : day(); // classic and your mix
        }
    }

    private static void routeFirst(P p) {
        p.bg = "#0D1015"; p.water = "#132235"; p.park = "#121C17"; p.wood = "#111A15"; p.building = "#1A1E26";
        p.minor = "#2B313C"; p.minorCase = "#0D1015"; p.major = "#465063"; p.majorCase = "#0D1015"; p.motorway = "#5B677D"; p.motorwayCase = "#0D1015";
        p.rail = "#222833"; p.text = "#C9CED6"; p.halo = "#000000"; p.place = "#7D8592"; p.roadScale = 0.85;
    }

    /** Looks that are always dark, so the phone map and the theme wipe use night colours for them. */
    public static boolean alwaysDark(String look) { return look.equals("route") || look.equals("brand") || look.equals("min"); }

    /** Clean, low-clutter dark Google-Maps-inspired style for Ride Report, Day Map, and Refuel pin maps. */
    public static String minimalGoogleDark() {
        P p = new P();
        p.bg = "#1D2633"; p.water = "#112238"; p.park = "#1B2E2B"; p.wood = "#192A27"; p.building = "#232D3B";
        p.minor = "#2D3746"; p.minorCase = "#1D2633"; p.major = "#3D495C"; p.majorCase = "#1A222E";
        p.motorway = "#5A5A4F"; p.motorwayCase = "#1A222E";
        p.rail = "#253040"; p.text = "#96A3B6"; p.halo = "#111822"; p.place = "#B9C5D6";
        p.roadScale = 0.72; p.minimal = true;
        String minor = roadFilter("minor", "service", "track");
        String major = roadFilter("primary", "secondary", "tertiary");
        String trunk = roadFilter("motorway", "trunk");
        return "{\"version\":8,\"name\":\"rtx-google-dark-min\","
                + "\"sources\":{\"omt\":{\"type\":\"vector\",\"url\":\"https://tiles.openfreemap.org/planet\"}},"
                + "\"glyphs\":\"https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf\","
                + "\"layers\":["
                + "{\"id\":\"bg\",\"type\":\"background\",\"paint\":{\"background-color\":\"" + p.bg + "\"}},"
                + "{\"id\":\"wood\",\"type\":\"fill\",\"source\":\"omt\",\"source-layer\":\"landcover\",\"filter\":[\"match\",[\"get\",\"class\"],[\"wood\",\"grass\"],true,false],\"paint\":{\"fill-color\":\"" + p.wood + "\"}},"
                + "{\"id\":\"park\",\"type\":\"fill\",\"source\":\"omt\",\"source-layer\":\"park\",\"paint\":{\"fill-color\":\"" + p.park + "\"}},"
                + "{\"id\":\"water\",\"type\":\"fill\",\"source\":\"omt\",\"source-layer\":\"water\",\"paint\":{\"fill-color\":\"" + p.water + "\"}},"
                + line("minor-case", minor, p.minorCase, width(4.0 * p.roadScale), true) + ","
                + line("major-case", major, p.majorCase, width(6.8 * p.roadScale), true) + ","
                + line("trunk-case", trunk, p.motorwayCase, width(8.6 * p.roadScale), true) + ","
                + line("minor", minor, p.minor, width(2.8 * p.roadScale), true) + ","
                + line("major", major, p.major, width(5.0 * p.roadScale), true) + ","
                + line("trunk", trunk, p.motorway, width(6.6 * p.roadScale), true) + ","
                + "{\"id\":\"road-names\",\"type\":\"symbol\",\"source\":\"omt\",\"source-layer\":\"transportation_name\",\"minzoom\":14,"
                + "\"layout\":{\"symbol-placement\":\"line\",\"text-field\":[\"coalesce\",[\"get\",\"name:en\"],[\"get\",\"name\"]],\"text-font\":[\"Noto Sans Regular\"],\"text-size\":11},"
                + "\"paint\":{\"text-color\":\"" + p.text + "\",\"text-halo-color\":\"" + p.halo + "\",\"text-halo-width\":1.5}},"
                + "{\"id\":\"places\",\"type\":\"symbol\",\"source\":\"omt\",\"source-layer\":\"place\",\"minzoom\":10,"
                + "\"filter\":[\"match\",[\"get\",\"class\"],[\"city\",\"town\",\"suburb\"],true,false],"
                + "\"layout\":{\"text-field\":[\"coalesce\",[\"get\",\"name:en\"],[\"get\",\"name\"]],\"text-font\":[\"Noto Sans Bold\"],\"text-size\":12},"
                + "\"paint\":{\"text-color\":\"" + p.place + "\",\"text-halo-color\":\"" + p.halo + "\",\"text-halo-width\":1.8}}"
                + "]}";
    }

    private static P day() {
        P p = new P();
        p.bg = "#EFEBE3"; p.water = "#7FB8E8"; p.park = "#C4E3A8"; p.wood = "#B5D99A"; p.building = "#DCD4C8";
        p.minor = "#FFFFFF"; p.minorCase = "#8E8A84"; p.major = "#FFD44D"; p.majorCase = "#9C7A00";
        p.motorway = "#F58A3A"; p.motorwayCase = "#9E4A0E"; p.rail = "#A9A39A";
        p.text = "#111111"; p.halo = "#FFFFFF"; p.place = "#333333";
        return p;
    }

    private static P night() {
        P p = new P();
        p.bg = "#161A21"; p.water = "#1B3A5C"; p.park = "#1C3324"; p.wood = "#1A2E21"; p.building = "#232833";
        p.minor = "#55607A"; p.minorCase = "#0B0D11"; p.major = "#D9B04A"; p.majorCase = "#0B0D11";
        p.motorway = "#E9803A"; p.motorwayCase = "#0B0D11"; p.rail = "#3A4150";
        p.text = "#F2F4F7"; p.halo = "#000000"; p.place = "#C8CDD6";
        return p;
    }

    /** Width that grows with zoom: w at z14, about 2.2x at z17. */
    private static String width(double w) {
        return "[\"interpolate\",[\"exponential\",1.5],[\"zoom\"],12," + fmt(w * 0.35) + ",14," + fmt(w) + ",17," + fmt(w * 2.2) + "]";
    }

    private static String fmt(double d) { return String.format(java.util.Locale.US, "%.2f", d); }

    private static String roadFilter(String... classes) {
        StringBuilder s = new StringBuilder("[\"all\",[\"==\",[\"geometry-type\"],\"LineString\"],[\"match\",[\"get\",\"class\"],[");
        for (int i = 0; i < classes.length; i++) { if (i > 0) s.append(','); s.append('"').append(classes[i]).append('"'); }
        return s.append("],true,false]]").toString();
    }

    private static String line(String id, String filter, String color, String width, boolean round) {
        return "{\"id\":\"" + id + "\",\"type\":\"line\",\"source\":\"omt\",\"source-layer\":\"transportation\",\"filter\":" + filter
                + ",\"layout\":{\"line-cap\":\"" + (round ? "round" : "butt") + "\",\"line-join\":\"round\"},"
                + "\"paint\":{\"line-color\":\"" + color + "\",\"line-width\":" + width + "}}";
    }

    public static String json(boolean night) { return json(night, "classic"); }

    public static String json(boolean night, String look) {
        P p = palette(look, night);
        double k = p.roadScale;
        String minor = roadFilter("minor", "service", "track");
        String major = roadFilter("primary", "secondary", "tertiary");
        String trunk = roadFilter("motorway", "trunk");
        StringBuilder s = new StringBuilder();
        s.append("{\"version\":8,\"name\":\"rtx-cluster-").append(look).append(night ? "-night" : "-day").append("\",");
        s.append("\"sources\":{\"omt\":{\"type\":\"vector\",\"url\":\"https://tiles.openfreemap.org/planet\"}},");
        s.append("\"glyphs\":\"https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf\",");
        s.append("\"layers\":[");
        s.append("{\"id\":\"bg\",\"type\":\"background\",\"paint\":{\"background-color\":\"").append(p.bg).append("\"}},");
        s.append("{\"id\":\"wood\",\"type\":\"fill\",\"source\":\"omt\",\"source-layer\":\"landcover\",\"filter\":[\"match\",[\"get\",\"class\"],[\"wood\",\"grass\"],true,false],\"paint\":{\"fill-color\":\"").append(p.wood).append("\"}},");
        s.append("{\"id\":\"park\",\"type\":\"fill\",\"source\":\"omt\",\"source-layer\":\"park\",\"paint\":{\"fill-color\":\"").append(p.park).append("\"}},");
        s.append("{\"id\":\"water\",\"type\":\"fill\",\"source\":\"omt\",\"source-layer\":\"water\",\"paint\":{\"fill-color\":\"").append(p.water).append("\"}},");
        if (!p.minimal) s.append("{\"id\":\"building\",\"type\":\"fill\",\"source\":\"omt\",\"source-layer\":\"building\",\"minzoom\":15,\"paint\":{\"fill-color\":\"").append(p.building).append("\"}},");
        if (!p.minimal) s.append("{\"id\":\"rail\",\"type\":\"line\",\"source\":\"omt\",\"source-layer\":\"transportation\",\"filter\":[\"==\",[\"get\",\"class\"],\"rail\"],\"paint\":{\"line-color\":\"").append(p.rail).append("\",\"line-width\":2}},");
        // casings first, then fills, so junctions look clean
        s.append(line("minor-case", minor, p.minorCase, width(5.5 * k), true)).append(',');
        s.append(line("major-case", major, p.majorCase, width(8.5 * k), true)).append(',');
        s.append(line("trunk-case", trunk, p.motorwayCase, width(10 * k), true)).append(',');
        s.append(line("minor", minor, p.minor, width(4 * k), true)).append(',');
        s.append(line("major", major, p.major, width(6.5 * k), true)).append(',');
        s.append(line("trunk", trunk, p.motorway, width(8 * k), true)).append(',');
        // street names along the road, bold with a thick halo
        s.append("{\"id\":\"road-names\",\"type\":\"symbol\",\"source\":\"omt\",\"source-layer\":\"transportation_name\",\"minzoom\":14,")
                .append("\"layout\":{\"symbol-placement\":\"line\",\"text-field\":[\"coalesce\",[\"get\",\"name:en\"],[\"get\",\"name\"]],")
                .append("\"text-font\":[\"Noto Sans Bold\"],\"text-size\":[\"interpolate\",[\"linear\"],[\"zoom\"],14,12,17,15],\"text-padding\":6,\"symbol-spacing\":220},")
                .append("\"paint\":{\"text-color\":\"").append(p.text).append("\",\"text-halo-color\":\"").append(p.halo).append("\",\"text-halo-width\":2.2}},");
        if (p.minimal) { s.setLength(s.length() - 1); s.append("]}"); return s.toString(); }
        s.append("{\"id\":\"places\",\"type\":\"symbol\",\"source\":\"omt\",\"source-layer\":\"place\",\"filter\":[\"match\",[\"get\",\"class\"],[\"city\",\"town\",\"suburb\",\"neighbourhood\",\"village\"],true,false],")
                .append("\"layout\":{\"text-field\":[\"coalesce\",[\"get\",\"name:en\"],[\"get\",\"name\"]],\"text-font\":[\"Noto Sans Bold\"],\"text-size\":13,\"text-transform\":\"uppercase\",\"text-letter-spacing\":0.05,\"text-max-width\":8},")
                .append("\"paint\":{\"text-color\":\"").append(p.place).append("\",\"text-halo-color\":\"").append(p.halo).append("\",\"text-halo-width\":2}}");
        s.append("]}");
        return s.toString();
    }

    /** True when the sun is below about 4 degrees under the horizon at this place and time. */
    public static boolean isNight(double lat, double lon, long ms) {
        if (Double.isNaN(lat)) {
            java.util.Calendar c = java.util.Calendar.getInstance();
            int m = c.get(java.util.Calendar.HOUR_OF_DAY) * 60 + c.get(java.util.Calendar.MINUTE);
            return m >= 18 * 60 + 30 || m < 6 * 60 + 15;
        }
        double d = ms / 86400000.0 - 10957.5; // days since J2000
        double g = Math.toRadians(357.529 + 0.98560028 * d);
        double q = 280.459 + 0.98564736 * d;
        double lng = Math.toRadians(q + 1.915 * Math.sin(g) + 0.020 * Math.sin(2 * g));
        double e = Math.toRadians(23.439 - 0.00000036 * d);
        double ra = Math.atan2(Math.cos(e) * Math.sin(lng), Math.cos(lng));
        double dec = Math.asin(Math.sin(e) * Math.sin(lng));
        double gmst = (18.697374558 + 24.06570982441908 * d) % 24;
        double ha = Math.toRadians(gmst * 15 + lon) - ra;
        double la = Math.toRadians(lat);
        double alt = Math.asin(Math.sin(la) * Math.sin(dec) + Math.cos(la) * Math.cos(dec) * Math.cos(ha));
        return Math.toDegrees(alt) < -4;
    }
}
