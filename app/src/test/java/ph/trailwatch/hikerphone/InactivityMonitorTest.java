package ph.trailwatch.hikerphone;

import org.junit.Test;

import static org.junit.Assert.*;

public class InactivityMonitorTest {
    @Test public void blankAndZeroThresholdsDisableMonitoring() {
        InactivityMonitor blank = new InactivityMonitor("  ");
        InactivityMonitor zero = new InactivityMonitor("0");
        InactivityMonitor numericZero = new InactivityMonitor(0f);

        assertEquals(InactivityMonitor.Transition.NONE, blank.onLocation(0, 0, true, 0));
        assertEquals(InactivityMonitor.Transition.NONE, blank.check(InactivityMonitor.STILLNESS_TIMEOUT_MS * 2));
        assertEquals(InactivityMonitor.Transition.NONE, zero.check(InactivityMonitor.STILLNESS_TIMEOUT_MS));
        assertEquals(InactivityMonitor.Transition.NONE, numericZero.check(InactivityMonitor.STILLNESS_TIMEOUT_MS));
    }

    @Test public void stillnessForThirtyMinutesTriggersPrompt() {
        InactivityMonitor monitor = new InactivityMonitor(5f);
        long start = 1_000L;
        monitor.onLocation(0, 0, true, start);

        assertEquals(InactivityMonitor.Transition.NONE,
                monitor.check(start + InactivityMonitor.STILLNESS_TIMEOUT_MS - 1));
        assertEquals(InactivityMonitor.Transition.PROMPT,
                monitor.check(start + InactivityMonitor.STILLNESS_TIMEOUT_MS));
        assertTrue(monitor.isPrompted());
    }

    @Test public void movementBeyondThresholdRestartsStillnessTimer() {
        InactivityMonitor monitor = new InactivityMonitor(5f);
        long start = 2_000L;
        monitor.onLocation(0, 0, true, start);
        long movedAt = start + 29L * 60L * 1000L;

        assertEquals(InactivityMonitor.Transition.MOVED,
                monitor.onLocation(0.0001, 0, true, movedAt));
        assertEquals(InactivityMonitor.Transition.NONE,
                monitor.check(start + InactivityMonitor.STILLNESS_TIMEOUT_MS));
        assertEquals(InactivityMonitor.Transition.PROMPT,
                monitor.check(movedAt + InactivityMonitor.STILLNESS_TIMEOUT_MS));
    }

    @Test public void unansweredPromptRaisesEmergencyAfterFifteenSeconds() {
        InactivityMonitor monitor = monitorAt(3_000L);
        long promptedAt = 3_000L + InactivityMonitor.STILLNESS_TIMEOUT_MS;
        assertEquals(InactivityMonitor.Transition.PROMPT, monitor.check(promptedAt));

        assertEquals(InactivityMonitor.Transition.EMERGENCY,
                monitor.check(promptedAt + InactivityMonitor.RESPONSE_TIMEOUT_MS));
        assertTrue(monitor.isEmergencyRaised());
        assertFalse(monitor.isPrompted());
    }

    @Test public void answeringPromptCancelsResponseCountdown() {
        InactivityMonitor monitor = monitorAt(4_000L);
        long promptedAt = 4_000L + InactivityMonitor.STILLNESS_TIMEOUT_MS;
        assertEquals(InactivityMonitor.Transition.PROMPT, monitor.check(promptedAt));

        assertTrue(monitor.respondOkay(promptedAt + 10_000L));
        assertFalse(monitor.isPrompted());
        assertFalse(monitor.isEmergencyRaised());
        assertEquals(InactivityMonitor.Transition.NONE,
                monitor.check(promptedAt + InactivityMonitor.RESPONSE_TIMEOUT_MS));
        assertEquals(InactivityMonitor.Transition.PROMPT,
                monitor.check(promptedAt + 10_000L + InactivityMonitor.STILLNESS_TIMEOUT_MS));
    }

    private InactivityMonitor monitorAt(long start) {
        InactivityMonitor monitor = new InactivityMonitor(5f);
        monitor.onLocation(0, 0, true, start);
        return monitor;
    }
}
