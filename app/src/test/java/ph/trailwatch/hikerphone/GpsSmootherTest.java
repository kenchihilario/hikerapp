package ph.trailwatch.hikerphone;

import org.junit.Test;

import static org.junit.Assert.*;

public final class GpsSmootherTest {
    private static final double BASE_LAT = 14.500000;
    private static final double BASE_LNG = 121.000000;

    private static GpsSmoother.Result fix(GpsSmoother smoother, double lat, double lng,
                                          float accuracy, float speed, long timeMs) {
        return smoother.filter(lat, lng, accuracy, speed, 0.1f, timeMs);
    }

    @Test public void stationaryJitterEventuallyLocks() {
        GpsSmoother smoother = new GpsSmoother();
        GpsSmoother.Result result = null;
        for (int i = 0; i < 8; i++) {
            double jitter = (i % 2 == 0 ? 0.000002 : -0.000002);
            result = fix(smoother, BASE_LAT + jitter, BASE_LNG, 4f, 0.1f, i * 1_000L);
        }
        assertNotNull(result);
        assertTrue(result.locked);
    }

    @Test public void multipathJumpIsHeld() {
        GpsSmoother smoother = new GpsSmoother();
        fix(smoother, BASE_LAT, BASE_LNG, 4f, 0.1f, 0L);

        GpsSmoother.Result result = fix(smoother, BASE_LAT, BASE_LNG + 0.01, 4f, 0.1f, 1_000L);

        assertNotNull(result);
        assertTrue(result.held);
        assertEquals(BASE_LAT, result.latitude, 0.000001);
        assertEquals(BASE_LNG, result.longitude, 0.000001);
    }

    @Test public void jumpPersistsForFiveFixesThenIsAccepted() {
        GpsSmoother smoother = new GpsSmoother();
        fix(smoother, BASE_LAT, BASE_LNG, 4f, 0.1f, 0L);
        GpsSmoother.Result result = null;

        for (int i = 1; i <= 5; i++) {
            result = fix(smoother, BASE_LAT, BASE_LNG + 0.01, 4f, 0.1f, i * 1_000L);
            if (i < 5) assertTrue(result.held);
        }

        assertNotNull(result);
        assertFalse(result.held);
        assertEquals(BASE_LNG + 0.01, result.longitude, 0.000001);
    }

    @Test public void lockReleasesAfterSustainedRealMovement() {
        GpsSmoother smoother = new GpsSmoother();
        GpsSmoother.Result result = null;
        for (int i = 0; i < 7; i++) {
            result = fix(smoother, BASE_LAT, BASE_LNG, 4f, 0.1f, i * 1_000L);
        }
        assertNotNull(result);
        assertTrue(result.locked);

        for (int i = 7; i <= 9; i++) {
            result = fix(smoother, BASE_LAT, BASE_LNG + 0.0004, 4f, 1.5f, i * 1_000L);
        }

        assertNotNull(result);
        assertFalse(result.locked);
    }

    @Test public void accuracyOverOneHundredMetersHoldsLastPosition() {
        GpsSmoother smoother = new GpsSmoother();
        fix(smoother, BASE_LAT, BASE_LNG, 4f, 0.1f, 0L);

        GpsSmoother.Result result = fix(smoother, BASE_LAT + 0.01, BASE_LNG, 101f, 0.1f, 1_000L);

        assertNotNull(result);
        assertTrue(result.held);
        assertEquals(BASE_LAT, result.latitude, 0.000001);
        assertEquals(BASE_LNG, result.longitude, 0.000001);
        assertEquals(GpsSmoother.Quality.POOR, result.quality);
    }
}
