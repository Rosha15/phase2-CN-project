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

public class StopAndWaitSender {
    public static final int DEFAULT_MSS = 1000;

    private final DatagramSocket socket;
    private final InetSocketAddress receiverAddress;
    private final ChannelSimulator channel;
    private final int mss;
    private final int maxRetriesPerSegment;
    private final RttEstimator rttEstimator;

    public StopAndWaitSender(
            DatagramSocket socket,
            InetSocketAddress receiverAddress,
            ChannelSimulator channel,
            int mss,
            int maxRetriesPerSegment,
            RttEstimator rttEstimator
    ) {
        this.socket = socket;
        this.receiverAddress = receiverAddress;
        this.channel = channel;
        this.mss = mss > 0 ? mss : DEFAULT_MSS;
        this.maxRetriesPerSegment = Math.max(1, maxRetriesPerSegment);
        this.rttEstimator = rttEstimator != null ? rttEstimator : new RttEstimator();
    }

    public StopAndWaitTransferResult sendFileStopAndWait(byte[] fileBytes, long initialSeq, long currentAckNum) throws Exception {
        long startNanos = System.nanoTime();
        long seq = initialSeq & 0xFFFFFFFFL;
        long uniqueBytes = 0;
        long wireDataBytes = 0;
        int packetsSent = 0;
        int retransmissions = 0;
        int timeouts = 0;

        int totalChunks = (fileBytes.length + mss - 1) / mss;
        if (totalChunks == 0) {
            double elapsed = (System.nanoTime() - startNanos) / 1_000_000_000.0;
            return new StopAndWaitTransferResult(
                    true, 0, 0, 0, 0, 0, elapsed,
                    rttEstimator.getEstRttMs(), rttEstimator.getRtoMs()
            );
        }

        byte[] recvBuf = new byte[4096];

        for (int chunkIdx = 0; chunkIdx < totalChunks; chunkIdx++) {
            int offset = chunkIdx * mss;
            int len = Math.min(mss, fileBytes.length - offset);
            byte[] chunk = Arrays.copyOfRange(fileBytes, offset, offset + len);

            MiniTcpPacket dataPkt = new MiniTcpPacket(seq, currentAckNum, Flags.DATA, 65535, chunk);
            byte[] wireBytes = dataPkt.toBytes();

            long expectedAckAfterChunk = (seq + len) & 0xFFFFFFFFL;
            boolean ackReceived = false;
            boolean retransmitted = false;
            long firstSendNanos = 0L;

            for (int attempt = 0; attempt <= maxRetriesPerSegment; attempt++) {
                if (attempt > 0) {
                    retransmissions++;
                    retransmitted = true;
                    System.out.println("[RETRANSMIT] Seq #" + seq);
                } else {
                    firstSendNanos = System.nanoTime();
                }

                channel.sendAsync(socket, wireBytes, receiverAddress);
                packetsSent++;
                wireDataBytes += len;

                long rtoMs = rttEstimator.getRtoMs();
                long deadlineNanos = System.nanoTime() + rtoMs * 1_000_000L;

                while (System.nanoTime() < deadlineNanos && !ackReceived) {
                    int remainingMs = (int) Math.max(
                            1L,
                            (deadlineNanos - System.nanoTime() + 999_999L) / 1_000_000L
                    );
                    socket.setSoTimeout(remainingMs);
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
                        if (ackPkt.hasFlag(Flags.ACK) && ackPkt.getAckNum() == expectedAckAfterChunk) {
                            if (!retransmitted && firstSendNanos > 0L) {
                                double sampleMs = (System.nanoTime() - firstSendNanos) / 1_000_000.0;
                                rttEstimator.recordSample(sampleMs);
                            }
                            ackReceived = true;
                            seq = expectedAckAfterChunk;
                            uniqueBytes += len;
                        }
                    } catch (SocketTimeoutException expired) {
                        timeouts++;
                        System.out.println("[TIMEOUT] Seq #" + seq + " (RTO = " + rtoMs + " ms)");
                        break;
                    } catch (IllegalArgumentException ignored) {
                    }
                }

                if (ackReceived) {
                    break;
                }
            }

            if (!ackReceived) {
                double elapsed = (System.nanoTime() - startNanos) / 1_000_000_000.0;
                return new StopAndWaitTransferResult(
                        false, uniqueBytes, wireDataBytes, packetsSent, retransmissions, timeouts,
                        elapsed, rttEstimator.getEstRttMs(), rttEstimator.getRtoMs()
                );
            }
        }

        double elapsed = (System.nanoTime() - startNanos) / 1_000_000_000.0;
        return new StopAndWaitTransferResult(
                true, uniqueBytes, wireDataBytes, packetsSent, retransmissions, timeouts,
                elapsed, rttEstimator.getEstRttMs(), rttEstimator.getRtoMs()
        );
    }
}