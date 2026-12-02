package ph.trailwatch.hikerphone;

/** Physical connection lifecycle state for an ESP32 transport. */
public enum ConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    ERROR
}
