package ph.trailwatch.hikerphone;

import android.util.Log;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.location.GnssStatus;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.BatteryManager;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.os.Vibrator;
import android.os.VibrationEffect;
import android.widget.Toast;

import com.google.android.gms.common.ConnectionResult;
import com.google.android.gms.common.GoogleApiAvailability;
import com.google.android.gms.location.FusedLocationProviderClient;
import com.google.android.gms.location.LocationCallback;
import com.google.android.gms.location.LocationRequest;
import com.google.android.gms.location.LocationResult;
import com.google.android.gms.location.LocationServices;
import com.google.android.gms.location.Priority;

import org.json.JSONObject;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class LocationTrackingService extends Service {
    public interface Listener {
        void onSample(GpsSample sample, long recordCount);
        void onGpsFix(Location location, Integer satellitesUsed, long recordCount);
        void onBatteryUpdate(int percent, boolean charging, long updatedAtMillis);
        void onStatus(String message, boolean active);
        void onSafetyEvent(String eventType, String message, boolean urgent, HikerFlags flags);
        void onInactivityPrompt(long secondsRemaining);
        default void onTransportStateChanged(TransportType type, ConnectionState state,
                                             String message, String deviceName) { }
    }

    private static final String TRACKING_CHANNEL_ID = "gps_tracking";
    private static final String ALERT_CHANNEL_ID = "safety_alerts";
    private static final int TRACKING_NOTIFICATION_ID = 41;
    private static final int SAFETY_NOTIFICATION_ID = 42;
    private static final String EXTRA_NODE_ID = "node_id";
    private final Binder binder = new LocalBinder();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private LocationManager locationManager;
    private FusedLocationProviderClient fusedLocationClient;
    private LocationCallback fusedLocationCallback;
    private long fusedUpdateGeneration;
    private GnssStatus.Callback gnssCallback;
    private int satellitesVisible = -1;
    private int satellitesUsed = -1;
    private Float bestSatelliteCn0DbHz;
    private String nodeId;
    private Listener listener;
    private LocalSampleStore store;
    private HikerSafetyState safetyState;
    private InactivityMonitor inactivityMonitor;
    private final GpsSmoother gpsSmoother = new GpsSmoother();
    private TransportManager transportManager;
    private boolean active;
    private android.os.PowerManager.WakeLock trackingWakeLock;
    private boolean batteryReceiverRegistered;
    private Integer currentBatteryPercent;
    private long recordCount;
    private long sessionRecordCount;
    private long trackingStartedAtMillis;
    private long trackingStartedElapsedMs;
    private long lastGpsFixTimeMillis;
    private long lastGpsFixElapsedMs;
    private long lastGoodFixElapsedMs;
    private Float lastGoodFixAccuracyM;
    private Float latestGpsAccuracyM;
    private long lastFusedFixElapsedMs;
    private boolean receivedGpsFix;
    private String gpsState = "LOST";
    private long gpsStateStartedElapsedMs;
    private long gpsLostStartedElapsedMs;
    private long longestLostGapMs;
    private long lastGpsNudgeElapsedMs;
    private boolean sessionSummaryWritten;
    private final Map<String, Long> gpsStateDurationsMs = new HashMap<>();
    private boolean checkpointCapturing;
    private long checkpointCaptureStartedElapsedMs;
    private final List<double[]> checkpointFixes = new ArrayList<>();

    private final TransportManager.Listener transportObserver = new TransportManager.Listener() {
        @Override public void onTransportStateChanged(TransportType type, ConnectionState state,
                                                      String message, String deviceName) {
            if (state == ConnectionState.CONNECTED) {
                String connectedMessage = type == TransportType.SIMULATED
                        ? "SIMULATED link · no real ESP32"
                        : type.name() + " link connected · PING/PONG verified";
                publishSafetyEvent("BOARD_CONNECTED", connectedMessage, false);
            } else if (state == ConnectionState.ERROR) {
                String errorMessage = type == TransportType.SIMULATED
                        ? "SIMULATED link · no real ESP32 · " + message : message;
                publishSafetyEvent("BOARD_ERROR", errorMessage, true);
            } else if (state == ConnectionState.DISCONNECTED && !"Disconnected".equals(message)) {
                String disconnectedMessage = type == TransportType.SIMULATED
                        ? "SIMULATED link disconnected · no real ESP32" : type.name() + " link disconnected";
                publishSafetyEvent("BOARD_DISCONNECTED", disconnectedMessage, false);
            }
            if (listener != null) listener.onTransportStateChanged(type, state, message, deviceName);
        }

        @Override public void onDownlink(HikerDownlink message) { acceptDownlink(message); }
        @Override public void onReplySlotClosed(boolean received) { closeReplySlot(received); }
    };

    public final class LocalBinder extends Binder {
        public LocationTrackingService getService() { return LocationTrackingService.this; }
    }

    private final Runnable inactivityTicker = new Runnable() {
        @Override public void run() {
            if (!active || inactivityMonitor == null) return;
            handleInactivityTransition(inactivityMonitor.check(SystemClock.elapsedRealtime()));
            if (active && inactivityMonitor != null) mainHandler.postDelayed(this, 1000L);
        }
    };

    private final Runnable gpsDiagnosticsTicker = new Runnable() {
        @Override public void run() {
            if (!active) return;
            long now = SystemClock.elapsedRealtime();
            updateGpsState(now);
            maybeNudgeForLongGpsLoss(now);
            mainHandler.postDelayed(this, 1000L);
        }
    };

    private final BroadcastReceiver batteryReceiver = new BroadcastReceiver() {
        @Override public void onReceive(android.content.Context context, Intent intent) {
            if (intent == null) return;
            int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
            int percent = level >= 0 && scale > 0 ? Math.round(level * 100f / scale) : -1;
            if (Intent.ACTION_BATTERY_LOW.equals(intent.getAction()) && percent < 0) {
                BatteryManager manager = (BatteryManager) getSystemService(BATTERY_SERVICE);
                if (manager != null) percent = manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
            }
            if (percent >= 0 && percent <= 100) {
                currentBatteryPercent = percent;
                safetyState.onBatteryPercent(percent);
                boolean charging = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
                Log.d("TrailwatchStatus", "Battery update percent=" + percent + " charging=" + charging);
                if (listener != null) listener.onBatteryUpdate(percent, charging, System.currentTimeMillis());
            }
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        locationManager = (LocationManager) getSystemService(LOCATION_SERVICE);
        store = new LocalSampleStore(this);
        recordCount = store.getRecordCount();
        safetyState = new HikerSafetyState();
        SharedPreferences preferences = getSharedPreferences("hiker", MODE_PRIVATE);
        safetyState.restoreFlags(
                preferences.getBoolean("flag_link_lost", false),
                preferences.getBoolean("flag_low_battery", false),
                preferences.getBoolean("flag_emergency", false),
                preferences.getBoolean("flag_turn_back_received", false),
                preferences.getBoolean("test_mode", true));
        safetyState.setListener(this::publishSafetyEvent);
        transportManager = TransportManager.getInstance(this);
        transportManager.addListener(transportObserver);
        createNotificationChannels();
        IntentFilter batteryFilter = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
        batteryFilter.addAction(Intent.ACTION_BATTERY_LOW);
        Intent initialBattery;
        if (Build.VERSION.SDK_INT >= 33) {
            initialBattery = registerReceiver(batteryReceiver, batteryFilter, RECEIVER_NOT_EXPORTED);
        } else {
            initialBattery = registerReceiver(batteryReceiver, batteryFilter);
        }
        batteryReceiverRegistered = true;
        if (initialBattery != null) batteryReceiver.onReceive(this, initialBattery);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        SharedPreferences preferences = getSharedPreferences("hiker", MODE_PRIVATE);
        String requestedNode = intent == null ? null : intent.getStringExtra(EXTRA_NODE_ID);
        if (requestedNode == null && preferences.getBoolean("tracking_active", false)) {
            requestedNode = preferences.getString("node_id", null);
        }
        if (requestedNode == null || requestedNode.isEmpty()) {
            stopSelf();
            return START_NOT_STICKY;
        }
        nodeId = requestedNode;
        if (active) return START_STICKY;
        startForeground(TRACKING_NOTIFICATION_ID, buildTrackingNotification("Waiting for GPS fix"));
        beginUpdates();
        return active ? START_STICKY : START_NOT_STICKY;
    }

    @Override public IBinder onBind(Intent intent) { return binder; }

    public void setListener(Listener listener) {
        this.listener = listener;
        if (listener == null) return;
        listener.onStatus(active ? "GPS tracking active" : "GPS tracking stopped", active);
        String savedMessage = getSharedPreferences("hiker", MODE_PRIVATE)
                .getString("last_event_message", safetySummary());
        listener.onSafetyEvent("STATE", savedMessage, false, safetyState.flags());
        if (inactivityMonitor != null && inactivityMonitor.isPrompted()) {
            listener.onInactivityPrompt(secondsToPromptExpiry());
        }
    }

    public boolean isActive() { return active; }
    public long getRecordCount() { return recordCount; }
    public long getTrackingStartedAtMillis() { return trackingStartedAtMillis; }
    public long getLastGpsFixTimeMillis() { return lastGpsFixTimeMillis; }
    public String getGpsState() { updateGpsState(SystemClock.elapsedRealtime()); return gpsState; }
    public long getGpsLostAgeSeconds() {
        if (lastGpsFixElapsedMs == 0L) return Math.max(0L, (SystemClock.elapsedRealtime() - trackingStartedElapsedMs) / 1000L);
        return Math.max(0L, (SystemClock.elapsedRealtime() - lastGpsFixElapsedMs) / 1000L);
    }
    public Long getLastGoodFixAgeSeconds() {
        return lastGoodFixElapsedMs == 0L ? null
                : Math.max(0L, (SystemClock.elapsedRealtime() - lastGoodFixElapsedMs) / 1000L);
    }
    public Float getLastGoodFixAccuracyM() { return lastGoodFixAccuracyM; }
    public Float getLastGpsAccuracyM() { return latestGpsAccuracyM; }
    public int getSatellitesVisible() { return satellitesVisible; }
    public int getSatellitesUsed() { return satellitesUsed; }
    public Float getBestSatelliteCn0DbHz() { return bestSatelliteCn0DbHz; }
    public boolean isNoFixAfter60Seconds() {
        return active && !receivedGpsFix
                && SystemClock.elapsedRealtime() - trackingStartedElapsedMs >= 60_000L;
    }

    public boolean beginCheckpointCapture() {
        if (!active || checkpointCapturing) return false;
        checkpointCapturing = true;
        checkpointCaptureStartedElapsedMs = SystemClock.elapsedRealtime();
        checkpointFixes.clear();
        return true;
    }

    public String finishCheckpointCapture() {
        if (!checkpointCapturing) return "Checkpoint capture was not active";
        long heldMs = SystemClock.elapsedRealtime() - checkpointCaptureStartedElapsedMs;
        checkpointCapturing = false;
        if (heldMs < 30_000L) {
            checkpointFixes.clear();
            return "Hold still for the full 30 seconds";
        }
        if (checkpointFixes.size() < 5) {
            checkpointFixes.clear();
            return "Checkpoint not saved · fewer than 5 valid fixes";
        }
        double meanLat = 0d;
        double meanLng = 0d;
        for (double[] fix : checkpointFixes) { meanLat += fix[0]; meanLng += fix[1]; }
        meanLat /= checkpointFixes.size();
        meanLng /= checkpointFixes.size();
        float spread = 0f;
        for (double[] fix : checkpointFixes) {
            spread = Math.max(spread, distanceMeters(meanLat, meanLng, fix[0], fix[1]));
        }
        try {
            JSONObject checkpoint = new JSONObject();
            checkpoint.put("record_type", "checkpoint");
            checkpoint.put("captured_at_utc", java.time.Instant.now().toString());
            checkpoint.put("latitude", meanLat);
            checkpoint.put("longitude", meanLng);
            checkpoint.put("fixes_used", checkpointFixes.size());
            checkpoint.put("spread_m", spread);
            appendTrackedRecord(checkpoint);
        } catch (Exception error) {
            Log.e("LocationTrackingService", "Could not save checkpoint", error);
            checkpointFixes.clear();
            return "Checkpoint could not be saved";
        }
        int count = checkpointFixes.size();
        checkpointFixes.clear();
        return "Checkpoint saved · " + count + " fixes";
    }

    /** Deletes the local JSONL file and resets the service's displayed counters. */
    public boolean clearLocalLog() {
        if (store == null) store = new LocalSampleStore(this);
        boolean deleted = !store.getFile().exists() || store.getFile().delete();
        if (deleted) {
            recordCount = 0;
            sessionRecordCount = 0;
        }
        return deleted;
    }
    public boolean isTransportConnected() {
        return transportManager != null && transportManager.isConnected();
    }
    public boolean isTransportSimulated() {
        return transportManager != null && transportManager.isSimulated();
    }
    public FakeEsp32Transport getSimulatedTransport() {
        return transportManager == null ? null : transportManager.getFakeTransport();
    }
    public TransportManager getTransportManager() { return transportManager; }

    /** Installs a transport through the app-scoped manager. */
    public void installTransport(Esp32Transport transport, PhoneLinkDesign design) {
        if (transportManager == null) transportManager = TransportManager.getInstance(this);
        if (transport == null) transportManager.disconnect();
        else transportManager.installExternal(transport, design);
    }

    /** Called by the hold-to-send SOS control. Without a board this remains local and is not delivered. */
    public void requestManualSOS() {
        safetyState.requestEmergency("manual_sos");
        persistSafetyFlags();
    }

    /** Clears only the phone-side emergency flag; it does not communicate with or recall a board SOS. */
    public boolean cancelEmergency() {
        return safetyState.cancelEmergency();
    }

    /** Future adapter reports the end of each reply slot; this class defines no reply-window timing. */
    public void closeReplySlot(boolean replyReceived) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post(() -> closeReplySlot(replyReceived));
            return;
        }
        safetyState.onReplySlotClosed(replyReceived);
        persistSafetyFlags();
    }

    /** Delivers an already-decoded logical message from the active transport. */
    public void acceptDownlink(HikerDownlink message) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post(() -> acceptDownlink(message));
            return;
        }
        if (message == null || nodeId == null || !nodeId.equals(message.nodeId)) return;
        safetyState.onDownlink(message);
        persistSafetyFlags();
        if (message.type == HikerDownlink.Type.ACKNOWLEDGEMENT) {
            String acknowledgement = isTransportSimulated()
                    ? "SIMULATED · reply received"
                    : "Base acknowledged your last update";
            publishSafetyEvent("BASE_ACKNOWLEDGEMENT", acknowledgement, false);
        }
    }

    private String downlinkDisplayMessage(String type, String message) {
        boolean simulated = isTransportSimulated();
        if ("SOS_RECEIVED".equals(type)) {
            String timeReceived = new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
                    .format(new java.util.Date());
            return simulated ? "SIMULATED · SOS received · " + timeReceived
                    : "Base acknowledged your SOS · received " + timeReceived;
        }
        if ("OFF_TRAIL".equals(type)) {
            return simulated ? "SIMULATED · off-trail alert" : "Base alert: off-trail";
        }
        if (simulated && "STORM_TURN_BACK".equals(type)) {
            return "SIMULATED · " + message;
        }
        if (simulated && "LINK_RESTORED".equals(type)) {
            return "SIMULATED · reply received · link restored";
        }
        return message;
    }

    public boolean respondToInactivityPrompt() {
        if (inactivityMonitor == null || !inactivityMonitor.respondOkay(SystemClock.elapsedRealtime())) return false;
        appendEvent("INACTIVITY_CONFIRMED", "Hiker answered: I'm OK", false);
        publishSafetyEvent("INACTIVITY_CONFIRMED", "You checked in · inactivity timer restarted", false);
        return true;
    }

    public HikerFlags getCurrentFlags() { return safetyState.flags(); }

    public void setTestMode(boolean enabled) {
        getSharedPreferences("hiker", MODE_PRIVATE).edit().putBoolean("test_mode", enabled).apply();
        safetyState.setTestMode(enabled);
        persistSafetyFlags();
        if (!enabled && isTransportSimulated()) transportManager.disconnect();
    }

    public void setKeepCpuAwake(boolean enabled) {
        getSharedPreferences("hiker", MODE_PRIVATE).edit().putBoolean("keep_cpu_awake", enabled).apply();
        if (enabled) {
            if (active && (trackingWakeLock == null || !trackingWakeLock.isHeld())) acquireTrackingWakeLock();
        } else {
            releaseTrackingWakeLock();
        }
    }

    public void stopTracking() {
        releaseTrackingWakeLock();
        if (isTransportSimulated()) transportManager.disconnect();
        writeSessionSummary(SystemClock.elapsedRealtime());
        removeLocationCallbacks();
        mainHandler.removeCallbacks(inactivityTicker);
        mainHandler.removeCallbacks(gpsDiagnosticsTicker);
        checkpointCapturing = false;
        checkpointFixes.clear();
        active = false;
        getSharedPreferences("hiker", MODE_PRIVATE).edit().putBoolean("tracking_active", false).apply();
        if (listener != null) listener.onStatus("GPS tracking stopped", false);
        stopForegroundCompat();
        stopSelf();
    }

    private void beginUpdates() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            failTracking("Location permission is required");
            return;
        }
        if (!locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            failTracking("Turn on Location / GPS, then start again");
            return;
        }
        SharedPreferences preferences = getSharedPreferences("hiker", MODE_PRIVATE);
        float threshold = preferences.getFloat("movement_threshold_meters", 0f);
        int stillnessMinutes = Math.max(1, preferences.getInt("inactivity_stillness_minutes", 30));
        int responseSeconds = Math.max(1, preferences.getInt("inactivity_response_seconds", 15));
        inactivityMonitor = threshold > 0f
                ? new InactivityMonitor(threshold, stillnessMinutes * 60_000L, responseSeconds * 1000L)
                : null;
        gpsSmoother.reset();
        resetSessionDiagnostics();
        try {
            if (Build.VERSION.SDK_INT >= 24) {
                gnssCallback = new GnssStatus.Callback() {
                    @Override public void onSatelliteStatusChanged(GnssStatus status) {
                        int visible = status.getSatelliteCount();
                        int used = 0;
                        float bestCn0 = -1f;
                        for (int i = 0; i < visible; i++) {
                            if (status.usedInFix(i)) used++;
                            float cn0 = status.getCn0DbHz(i);
                            if (Float.isFinite(cn0) && cn0 > bestCn0) bestCn0 = cn0;
                        }
                        satellitesVisible = visible;
                        satellitesUsed = used;
                        bestSatelliteCn0DbHz = bestCn0 >= 0f ? bestCn0 : null;
                    }
                };
                locationManager.registerGnssStatusCallback(gnssCallback, new Handler(Looper.getMainLooper()));
            }
            locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 5000L, 0f, locationListener, Looper.getMainLooper());
            trackingStartedAtMillis = System.currentTimeMillis();
            lastGpsFixTimeMillis = 0L;
            active = true;
            if (preferences.getBoolean("keep_cpu_awake", true)) acquireTrackingWakeLock();
            trackingStartedElapsedMs = SystemClock.elapsedRealtime();
            initializeSessionState(trackingStartedElapsedMs);
            writeSessionHeader(preferences, stillnessMinutes, responseSeconds, threshold);
            startFusedLocationUpdates();
            mainHandler.postDelayed(gpsDiagnosticsTicker, 1000L);
            preferences.edit().putBoolean("tracking_active", true).putString("node_id", nodeId).apply();
            if (inactivityMonitor != null) mainHandler.postDelayed(inactivityTicker, 1000L);
            String status = inactivityMonitor == null
                    ? "GPS tracking active · inactivity check needs a movement threshold"
                    : "GPS tracking active · inactivity check armed";
            if (listener != null) listener.onStatus(status, true);
        } catch (SecurityException | IllegalArgumentException e) {
            failTracking("Could not start GPS: " + e.getMessage());
        }
    }

    private void resetSessionDiagnostics() {
        gpsStateDurationsMs.clear();
        sessionSummaryWritten = false;
        sessionRecordCount = 0L;
        trackingStartedAtMillis = 0L;
        trackingStartedElapsedMs = 0L;
        lastGpsFixTimeMillis = 0L;
        checkpointCapturing = false;
        checkpointFixes.clear();
        receivedGpsFix = false;
        lastGpsFixElapsedMs = 0L;
        lastGoodFixElapsedMs = 0L;
        lastGoodFixAccuracyM = null;
        latestGpsAccuracyM = null;
        lastFusedFixElapsedMs = 0L;
        satellitesVisible = -1;
        satellitesUsed = -1;
        bestSatelliteCn0DbHz = null;
        longestLostGapMs = 0L;
        lastGpsNudgeElapsedMs = 0L;
    }

    private void initializeSessionState(long nowElapsedMs) {
        gpsStateDurationsMs.put("GOOD", 0L);
        gpsStateDurationsMs.put("WEAK", 0L);
        gpsStateDurationsMs.put("LOST", 0L);
        gpsStateDurationsMs.put("ESTIMATED", 0L);
        gpsStateDurationsMs.put("WAITING", 0L);
        gpsState = "WAITING";
        gpsStateStartedElapsedMs = nowElapsedMs;
        gpsLostStartedElapsedMs = 0L;
    }

    private void writeSessionHeader(SharedPreferences preferences, int stillnessMinutes,
                                    int responseSeconds, float distanceThreshold) {
        try {
            JSONObject header = new JSONObject();
            header.put("record_type", "session_header");
            header.put("phone_model", Build.MANUFACTURER + " " + Build.MODEL);
            header.put("android_version", Build.VERSION.RELEASE);
            String appVersion = "unknown";
            try {
                android.content.pm.PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), 0);
                if (info.versionName != null) appVersion = info.versionName;
            } catch (PackageManager.NameNotFoundException ignored) { }
            header.put("app_version", appVersion);
            header.put("inactivity_stillness_minutes", stillnessMinutes);
            header.put("inactivity_response_seconds", responseSeconds);
            header.put("inactivity_distance_threshold_m", distanceThreshold > 0f
                    ? distanceThreshold : JSONObject.NULL);
            boolean testMode = preferences.getBoolean("test_mode", true);
            header.put("test_mode", testMode);
            header.put("mode", testMode ? "TEST" : "LIVE");
            appendTrackedRecord(header);
        } catch (Exception error) {
            Log.e("LocationTrackingService", "Could not save session header", error);
        }
    }

    private void updateGpsState(long nowElapsedMs) {
        if (!active || trackingStartedElapsedMs == 0L) return;
        boolean hasReachedLossTimeout = lastGpsFixElapsedMs == 0L
                ? nowElapsedMs - trackingStartedElapsedMs >= 20_000L
                : nowElapsedMs - lastGpsFixElapsedMs >= 20_000L;
        boolean fusedFresh = lastFusedFixElapsedMs > 0L
                && nowElapsedMs - lastFusedFixElapsedMs >= 0L
                && nowElapsedMs - lastFusedFixElapsedMs <= 15_000L;
        String next;
        if (!receivedGpsFix && !hasReachedLossTimeout) next = "WAITING";
        else if (hasReachedLossTimeout) next = fusedFresh ? "ESTIMATED" : "LOST";
        else next = latestGpsAccuracyM != null && latestGpsAccuracyM <= 25f ? "GOOD" : "WEAK";
        if (!next.equals(gpsState)) {
            if ("LOST".equals(gpsState) && gpsLostStartedElapsedMs != 0L) {
                longestLostGapMs = Math.max(longestLostGapMs, nowElapsedMs - gpsLostStartedElapsedMs);
            }
            gpsStateDurationsMs.put(gpsState, gpsStateDurationsMs.getOrDefault(gpsState, 0L)
                    + Math.max(0L, nowElapsedMs - gpsStateStartedElapsedMs));
            gpsState = next;
            gpsStateStartedElapsedMs = nowElapsedMs;
            gpsLostStartedElapsedMs = "LOST".equals(next) ? nowElapsedMs : 0L;
            if ("LOST".equals(next)) writeGpsStateRecord(next);
        }
    }

    private static boolean isGoodGpsFix(Location location) {
        if (location == null || !location.hasAccuracy() || !Float.isFinite(location.getAccuracy())
                || location.getAccuracy() > 25f) return false;
        long age = GpsSample.fixAgeMs(location);
        boolean mock = Build.VERSION.SDK_INT >= 31 ? location.isMock() : location.isFromMockProvider();
        return age >= 0L && age <= 10_000L && !mock;
    }

    private String gpsStateForFix(Location location) {
        return isGoodGpsFix(location) ? "GOOD" : "WEAK";
    }

    private void writeGpsStateRecord(String state) {
        try {
            JSONObject record = new JSONObject();
            record.put("record_type", "gps_state_change");
            record.put("captured_at_utc", java.time.Instant.now().toString());
            record.put("gps_state", state);
            record.put("last_good_fix_age_s", getLastGoodFixAgeSeconds() == null
                    ? JSONObject.NULL : getLastGoodFixAgeSeconds());
            appendTrackedRecord(record);
        } catch (Exception error) {
            Log.e("LocationTrackingService", "Could not save GPS state change", error);
        }
    }

    private void maybeNudgeForLongGpsLoss(long nowElapsedMs) {
        if (!"LOST".equals(gpsState) || gpsLostStartedElapsedMs == 0L
                || nowElapsedMs - gpsLostStartedElapsedMs < 180_000L
                || (lastGpsNudgeElapsedMs != 0L && nowElapsedMs - lastGpsNudgeElapsedMs < 300_000L)) return;
        lastGpsNudgeElapsedMs = nowElapsedMs;
        Toast.makeText(getApplicationContext(), "GPS lost, move to open sky", Toast.LENGTH_LONG).show();
        Vibrator vibrator = (Vibrator) getSystemService(VIBRATOR_SERVICE);
        if (vibrator != null && vibrator.hasVibrator()) {
            if (Build.VERSION.SDK_INT >= 26) vibrator.vibrate(VibrationEffect.createOneShot(100L, VibrationEffect.DEFAULT_AMPLITUDE));
            else vibrator.vibrate(100L);
        }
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

    private void appendTrackedRecord(JSONObject record) throws Exception {
        store.appendRecord(record);
        recordCount++;
        sessionRecordCount++;
    }

    private void writeSessionSummary(long nowElapsedMs) {
        if (sessionSummaryWritten || trackingStartedElapsedMs == 0L) return;
        sessionSummaryWritten = true;
        updateGpsState(nowElapsedMs);
        long totalMs = Math.max(1L, nowElapsedMs - trackingStartedElapsedMs);
        Map<String, Long> durations = new HashMap<>(gpsStateDurationsMs);
        durations.put(gpsState, durations.getOrDefault(gpsState, 0L)
                + Math.max(0L, nowElapsedMs - gpsStateStartedElapsedMs));
        if (gpsLostStartedElapsedMs != 0L) {
            longestLostGapMs = Math.max(longestLostGapMs, nowElapsedMs - gpsLostStartedElapsedMs);
        }
        try {
            JSONObject summary = new JSONObject();
            summary.put("record_type", "session_summary");
            summary.put("good_percent", durations.getOrDefault("GOOD", 0L) * 100.0 / totalMs);
            summary.put("weak_percent", durations.getOrDefault("WEAK", 0L) * 100.0 / totalMs);
            summary.put("lost_percent", durations.getOrDefault("LOST", 0L) * 100.0 / totalMs);
            summary.put("estimated_percent", durations.getOrDefault("ESTIMATED", 0L) * 100.0 / totalMs);
            summary.put("waiting_percent", durations.getOrDefault("WAITING", 0L) * 100.0 / totalMs);
            summary.put("longest_lost_gap_s", longestLostGapMs / 1000.0);
            summary.put("total_tracked_time_s", totalMs / 1000.0);
            appendTrackedRecord(summary);
        } catch (Exception error) {
            Log.e("LocationTrackingService", "Could not save session summary", error);
            sessionSummaryWritten = false;
        }
    }

    private void startFusedLocationUpdates() {
        try {
            if (GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(this)
                    != ConnectionResult.SUCCESS) return;

            fusedLocationClient = LocationServices.getFusedLocationProviderClient(this);
            final long generation = ++fusedUpdateGeneration;
            final LocationCallback callback = new LocationCallback() {
                @Override public void onLocationResult(LocationResult result) {
                    if (!active || generation != fusedUpdateGeneration || result == null) return;
                    for (Location location : result.getLocations()) saveEstimatedLocation(location);
                }
            };
            fusedLocationCallback = callback;
            LocationRequest request = new LocationRequest.Builder(
                    Priority.PRIORITY_BALANCED_POWER_ACCURACY, 5_000L)
                    .setMinUpdateIntervalMillis(5_000L)
                    .build();
            fusedLocationClient.requestLocationUpdates(request, callback, mainHandler.getLooper())
                    .addOnSuccessListener(unused -> {
                        if (!active || generation != fusedUpdateGeneration) {
                            fusedLocationClient.removeLocationUpdates(callback);
                        }
                    })
                    .addOnFailureListener(error ->
                            Log.w("LocationTrackingService", "Fused updates unavailable", error));
        } catch (SecurityException | IllegalArgumentException | IllegalStateException ignored) {
            // GPS_PROVIDER remains active if fused updates cannot be registered.
        }
    }

    private void saveEstimatedLocation(Location location) {
        if (location == null || !active) return;
        lastFusedFixElapsedMs = SystemClock.elapsedRealtime();
        updateGpsState(lastFusedFixElapsedMs);
        GpsSample sample = GpsSample.fromEstimatedLocation(
                nodeId, location, currentBatteryPercent, safetyState.flags(),
                getLastGoodFixAgeSeconds(), satellitesVisible >= 0 ? satellitesVisible : null);
        try {
            store.append(sample);
            recordCount++;
            sessionRecordCount++;
        } catch (Exception e) {
            publishSafetyEvent("LOCAL_SAVE_ERROR", "Could not save estimated location record", true);
            return;
        }
        if (listener != null) listener.onSample(sample, recordCount);
        getSystemService(NotificationManager.class).notify(
                TRACKING_NOTIFICATION_ID,
                buildTrackingNotification("Estimated location saved · " + recordCount + " local records"));
    }

    private final LocationListener locationListener = new LocationListener() {
        @Override public void onLocationChanged(Location location) {
            long nowElapsed = SystemClock.elapsedRealtime();
            lastGpsFixTimeMillis = System.currentTimeMillis();
            lastGpsFixElapsedMs = nowElapsed;
            receivedGpsFix = true;
            latestGpsAccuracyM = location.hasAccuracy() ? location.getAccuracy() : null;
            if (isGoodGpsFix(location)) {
                lastGoodFixElapsedMs = nowElapsed;
                lastGoodFixAccuracyM = location.getAccuracy();
            }
            updateGpsState(nowElapsed);
            Integer sats = satellitesUsed >= 0 ? satellitesUsed : null;
            Integer visible = satellitesVisible >= 0 ? satellitesVisible : null;
            Integer battery = readBatteryPercent();
            GpsSmoother.Result filteredPosition = gpsSmoother.filter(location);
            GpsSample sample = new GpsSample(nodeId, location, sats, battery, safetyState.flags(),
                    filteredPosition, gpsStateForFix(location), getLastGoodFixAgeSeconds(), visible);
            if (checkpointCapturing && location.hasAccuracy()
                    && Float.isFinite(location.getAccuracy()) && location.getAccuracy() >= 0f
                    && location.getAccuracy() <= 10f && sats != null && sats >= 5) {
                checkpointFixes.add(new double[]{location.getLatitude(), location.getLongitude()});
            }
            try {
                store.append(sample);
                recordCount++;
                sessionRecordCount++;
            } catch (Exception e) {
                publishSafetyEvent("LOCAL_SAVE_ERROR", "Could not save GPS record", true);
                return;
            }
            Esp32Transport activeTransport = transportManager == null ? null : transportManager.getActiveTransport();
            if (activeTransport != null && activeTransport.isConnected() && activeTransport.supportsPayloadTransfer()) {
                try {
                    if (!activeTransport.sendGpsObservation(sample, safetyState.flags())) {
                        publishSafetyEvent("BOARD_SEND_REJECTED", "ESP32 adapter did not accept the GPS observation", true);
                    }
                } catch (RuntimeException e) {
                    publishSafetyEvent("BOARD_ERROR", "Could not submit GPS observation to the ESP32 adapter", true);
                }
            }
            if (listener != null) {
                listener.onSample(sample, recordCount);
                listener.onGpsFix(location, sats, sessionRecordCount);
            }
            getSystemService(NotificationManager.class).notify(
                    TRACKING_NOTIFICATION_ID,
                    buildTrackingNotification("GPS fix saved · " + recordCount + " local records"));
            if (inactivityMonitor != null && (filteredPosition == null || !filteredPosition.held)) {
                handleInactivityTransition(inactivityMonitor.onLocation(location, SystemClock.elapsedRealtime()));
            }
        }
        @Override public void onProviderEnabled(String provider) { reportStatus("GPS provider ready", true); }
        @Override public void onProviderDisabled(String provider) { failTracking("GPS was turned off"); }
        @Override public void onStatusChanged(String provider, int status, Bundle extras) { }
    };

    private void handleInactivityTransition(InactivityMonitor.Transition transition) {
        if (transition == InactivityMonitor.Transition.PROMPT) {
            long responseSeconds = inactivityMonitor == null ? 15L
                    : inactivityMonitor.getResponseTimeoutMillis() / 1000L;
            String promptMessage = "ARE YOU OK? Response needed within " + responseSeconds + " seconds";
            appendEvent("INACTIVITY_PROMPT", promptMessage, true);
            AlertFeedback.alert(this, "INACTIVITY_PROMPT");
            if (listener != null) listener.onSafetyEvent("INACTIVITY_PROMPT",
                    promptMessage, true, safetyState.flags());
            if (listener != null) listener.onInactivityPrompt(responseSeconds);
            showSafetyNotification("ARE YOU OK? Open Trailwatch and answer now · " + responseSeconds + " seconds", true);
        } else if (transition == InactivityMonitor.Transition.EMERGENCY) {
            safetyState.requestEmergency("inactivity timeout");
            persistSafetyFlags();
        }
    }

    private Integer readBatteryPercent() {
        BatteryManager battery = (BatteryManager) getSystemService(BATTERY_SERVICE);
        if (battery == null || Build.VERSION.SDK_INT < 21) return null;
        int level = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        if (level < 0 || level > 100) return null;
        currentBatteryPercent = level;
        safetyState.onBatteryPercent(level);
        persistSafetyFlags();
        return level;
    }

    private void publishSafetyEvent(String type, String message, boolean urgent) {
        String eventMessage = downlinkDisplayMessage(type, message);
        appendEvent(type, eventMessage, urgent);
        persistSafetyFlags();
        HikerFlags flags = safetyState.flags();
        boolean emergencyNotConnected = "SOS_PENDING".equals(type) && !isTransportConnected();
        boolean emergencyOnSimulated = "SOS_PENDING".equals(type) && isTransportConnected() && isTransportSimulated();
        String visibleMessage = emergencyNotConnected ? "SOS NOT SENT · no ESP32 connection" : emergencyOnSimulated ? "SOS passed to SIMULATED link · NOT sent to a real board" : eventMessage;
        getSharedPreferences("hiker", MODE_PRIVATE).edit()
                .putString("last_event_type", type)
                .putString("last_event_message", visibleMessage)
                .apply();
        if (listener != null) listener.onSafetyEvent(type, visibleMessage, urgent, flags);
        if (urgent || "LOW_BATTERY".equals(type)) {
            AlertFeedback.alert(this, type);
            showSafetyNotification(visibleMessage, urgent);
        }
        Esp32Transport activeTransport = transportManager == null ? null : transportManager.getActiveTransport();
        if ("SOS_PENDING".equals(type) && activeTransport != null && activeTransport.isConnected()) {
            try {
                boolean accepted = activeTransport.supportsPayloadTransfer()
                        && activeTransport.sendEmergency(flags);
                if (!accepted) {
                    publishSafetyEvent("BOARD_SEND_REJECTED",
                            "SOS not sent yet · no recent GPS position or link problem. Call or text for help.", true);
                } else if (!(activeTransport instanceof FakeEsp32Transport)) {
                    publishSafetyEvent("SOS_HANDOFF",
                            "SOS handed to ESP32 · NOT confirmed by base yet", false);
                }
            } catch (RuntimeException e) {
                publishSafetyEvent("BOARD_ERROR", "Could not submit emergency flag", true);
            }
        }
    }

    private void appendEvent(String type, String message, boolean urgent) {
        try {
            JSONObject event = new JSONObject();
            event.put("record_type", "safety_event");
            event.put("node_id", nodeId == null ? JSONObject.NULL : nodeId);
            event.put("captured_at_utc", java.time.Instant.now().toString());
            event.put("event_type", type);
            event.put("message", message);
            event.put("urgent", urgent);
            event.put("source", safetyState.flags().testMode ? "TEST" : "REAL");
            store.appendRecord(event);
        } catch (Exception ignored) { }
    }

    private void persistSafetyFlags() {
        HikerFlags flags = safetyState.flags();
        getSharedPreferences("hiker", MODE_PRIVATE).edit()
                .putBoolean("flag_link_lost", flags.linkLost)
                .putBoolean("flag_low_battery", flags.lowBattery)
                .putBoolean("flag_emergency", flags.emergency)
                .putBoolean("flag_turn_back_received", flags.turnBackReceived)
                .putBoolean("test_mode", flags.testMode)
                .apply();
    }

    private String safetySummary() {
        if (safetyState.isEmergencyPending()) return "SOS pending · delivery not confirmed";
        if (safetyState.isLinkLost()) return "LINK LOST";
        if (safetyState.isLowBattery()) return "Phone battery below 20%";
        if (safetyState.isTurnBackReceived()) return "STORM - TURN BACK received";
        return "No active phone warning";
    }

    private long secondsToPromptExpiry() {
        return inactivityMonitor == null ? 0L : inactivityMonitor.secondsRemaining(SystemClock.elapsedRealtime());
    }

    private void reportStatus(String message, boolean running) {
        if (listener != null) listener.onStatus(message, running);
    }

    private void failTracking(String message) {
        releaseTrackingWakeLock();
        writeSessionSummary(SystemClock.elapsedRealtime());
        removeLocationCallbacks();
        mainHandler.removeCallbacks(inactivityTicker);
        mainHandler.removeCallbacks(gpsDiagnosticsTicker);
        checkpointCapturing = false;
        checkpointFixes.clear();
        active = false;
        getSharedPreferences("hiker", MODE_PRIVATE).edit().putBoolean("tracking_active", false).apply();
        if (listener != null) listener.onStatus(message, false);
        stopForegroundCompat();
        stopSelf();
    }

    private void acquireTrackingWakeLock() {
        if (trackingWakeLock != null && trackingWakeLock.isHeld()) return;
        android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
        if (pm == null) return;
        trackingWakeLock = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "trailwatch:gps");
        trackingWakeLock.setReferenceCounted(false);
        trackingWakeLock.acquire(24 * 60 * 60 * 1000L);
    }

    private void releaseTrackingWakeLock() {
        if (trackingWakeLock != null) {
            if (trackingWakeLock.isHeld()) trackingWakeLock.release();
            trackingWakeLock = null;
        }
    }

    private void removeLocationCallbacks() {
        if (locationManager != null) {
            try { locationManager.removeUpdates(locationListener); } catch (SecurityException ignored) { }
            if (Build.VERSION.SDK_INT >= 24 && gnssCallback != null) {
                try { locationManager.unregisterGnssStatusCallback(gnssCallback); } catch (RuntimeException ignored) { }
                gnssCallback = null;
            }
        }
        fusedUpdateGeneration++;
        LocationCallback callback = fusedLocationCallback;
        fusedLocationCallback = null;
        if (fusedLocationClient != null && callback != null) {
            fusedLocationClient.removeLocationUpdates(callback);
        }
    }

    private void stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE);
        else { //noinspection deprecation
            stopForeground(true);
        }
    }

    private void createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager manager = getSystemService(NotificationManager.class);
            manager.createNotificationChannel(new NotificationChannel(
                    TRACKING_CHANNEL_ID, "Hiker GPS tracking", NotificationManager.IMPORTANCE_LOW));
            manager.createNotificationChannel(new NotificationChannel(
                    ALERT_CHANNEL_ID, "Trailwatch safety alerts", NotificationManager.IMPORTANCE_HIGH));
        }
    }

    private PendingIntent activityPendingIntent() {
        Intent open = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getActivity(this, 1, open, flags);
    }

    private Notification buildTrackingNotification(String text) {
        return new Notification.Builder(this, TRACKING_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .setContentTitle("Trailwatch GPS is active")
                .setContentText(text)
                .setContentIntent(activityPendingIntent())
                .setOngoing(true)
                .setCategory(Notification.CATEGORY_SERVICE)
                .build();
    }

    private void showSafetyNotification(String text, boolean urgent) {
        Notification.Builder builder = new Notification.Builder(this, ALERT_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle(urgent ? "Trailwatch safety alert" : "Trailwatch warning")
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(activityPendingIntent())
                .setAutoCancel(false)
                .setCategory(urgent ? Notification.CATEGORY_ALARM : Notification.CATEGORY_STATUS);
        builder.setSound(null).setVibrate(new long[]{0L});
        getSystemService(NotificationManager.class).notify(SAFETY_NOTIFICATION_ID, builder.build());
    }

    @Override public void onDestroy() {
        if (active) stopTracking();
        releaseTrackingWakeLock();
        if (batteryReceiverRegistered) {
            try { unregisterReceiver(batteryReceiver); } catch (IllegalArgumentException ignored) { }
        }
        if (transportManager != null) {
            transportManager.removeListener(transportObserver);
            transportManager.disconnect();
        }
        super.onDestroy();
    }
}
