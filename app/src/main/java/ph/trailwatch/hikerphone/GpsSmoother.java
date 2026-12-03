package ph.trailwatch.hikerphone;

import android.location.Location;
import android.os.SystemClock;

/**
 * Reduces GPS drift and rejects bad fixes. Version 2: handles poor signal (mountains, canopy, canyons).
 * It never modifies the raw Location. Keep storing raw lat/lng as-is and store this
 * result in separate fields (filteredLat, filteredLng, filteredAccuracyM, filteredLocked,
 * filteredHeld, filteredQuality).
 *
 * Stages:
 *  1. Quality gate: fixes with accuracy over MAX_ACCURACY_M are not used. The last position is
 *     repeated (held = true) and its reported uncertainty grows with time.
 *  2. Jump gate: a fix farther away than a hiker could plausibly have travelled is treated as
 *     multipath. It is skipped unless it persists for JUMP_ACCEPT_FIXES fixes in a row.
 *  3. Kalman filter: each accepted fix is weighted by its reported accuracy.
 *  4. Stationary lock: when trusted Doppler speed says "not moving", the position is frozen.
 *     Doppler speed is mostly immune to multipath position jumps, so a jump with near-zero
 *     speed does not release the lock.
 *
 * No filter can create accuracy that the signal does not contain. Always show or store
 * quality + accuracyM so the data is not read as more precise than it is.
 * All constants are starting points: tune them with field tests.
 */
public final class GpsSmoother {

    public enum Quality { GOOD, DEGRADED, POOR }

    public static final class Result {
        public final double latitude;
        public final double longitude;
        public final float accuracyM;
        public final boolean locked;   // held at the stationary anchor
        public final boolean held;     // this fix was rejected; last known position repeated
        public final Quality quality;  // quality of the incoming fix

        Result(double latitude, double longitude, float accuracyM,
               boolean locked, boolean held, Quality quality) {
            this.latitude = latitude;
            this.longitude = longitude;
            this.accuracyM = accuracyM;
            this.locked = locked;
            this.held = held;
            this.quality = quality;
        }
    }

    private static final float GOOD_ACCURACY_M = 25f;
    private static final float MAX_ACCURACY_M = 100f;      // above this the fix is not used
    private static final long MAX_AGE_MS = 10_000L;        // stale fixes are ignored
    private static final float PROCESS_NOISE_MPS = 1.5f;   // how fast the true position may change
    private static final float MAX_HIKER_SPEED_MPS = 5f;   // jump gate: faster than this is implausible
    private static final int JUMP_ACCEPT_FIXES = 5;        // persistent "jump" is accepted as real
    private static final float STILL_SPEED_MPS = 0.5f;
    private static final float MOVE_SPEED_MPS = 1.0f;
    private static final float TRUSTED_SPEED_ACCURACY_MPS = 1.0f;
    private static final float MIN_RELEASE_GATE_M = 8f;
    private static final int LOCK_AFTER_FIXES = 5;
    private static final int RELEASE_AFTER_FIXES = 3;           // good signal
    private static final int RELEASE_AFTER_FIXES_DEGRADED = 6;  // weak signal: be more patient

    private boolean hasState;
    private double lat;
    private double lng;
    private float variance;     // m^2
    private long lastTimeMs;    // time of the last ACCEPTED fix

    private boolean locked;
    private double anchorLat;
    private double anchorLng;
    private float anchorAccuracy;
    private int stillCount;
    private int awayCount;
    private int outlierCount;

    /**
     * Android wrapper. Staleness is checked here; the numeric core below has no Android dependency.
     */
    public synchronized Result filter(Location loc) {
        if (loc == null) return null;
        long fixMs = loc.getElapsedRealtimeNanos() / 1_000_000L;
        if (SystemClock.elapsedRealtime() - fixMs > MAX_AGE_MS) return null;

        float accuracy = loc.hasAccuracy() ? loc.getAccuracy() : Float.MAX_VALUE;
        float speed = loc.hasSpeed() ? loc.getSpeed() : -1f;
        float speedAccuracy = loc.hasSpeedAccuracy()
                ? loc.getSpeedAccuracyMetersPerSecond() : -1f;
        return filter(loc.getLatitude(), loc.getLongitude(), accuracy, speed, speedAccuracy, fixMs);
    }

    /** Filters plain values; timeMs is the fix time in elapsed-realtime milliseconds. */
    public synchronized Result filter(double latitude, double longitude, float accuracyM,
                                      float speedMps, float speedAccuracyMps, long timeMs) {
        if (!Double.isFinite(latitude) || !Double.isFinite(longitude) || timeMs < 0L) return null;
        float acc = Float.isFinite(accuracyM) && accuracyM >= 0f
                ? Math.max(accuracyM, 1f) : Float.MAX_VALUE;
        Quality q = classify(acc);

        if (q == Quality.POOR) {
            return hasState ? snapshot(true, q, timeMs) : null;
        }
        if (!hasState) {
            seed(latitude, longitude, acc, timeMs);
            return snapshot(false, q, timeMs);
        }

        float speed = trustedSpeed(speedMps, speedAccuracyMps);
        if (locked) {
            float dist = distanceMeters(anchorLat, anchorLng, latitude, longitude);
            float gate = Math.max(MIN_RELEASE_GATE_M, anchorAccuracy + acc);
            boolean movingBySpeed = speed >= MOVE_SPEED_MPS;
            boolean movedByDistance = dist > gate && (speed < 0 || speed >= STILL_SPEED_MPS);
            awayCount = (movingBySpeed || movedByDistance) ? awayCount + 1 : 0;

            int needed = (q == Quality.GOOD) ? RELEASE_AFTER_FIXES : RELEASE_AFTER_FIXES_DEGRADED;
            if (awayCount >= needed) {
                locked = false;
                stillCount = 0;
                awayCount = 0;
                outlierCount = 0;
                seed(latitude, longitude, acc, timeMs);
                return snapshot(false, q, timeMs);
            }
            return snapshot(false, q, timeMs);
        }

        float jump = distanceMeters(lat, lng, latitude, longitude);
        double dtS = Math.max(0L, timeMs - lastTimeMs) / 1000.0;
        double plausible = MAX_HIKER_SPEED_MPS * dtS + 3.0 * (Math.sqrt(variance) + acc);
        if (jump > plausible) {
            outlierCount++;
            if (outlierCount < JUMP_ACCEPT_FIXES) return snapshot(true, q, timeMs);
            outlierCount = 0;
            stillCount = 0;
            seed(latitude, longitude, acc, timeMs);
            return snapshot(false, q, timeMs);
        }
        outlierCount = 0;

        variance += dtS * PROCESS_NOISE_MPS * PROCESS_NOISE_MPS;
        float gain = variance / (variance + acc * acc);
        lat += gain * (latitude - lat);
        lng += gain * (longitude - lng);
        variance = (1f - gain) * variance;
        lastTimeMs = timeMs;

        if (speed >= 0) stillCount = speed < STILL_SPEED_MPS ? stillCount + 1 : 0;
        if (stillCount >= LOCK_AFTER_FIXES) {
            locked = true;
            anchorLat = lat;
            anchorLng = lng;
            anchorAccuracy = (float) Math.sqrt(variance);
            awayCount = 0;
        }
        return snapshot(false, q, timeMs);
    }

    public synchronized void reset() {
        hasState = false;
        locked = false;
        stillCount = 0;
        awayCount = 0;
        outlierCount = 0;
    }

    private Result snapshot(boolean held, Quality q, long nowMs) {
        if (locked) {
            return new Result(anchorLat, anchorLng, anchorAccuracy, true, held, q);
        }
        double growth = held
                ? Math.max(0L, nowMs - lastTimeMs) * PROCESS_NOISE_MPS * PROCESS_NOISE_MPS / 1000.0
                : 0.0;
        float accuracy = (float) Math.sqrt(variance + growth);
        return new Result(lat, lng, accuracy, false, held, q);
    }

    private void seed(double latitude, double longitude, float acc, long fixMs) {
        lat = latitude;
        lng = longitude;
        variance = acc * acc;
        lastTimeMs = fixMs;
        hasState = true;
    }

    private static Quality classify(float acc) {
        if (acc <= GOOD_ACCURACY_M) return Quality.GOOD;
        if (acc <= MAX_ACCURACY_M) return Quality.DEGRADED;
        return Quality.POOR;
    }

    /** Returns a Doppler speed only when its reported uncertainty is usable. */
    private static float trustedSpeed(float speedMps, float speedAccuracyMps) {
        if (!Float.isFinite(speedMps) || speedMps < 0f) return -1f;
        if (Float.isFinite(speedAccuracyMps)
                && speedAccuracyMps > TRUSTED_SPEED_ACCURACY_MPS) return -1f;
        return speedMps;
    }

    private static float distanceMeters(double lat1, double lng1, double lat2, double lng2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double sinLat = Math.sin(dLat / 2.0);
        double sinLng = Math.sin(dLng / 2.0);
        double a = sinLat * sinLat
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * sinLng * sinLng;
        return (float) (6_371_008.8 * 2.0 * Math.asin(Math.sqrt(Math.min(1.0, a))));
    }
}
