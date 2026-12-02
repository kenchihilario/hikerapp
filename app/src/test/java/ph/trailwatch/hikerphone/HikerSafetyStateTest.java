package ph.trailwatch.hikerphone;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

public class HikerSafetyStateTest {
    private HikerSafetyState state;
    private final List<String> events = new ArrayList<>();

    @Before public void setUp() {
        state = new HikerSafetyState();
        state.setListener((type, message, urgent) -> events.add(type));
    }

    @Test public void threeUnansweredReplySlotsSetLinkLost() {
        state.onReplySlotClosed(false);
        state.onReplySlotClosed(false);
        assertFalse(state.isLinkLost());

        state.onReplySlotClosed(false);
        assertTrue(state.isLinkLost());
        assertEquals("LINK_LOST", events.get(events.size() - 1));
    }

    @Test public void acknowledgedSlotClearsLinkLost() {
        for (int i = 0; i < 3; i++) state.onReplySlotClosed(false);
        state.onReplySlotClosed(true);

        assertFalse(state.isLinkLost());
        assertEquals("LINK_RESTORED", events.get(events.size() - 1));
    }

    @Test public void twoUnansweredReplySlotsDoNotSetLinkLost() {
        state.onReplySlotClosed(false);
        state.onReplySlotClosed(false);

        assertFalse(state.isLinkLost());
        assertFalse(events.contains("LINK_LOST"));
    }

    @Test public void lowBatteryEventFiresOnceUntilBatteryRecovers() {
        state.onBatteryPercent(19);
        state.onBatteryPercent(10);
        assertEquals(1, countEvents("LOW_BATTERY"));
        assertTrue(state.isLowBattery());

        state.onBatteryPercent(20);
        assertFalse(state.isLowBattery());
        assertEquals(1, countEvents("BATTERY_RECOVERED"));

        state.onBatteryPercent(19);
        assertEquals(2, countEvents("LOW_BATTERY"));
    }

    @Test public void acknowledgementDownlinkClearsLinkLost() {
        for (int i = 0; i < 3; i++) state.onReplySlotClosed(false);
        state.onDownlink(downlink(HikerDownlink.Type.ACKNOWLEDGEMENT));

        assertFalse(state.isLinkLost());
    }

    @Test public void alertDownlinkEmitsOffTrailEvent() {
        state.onDownlink(downlink(HikerDownlink.Type.ALERT));

        assertTrue(events.contains("OFF_TRAIL"));
    }

    @Test public void sosReceivedDownlinkClearsEmergency() {
        state.requestEmergency("manual_sos");
        state.onDownlink(downlink(HikerDownlink.Type.SOS_RECEIVED));

        assertFalse(state.isEmergencyPending());
        assertTrue(events.contains("SOS_RECEIVED"));
    }

    @Test public void stormTurnBackDownlinkSetsTurnBackFlag() {
        state.onDownlink(downlink(HikerDownlink.Type.STORM_TURN_BACK));

        assertTrue(state.isTurnBackReceived());
        assertTrue(state.flags().turnBackReceived);
        assertTrue(events.contains("STORM_TURN_BACK"));
    }

    @Test public void emergencyCanBeCancelledLocally() {
        state.requestEmergency("manual_sos");
        assertTrue(state.isEmergencyPending());

        assertTrue(state.cancelEmergency());
        assertFalse(state.isEmergencyPending());
        assertEquals("SOS_CANCELLED", events.get(events.size() - 1));
        assertFalse(state.cancelEmergency());
    }

    private HikerDownlink downlink(HikerDownlink.Type type) {
        return new HikerDownlink("H1", null, null, type);
    }

    private int countEvents(String expected) {
        int count = 0;
        for (String event : events) if (expected.equals(event)) count++;
        return count;
    }
}
