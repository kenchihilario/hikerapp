package ph.trailwatch.hikerphone;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class AbstractLineEsp32TransportTest {
    private TestTransport transport;

    @Before public void setUp() {
        transport = new TestTransport();
        transport.markConnected();
    }

    @After public void tearDown() {
        if (transport != null) transport.disconnect();
    }

    @Test public void sendEmergencyWithoutObservationReturnsFalse() {
        assertFalse(transport.sendEmergency(emergencyFlags()));
        assertTrue(transport.writtenLines.isEmpty());
    }

    @Test public void freshObservationCanBeRewrittenWithEmergencyFlag() throws Exception {
        transport.nowMs = 10_000L;
        assertTrue(transport.sendGpsObservation(sample(), normalFlags()));
        transport.nowMs += 29_999L;

        assertTrue(transport.sendEmergency(emergencyFlags()));
        assertEquals("GPS,N1,14.599664,121.003977,14.6,10,84,GOOD,00101",
                transport.writtenLines.get(1));
    }

    @Test public void observationOlderThanThirtySecondsReturnsFalse() throws Exception {
        transport.nowMs = 10_000L;
        assertTrue(transport.sendGpsObservation(sample(), normalFlags()));
        transport.nowMs += 30_001L;

        assertFalse(transport.sendEmergency(emergencyFlags()));
        assertEquals(1, transport.writtenLines.size());
    }

    @Test public void observationIsClearedAfterConnectionLoss() throws Exception {
        rememberObservation();
        transport.reportDisconnect();
        transport.markConnected();

        assertFalse(transport.sendEmergency(emergencyFlags()));
    }

    @Test public void observationIsClearedAfterUserDisconnect() throws Exception {
        rememberObservation();
        transport.disconnect();
        transport.markConnected();

        assertFalse(transport.sendEmergency(emergencyFlags()));
    }

    @Test public void observationIsClearedWhenNewConnectionAttemptStarts() throws Exception {
        rememberObservation();
        transport.beginAttempt();
        assertTrue(transport.awaitPhysicalOpen());

        transport.markConnected();
        assertFalse(transport.sendEmergency(emergencyFlags()));
    }

    @Test public void readReturningMinusOneSchedulesReconnectWithoutCrashing() throws Exception {
        TestTransport retryTransport = new TestTransport();
        retryTransport.failRead = true;
        try {
            retryTransport.connect(PhoneLinkDesign.BLE, new Esp32Transport.Listener() {
                @Override public void onConnected() { }
                @Override public void onDisconnected() { }
                @Override public void onError(String safeMessage) { }
                @Override public void onDownlink(HikerDownlink message) { }
                @Override public void onReplySlotClosed(boolean replyReceived) { }
            });

            assertTrue(retryTransport.reconnectScheduled.await(2, TimeUnit.SECONDS));
            assertEquals(1L, retryTransport.lastReconnectDelaySeconds);
            assertEquals("Remote device closed the link", retryTransport.lastReconnectReason);
        } finally {
            retryTransport.disconnect();
        }
    }

    @Test public void checkpointToggleFlipAppliesToNextTxWithoutChangingOpenSlot() throws Exception {
        CountDownLatch directMiss = new CountDownLatch(1);
        CountDownLatch relayedMiss = new CountDownLatch(1);
        AtomicInteger closedSlots = new AtomicInteger();
        transport.listener = new Esp32Transport.Listener() {
            @Override public void onConnected() { }
            @Override public void onDisconnected() { }
            @Override public void onError(String safeMessage) { }
            @Override public void onDownlink(HikerDownlink message) { }
            @Override public void onReplySlotClosed(boolean replyReceived) {
                if (replyReceived) return;
                if (closedSlots.getAndIncrement() == 0) directMiss.countDown();
                else relayedMiss.countDown();
            }
        };

        transport.setCheckpointInUse(false);
        transport.processBoardLine("TX,1");
        transport.setCheckpointInUse(true);
        assertTrue(directMiss.await(3, TimeUnit.SECONDS));

        transport.processBoardLine("TX,2");
        assertFalse(relayedMiss.await(2_100, TimeUnit.MILLISECONDS));
        assertTrue(relayedMiss.await(2_500, TimeUnit.MILLISECONDS));
    }

    @Test public void openReplySlotIsCancelledOnDisconnectWithoutCountingAMiss() throws Exception {
        List<Boolean> directResults = new ArrayList<>();
        TestTransport directTransport = new TestTransport();
        FakeReplyClock directClock = new FakeReplyClock();
        try {
            directTransport.useReplyTestClock(directClock);
            directTransport.listener = recordingListener(directResults);
            directTransport.markConnected();
            directTransport.setCheckpointInUse(false);
            directTransport.processBoardLine("TX,7");

            assertEquals(2_000L, directClock.lastScheduledDelayMillis);
            directTransport.reportDisconnect();
            assertEquals(ConnectionState.DISCONNECTED, directTransport.getState());
            directClock.advanceBy(2_001L);
            assertTrue(directResults.isEmpty());
        } finally {
            directTransport.disconnect();
        }

        List<Boolean> relayedResults = new ArrayList<>();
        TestTransport relayedTransport = new TestTransport();
        FakeReplyClock relayedClock = new FakeReplyClock();
        try {
            relayedTransport.useReplyTestClock(relayedClock);
            relayedTransport.listener = recordingListener(relayedResults);
            relayedTransport.markConnected();
            relayedTransport.setCheckpointInUse(true);
            relayedTransport.processBoardLine("TX,7");

            assertEquals(4_000L, relayedClock.lastScheduledDelayMillis);
            relayedTransport.reportDisconnect();
            assertEquals(ConnectionState.DISCONNECTED, relayedTransport.getState());
            relayedClock.advanceBy(4_001L);
            assertTrue(relayedResults.isEmpty());
        } finally {
            relayedTransport.disconnect();
        }

        List<Boolean> reconnectResults = new ArrayList<>();
        TestTransport reconnectTransport = new TestTransport();
        FakeReplyClock reconnectClock = new FakeReplyClock();
        try {
            reconnectTransport.useReplyTestClock(reconnectClock);
            reconnectTransport.listener = recordingListener(reconnectResults);
            reconnectTransport.markConnected();
            reconnectTransport.setCheckpointInUse(false);
            reconnectTransport.processBoardLine("TX,7");
            reconnectTransport.reportDisconnect();
            reconnectClock.advanceBy(2_001L);
            assertTrue(reconnectResults.isEmpty());

            reconnectTransport.beginAttempt();
            assertTrue(reconnectTransport.awaitPhysicalOpen());
            reconnectTransport.markConnected();
            reconnectTransport.processBoardLine("TX,8");
            reconnectTransport.processBoardLine("D,H1,8,ACK");

            assertEquals(1, reconnectResults.size());
            assertTrue(reconnectResults.get(0));
        } finally {
            reconnectTransport.disconnect();
        }
    }

    private static Esp32Transport.Listener recordingListener(List<Boolean> replyClosures) {
        return new Esp32Transport.Listener() {
            @Override public void onConnected() { }
            @Override public void onDisconnected() { }
            @Override public void onError(String safeMessage) { }
            @Override public void onDownlink(HikerDownlink message) { }
            @Override public void onReplySlotClosed(boolean replyReceived) {
                replyClosures.add(replyReceived);
            }
        };
    }

    private void rememberObservation() throws Exception {
        transport.nowMs = 20_000L;
        assertTrue(transport.sendGpsObservation(sample(), normalFlags()));
    }

    private static HikerFlags normalFlags() {
        return new HikerFlags(false, false, false, false, true);
    }

    private static HikerFlags emergencyFlags() {
        return new HikerFlags(false, false, true, false, true);
    }

    private static GpsSample sample() throws Exception {
        GpsSample sample = allocateWithoutAndroidConstructor();
        setField(sample, "nodeId", "N1");
        setField(sample, "latitude", 14.599664d);
        setField(sample, "longitude", 121.003977d);
        setField(sample, "accuracyMeters", 14.6f);
        setField(sample, "satellitesUsed", 10);
        setField(sample, "phoneBatteryPercent", 84);
        setField(sample, "quality", "GOOD");
        return sample;
    }

    private static GpsSample allocateWithoutAndroidConstructor() throws Exception {
        Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
        Field unsafeField = unsafeClass.getDeclaredField("theUnsafe");
        unsafeField.setAccessible(true);
        Object unsafe = unsafeField.get(null);
        Method allocateInstance = unsafeClass.getMethod("allocateInstance", Class.class);
        return (GpsSample) allocateInstance.invoke(unsafe, GpsSample.class);
    }

    private static void setField(GpsSample sample, String name, Object value) throws Exception {
        Field field = GpsSample.class.getField(name);
        field.setAccessible(true);
        field.set(sample, value);
    }

    private static final class FakeReplyClock implements ReplySlotTracker.Clock, ReplySlotTracker.Scheduler {
        private long nowMillis;
        private long lastScheduledDelayMillis;
        private final List<FakeScheduledTask> tasks = new ArrayList<>();

        @Override public long nowMillis() { return nowMillis; }

        @Override public ReplySlotTracker.Cancellable schedule(Runnable task, long delayMillis) {
            lastScheduledDelayMillis = delayMillis;
            FakeScheduledTask scheduled = new FakeScheduledTask(task, nowMillis + delayMillis);
            tasks.add(scheduled);
            return () -> scheduled.cancelled = true;
        }

        void advanceBy(long deltaMillis) {
            nowMillis += deltaMillis;
            boolean ranTask;
            do {
                ranTask = false;
                for (FakeScheduledTask task : tasks) {
                    if (!task.cancelled && task.dueMillis <= nowMillis) {
                        task.cancelled = true;
                        task.runnable.run();
                        ranTask = true;
                    }
                }
            } while (ranTask);
        }
    }

    private static final class FakeScheduledTask {
        final Runnable runnable;
        final long dueMillis;
        boolean cancelled;

        FakeScheduledTask(Runnable runnable, long dueMillis) {
            this.runnable = runnable;
            this.dueMillis = dueMillis;
        }
    }

    private static final class TestTransport extends AbstractLineEsp32Transport {
        private final List<String> writtenLines = new ArrayList<>();
        private final CountDownLatch physicalOpenStarted = new CountDownLatch(1);
        private final CountDownLatch reconnectScheduled = new CountDownLatch(1);
        private volatile long lastReconnectDelaySeconds;
        private volatile String lastReconnectReason;
        private volatile boolean failRead;
        private long nowMs = 1_000L;

        @Override protected long currentTimeMillis() { return nowMs; }

        void markConnected() { setState(ConnectionState.CONNECTED, "test connected"); }

        void reportDisconnect() { reportPhysicalDisconnect("test disconnect"); }

        void useReplyTestClock(FakeReplyClock clock) throws Exception {
            Field field = AbstractLineEsp32Transport.class.getDeclaredField("replySlotTracker");
            field.setAccessible(true);
            field.set(this, new ReplySlotTracker(clock, clock, replyReceived -> {
                Esp32Transport.Listener current = listener;
                if (current != null) current.onReplySlotClosed(replyReceived);
            }));
        }

        void processBoardLine(String line) throws Exception {
            Method processLine = AbstractLineEsp32Transport.class.getDeclaredMethod("processLine", String.class);
            processLine.setAccessible(true);
            processLine.invoke(this, line);
        }

        void beginAttempt() { startConnectionAttempt(); }

        boolean awaitPhysicalOpen() throws InterruptedException {
            return physicalOpenStarted.await(2, TimeUnit.SECONDS);
        }

        @Override protected void openPhysical() throws IOException {
            physicalOpenStarted.countDown();
            if (failRead) return;
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("test connection attempt interrupted", e);
            }
        }

        @Override protected int readBytes(byte[] buffer, int timeoutMs) {
            return failRead ? -1 : 0;
        }

        @Override protected void writeBytes(byte[] bytes) {
            writtenLines.add(new String(bytes, StandardCharsets.UTF_8).trim());
        }

        @Override protected void closePhysical() { }

        @Override protected void logReconnectScheduled(String message, long delaySeconds) {
            lastReconnectReason = message;
            lastReconnectDelaySeconds = delaySeconds;
            reconnectScheduled.countDown();
        }

        @Override protected void logInfo(String message) { }
        @Override protected void logWarning(String message) { }
        @Override protected void logWarning(String message, Throwable error) { }
        @Override protected void logError(String message) { }
        @Override protected void postToMainThread(Runnable task) { task.run(); }

        @Override public String getDeviceName() { return "unit-test"; }
    }
}
