package ph.trailwatch.hikerphone;

import android.location.Location;

/** Inactivity thresholds follow the proposal; the movement threshold must be set by the operator. */
public final class InactivityMonitor {
    public enum Transition { NONE, MOVED, PROMPT, EMERGENCY }

    public static final long STILLNESS_TIMEOUT_MS = 30L * 60L * 1000L;
    public static final long RESPONSE_TIMEOUT_MS = 15L * 1000L;
    private static final double EARTH_RADIUS_METERS = 6_371_008.8;

    private final float movementThresholdMeters;
    private final boolean enabled;
    private final long stillnessTimeoutMillis;
    private final long responseTimeoutMillis;
    private Location lastAndroidLocation;
    private double lastLatitude;
    private double lastLongitude;
    private boolean hasLastMovementLocation;
    private long lastMovementElapsedMs;
    private long promptStartedElapsedMs;
    private boolean prompted;
    private boolean emergencyRaised;

    public InactivityMonitor(float movementThresholdMeters) {
        this(movementThresholdMeters, STILLNESS_TIMEOUT_MS, RESPONSE_TIMEOUT_MS);
    }

    public InactivityMonitor(float movementThresholdMeters, long stillnessTimeoutMillis,
                             long responseTimeoutMillis) {
        if (!Float.isFinite(movementThresholdMeters) || movementThresholdMeters < 0f) {
            throw new IllegalArgumentException("Movement threshold must be a non-negative number of meters");
        }
        if (stillnessTimeoutMillis <= 0L || responseTimeoutMillis <= 0L) {
            throw new IllegalArgumentException("Inactivity timeouts must be positive");
        }
        this.movementThresholdMeters = movementThresholdMeters;
        this.enabled = movementThresholdMeters > 0f;
        this.stillnessTimeoutMillis = stillnessTimeoutMillis;
        this.responseTimeoutMillis = responseTimeoutMillis;
    }

    /** Blank and zero thresholds disable monitoring; supplied for configuration and plain JVM tests. */
    public InactivityMonitor(String movementThresholdMeters) {
        this(parseThreshold(movementThresholdMeters));
    }

    private static float parseThreshold(String threshold) {
        if (threshold == null || threshold.trim().isEmpty()) return 0f;
        return Float.parseFloat(threshold.trim());
    }

    public Transition onLocation(Location location, long nowElapsedMs) {
        if (!enabled || !isUsableMovementFix(location)) return Transition.NONE;
        double latitude = location.getLatitude();
        double longitude = location.getLongitude();
        if (!hasLastMovementLocation) {
            rememberMovement(latitude, longitude, nowElapsedMs);
            lastAndroidLocation = new Location(location);
            return Transition.NONE;
        }
        if (prompted || emergencyRaised) return Transition.NONE;
        double distance = lastAndroidLocation == null
                ? distanceMeters(lastLatitude, lastLongitude, latitude, longitude)
                : lastAndroidLocation.distanceTo(location);
        double previousAccuracy = lastAndroidLocation != null && lastAndroidLocation.hasAccuracy()
                ? lastAndroidLocation.getAccuracy() : 0d;
        double uncertainty = Math.hypot(previousAccuracy, location.getAccuracy());
        if (distance >= movementThresholdMeters + uncertainty) {
            rememberMovement(latitude, longitude, nowElapsedMs);
            lastAndroidLocation = new Location(location);
            return Transition.MOVED;
        }
        return check(nowElapsedMs);
    }

    private static boolean isUsableMovementFix(Location location) {
        if (location == null || !location.hasAccuracy()) return false;
        float accuracy = location.getAccuracy();
        if (!Float.isFinite(accuracy) || accuracy < 0f || accuracy > 50f) return false;
        long ageMillis = System.currentTimeMillis() - location.getTime();
        if (ageMillis < 0L || ageMillis > 10_000L) return false;
        return android.os.Build.VERSION.SDK_INT >= 31
                ? !location.isMock() : !location.isFromMockProvider();
    }

    /** Coordinate-based entry point keeps the timer logic testable without Android Location objects. */
    public Transition onLocation(double latitude, double longitude, boolean hasAccuracy, long nowElapsedMs) {
        if (!enabled || !hasAccuracy || !Double.isFinite(latitude) || !Double.isFinite(longitude)) {
            return Transition.NONE;
        }
        lastAndroidLocation = null;
        if (!hasLastMovementLocation) {
            rememberMovement(latitude, longitude, nowElapsedMs);
            return Transition.NONE;
        }
        if (prompted || emergencyRaised) return Transition.NONE;
        if (distanceMeters(lastLatitude, lastLongitude, latitude, longitude) >= movementThresholdMeters) {
            rememberMovement(latitude, longitude, nowElapsedMs);
            return Transition.MOVED;
        }
        return check(nowElapsedMs);
    }

    public Transition check(long nowElapsedMs) {
        if (!enabled || !hasLastMovementLocation || emergencyRaised) return Transition.NONE;
        if (!prompted && nowElapsedMs - lastMovementElapsedMs >= stillnessTimeoutMillis) {
            prompted = true;
            promptStartedElapsedMs = nowElapsedMs;
            return Transition.PROMPT;
        }
        if (prompted && nowElapsedMs - promptStartedElapsedMs >= responseTimeoutMillis) {
            emergencyRaised = true;
            return Transition.EMERGENCY;
        }
        return Transition.NONE;
    }

    public boolean respondOkay(long nowElapsedMs) {
        if (!enabled || !prompted || emergencyRaised) return false;
        if (nowElapsedMs - promptStartedElapsedMs >= responseTimeoutMillis) {
            emergencyRaised = true;
            return false;
        }
        prompted = false;
        lastMovementElapsedMs = nowElapsedMs;
        promptStartedElapsedMs = 0;
        return true;
    }

    private void rememberMovement(double latitude, double longitude, long nowElapsedMs) {
        lastLatitude = latitude;
        lastLongitude = longitude;
        hasLastMovementLocation = true;
        lastMovementElapsedMs = nowElapsedMs;
    }

    private static double distanceMeters(double lat1, double lon1, double lat2, double lon2) {
        double latDelta = Math.toRadians(lat2 - lat1);
        double lonDelta = Math.toRadians(lon2 - lon1);
        double sinLat = Math.sin(latDelta / 2.0);
        double sinLon = Math.sin(lonDelta / 2.0);
        double a = sinLat * sinLat
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * sinLon * sinLon;
        return 2.0 * EARTH_RADIUS_METERS * Math.asin(Math.sqrt(Math.min(1.0, a)));
    }

    public boolean isPrompted() { return prompted && !emergencyRaised; }
    public boolean isEmergencyRaised() { return emergencyRaised; }
    public float getMovementThresholdMeters() { return movementThresholdMeters; }
    public long getStillnessTimeoutMillis() { return stillnessTimeoutMillis; }
    public long getResponseTimeoutMillis() { return responseTimeoutMillis; }
    public long secondsRemaining(long nowElapsedMs) {
        if (!isPrompted()) return 0L;
        long remaining = responseTimeoutMillis - (nowElapsedMs - promptStartedElapsedMs);
        return Math.max(0L, (remaining + 999L) / 1000L);
    }
}
