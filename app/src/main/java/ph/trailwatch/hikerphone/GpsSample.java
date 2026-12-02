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
    public final double latitude;
    public final double longitude;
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

    public GpsSample(String nodeId, Location location, Integer satellitesUsed, Integer batteryPercent, HikerFlags flags) {
        this.nodeId = nodeId;
        this.capturedAt = Instant.now().toString();
        this.latitude = location.getLatitude();
        this.longitude = location.getLongitude();
        this.accuracyMeters = location.hasAccuracy() ? location.getAccuracy() : null;
        this.speedMetersPerSecond = location.hasSpeed() ? location.getSpeed() : null;
        this.bearingDegrees = location.hasBearing() ? location.getBearing() : null;
        this.altitudeMeters = location.hasAltitude() ? location.getAltitude() : null;
        this.provider = location.getProvider();
        long ageMillis = System.currentTimeMillis() - location.getTime();
        this.stale = ageMillis > 10_000L;
        this.mock = Build.VERSION.SDK_INT >= 31 ? location.isMock() : location.isFromMockProvider();
        if (stale || mock || accuracyMeters == null || !Float.isFinite(accuracyMeters)
                || accuracyMeters > 50f) {
            this.quality = "POOR";
        } else if (accuracyMeters <= 15f) {
            this.quality = "GOOD";
        } else {
            this.quality = "FAIR";
        }
        this.satellitesUsed = satellitesUsed;
        this.phoneBatteryPercent = batteryPercent;
        this.flags = flags;
    }

    public boolean qualifiesAsInitialFix() {
        return !stale && !mock && accuracyMeters != null && Float.isFinite(accuracyMeters)
                && accuracyMeters < 50f;
    }

    public JSONObject toJson() throws JSONException {
        JSONObject row = new JSONObject();
        row.put("record_type", "local_gps_observation");
        row.put("source", flags != null && flags.testMode ? "TEST" : "REAL");
        row.put("node_id", nodeId);
        row.put("captured_at_utc", capturedAt);
        row.put("latitude", latitude);
        row.put("longitude", longitude);
        row.put("gps_accuracy_m", accuracyMeters == null ? JSONObject.NULL : accuracyMeters);
        row.put("gps_speed_mps", speedMetersPerSecond == null ? JSONObject.NULL : speedMetersPerSecond);
        row.put("gps_bearing_deg", bearingDegrees == null ? JSONObject.NULL : bearingDegrees);
        row.put("gps_altitude_m", altitudeMeters == null ? JSONObject.NULL : altitudeMeters);
        row.put("gps_provider", provider == null ? JSONObject.NULL : provider);
        row.put("gps_quality", quality);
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
