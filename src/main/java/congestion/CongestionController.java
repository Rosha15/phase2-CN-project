package congestion;

public interface CongestionController {
    double cwndBytes();
    double ssthreshBytes();
    void onNewAck();
    void onTripleDuplicateAck();
    void onAdditionalDuplicateAck();
    void onTimeout();
    default void onNewAck(long ack, int newlyAcked) { onNewAck(); }
    default void onDuplicateAck(long ack, long highestSent, int count, boolean fastTriggered) {
        if (fastTriggered) onTripleDuplicateAck();
        else if (count > 3) onAdditionalDuplicateAck();
    }
    default void onTimeout(long highestSent) { onTimeout(); }
}
