
package receiver;

import packet.Flags;
import packet.MiniTcpPacket;

import java.io.ByteArrayOutputStream;

public class GbnReceiverState {

    private long expectedSeqNum;
    private long lastCumulativeAck;
    private final int mss;
    private final ByteArrayOutputStream reassembledFile;

    public GbnReceiverState(long initialSeqNum, int mss) {
        if (mss <= 0 || mss > 65535) {
            throw new IllegalArgumentException("Invalid MSS");
        }

        this.expectedSeqNum = initialSeqNum & 0xFFFFFFFFL;
        this.lastCumulativeAck = this.expectedSeqNum;
        this.mss = mss;
        this.reassembledFile = new ByteArrayOutputStream();
    }

    public synchronized GbnReceiveOutcome onDataPacket(
            MiniTcpPacket packet
    ) {
        if (packet == null || !packet.hasFlag(Flags.DATA)) {
            return new GbnReceiveOutcome(
                    false, false, false,
                    lastCumulativeAck, 0, -1L
            );
        }

        long seq = packet.getSeqNum() & 0xFFFFFFFFL;
        byte[] payload = packet.getPayload();
        int len = payload.length;

        if (len == 0 || len > mss) {
            return new GbnReceiveOutcome(
                    false, false, false,
                    lastCumulativeAck, 0, seq
            );
        }

        if (seq == expectedSeqNum) {
            reassembledFile.write(payload, 0, len);

            expectedSeqNum = (expectedSeqNum + len) & 0xFFFFFFFFL;
            lastCumulativeAck = expectedSeqNum;

            return new GbnReceiveOutcome(
                    true, false, false,
                    lastCumulativeAck, len, seq
            );
        }

        long distance = (expectedSeqNum - seq) & 0xFFFFFFFFL;

        boolean duplicate = distance > 0
                && distance < 0x80000000L;

        return new GbnReceiveOutcome(
                false,
                !duplicate,
                duplicate,
                lastCumulativeAck,
                0,
                seq
        );
    }

    public synchronized long getExpectedSeqNum() {
        return expectedSeqNum;
    }

    public synchronized long getLastCumulativeAck() {
        return lastCumulativeAck;
    }

    public synchronized long getTotalBytesWritten() {
        return reassembledFile.size();
    }

    public synchronized byte[] getReassembledBytes() {
        return reassembledFile.toByteArray();
    }

    public int getMss() {
        return mss;
    }
}
