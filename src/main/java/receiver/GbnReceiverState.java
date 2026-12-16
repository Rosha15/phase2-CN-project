package receiver;

import packet.Flags;
import packet.MiniTcpPacket;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.HashSet;
import java.util.Set;

public class GbnReceiverState {
    private long expectedSeqNum;
    private long lastCumulativeAck;
    private final long windowBaseAck;
    private final int mss;
    private final ByteArrayOutputStream reassembledFile;
    private final Set<Long> seenSequenceNumbers;

    public GbnReceiverState(long initialSeqNum, int mss) {
        this.expectedSeqNum = initialSeqNum & 0xFFFFFFFFL;
        this.lastCumulativeAck = this.expectedSeqNum;
        this.windowBaseAck = this.expectedSeqNum;
        this.mss = mss > 0 ? mss : 1000;
        this.reassembledFile = new ByteArrayOutputStream();
        this.seenSequenceNumbers = new HashSet<>();
    }

    public synchronized GbnReceiveOutcome onDataPacket(MiniTcpPacket packet) {
        if (packet == null || !packet.hasFlag(Flags.DATA)) {
            return new GbnReceiveOutcome(false, false, false, lastCumulativeAck, 0, -1L);
        }

        long seq = packet.getSeqNum() & 0xFFFFFFFFL;
        byte[] payload = packet.getPayload();
        int len = payload.length;

        if (seq == expectedSeqNum) {
            try {
                reassembledFile.write(payload);
            } catch (IOException ignored) {
            }
            seenSequenceNumbers.add(seq);
            expectedSeqNum = (expectedSeqNum + len) & 0xFFFFFFFFL;
            lastCumulativeAck = expectedSeqNum;
            return new GbnReceiveOutcome(true, false, false, lastCumulativeAck, len, seq);
        }

        boolean duplicate = seenSequenceNumbers.contains(seq) || isBefore(seq, expectedSeqNum, windowBaseAck);
        return new GbnReceiveOutcome(false, !duplicate, duplicate, lastCumulativeAck, 0, seq);
    }

    private static boolean isBefore(long candidate, long expected, long base) {
        long spanFromBaseToExpected = (expected - base) & 0xFFFFFFFFL;
        long spanFromBaseToCandidate = (candidate - base) & 0xFFFFFFFFL;
        return spanFromBaseToCandidate < spanFromBaseToExpected;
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