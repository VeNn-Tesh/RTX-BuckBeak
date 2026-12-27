package dev.sage.rtxmirror;

import java.util.Locale;

/**
 * Live turn-by-turn navigation state received directly from Android Auto's
 * Navigation Status Service (CH_NAV = 8). Feeds real maneuver, next-turn meters,
 * remaining distance, and ETA straight into the cluster's 0x5A 0x4E frame.
 */
final class AaNav {
    private AaNav() {}

    static final int MSG_NAV_STATUS = 0x8003;
    static final int MSG_NEXT_TURN = 0x8004;
    static final int MSG_NEXT_TURN_DIST = 0x8005;
    static final int MSG_NAV_STATE = 0x8006;
    static final int MSG_CURRENT_POS = 0x8007;

    private static final long FRESH_MS = 25_000L;
    private static final int ARRIVE_THRESHOLD_M = 25;

    public static volatile boolean active = false;
    public static volatile int code = 87;
    public static volatile int nextM = 0;
    public static volatile int remainM = 0;
    public static volatile int etaMin = 0;
    public static volatile String road = "";
    private static volatile boolean pendingArrive = false;
    private static volatile long lastMs = 0;
    private static int rawLogged = 0;
    private static String lastLogSig = "";

    static boolean fresh() {
        return active && (System.currentTimeMillis() - lastMs < FRESH_MS);
    }

    static void reset() {
        active = false;
        code = 87;
        nextM = 0;
        remainM = 0;
        etaMin = 0;
        road = "";
        pendingArrive = false;
        lastMs = 0;
        rawLogged = 0;
        lastLogSig = "";
    }

    /** Only send cluster "Destination Reached" (34) once actually close to the destination. */
    private static int effectiveCode() {
        if (pendingArrive) {
            return (remainM > 0 && remainM <= ARRIVE_THRESHOLD_M) ? 34 : 87;
        }
        return code;
    }

    static int clusterCode() {
        return effectiveCode();
    }

    static void onMessage(int id, byte[] p, int off, int len) {
        try {
            if (rawLogged < 10) {
                rawLogged++;
                L.i(String.format(Locale.US, "AA nav raw 0x%04X (%dB): %s",
                        id, len, L.hex(p, off, Math.min(len, 64))));
            }
            switch (id) {
                case MSG_NAV_STATUS: {
                    long status = AaProto.readVarint(p, off, len, 1, 0L);
                    active = (status == 1L);
                    if (!active) pendingArrive = false;
                    if (active) lastMs = System.currentTimeMillis();
                    L.i("AA nav: status=" + status + " (active=" + active + ")");
                    break;
                }
                case MSG_NEXT_TURN: {
                    String r = AaProto.readString(p, off, len, 1);
                    int side = (int) AaProto.readVarint(p, off, len, 2, 0L);
                    int event = (int) AaProto.readVarint(p, off, len, 3, 0L);
                    if (r != null) road = r;
                    pendingArrive = (event == 19);
                    code = pendingArrive ? 87 : mapManeuver(event, side);
                    active = true;
                    lastMs = System.currentTimeMillis();
                    logState("turn event=" + event + " side=" + side);
                    break;
                }
                case MSG_NEXT_TURN_DIST: {
                    int distM = (int) AaProto.readVarint(p, off, len, 1, -1L);
                    int timeS = (int) AaProto.readVarint(p, off, len, 2, -1L);
                    if (distM >= 0) nextM = distM;
                    if (timeS >= 0 && remainM == 0) etaMin = Math.max(0, (int) Math.round(timeS / 60.0));
                    active = true;
                    lastMs = System.currentTimeMillis();
                    logState("step dist");
                    break;
                }
                case MSG_NAV_STATE: {
                    // NavigationState (AAP 1.7): field 1 = steps[], field 2 = destinations[]
                    byte[] step = AaProto.readBytes(p, off, len, 1);
                    if (step != null) {
                        byte[] man = AaProto.readBytes(step, 0, step.length, 1);
                        if (man != null) {
                            int mType = (int) AaProto.readVarint(man, 0, man.length, 1, 0L);
                            if (mType == 19 || mType == 39 || mType == 40) {
                                pendingArrive = true;
                                code = 87;
                            } else if (mType != 0) {
                                pendingArrive = false;
                                code = mapModernManeuver(mType);
                            } else {
                                pendingArrive = false;
                                int side = (int) AaProto.readVarint(man, 0, man.length, 2, 0L);
                                if (side != 0) code = mapManeuver(4, side);
                            }
                        }
                        byte[] stepRoad = AaProto.readBytes(step, 0, step.length, 2);
                        if (stepRoad != null) {
                            String rs = AaProto.readString(stepRoad, 0, stepRoad.length, 1);
                            if (rs != null && !rs.isEmpty()) road = rs;
                        }
                    }
                    active = true;
                    lastMs = System.currentTimeMillis();
                    logState("nav state");
                    break;
                }
                case MSG_CURRENT_POS: {
                    // NavigationCurrentPosition (verified against AAP 1.7 raw hex):
                    //   field 1 = step_distance { field 1 = distance { field 1 = meters }, field 2 = time_to_step_seconds }
                    //   field 2 = destination_distances[0] { field 1 = distance { field 1 = meters }, field 2 = "HH:mm" string, field 3 = time_to_arrival_seconds }
                    byte[] stepDist = AaProto.readBytes(p, off, len, 1);
                    if (stepDist != null) {
                        byte[] dObj = AaProto.readBytes(stepDist, 0, stepDist.length, 1);
                        if (dObj != null) {
                            int m = (int) AaProto.readVarint(dObj, 0, dObj.length, 1, -1L);
                            if (m >= 0) nextM = m;
                        }
                    }
                    byte[] dest = AaProto.readBytes(p, off, len, 2);
                    if (dest != null) {
                        byte[] dObj = AaProto.readBytes(dest, 0, dest.length, 1);
                        if (dObj != null) {
                            int m = (int) AaProto.readVarint(dObj, 0, dObj.length, 1, -1L);
                            if (m >= 0) remainM = m;
                        }
                        long etaSec = AaProto.readVarint(dest, 0, dest.length, 3, -1L);
                        if (etaSec >= 0) etaMin = Math.max(0, (int) Math.round(etaSec / 60.0));
                    }
                    if (remainM > 0 || nextM > 0) {
                        active = true;
                        lastMs = System.currentTimeMillis();
                        logState("pos");
                    }
                    break;
                }
                default:
                    L.i(String.format(Locale.US, "AA nav: msg 0x%04X (%dB)", id, len));
                    break;
            }
        } catch (Exception e) {
            L.i("AA nav parse error: " + e.getMessage());
        }
    }

    private static void logState(String src) {
        int ec = effectiveCode();
        String sig = ec + "|" + (nextM / 10) + "|" + (remainM / 100) + "|" + etaMin + "|" + road;
        if (!sig.equals(lastLogSig)) {
            lastLogSig = sig;
            L.i(String.format(Locale.US, "AA nav (%s): code=%d next=%dm remain=%dm eta=%dmin road=%s",
                    src, ec, nextM, remainM, etaMin, road));
        }
    }

    /** Legacy NavigationNextTurnEvent (0x8004): event + side (1=left, 2=right). */
    private static int mapManeuver(int event, int side) {
        boolean left = (side == 1), right = (side == 2);
        return switch (event) {
            case 19 -> 34; // DESTINATION / arrive
            case 10 -> 103; // MERGE
            case 11, 12, 13 -> left ? 40 : right ? 50 : 72; // ROUNDABOUT
            case 9 -> left ? 7 : right ? 23 : 87; // FORK
            case 8 -> left ? 8 : right ? 24 : 87; // OFF_RAMP
            case 6 -> right ? 32 : 96; // U_TURN
            case 3 -> left ? 2 : right ? 18 : 87; // SLIGHT_TURN
            case 5 -> left ? 1 : right ? 17 : 87; // SHARP_TURN
            case 4 -> left ? 0 : right ? 16 : 87; // TURN
            default -> 87; // STRAIGHT
        };
    }

    /** AAP 1.7 NavigationManeuver.Type enum mapping (verified against live Google Maps turns). */
    private static int mapModernManeuver(int type) {
        return switch (type) {
            case 3 -> 7;   // KEEP_LEFT
            case 4 -> 23;  // KEEP_RIGHT
            case 5 -> 2;   // TURN_SLIGHT_LEFT
            case 6 -> 18;  // TURN_SLIGHT_RIGHT
            case 7 -> 0;   // TURN_NORMAL_LEFT
            case 8 -> 16;  // TURN_NORMAL_RIGHT
            case 9 -> 1;   // TURN_SHARP_LEFT
            case 10 -> 17; // TURN_SHARP_RIGHT
            case 11 -> 96; // U_TURN_LEFT
            case 12 -> 32; // U_TURN_RIGHT
            case 13, 14 -> 87; // ON_RAMP
            case 15, 17 -> 8;  // OFF_RAMP left
            case 16, 18 -> 24; // OFF_RAMP right
            case 20, 21, 22 -> 103; // MERGE
            case 32, 33, 34 -> 40;  // ROUNDABOUT left
            case 35, 36, 37 -> 50;  // ROUNDABOUT right
            case 23, 24, 25, 26, 27, 28, 29, 30, 31 -> 72; // ROUNDABOUT generic
            default -> 87; // STRAIGHT / DEPART / NAME_CHANGE
        };
    }
}
