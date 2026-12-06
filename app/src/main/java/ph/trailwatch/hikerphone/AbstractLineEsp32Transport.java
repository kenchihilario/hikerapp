package ph.trailwatch.hikerphone;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** Shared newline framing, PING/PONG handshake, heartbeat, and reconnect logic. */
public abstract class AbstractLineEsp32Transport implements Esp32Transport {
    public static final String PING = "PING";
    public static final String PONG = "PONG";
    private static final long HANDSHAKE_TIMEOUT_MS = 2_000L;
    private static final long HEARTBEAT_PERIOD_SECONDS = 4L;
    private static final String TAG = "Esp32LineTransport";

    private volatile Handler mainHandler;
    private final ExecutorService connector = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "esp32-connect");
        thread.setDaemon(true);
        return thread;
    });
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "esp32-heartbeat");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicLong generation = new AtomicLong();
    private final Object writeLock = new Object();
    protected volatile Listener listener;
    private volatile ConnectionState state = ConnectionState.DISCONNECTED;
    private volatile boolean userDisconnected;
    private volatile CountDownLatch handshakeLatch;
    private volatile boolean heartbeatWaitingForPong;
    private volatile int missedHeartbeats;
    private volatile long nextReconnectDelaySeconds = 1L;
    private volatile Thread readerThread;
    private ScheduledFuture<?> heartbeatTask;
    private ScheduledFuture<?> reconnectTask;
    private static final long MAX_EMERGENCY_OBSERVATION_AGE_MS = 30_000L;
    private volatile GpsSample lastValidObservation;
    private volatile long lastValidObservationTimeMs;

    protected AbstractLineEsp32Transport() { }

    private Handler mainHandler() {
        Handler current = mainHandler;
        if (current == null) {
            synchronized (this) {
                current = mainHandler;
                if (current == null) {
                    current = new Handler(Looper.getMainLooper());
                    mainHandler = current;
                }
            }
        }
        return current;
    }

    /** Clock seam for deterministic tests of the emergency observation age limit. */
    protected long currentTimeMillis() { return System.currentTimeMillis(); }

    /** Opens the physical transport; called from a background connection thread. */
    protected abstract void openPhysical() throws IOException;

    /** Reads bytes from the open physical transport. Return 0 on a read timeout. */
    protected abstract int readBytes(byte[] buffer, int timeoutMs) throws IOException;

    /** Writes the complete byte array to the open physical transport. */
    protected abstract void writeBytes(byte[] bytes) throws IOException;

    /** Closes the physical socket or serial port and any associated connection. */
    protected abstract void closePhysical();

    @Override public final ConnectionState getState() { return state; }

    @Override public final boolean isConnected() { return state == ConnectionState.CONNECTED; }

    @Override public boolean supportsPayloadTransfer() { return true; }

    @Override public final boolean sendGpsObservation(GpsSample sample, HikerFlags flags) {
        if (!isConnected() || sample == null) return false;
        String line = buildGpsLine(sample, flags);
        if (line == null) return false;
        lastValidObservationTimeMs = currentTimeMillis();
        lastValidObservation = sample;
        return writePayloadLine(line);
    }

    /** Writes the latest valid GPS position with the emergency flag supplied by the service. */
    @Override public final boolean sendEmergency(HikerFlags flags) {
        GpsSample sample = lastValidObservation;
        long observationAgeMs = currentTimeMillis() - lastValidObservationTimeMs;
        if (!isConnected() || sample == null || observationAgeMs < 0
                || observationAgeMs > MAX_EMERGENCY_OBSERVATION_AGE_MS) return false;
        String line = buildGpsLine(sample, flags);
        return line != null && writePayloadLine(line);
    }

    private static String buildGpsLine(GpsSample sample, HikerFlags flags) {
        return Esp32LineProtocol.buildGpsLine(sample.nodeId, sample.latitude, sample.longitude,
                sample.accuracyMeters, sample.satellitesUsed, sample.phoneBatteryPercent,
                sample.quality, flags);
    }

    private boolean writePayloadLine(String line) {
        long token = generation.get();
        try {
            writeLine(line);
            return true;
        } catch (IOException e) {
            connectionLost(token, "write failed: " + safeMessage(e));
            return false;
        }
    }

    /** Starts the physical connection attempt off the main thread. */
    @Override public void connect(PhoneLinkDesign design, Listener listener) {
        beginConnecting(listener, "Connecting to " + getDeviceName());
        startConnectionAttempt();
    }

    protected final void beginConnecting(Listener newListener, String message) {
        listener = newListener;
        userDisconnected = false;
        setState(ConnectionState.CONNECTING, message);
    }

    protected final void startConnectionAttempt() {
        if (userDisconnected) return;
        clearLastValidObservation();
        cancelReconnect();
        setState(ConnectionState.CONNECTING, "Opening " + getDeviceName());
        connector.execute(this::connectAndHandshake);
    }

    private void connectAndHandshake() {
        long token = generation.incrementAndGet();
        CountDownLatch latch = new CountDownLatch(1);
        handshakeLatch = latch;
        try {
            closePhysical();
            openPhysical();
            if (userDisconnected || generation.get() != token) {
                closePhysical();
                return;
            }
            Thread reader = new Thread(() -> readLoop(token), "esp32-reader");
            reader.setDaemon(true);
            readerThread = reader;
            reader.start();
            writeLine(PING);
            if (!latch.await(HANDSHAKE_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                throw new IOException("Handshake timed out: no PONG received within 2 seconds");
            }
            if (userDisconnected || generation.get() != token) {
                closePhysical();
                return;
            }
            handshakeLatch = null;
            missedHeartbeats = 0;
            heartbeatWaitingForPong = false;
            nextReconnectDelaySeconds = 1L;
            setState(ConnectionState.CONNECTED,
                    "PING/PONG verified · GPS/SOS lines are handed to the ESP32 · base delivery not confirmed");
            startHeartbeat(token);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (!userDisconnected) failConnect(token, "Connection attempt interrupted");
        } catch (SecurityException e) {
            failConnect(token, "Permission denied: " + safeMessage(e));
        } catch (Exception e) {
            failConnect(token, safeMessage(e));
        } finally {
            if (handshakeLatch == latch) handshakeLatch = null;
        }
    }

    private void readLoop(long token) {
        byte[] buffer = new byte[256];
        StringBuilder line = new StringBuilder();
        try {
            while (!userDisconnected && generation.get() == token) {
                int count = readBytes(buffer, 1_000);
                if (count < 0) throw new IOException("Remote device closed the link");
                for (int i = 0; i < count; i++) {
                    char value = (char) (buffer[i] & 0xff);
                    if (value == '\r') continue;
                    if (value == '\n') {
                        processLine(line.toString().trim());
                        line.setLength(0);
                    } else {
                        line.append(value);
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            if (!userDisconnected) connectionLost(token, safeMessage(e));
        }
    }

    private void processLine(String line) {
        if (PONG.equals(line)) {
            CountDownLatch latch = handshakeLatch;
            if (latch != null) {
                latch.countDown();
                return;
            }
            if (state == ConnectionState.CONNECTED) {
                heartbeatWaitingForPong = false;
                missedHeartbeats = 0;
            }
            return;
        }

        HikerDownlink downlink = Esp32LineProtocol.parseDownlinkLine(line);
        if (downlink == null) {
            Log.w(TAG, "Ignoring malformed downlink line");
            return;
        }
        Listener current = listener;
        if (current != null) {
            mainHandler().post(() -> {
                if (listener == current) current.onDownlink(downlink);
            });
        }
    }

    private void startHeartbeat(long token) {
        if (heartbeatTask != null) heartbeatTask.cancel(false);
        heartbeatTask = scheduler.scheduleAtFixedRate(() -> {
            if (userDisconnected || generation.get() != token || state != ConnectionState.CONNECTED) return;
            if (heartbeatWaitingForPong) missedHeartbeats++;
            if (missedHeartbeats >= 2) {
                connectionLost(token, "Two heartbeat PONG replies were missed");
                return;
            }
            heartbeatWaitingForPong = true;
            try {
                writeLine(PING);
            } catch (IOException e) {
                connectionLost(token, safeMessage(e));
            }
        }, HEARTBEAT_PERIOD_SECONDS, HEARTBEAT_PERIOD_SECONDS, TimeUnit.SECONDS);
    }

    private void writeLine(String line) throws IOException {
        byte[] bytes = (line + "\n").getBytes(StandardCharsets.UTF_8);
        synchronized (writeLock) {
            if (userDisconnected) throw new IOException("Transport is disconnected");
            writeBytes(bytes);
        }
    }

    private void failConnect(long token, String message) {
        if (generation.get() != token || userDisconnected) return;
        Log.e(TAG, getDeviceName() + " connection failed: " + message);
        closePhysical();
        setState(ConnectionState.ERROR, message);
    }

    /** Called by a physical disconnect broadcast or a heartbeat failure. */
    protected final void reportPhysicalDisconnect(String message) {
        connectionLost(generation.get(), message);
    }

    private void connectionLost(long token, String message) {
        if (generation.get() != token || state != ConnectionState.CONNECTED || userDisconnected) return;
        clearLastValidObservation();
        generation.incrementAndGet();
        if (heartbeatTask != null) heartbeatTask.cancel(false);
        heartbeatWaitingForPong = false;
        missedHeartbeats = 0;
        closePhysical();
        setState(ConnectionState.DISCONNECTED, message);
        long delay = nextReconnectDelaySeconds;
        nextReconnectDelaySeconds = Math.min(30L, nextReconnectDelaySeconds * 2L);
        logReconnectScheduled(message, delay);
        reconnectTask = scheduler.schedule(this::startConnectionAttempt, delay, TimeUnit.SECONDS);
    }

    /** Logs an automatic reconnect; overridable so local JVM tests avoid Android logging APIs. */
    protected void logReconnectScheduled(String message, long delaySeconds) {
        Log.w(TAG, getDeviceName() + " disconnected; retrying in " + delaySeconds + "s: " + message);
    }

    protected final void reportConnectionError(String message) {
        userDisconnected = false;
        setState(ConnectionState.ERROR, message);
    }

    protected final boolean isUserDisconnected() { return userDisconnected; }

    @Override public void disconnect() {
        boolean notify = state != ConnectionState.DISCONNECTED;
        clearLastValidObservation();
        userDisconnected = true;
        generation.incrementAndGet();
        cancelReconnect();
        if (heartbeatTask != null) heartbeatTask.cancel(true);
        closePhysical();
        onUserDisconnect();
        setState(ConnectionState.DISCONNECTED, "Disconnected by user", notify);
        connector.shutdownNow();
        scheduler.shutdownNow();
    }

    /** Clears the remembered GPS position so it cannot be reused after a link transition. */
    private void clearLastValidObservation() {
        lastValidObservation = null;
        lastValidObservationTimeMs = 0L;
    }

    /** Called after the user disconnects, for receiver cleanup in concrete transports. */
    protected void onUserDisconnect() { }

    private void cancelReconnect() {
        if (reconnectTask != null) reconnectTask.cancel(false);
        reconnectTask = null;
    }

    protected final void setState(ConnectionState value, String message) {
        setState(value, message, true);
    }

    private void setState(ConnectionState value, String message, boolean notify) {
        ConnectionState old = state;
        state = value;
        if (!notify || old == value && value == ConnectionState.DISCONNECTED) return;
        Listener current = listener;
        if (current == null) return;
        mainHandler().post(() -> {
            if (listener != current) return;
            current.onStateChanged(value, message);
            if (value == ConnectionState.CONNECTED) current.onConnected();
            else if (value == ConnectionState.DISCONNECTED) current.onDisconnected();
            else if (value == ConnectionState.ERROR) current.onError(message);
        });
    }

    private static String safeMessage(Throwable error) {
        String message = error.getMessage();
        return message == null || message.trim().isEmpty() ? error.getClass().getSimpleName() : message;
    }
}
