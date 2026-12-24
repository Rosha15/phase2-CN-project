package sender;

public class StopAndWaitTransferResult {
    public final boolean success;
    public final long bytesSentUnique;
    public final long totalDataBytesSent;
    public final int packetsSent;
    public final int retransmissions;
    public final int timeouts;
    public final double elapsedSeconds;
    public final double finalEstRttMs;
    public final double finalRtoMs;

    public StopAndWaitTransferResult(
            boolean success,
            long bytesSentUnique,
            long totalDataBytesSent,
            int packetsSent,
            int retransmissions,
            int timeouts,
            double elapsedSeconds,
            double finalEstRttMs,
            double finalRtoMs
    ) {
        this.success = success;
        this.bytesSentUnique = bytesSentUnique;
        this.totalDataBytesSent = totalDataBytesSent;
        this.packetsSent = packetsSent;
        this.retransmissions = retransmissions;
        this.timeouts = timeouts;
        this.elapsedSeconds = elapsedSeconds;
        this.finalEstRttMs = finalEstRttMs;
        this.finalRtoMs = finalRtoMs;
    }
}