package ph.trailwatch.hikerphone;

import android.location.Location;
import android.os.Build;
import org.json.JSONException;
import org.json.JSONObject;
import java.time.Instant;

/** A local GPS observation. This is not an uplink or a radio packet. */
public final class GpsSample {
    public final String nodeId;
    public final String capturedAt;
    public final Double latitude;
    public final Double longitude;
    public final Float accuracyMeters;
    public final Float speedMetersPerSecond;
    public final Float bearingDegrees;
    public final Double altitudeMeters;
    public final String provider;
    public final String quality;
    public final boolean stale;
    public final boolean mock;
    public final Integer satellitesUsed;
    public final Integer phoneBatteryPercent;
    public final HikerFlags flags;
    public final boolean estimated;
    public final String gpsState;
    public final Long lastGoodFixAgeSeconds;
    public final Integer satellitesVisible;
    public final Double estimatedLatitude;
    public final Double estimatedLongitude;
    public final Float estimatedAccuracyM;

    public final Double filteredLatitude;
    public final Double filteredLongitude;
    public final Float filteredAccuracyM;
    public final boolean filteredLocked;
    public final boolean filteredHeld;
    public final String filteredQuality;

    public static long fixAgeMs(Location location) {
        long nanos = location.getElapsedRealtimeNanos();
        if (nanos > 0L) {
            return (android.os.SystemClock.elapsedRealtimeNanos() - nanos) / 1_000_000L;
        }
        return System.currentTimeMillis() - location.getTime();
    }

    public GpsSample(String nodeId, Location location, Integer satellitesUsed, Integer batteryPercent, HikerFlags flags) {
        this(nodeId, location, satellitesUsed, batteryPercent, flags, null);
    }

    public GpsSample(String nodeId, Location location, Integer satellitesUsed, Integer batteryPercent,
                     HikerFlags flags, GpsSmoother.Result filteredPosition) {
        this(nodeId, location, satellitesUsed, batteryPercent, flags, filteredPosition, false,
                null, null, null);
    }

    public GpsSample(String nodeId, Location location, Integer satellitesUsed, Integer batteryPercent,
                     HikerFlags flags, GpsSmoother.Result filteredPosition, String gpsState,
                     Long lastGoodFixAgeSeconds, Integer satellitesVisible) {
        this(nodeId, location, satellitesUsed, batteryPercent, flags, filteredPosition, false,
                gpsState, lastGoodFixAgeSeconds, satellitesVisible);
    }

    public static GpsSample fromEstimatedLocation(String nodeId, Location location,
                                                   Integer batteryPercent, HikerFlags flags) {
        return fromEstimatedLocation(nodeId, location, batteryPercent, flags, null, null);
    }

    public static GpsSample fromEstimatedLocation(String nodeId, Location location,
                                                   Integer batteryPercent, HikerFlags flags,
                                                   Long lastGoodFixAgeSeconds, Integer satellitesVisible) {
        return new GpsSample(nodeId, location, null, batteryPercent, flags, null, true,
                "ESTIMATED", lastGoodFixAgeSeconds, satellitesVisible);
    }

    private GpsSample(String nodeId, Location location, Integer satellitesUsed, Integer batteryPercent,
                      HikerFlags flags, GpsSmoother.Result filteredPosition, boolean estimated,
                      String gpsState, Long lastGoodFixAgeSeconds, Integer satellitesVisible) {
        this.nodeId = nodeId;
        this.capturedAt = Instant.now().toString();
        this.latitude = estimated ? null : location.getLatitude();
        this.longitude = estimated ? null : location.getLongitude();
        this.accuracyMeters = !estimated && location.hasAccuracy() ? location.getAccuracy() : null;
        this.speedMetersPerSecond = !estimated && location.hasSpeed() ? location.getSpeed() : null;
        this.bearingDegrees = !estimated && location.hasBearing() ? location.getBearing() : null;
        this.altitudeMeters = !estimated && location.hasAltitude() ? location.getAltitude() : null;
        this.provider = estimated ? "fused" : location.getProvider();
        this.estimated = estimated;
        this.gpsState = gpsState != null ? gpsState : estimated ? "ESTIMATED"
                : accuracyMeters != null && accuracyMeters <= 25f ? "GOOD" : "WEAK";
        this.lastGoodFixAgeSeconds = lastGoodFixAgeSeconds;
        this.satellitesVisible = satellitesVisible;
        this.estimatedLatitude = estimated ? location.getLatitude() : null;
        this.estimatedLongitude = estimated ? location.getLongitude() : null;
        this.estimatedAccuracyM = estimated && location.hasAccuracy() ? location.getAccuracy() : null;
        this.stale = fixAgeMs(location) > 10_000L;
        this.mock = Build.VERSION.SDK_INT >= 31 ? location.isMock() : location.isFromMockProvider();
        Float sampleAccuracy = estimated ? estimatedAccuracyM : accuracyMeters;
        if (stale || mock || sampleAccuracy == null || !Float.isFinite(sampleAccuracy)
                || sampleAccuracy > 50f) {
            this.quality = "POOR";
        } else if (sampleAccuracy <= 15f) {
            this.quality = "GOOD";
        } else {
            this.quality = "FAIR";
        }
        this.filteredLatitude = estimated || filteredPosition == null ? null : filteredPosition.latitude;
        this.filteredLongitude = estimated || filteredPosition == null ? null : filteredPosition.longitude;
        this.filteredAccuracyM = estimated || filteredPosition == null ? null : filteredPosition.accuracyM;
        this.filteredLocked = !estimated && filteredPosition != null && filteredPosition.locked;
        this.filteredHeld = !estimated && filteredPosition != null && filteredPosition.held;
        this.filteredQuality = estimated || filteredPosition == null || filteredPosition.quality == null
                ? null : filteredPosition.quality.name();
        this.satellitesUsed = satellitesUsed;
        this.phoneBatteryPercent = batteryPercent;
        this.flags = flags;
    }

    public boolean qualifiesAsInitialFix() {
        return !stale && !mock && accuracyMeters != null && Float.isFinite(accuracyMeters)
                && accuracyMeters <= 500f;
    }

    public JSONObject toJson() throws JSONException {
        JSONObject row = new JSONObject();
        row.put("record_type", "local_gps_observation");
        row.put("source", flags != null && flags.testMode ? "TEST" : "REAL");
        row.put("node_id", nodeId);
        row.put("captured_at_utc", capturedAt);
        row.put("latitude", latitude == null ? JSONObject.NULL : latitude);
        row.put("longitude", longitude == null ? JSONObject.NULL : longitude);
        row.put("estimated", estimated);
        if (estimated) {
            row.put("estimated_latitude", estimatedLatitude == null ? JSONObject.NULL : estimatedLatitude);
            row.put("estimated_longitude", estimatedLongitude == null ? JSONObject.NULL : estimatedLongitude);
            row.put("estimated_accuracy_m", estimatedAccuracyM == null ? JSONObject.NULL : estimatedAccuracyM);
        }
        if (filteredLatitude != null && filteredLongitude != null && filteredAccuracyM != null) {
            row.put("filtered_latitude", filteredLatitude);
            row.put("filtered_longitude", filteredLongitude);
            row.put("filtered_accuracy_m", filteredAccuracyM);
            row.put("filtered_locked", filteredLocked);
            row.put("filtered_held", filteredHeld);
            row.put("filtered_quality", filteredQuality == null ? JSONObject.NULL : filteredQuality);
        }
        row.put("gps_accuracy_m", accuracyMeters == null ? JSONObject.NULL : accuracyMeters);
        row.put("gps_speed_mps", speedMetersPerSecond == null ? JSONObject.NULL : speedMetersPerSecond);
        row.put("gps_bearing_deg", bearingDegrees == null ? JSONObject.NULL : bearingDegrees);
        row.put("gps_altitude_m", altitudeMeters == null ? JSONObject.NULL : altitudeMeters);
        row.put("gps_provider", provider == null ? JSONObject.NULL : provider);
        row.put("gps_quality", quality);
        row.put("gps_state", gpsState);
        row.put("last_good_fix_age_s", lastGoodFixAgeSeconds == null ? JSONObject.NULL : lastGoodFixAgeSeconds);
        row.put("satellites_visible", satellitesVisible == null ? JSONObject.NULL : satellitesVisible);
        row.put("gps_stale", stale);
        row.put("gps_mock", mock);
        row.put("satellites_used_in_fix", satellitesUsed == null ? JSONObject.NULL : satellitesUsed);
        row.put("phone_battery_percent", phoneBatteryPercent == null ? JSONObject.NULL : phoneBatteryPercent);
        if (flags != null) {
            JSONObject rowFlags = new JSONObject();
            rowFlags.put("link_lost", flags.linkLost);
            rowFlags.put("low_battery", flags.lowBattery);
            rowFlags.put("emergency", flags.emergency);
            rowFlags.put("turn_back_received", flags.turnBackReceived);
            rowFlags.put("test_mode", flags.testMode);
            row.put("flags", rowFlags);
        }
        return row;
    }
}
