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

    private static final class TestTransport extends AbstractLineEsp32Transport {
        private final List<String> writtenLines = new ArrayList<>();
        private final CountDownLatch physicalOpenStarted = new CountDownLatch(1);
        private long nowMs = 1_000L;

        @Override protected long currentTimeMillis() { return nowMs; }

        void markConnected() { setState(ConnectionState.CONNECTED, "test connected"); }

        void reportDisconnect() { reportPhysicalDisconnect("test disconnect"); }

        void beginAttempt() { startConnectionAttempt(); }

        boolean awaitPhysicalOpen() throws InterruptedException {
            return physicalOpenStarted.await(2, TimeUnit.SECONDS);
        }

        @Override protected void openPhysical() throws IOException {
            physicalOpenStarted.countDown();
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("test connection attempt interrupted", e);
            }
        }

        @Override protected int readBytes(byte[] buffer, int timeoutMs) { return 0; }

        @Override protected void writeBytes(byte[] bytes) {
            writtenLines.add(new String(bytes, StandardCharsets.UTF_8).trim());
        }

        @Override protected void closePhysical() { }

        @Override protected void logReconnectScheduled(String message, long delaySeconds) { }

        @Override public String getDeviceName() { return "unit-test"; }
    }
}
