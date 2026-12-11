package ph.trailwatch.hikerphone;

import org.junit.Test;

import java.util.Locale;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public final class Esp32LineProtocolTest {
    private static HikerFlags exampleFlags() {
        return new HikerFlags(false, false, true, false, true);
    }

    private static String build(String node, Double lat, Double lon, Number accuracy,
                                Integer satellites, Integer battery, String quality, HikerFlags flags) {
        return Esp32LineProtocol.buildGpsLine(
                node, lat, lon, accuracy, satellites, battery, quality, flags);
    }

    @Test public void formatsApprovedExampleWithExactlyEightCommas() {
        String line = build("H1", 14.599664, 121.003977, 14.6d, 10, 84,
                "GOOD", exampleFlags());

        assertEquals("GPS,H1,14.599664,121.003977,14.6,10,84,GOOD,00101", line);
        assertEquals(8, countCommas(line));
        assertTrue(line.length() + 1 <= 100);
    }

    @Test public void formattingIsUsLocaleIndependent() {
        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.GERMANY);
            assertEquals("GPS,H1,14.599664,121.003977,14.6,10,84,GOOD,00101",
                    build("H1", 14.599664, 121.003977, 14.6d, 10, 84, "GOOD", exampleFlags()));
            Locale.setDefault(Locale.FRANCE);
            assertEquals("GPS,H1,14.599664,121.003977,14.6,10,84,GOOD,00101",
                    build("H1", 14.599664, 121.003977, 14.6d, 10, 84, "GOOD", exampleFlags()));
        } finally {
            Locale.setDefault(previous);
        }
    }

    @Test public void missingSatelliteCountUsesZeroAndQualityIsSanitized() {
        assertEquals("GPS,H1,14.599664,121.003977,14.6,0,84,GOODx,00101",
                build("H1", 14.599664, 121.003977, 14.6d, null, 84,
                        "GOOD- x!", exampleFlags()));
        assertEquals("GPS,H1,14.599664,121.003977,14.6,10,84,NA,00101",
                build("H1", 14.599664, 121.003977, 14.6d, 10, 84,
                        " !- ", exampleFlags()));
    }

    @Test public void invalidNodeIdsReturnNull() {
        assertNull(build("", 1d, 1d, 1d, 1, 50, "GOOD", exampleFlags()));
        assertNull(build("12345678901234567", 1d, 1d, 1d, 1, 50, "GOOD", exampleFlags()));
        assertNull(build("bad,node", 1d, 1d, 1d, 1, 50, "GOOD", exampleFlags()));
        assertNull(build("bad node", 1d, 1d, 1d, 1, 50, "GOOD", exampleFlags()));
        assertNull(build("bad\nnode", 1d, 1d, 1d, 1, 50, "GOOD", exampleFlags()));
        assertNull(build("nød", 1d, 1d, 1d, 1, 50, "GOOD", exampleFlags()));
    }

    @Test public void missingNonFiniteAndOutOfRangeCoordinatesReturnNull() {
        assertNull(build("H1", null, 1d, 1d, 1, 50, "GOOD", exampleFlags()));
        assertNull(build("H1", Double.NaN, 1d, 1d, 1, 50, "GOOD", exampleFlags()));
        assertNull(build("H1", Double.POSITIVE_INFINITY, 1d, 1d, 1, 50, "GOOD", exampleFlags()));
        assertNull(build("H1", 90.000001d, 1d, 1d, 1, 50, "GOOD", exampleFlags()));
        assertNull(build("H1", 1d, null, 1d, 1, 50, "GOOD", exampleFlags()));
        assertNull(build("H1", 1d, Double.NaN, 1d, 1, 50, "GOOD", exampleFlags()));
        assertNull(build("H1", 1d, Double.NEGATIVE_INFINITY, 1d, 1, 50, "GOOD", exampleFlags()));
        assertNull(build("H1", 1d, 180.000001d, 1d, 1, 50, "GOOD", exampleFlags()));
    }

    @Test public void missingInvalidAccuracyAndBatteryReturnNull() {
        assertNull(build("H1", 1d, 1d, null, 1, 50, "GOOD", exampleFlags()));
        assertNull(build("H1", 1d, 1d, Double.NaN, 1, 50, "GOOD", exampleFlags()));
        assertNull(build("H1", 1d, 1d, Double.NEGATIVE_INFINITY, 1, 50, "GOOD", exampleFlags()));
        assertNull(build("H1", 1d, 1d, -0.1d, 1, 50, "GOOD", exampleFlags()));
        assertNull(build("H1", 1d, 1d, 1d, 1, null, "GOOD", exampleFlags()));
        assertNull(build("H1", 1d, 1d, 1d, 1, -1, "GOOD", exampleFlags()));
        assertNull(build("H1", 1d, 1d, 1d, 1, 101, "GOOD", exampleFlags()));
        assertNull(build("H1", 1d, 1d, 1d, -1, 50, "GOOD", exampleFlags()));
        assertNull(build("H1", 1d, 1d, 1d, 1, 50, "GOOD", null));
    }

    @Test public void oversizedFormattedLineReturnsNull() {
        assertNull(build("1234567890123456", 89.999999d, 179.999999d,
                Double.MAX_VALUE, 999999, 100, "GOOD", exampleFlags()));
    }

    @Test public void parsesAllFourDownlinkTypes() {
        assertDownlink("D,H1,0,ACK", HikerDownlink.Type.ACKNOWLEDGEMENT, 0L);
        assertDownlink("D,H2,65535,OFF_TRAIL_ALERT", HikerDownlink.Type.ALERT, 65535L);
        assertDownlink("D,H3,42,SOS_ACK", HikerDownlink.Type.SOS_RECEIVED, 42L);
        assertDownlink("D,H4,17,STORM_TURN_BACK", HikerDownlink.Type.STORM_TURN_BACK, 17L);
    }

    @Test public void malformedDownlinkLinesReturnNull() {
        assertNull(Esp32LineProtocol.parseDownlinkLine(null));
        assertNull(Esp32LineProtocol.parseDownlinkLine(""));
        assertNull(Esp32LineProtocol.parseDownlinkLine("D,H1,1,ACK,extra"));
        assertNull(Esp32LineProtocol.parseDownlinkLine("X,H1,1,ACK"));
        assertNull(Esp32LineProtocol.parseDownlinkLine("D,,1,ACK"));
        assertNull(Esp32LineProtocol.parseDownlinkLine("D,H1,,ACK"));
        assertNull(Esp32LineProtocol.parseDownlinkLine("D,H1,+1,ACK"));
        assertNull(Esp32LineProtocol.parseDownlinkLine("D,H1,65536,ACK"));
        assertNull(Esp32LineProtocol.parseDownlinkLine("D,H1,-1,ACK"));
        assertNull(Esp32LineProtocol.parseDownlinkLine("D,H1,1,UNKNOWN"));
        assertNull(Esp32LineProtocol.parseDownlinkLine("D,H1,1,ACK "));
    }

    @Test public void recognizesBoardDebugLinesAfterTrimming() {
        assertTrue(Esp32LineProtocol.isBoardDebugLine("# hiker alive"));
        assertTrue(Esp32LineProtocol.isBoardDebugLine("#x"));
        assertTrue(Esp32LineProtocol.isBoardDebugLine("  # indented"));
        assertFalse(Esp32LineProtocol.isBoardDebugLine("TX,5"));
        assertFalse(Esp32LineProtocol.isBoardDebugLine("D,N1,5,ACK"));
        assertFalse(Esp32LineProtocol.isBoardDebugLine("PONG"));
        assertFalse(Esp32LineProtocol.isBoardDebugLine(""));
        assertFalse(Esp32LineProtocol.isBoardDebugLine(null));
    }

    @Test public void parsesValidTxSequences() {
        assertEquals(Integer.valueOf(0), Esp32LineProtocol.parseTxSequence("TX,0"));
        assertEquals(Integer.valueOf(65_535), Esp32LineProtocol.parseTxSequence("TX,65535"));
    }

    @Test public void malformedTxLinesReturnNull() {
        assertNull(Esp32LineProtocol.parseTxSequence(null));
        assertNull(Esp32LineProtocol.parseTxSequence("TX"));
        assertNull(Esp32LineProtocol.parseTxSequence("TX,"));
        assertNull(Esp32LineProtocol.parseTxSequence("TX,+1"));
        assertNull(Esp32LineProtocol.parseTxSequence("TX,-1"));
        assertNull(Esp32LineProtocol.parseTxSequence("TX,65536"));
        assertNull(Esp32LineProtocol.parseTxSequence("TX,1,extra"));
        assertNull(Esp32LineProtocol.parseTxSequence("TX, 1"));
        assertNull(Esp32LineProtocol.parseTxSequence("TX,1 "));
        assertNull(Esp32LineProtocol.parseTxSequence("TX,１"));
        assertNull(Esp32LineProtocol.parseTxSequence("TX,1" + (char) 1));
    }

    private static void assertDownlink(String line, HikerDownlink.Type type, long sequence) {
        HikerDownlink downlink = Esp32LineProtocol.parseDownlinkLine(line);
        assertNotNull(downlink);
        assertEquals(line.split(",", -1)[1], downlink.nodeId);
        assertNull(downlink.baseId);
        assertEquals(Long.valueOf(sequence), downlink.sequenceNumberAnswered);
        assertEquals(type, downlink.type);
    }

    private static int countCommas(String value) {
        int count = 0;
        for (int i = 0; i < value.length(); i++) {
            if (value.charAt(i) == ',') count++;
        }
        return count;
    }
}
