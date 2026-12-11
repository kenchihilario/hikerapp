package ph.trailwatch.hikerphone;

/**
 * Tracks the single outstanding board uplink reply window. This class has no Android dependencies,
 * so its timing can be controlled by plain JVM unit tests.
 */
public final class ReplySlotTracker {
    public interface Clock {
        long nowMillis();
    }

    public interface Cancellable {
        void cancel();
    }

    public interface Scheduler {
        Cancellable schedule(Runnable task, long delayMillis);
    }

    public interface Listener {
        void onReplySlotClosed(boolean replyReceived);
    }

    public static final long DIRECT_REPLY_TIMEOUT_MS = 2_000L;
    public static final long RELAYED_REPLY_TIMEOUT_MS = 4_000L;
    // Timeouts are the locked values (2 s direct, 4 s relayed); do not change them with the radio SF.

    private final Object lock = new Object();
    private final Clock clock;
    private final Scheduler scheduler;
    private final Listener listener;
    private boolean slotOpen;
    private int openSequence;
    private long deadlineMillis;
    private long generation;
    private Cancellable timeout;

    public ReplySlotTracker(Clock clock, Scheduler scheduler, Listener listener) {
        if (clock == null || scheduler == null || listener == null) {
            throw new IllegalArgumentException("Clock, scheduler, and listener are required");
        }
        this.clock = clock;
        this.scheduler = scheduler;
        this.listener = listener;
    }

    /**
     * Opens a reply slot. A new TX before the previous slot closes counts the old one as missed.
     * A null relay flag uses 4 seconds because the app currently has no relay-path signal at TX time.
     */
    public void onTx(int sequence, Boolean relayed) {
        if (sequence < 0 || sequence > 65_535) return;
        boolean missedPrevious = false;
        synchronized (lock) {
            if (slotOpen) {
                clearSlotLocked();
                missedPrevious = true;
            }
            long timeoutMs = relayed == null || relayed
                    ? RELAYED_REPLY_TIMEOUT_MS : DIRECT_REPLY_TIMEOUT_MS;
            slotOpen = true;
            openSequence = sequence;
            deadlineMillis = clock.nowMillis() + timeoutMs;
            long slotGeneration = ++generation;
            scheduleDeadlineLocked(slotGeneration, timeoutMs);
        }
        if (missedPrevious) listener.onReplySlotClosed(false);
    }

    /** Closes the current slot as received only when the reply sequence matches it. */
    public void onDownlinkSequence(int sequence) {
        boolean received = false;
        synchronized (lock) {
            if (slotOpen && sequence == openSequence) {
                clearSlotLocked();
                received = true;
            }
        }
        if (received) listener.onReplySlotClosed(true);
    }

    /** Cancels any open slot during disconnect without counting it as missed. */
    public void cancelAll() {
        synchronized (lock) {
            clearSlotLocked();
        }
    }

    private void scheduleDeadlineLocked(long slotGeneration, long delayMillis) {
        timeout = scheduler.schedule(() -> onDeadline(slotGeneration), Math.max(0L, delayMillis));
    }

    private void onDeadline(long slotGeneration) {
        boolean missed = false;
        synchronized (lock) {
            if (!slotOpen || generation != slotGeneration) return;
            long remaining = deadlineMillis - clock.nowMillis();
            if (remaining > 0L) {
                scheduleDeadlineLocked(slotGeneration, remaining);
            } else {
                clearSlotLocked();
                missed = true;
            }
        }
        if (missed) listener.onReplySlotClosed(false);
    }

    private void clearSlotLocked() {
        generation++;
        slotOpen = false;
        if (timeout != null) {
            timeout.cancel();
            timeout = null;
        }
    }
}
