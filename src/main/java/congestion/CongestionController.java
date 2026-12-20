package congestion;

public interface CongestionController {
    double cwndBytes();
    double ssthreshBytes();
    void onNewAck();
    void onTripleDuplicateAck();
    void onAdditionalDuplicateAck();
    void onTimeout();
}
