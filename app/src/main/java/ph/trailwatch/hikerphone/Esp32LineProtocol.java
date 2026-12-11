package ph.trailwatch.hikerphone;

import java.util.Locale;

/** Pure-Java formatter and parser for the approved ESP32 text-line contract. */
public final class Esp32LineProtocol {
    private static final int MAX_LINE_LENGTH_WITH_NEWLINE = 100;

    private Esp32LineProtocol() { }

    /**
     * Builds a GPS observation line without its terminating newline.
     * Returns null when a required value is invalid or the wire line would exceed 100 characters.
     */
    public static String buildGpsLine(String nodeId, Double lat, Double lon, Number accuracyM,
                                      Integer satellites, Integer batteryPct, String quality,
                                      HikerFlags flags) {
        if (!isValidNodeId(nodeId) || lat == null || lon == null || accuracyM == null || batteryPct == null
                || flags == null) return null;

        double latitude = lat;
        double longitude = lon;
        double accuracy = accuracyM.doubleValue();
        if (!Double.isFinite(latitude) || latitude < -90d || latitude > 90d
                || !Double.isFinite(longitude) || longitude < -180d || longitude > 180d
                || !Double.isFinite(accuracy) || accuracy < 0d
                || batteryPct < 0 || batteryPct > 100
                || satellites != null && satellites < 0) {
            return null;
        }

        int satelliteCount = satellites == null ? 0 : satellites;
        String safeQuality = sanitizeQuality(quality);
        if (safeQuality.isEmpty()) safeQuality = "NA";

        String flagDigits = new StringBuilder(5)
                .append(flags.linkLost ? '1' : '0')
                .append(flags.lowBattery ? '1' : '0')
                .append(flags.emergency ? '1' : '0')
                .append(flags.turnBackReceived ? '1' : '0')
                .append(flags.testMode ? '1' : '0')
                .toString();

        String line = String.format(Locale.US, "GPS,%s,%.6f,%.6f,%.1f,%d,%d,%s,%s",
                nodeId, latitude, longitude, accuracy, satelliteCount, batteryPct, safeQuality, flagDigits);
        return line.length() + 1 <= MAX_LINE_LENGTH_WITH_NEWLINE ? line : null;
    }

    /** Parses a base reply line; malformed or unsupported messages return null. */
    public static HikerDownlink parseDownlinkLine(String line) {
        if (line == null) return null;
        String[] fields = line.split(",", -1);
        if (fields.length != 4 || !"D".equals(fields[0]) || !isValidNodeId(fields[1])
                || fields[2].isEmpty() || !containsOnlyAsciiDigits(fields[2])) {
            return null;
        }

        final int sequence;
        try {
            sequence = Integer.parseInt(fields[2]);
        } catch (NumberFormatException invalidSequence) {
            return null;
        }
        if (sequence < 0 || sequence > 65_535) return null;

        HikerDownlink.Type type;
        switch (fields[3]) {
            case "ACK":
                type = HikerDownlink.Type.ACKNOWLEDGEMENT;
                break;
            case "OFF_TRAIL_ALERT":
                type = HikerDownlink.Type.ALERT;
                break;
            case "SOS_ACK":
                type = HikerDownlink.Type.SOS_RECEIVED;
                break;
            case "STORM_TURN_BACK":
                type = HikerDownlink.Type.STORM_TURN_BACK;
                break;
            default:
                return null;
        }
        return new HikerDownlink(fields[1], null, (long) sequence, type);
    }

    /** Returns true for a board debug line beginning with # after trimming. */
    public static boolean isBoardDebugLine(String line) {
        return line != null && line.trim().startsWith("#");
    }

    /** Parses a board TX line and returns its 16-bit sequence, or null when malformed. */
    public static Integer parseTxSequence(String line) {
        if (line == null || !line.startsWith("TX,")) return null;
        int comma = line.indexOf(',', 3);
        if (comma >= 0 || line.length() <= 3) return null;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (ch < 0x20 || ch > 0x7e) return null;
        }
        String digits = line.substring(3);
        if (!containsOnlyAsciiDigits(digits)) return null;
        try {
            int sequence = Integer.parseInt(digits);
            return sequence <= 65_535 ? sequence : null;
        } catch (NumberFormatException invalidSequence) {
            return null;
        }
    }

    private static boolean isValidNodeId(String nodeId) {
        if (nodeId == null || nodeId.isEmpty() || nodeId.length() > 16) return false;
        for (int i = 0; i < nodeId.length(); i++) {
            char ch = nodeId.charAt(i);
            if (ch < 0x21 || ch > 0x7e || ch == ',') return false;
        }
        return true;
    }

    private static String sanitizeQuality(String quality) {
        if (quality == null || quality.isEmpty()) return "";
        StringBuilder safe = new StringBuilder(quality.length());
        for (int i = 0; i < quality.length(); i++) {
            char ch = quality.charAt(i);
            if (ch >= 'A' && ch <= 'Z' || ch >= 'a' && ch <= 'z'
                    || ch >= '0' && ch <= '9' || ch == '_') {
                safe.append(ch);
            }
        }
        return safe.toString();
    }

    private static boolean containsOnlyAsciiDigits(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (value.charAt(i) < '0' || value.charAt(i) > '9') return false;
        }
        return true;
    }
}
