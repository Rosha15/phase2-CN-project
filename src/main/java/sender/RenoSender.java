package sender;

import channel.ChannelSimulator;
import packet.ChecksumUtil;
import packet.Flags;
import packet.MiniTcpPacket;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.util.Arrays;
import java.util.List;

public class RenoSender {
    public static final class Result {
        public final boolean success;
        public final long bytesSent;
        public final int packetsSent;
        public final int retransmissions;
        public final int fastRetransmits;
        public final int timeouts;
        public final double finalCwndSegments;
        public final double finalSsthreshSegments;
        public final double elapsedSeconds;
        public final List<RenoState.Sample> cwndHistory;

        public Result(
                boolean success,
                long bytesSent,
                int packetsSent,
                int retransmissions,
                int fastRetransmits,
                int timeouts,
                double finalCwndSegments,
                double finalSsthreshSegments,
                double elapsedSeconds,
                List<RenoState.Sample> cwndHistory
        ) {
            this.success = success;
            this.bytesSent = bytesSent;
            this.packetsSent = packetsSent;
            this.retransmissions = retransmissions;
            this.fastRetransmits = fastRetransmits;
            this.timeouts = timeouts;
            this.finalCwndSegments = finalCwndSegments;
            this.finalSsthreshSegments = finalSsthreshSegments;
            this.elapsedSeconds = elapsedSeconds;
            this.cwndHistory = cwndHistory;
        }
    }

    private final DatagramSocket socket;
    private final InetSocketAddress receiverAddress;
    private final ChannelSimulator channel;
    private final int mss;
    private final int maxWindowSegments;
    private final int maxRetries;
    private final RttEstimator rttEstimator;
    private final RenoState renoState;

    public RenoSender(
            DatagramSocket socket,
            InetSocketAddress receiverAddress,
            ChannelSimulator channel,
            int mss,
            int maxWindowSegments,
            int maxRetries,
            RttEstimator rttEstimator,
            RenoState renoState
    ) {
        if (socket == null || receiverAddress == null || channel == null) {
            throw new IllegalArgumentException("Invalid RenoSender configuration");
        }
        this.socket = socket;
        this.receiverAddress = receiverAddress;
        this.channel = channel;
        this.mss = mss > 0 ? mss : 1000;
        this.maxWindowSegments = Math.max(1, maxWindowSegments);
        this.maxRetries = Math.max(1, maxRetries);
        this.rttEstimator = rttEstimator != null ? rttEstimator : new RttEstimator();
        this.renoState = renoState != null ? renoState : new RenoState(1.0, 16.0);
    }

    public Result sendFile(byte[] fileBytes, long initialSeq, long ackNum) throws Exception {
        if (fileBytes == null) {
            throw new IllegalArgumentException("fileBytes cannot be null");
        }
        long startNanos = System.nanoTime();
        int totalSegments = (fileBytes.length + mss - 1) / mss;
        if (totalSegments == 0) {
            return new Result(true, 0, 0, 0, 0, 0,
                    renoState.getCwndSegments(), renoState.getSsthreshSegments(),
                    0.0, renoState.getHistory());
        }

        long baseSeq = initialSeq & 0xFFFFFFFFL;
        long[] segStartSeq = new long[totalSegments];
        long[] segEndSeq = new long[totalSegments];
        int[] segLen = new int[totalSegments];
        int[] attempts = new int[totalSegments];
        long[] firstSendNanos = new long[totalSegments];
        boolean[] retransmitted = new boolean[totalSegments];

        long cursor = baseSeq;
        for (int i = 0; i < totalSegments; i++) {
            int offset = i * mss;
            int len = Math.min(mss, fileBytes.length - offset);
            segStartSeq[i] = cursor;
            segLen[i] = len;
            cursor = (cursor + len) & 0xFFFFFFFFL;
            segEndSeq[i] = cursor;
        }

        int baseIdx = 0;
        int nextIdx = 0;
        int packetsSent = 0;
        int retransmissions = 0;
        int fastRetransmits = 0;
        int timeouts = 0;
        long lastAck = baseSeq;
        long deadlineNanos = 0L;
        byte[] recvBuf = new byte[4096];

        while (baseIdx < totalSegments) {
            int allowedWindow = Math.min(maxWindowSegments, renoState.getEffectiveWindowSegments());
            while (nextIdx < totalSegments && (nextIdx - baseIdx) < allowedWindow) {
                if (attempts[nextIdx] > maxRetries) {
                    return finishResult(false, (lastAck - baseSeq) & 0xFFFFFFFFL,
                            packetsSent, retransmissions, fastRetransmits, timeouts, startNanos);
                }
                sendSegment(fileBytes, nextIdx, ackNum, segStartSeq, segLen, attempts, firstSendNanos, false);
                packetsSent++;
                if (baseIdx == nextIdx) {
                    deadlineNanos = System.nanoTime() + rttEstimator.getRtoMs() * 1_000_000L;
                }
                nextIdx++;
            }

            long remaining = deadlineNanos - System.nanoTime();
            if (remaining <= 0L) {
                if (attempts[baseIdx] > maxRetries) {
                    return finishResult(false, (lastAck - baseSeq) & 0xFFFFFFFFL,
                            packetsSent, retransmissions, fastRetransmits, timeouts, startNanos);
                }
                timeouts++;
                renoState.onTimeout(segEndSeq[Math.max(baseIdx, nextIdx - 1)]);
                System.out.println("[RENO_TIMEOUT] Base Seq #" + segStartSeq[baseIdx]
                        + " -> cwnd=" + renoState.getCwndSegments()
                        + ", ssthresh=" + renoState.getSsthreshSegments());

                retransmitted[baseIdx] = true;
                sendSegment(fileBytes, baseIdx, ackNum, segStartSeq, segLen, attempts, firstSendNanos, true);
                packetsSent++;
                retransmissions++;
                nextIdx = Math.min(nextIdx, baseIdx + 1);
                deadlineNanos = System.nanoTime() + rttEstimator.getRtoMs() * 1_000_000L;
                continue;
            }

            int waitMs = (int) Math.max(1L, (remaining + 999_999L) / 1_000_000L);
            socket.setSoTimeout(waitMs);
            try {
                DatagramPacket dp = new DatagramPacket(recvBuf, recvBuf.length);
                socket.receive(dp);
                if (!receiverAddress.equals(dp.getSocketAddress())) {
                    continue;
                }
                byte[] raw = Arrays.copyOfRange(dp.getData(), dp.getOffset(), dp.getOffset() + dp.getLength());
                if (!ChecksumUtil.isValid(raw)) {
                    continue;
                }
                MiniTcpPacket ackPkt = MiniTcpPacket.fromBytes(raw);
                if (!ackPkt.hasFlag(Flags.ACK) || ackPkt.getPayloadLen() != 0) {
                    continue;
                }
                long ack = ackPkt.getAckNum() & 0xFFFFFFFFL;
                int advancedTo = findAckIndex(ack, segEndSeq, baseIdx, nextIdx);

                if (advancedTo > baseIdx) {
                    int ackedSegments = advancedTo - baseIdx;
                    for (int i = baseIdx; i < advancedTo; i++) {
                        if (!retransmitted[i] && firstSendNanos[i] > 0L) {
                            double rttMs = (System.nanoTime() - firstSendNanos[i]) / 1_000_000.0;
                            rttEstimator.recordSample(rttMs);
                        }
                    }
                    baseIdx = advancedTo;
                    lastAck = ack;
                    renoState.onNewAck(ack, ackedSegments, true);
                    if (baseIdx < nextIdx) {
                        deadlineNanos = System.nanoTime() + rttEstimator.getRtoMs() * 1_000_000L;
                    }
                } else if (ack == lastAck && baseIdx < nextIdx) {
                    long highestSent = segEndSeq[nextIdx - 1];
                    boolean triggerFastRtx = renoState.onDuplicateAck(ack, highestSent);
                    if (triggerFastRtx) {
                        if (attempts[baseIdx] > maxRetries) {
                            return finishResult(false, (lastAck - baseSeq) & 0xFFFFFFFFL,
                                    packetsSent, retransmissions, fastRetransmits, timeouts, startNanos);
                        }
                        fastRetransmits++;
                        retransmitted[baseIdx] = true;
                        sendSegment(fileBytes, baseIdx, ackNum, segStartSeq, segLen, attempts, firstSendNanos, true);
                        packetsSent++;
                        retransmissions++;
                        System.out.println("[RENO_FAST_RTX] Seq #" + segStartSeq[baseIdx]
                                + " -> cwnd=" + renoState.getCwndSegments()
                                + ", ssthresh=" + renoState.getSsthreshSegments());
                    }
                }
            } catch (SocketTimeoutException ignored) {
            }
        }

        return finishResult(true, fileBytes.length, packetsSent, retransmissions,
                fastRetransmits, timeouts, startNanos);
    }

    private int findAckIndex(long ack, long[] segEndSeq, int baseIdx, int nextIdx) {
        for (int i = nextIdx - 1; i >= baseIdx; i--) {
            if (ack == segEndSeq[i]) {
                return i + 1;
            }
        }
        return baseIdx;
    }

    private void sendSegment(
            byte[] fileBytes,
            int index,
            long ackNum,
            long[] segStartSeq,
            int[] segLen,
            int[] attempts,
            long[] firstSendNanos,
            boolean retransmission
    ) {
        int offset = index * mss;
        int len = segLen[index];
        byte[] payload = Arrays.copyOfRange(fileBytes, offset, offset + len);
        MiniTcpPacket pkt = new MiniTcpPacket(segStartSeq[index], ackNum, Flags.DATA, 65535L, payload);
        channel.sendAsync(socket, pkt.toBytes(), receiverAddress);
        attempts[index]++;
        if (!retransmission && firstSendNanos[index] == 0L) {
            firstSendNanos[index] = System.nanoTime();
        }
    }

    private Result finishResult(
            boolean success,
            long bytesSent,
            int packetsSent,
            int retransmissions,
            int fastRetransmits,
            int timeouts,
            long startNanos
    ) {
        double elapsed = (System.nanoTime() - startNanos) / 1_000_000_000.0;
        return new Result(
                success,
                bytesSent,
                packetsSent,
                retransmissions,
                fastRetransmits,
                timeouts,
                renoState.getCwndSegments(),
                renoState.getSsthreshSegments(),
                elapsed,
                renoState.getHistory()
        );
    }
}