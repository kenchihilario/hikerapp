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
    private volatile boolean checkpointInUse;
    private final ReplySlotTracker replySlotTracker;

    protected AbstractLineEsp32Transport() {
        replySlotTracker = new ReplySlotTracker(System::currentTimeMillis,
                (task, delayMillis) -> {
                    ScheduledFuture<?> future = scheduler.schedule(task, delayMillis, TimeUnit.MILLISECONDS);
                    return () -> future.cancel(false);
                }, this::dispatchReplySlotClosed);
    }

    public final void setCheckpointInUse(boolean enabled) {
        checkpointInUse = enabled;
    }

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

    /** Dispatch hook for JVM tests; production work remains serialized on Android's main thread. */
    protected void postToMainThread(Runnable task) { mainHandler().post(task); }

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
        replySlotTracker.cancelAll();
        clearLastValidObservation();
        cancelReconnect();
        logInfo(getDeviceName() + " reconnect attempt starting");
        setState(ConnectionState.CONNECTING, "Opening " + getDeviceName());
        try {
            connector.execute(this::connectAndHandshake);
        } catch (java.util.concurrent.RejectedExecutionException stopped) {
            logWarning(getDeviceName() + " reconnect attempt skipped because the transport is shutting down");
        }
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
            logInfo(getDeviceName() + " connected: PING/PONG handshake verified");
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
                        processLine(line.toString());
                        line.setLength(0);
                    } else {
                        line.append(value);
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            if (userDisconnected || generation.get() != token) return;
            String reason = safeMessage(e);
            logWarning(getDeviceName() + " reader stopped: " + reason);
            CountDownLatch latch = handshakeLatch;
            if (state == ConnectionState.CONNECTING && latch != null) {
                failConnect(token, reason);
                latch.countDown();
            } else {
                connectionLost(token, reason);
            }
        }
    }

    private void processLine(String rawLine) {
        String line = rawLine.trim();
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

        if (Esp32LineProtocol.isBoardDebugLine(rawLine)) return;

        if (line.startsWith("TX")) {
            Integer sequence = Esp32LineProtocol.parseTxSequence(rawLine);
            if (sequence == null) {
                logWarning("Ignoring malformed TX line");
            } else if (state == ConnectionState.CONNECTED) {
                // The relay path is unknown at TX time, so the window comes from the user's "Checkpoint in use" toggle (2 s direct, 4 s relayed).
                replySlotTracker.onTx(sequence, checkpointInUse);
            }
            return;
        }

        HikerDownlink downlink = Esp32LineProtocol.parseDownlinkLine(line);
        if (downlink == null) {
            logWarning("Ignoring malformed downlink line");
            return;
        }
        if (downlink.sequenceNumberAnswered != null) {
            replySlotTracker.onDownlinkSequence(downlink.sequenceNumberAnswered.intValue());
        }
        Listener current = listener;
        if (current != null) {
            postToMainThread(() -> {
                if (listener == current) current.onDownlink(downlink);
            });
        }
    }

    private void dispatchReplySlotClosed(boolean received) {
        Listener current = listener;
        if (current == null) return;
        postToMainThread(() -> {
            if (listener == current) current.onReplySlotClosed(received);
        });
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
        logError(getDeviceName() + " connection attempt failed: " + message);
        replySlotTracker.cancelAll();
        clearLastValidObservation();
        generation.incrementAndGet();
        if (heartbeatTask != null) heartbeatTask.cancel(false);
        heartbeatWaitingForPong = false;
        missedHeartbeats = 0;
        closePhysical();
        setState(ConnectionState.DISCONNECTED, message);
        scheduleReconnect(message);
    }

    /** Called by a physical disconnect broadcast or a heartbeat failure. */
    protected final void reportPhysicalDisconnect(String message) {
        connectionLost(generation.get(), message);
    }

    private void connectionLost(long token, String message) {
        if (generation.get() != token || state != ConnectionState.CONNECTED || userDisconnected) return;
        replySlotTracker.cancelAll();
        clearLastValidObservation();
        generation.incrementAndGet();
        if (heartbeatTask != null) heartbeatTask.cancel(false);
        heartbeatWaitingForPong = false;
        missedHeartbeats = 0;
        closePhysical();
        setState(ConnectionState.DISCONNECTED, message);
        scheduleReconnect(message);
    }

    private void scheduleReconnect(String reason) {
        if (userDisconnected) return;
        cancelReconnect();
        long delay = nextReconnectDelaySeconds;
        nextReconnectDelaySeconds = Math.min(30L, nextReconnectDelaySeconds * 2L);
        logReconnectScheduled(reason, delay);
        try {
            reconnectTask = scheduler.schedule(this::startConnectionAttempt, delay, TimeUnit.SECONDS);
        } catch (java.util.concurrent.RejectedExecutionException stopped) {
            logWarning(getDeviceName() + " reconnect not scheduled because the transport is shutting down", stopped);
        }
    }

    /** Logs an automatic reconnect; overridable so local JVM tests avoid Android logging APIs. */
    protected void logReconnectScheduled(String message, long delaySeconds) {
        logWarning(getDeviceName() + " disconnected; retrying in " + delaySeconds + "s: " + message);
    }

    /** Logging hooks let local JVM transport tests avoid Android's unmocked Log methods. */
    protected void logInfo(String message) { Log.i(TAG, message); }
    protected void logWarning(String message) { Log.w(TAG, message); }
    protected void logWarning(String message, Throwable error) { Log.w(TAG, message, error); }
    protected void logError(String message) { Log.e(TAG, message); }

    protected final void reportConnectionError(String message) {
        userDisconnected = false;
        setState(ConnectionState.ERROR, message);
    }

    protected final boolean isUserDisconnected() { return userDisconnected; }

    @Override public void disconnect() {
        boolean notify = state != ConnectionState.DISCONNECTED;
        logInfo(getDeviceName() + " user disconnect requested");
        replySlotTracker.cancelAll();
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
        postToMainThread(() -> {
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
