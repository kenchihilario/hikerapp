package ph.trailwatch.hikerphone;

import android.os.Handler;
import android.os.Looper;

/** SIMULATED transport only: not a real board and never for LIVE mode. */
public final class FakeEsp32Transport implements Esp32Transport {
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private Listener listener;
    private volatile ConnectionState state = ConnectionState.DISCONNECTED;
    private final Runnable delayedConnect = () -> {
        state = ConnectionState.CONNECTED;
        notifyState(ConnectionState.CONNECTED, "SIMULATED link connected · no real ESP32");
    };
    private int gpsObservationCount;
    private int emergencyCount;

    /** Returns the number of GPS samples passed to this simulator. */
    public int getGpsObservationCount() { return gpsObservationCount; }

    /** Returns the number of emergency flags passed to this simulator. */
    public int getEmergencyCount() { return emergencyCount; }

    @Override public ConnectionState getState() { return state; }
    @Override public boolean isConnected() { return state == ConnectionState.CONNECTED; }
    @Override public String getDeviceName() { return "SIMULATED"; }
    @Override public boolean supportsPayloadTransfer() { return true; }

    @Override public void connect(PhoneLinkDesign design, Listener listener) {
        this.listener = listener;
        state = ConnectionState.CONNECTING;
        notifyState(ConnectionState.CONNECTING, "Connecting simulated link");
        mainHandler.removeCallbacks(delayedConnect);
        mainHandler.postDelayed(delayedConnect, 300L);
    }

    @Override public void disconnect() {
        mainHandler.removeCallbacks(delayedConnect);
        boolean wasConnected = isConnected();
        state = ConnectionState.DISCONNECTED;
        if (wasConnected) notifyState(ConnectionState.DISCONNECTED, "SIMULATED link disconnected · no real ESP32");
    }

    @Override public boolean sendGpsObservation(GpsSample sample, HikerFlags flags) {
        if (!isConnected()) return false;
        gpsObservationCount++;
        return true;
    }

    @Override public boolean sendEmergency(HikerFlags flags) {
        if (!isConnected()) return false;
        emergencyCount++;
        return true;
    }

    /** Delivers an existing logical downlink only to the simulated service path. */
    public void fakeDownlink(HikerDownlink message) {
        if (isConnected() && listener != null) listener.onDownlink(message);
    }

    /** Closes a simulated reply slot. */
    public void closeReplySlot(boolean received) {
        if (isConnected() && listener != null) listener.onReplySlotClosed(received);
    }

    private void notifyState(ConnectionState value, String message) {
        Listener current = listener;
        if (current == null) return;
        mainHandler.post(() -> {
            if (listener != current) return;
            current.onStateChanged(value, message);
            if (value == ConnectionState.CONNECTED) current.onConnected();
            else if (value == ConnectionState.DISCONNECTED) current.onDisconnected();
            else if (value == ConnectionState.ERROR) current.onError(message);
        });
    }
}
