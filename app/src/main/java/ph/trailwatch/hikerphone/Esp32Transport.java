package ph.trailwatch.hikerphone;

/**
 * Phone-to-board link boundary. CONNECTED means the transport's physical link
 * is open and its PING/PONG handshake has succeeded; it does not confirm delivery.
 */
public interface Esp32Transport {
    interface Listener {
        void onConnected();
        void onDisconnected();
        void onError(String safeMessage);
        void onDownlink(HikerDownlink message);
        void onReplySlotClosed(boolean replyReceived);
        default void onStateChanged(ConnectionState state, String message) { }
    }

    /** Returns the transport lifecycle state. */
    ConnectionState getState();

    /** Returns true only after the link handshake succeeds. */
    boolean isConnected();

    /** Returns a safe user-visible transport/device name. */
    String getDeviceName();

    /** Starts connection work without blocking the calling thread. */
    void connect(PhoneLinkDesign design, Listener listener);

    /** Disconnects and stops reconnect attempts. */
    void disconnect();

    /** Sends a GPS observation only when the firmware payload protocol is supported. */
    boolean sendGpsObservation(GpsSample sample, HikerFlags flags);

    /** Sends an emergency only when the firmware payload protocol is supported. */
    boolean sendEmergency(HikerFlags flags);

    /** Indicates whether the transport has a defined application payload protocol. */
    default boolean supportsPayloadTransfer() { return true; }
}
