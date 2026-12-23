package receiver;

public class GbnReceiveOutcome {
    public final boolean acceptedInOrder;
    public final boolean outOfOrderDiscarded;
    public final boolean duplicateDiscarded;
    public final long cumulativeAckNum;
    public final int bytesWritten;
    public final long packetSeqNum;

    public GbnReceiveOutcome(
            boolean acceptedInOrder,
            boolean outOfOrderDiscarded,
            boolean duplicateDiscarded,
            long cumulativeAckNum,
            int bytesWritten,
            long packetSeqNum
    ) {
        this.acceptedInOrder = acceptedInOrder;
        this.outOfOrderDiscarded = outOfOrderDiscarded;
        this.duplicateDiscarded = duplicateDiscarded;
        this.cumulativeAckNum = cumulativeAckNum;
        this.bytesWritten = bytesWritten;
        this.packetSeqNum = packetSeqNum;
    }
}