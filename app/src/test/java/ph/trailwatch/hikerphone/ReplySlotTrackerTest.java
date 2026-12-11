package ph.trailwatch.hikerphone;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class ReplySlotTrackerTest {
    @Test public void txThenMatchingDownlinkClosesAsReceived() {
        TestClock clock = new TestClock();
        List<Boolean> results = new ArrayList<>();
        ReplySlotTracker tracker = tracker(clock, results::add);

        tracker.onTx(42, Boolean.FALSE);
        closeWithDownlink(tracker, "D,H1,42,ACK");

        assertEquals(1, results.size());
        assertTrue(results.get(0));
    }

    @Test public void txThenDeadlineClosesAsMissed() {
        TestClock clock = new TestClock();
        List<Boolean> results = new ArrayList<>();
        ReplySlotTracker tracker = tracker(clock, results::add);

        tracker.onTx(42, Boolean.FALSE);
        clock.advanceBy(ReplySlotTracker.DIRECT_REPLY_TIMEOUT_MS - 1L);
        assertTrue(results.isEmpty());
        clock.advanceBy(1L);

        assertEquals(1, results.size());
        assertFalse(results.get(0));
    }

    @Test public void relayedTxUsesFourSecondDeadline() {
        TestClock clock = new TestClock();
        List<Boolean> results = new ArrayList<>();
        ReplySlotTracker tracker = tracker(clock, results::add);

        tracker.onTx(42, Boolean.TRUE);
        clock.advanceBy(ReplySlotTracker.RELAYED_REPLY_TIMEOUT_MS - 1L);
        assertTrue(results.isEmpty());
        clock.advanceBy(1L);

        assertEquals(1, results.size());
        assertFalse(results.get(0));
    }

    @Test public void threeMissesSetLinkLostAndLaterReplyClearsIt() {
        TestClock clock = new TestClock();
        HikerSafetyState safetyState = new HikerSafetyState();
        ReplySlotTracker tracker = tracker(clock, safetyState::onReplySlotClosed);

        for (int sequence = 0; sequence < 3; sequence++) {
            tracker.onTx(sequence, Boolean.FALSE);
            clock.advanceBy(ReplySlotTracker.DIRECT_REPLY_TIMEOUT_MS);
        }
        assertTrue(safetyState.isLinkLost());

        tracker.onTx(3, Boolean.FALSE);
        tracker.onDownlinkSequence(3);
        assertFalse(safetyState.isLinkLost());
    }

    @Test public void mismatchedSequenceDoesNotCloseSlot() {
        TestClock clock = new TestClock();
        List<Boolean> results = new ArrayList<>();
        ReplySlotTracker tracker = tracker(clock, results::add);

        tracker.onTx(12, Boolean.FALSE);
        closeWithDownlink(tracker, "D,H1,13,ACK");

        assertTrue(results.isEmpty());
        clock.advanceBy(ReplySlotTracker.DIRECT_REPLY_TIMEOUT_MS);
        assertEquals(1, results.size());
        assertFalse(results.get(0));
    }

    @Test public void sequenceWraparoundFrom65535ToZeroClosesExpectedSlot() {
        TestClock clock = new TestClock();
        List<Boolean> results = new ArrayList<>();
        ReplySlotTracker tracker = tracker(clock, results::add);

        tracker.onTx(65_535, Boolean.FALSE);
        tracker.onTx(0, Boolean.FALSE);
        closeWithDownlink(tracker, "D,H1,0,ACK");

        assertEquals(2, results.size());
        assertFalse(results.get(0));
        assertTrue(results.get(1));
    }

    @Test public void disconnectCancelsDirectAndRelayedSlotsWithoutCountingThemAsMissed() {
        for (boolean relayed : new boolean[]{false, true}) {
            TestClock clock = new TestClock();
            List<Boolean> results = new ArrayList<>();
            ReplySlotTracker tracker = tracker(clock, results::add);

            tracker.onTx(7, relayed);
            tracker.cancelAll();
            clock.advanceBy(relayed ? ReplySlotTracker.RELAYED_REPLY_TIMEOUT_MS
                    : ReplySlotTracker.DIRECT_REPLY_TIMEOUT_MS);

            assertTrue(results.isEmpty());
        }
    }

    @Test public void absentRelayInformationUsesRelayedDeadline() {
        TestClock clock = new TestClock();
        List<Boolean> results = new ArrayList<>();
        ReplySlotTracker tracker = tracker(clock, results::add);

        tracker.onTx(8, null);
        clock.advanceBy(ReplySlotTracker.DIRECT_REPLY_TIMEOUT_MS);
        assertTrue(results.isEmpty());
        clock.advanceBy(ReplySlotTracker.RELAYED_REPLY_TIMEOUT_MS
                - ReplySlotTracker.DIRECT_REPLY_TIMEOUT_MS);
        assertEquals(1, results.size());
        assertFalse(results.get(0));
    }

    @Test public void noTxMeansNoReplySlotEventsForLegacyFirmware() {
        TestClock clock = new TestClock();
        List<Boolean> results = new ArrayList<>();
        ReplySlotTracker tracker = tracker(clock, results::add);

        clock.advanceBy(10_000L);

        assertTrue(results.isEmpty());
    }

    private static ReplySlotTracker tracker(TestClock clock, ReplySlotTracker.Listener listener) {
        return new ReplySlotTracker(clock, clock, listener);
    }

    private static void closeWithDownlink(ReplySlotTracker tracker, String line) {
        HikerDownlink downlink = Esp32LineProtocol.parseDownlinkLine(line);
        if (downlink != null && downlink.sequenceNumberAnswered != null) {
            tracker.onDownlinkSequence(downlink.sequenceNumberAnswered.intValue());
        }
    }

    private static final class TestClock implements ReplySlotTracker.Clock, ReplySlotTracker.Scheduler {
        private long nowMillis;
        private final List<ScheduledTask> tasks = new ArrayList<>();

        @Override public long nowMillis() { return nowMillis; }

        @Override public ReplySlotTracker.Cancellable schedule(Runnable task, long delayMillis) {
            ScheduledTask scheduled = new ScheduledTask(task, nowMillis + delayMillis);
            tasks.add(scheduled);
            return () -> scheduled.cancelled = true;
        }

        void advanceBy(long deltaMillis) {
            nowMillis += deltaMillis;
            boolean ranTask;
            do {
                ranTask = false;
                for (ScheduledTask task : tasks) {
                    if (!task.cancelled && task.dueMillis <= nowMillis) {
                        task.cancelled = true;
                        task.runnable.run();
                        ranTask = true;
                    }
                }
            } while (ranTask);
        }
    }

    private static final class ScheduledTask {
        final Runnable runnable;
        final long dueMillis;
        boolean cancelled;

        ScheduledTask(Runnable runnable, long dueMillis) {
            this.runnable = runnable;
            this.dueMillis = dueMillis;
        }
    }
}
