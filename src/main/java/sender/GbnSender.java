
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

public class GbnSender {

    private final DatagramSocket socket;
    private final InetSocketAddress receiverAddress;
    private final ChannelSimulator channel;
    private final int mss;
    private final int windowSize;
    private final int timeoutMs;
    private final int maxRetries;

    private long sendBase;
    private long nextSeqNum;

    private int packetsSent;
    private int retransmissions;
    private int timeouts;
    private int fastRetransmits;

    public GbnSender(
            DatagramSocket socket,
            InetSocketAddress receiverAddress,
            ChannelSimulator channel,
            int mss,
            int windowSize,
            int timeoutMs,
            int maxRetries
    ) {
        if (socket == null || receiverAddress == null || channel == null) {
            throw new IllegalArgumentException("Invalid sender configuration");
        }
        if (mss <= 0 || mss > 65535 || windowSize <= 0
                || timeoutMs <= 0 || maxRetries < 0) {
            throw new IllegalArgumentException("Invalid GBN parameters");
        }

        this.socket = socket;
        this.receiverAddress = receiverAddress;
        this.channel = channel;
        this.mss = mss;
        this.windowSize = windowSize;
        this.timeoutMs = timeoutMs;
        this.maxRetries = maxRetries;
    }

    public Result sendFile(byte[] fileBytes, long initialSeq, long ackNum)
            throws Exception {

        if (fileBytes == null) {
            throw new IllegalArgumentException("File data cannot be null");
        }

        long startTime = System.nanoTime();

        sendBase = initialSeq & 0xFFFFFFFFL;
        nextSeqNum = sendBase;

        packetsSent = 0;
        retransmissions = 0;
        timeouts = 0;
        fastRetransmits = 0;

        int totalSegments = (fileBytes.length + mss - 1) / mss;

        if (totalSegments == 0) {
            return createResult(true, 0, startTime);
        }

        int[] attempts = new int[totalSegments];
        long[] endSeq = new long[totalSegments];

        int base = 0;
        int next = 0;
        int duplicateAcks = 0;

        byte[] recvBuffer = new byte[4096];

        while (base < totalSegments) {

            while (next < totalSegments && next - base < windowSize) {
                sendSegment(fileBytes, next, initialSeq, ackNum,
                        attempts, endSeq, false);
                next++;
                nextSeqNum = endSeq[next - 1];
            }

            long deadline = System.nanoTime()
                    + timeoutMs * 1_000_000L;

            boolean windowAdvanced = false;

            while (!windowAdvanced) {

                long remaining = deadline - System.nanoTime();

                if (remaining <= 0) {
                    timeouts++;
                    System.out.println("[TIMEOUT] Base Seq #" + sendBase);

                    for (int i = base; i < next; i++) {
                        sendSegment(fileBytes, i, initialSeq, ackNum,
                                attempts, endSeq, true);
                    }

                    deadline = System.nanoTime()
                            + timeoutMs * 1_000_000L;
                    duplicateAcks = 0;
                    continue;
                }

                int remainingMs = (int) Math.max(
                        1L,
                        (remaining + 999_999L) / 1_000_000L
                );

                socket.setSoTimeout(remainingMs);

                try {
                    DatagramPacket datagram = new DatagramPacket(
                            recvBuffer, recvBuffer.length
                    );

                    socket.receive(datagram);

                    if (!receiverAddress.equals(datagram.getSocketAddress())) {
                        continue;
                    }

                    byte[] raw = Arrays.copyOfRange(
                            datagram.getData(),
                            datagram.getOffset(),
                            datagram.getOffset() + datagram.getLength()
                    );

                    if (!ChecksumUtil.isValid(raw)) {
                        continue;
                    }

                    MiniTcpPacket ackPacket =
                            MiniTcpPacket.fromBytes(raw);

                    if (!ackPacket.hasFlag(Flags.ACK)
                            || ackPacket.getPayloadLen() != 0) {
                        continue;
                    }

                    long ack = ackPacket.getAckNum() & 0xFFFFFFFFL;

                    int acknowledgedIndex = findAcknowledgedSegment(
                            ack, endSeq, base, next
                    );

                    if (acknowledgedIndex > base) {
                        base = acknowledgedIndex;
                        sendBase = endSeq[base - 1];
                        duplicateAcks = 0;
                        windowAdvanced = true;

                        System.out.println(
                                "[GBN_ACK] ACK #" + ack
                                        + " | send_base=" + sendBase
                        );

                    } else if (ack == sendBase) {
                        duplicateAcks++;

                        System.out.println(
                                "[DUP_ACK] " + duplicateAcks
                        );

                        if (duplicateAcks == 3 && base < next) {
                            fastRetransmits++;

                            System.out.println(
                                    "[FAST_RTX] Seq #" + sendBase
                            );

                            sendSegment(
                                    fileBytes, base, initialSeq,
                                    ackNum, attempts, endSeq, true
                            );

                            duplicateAcks = 0;
                            deadline = System.nanoTime()
                                    + timeoutMs * 1_000_000L;
                        }
                    }

                } catch (SocketTimeoutException ignored) {
                }
            }
        }

        return createResult(true, fileBytes.length, startTime);
    }

    private int findAcknowledgedSegment(
            long ack,
            long[] endSeq,
            int base,
            int next
    ) {
        for (int i = base; i < next; i++) {
            if (ack == endSeq[i]) {
                return i + 1;
            }
        }
        return -1;
    }

    private void sendSegment(
            byte[] fileBytes,
            int index,
            long initialSeq,
            long ackNum,
            int[] attempts,
            long[] endSeq,
            boolean retransmission
    ) throws Exception {

        int offset = index * mss;
        int length = Math.min(mss, fileBytes.length - offset);

        if (attempts[index] >= maxRetries + 1) {
            throw new SocketTimeoutException(
                    "Maximum retransmission attempts reached for segment "
                            + index
            );
        }

        byte[] payload = Arrays.copyOfRange(
                fileBytes, offset, offset + length
        );

        long seq = (initialSeq + offset) & 0xFFFFFFFFL;

        MiniTcpPacket packet = new MiniTcpPacket(
                seq,
                ackNum,
                Flags.DATA,
                65535,
                payload
        );

        channel.sendAsync(
                socket,
                packet.toBytes(),
                receiverAddress
        );

        attempts[index]++;
        packetsSent++;

        if (retransmission) {
            retransmissions++;
        }

        endSeq[index] = (seq + length) & 0xFFFFFFFFL;

        System.out.println(
                "[GBN_SEND] Seq #" + seq
                        + " | Length=" + length
                        + (retransmission ? " | RETRANSMIT" : "")
        );
    }

    private Result createResult(
            boolean success,
            long bytesSent,
            long startTime
    ) {
        double elapsed = (System.nanoTime() - startTime)
                / 1_000_000_000.0;

        return new Result(
                success,
                bytesSent,
                packetsSent,
                retransmissions,
                timeouts,
                fastRetransmits,
                elapsed
        );
    }

    public long getSendBase() {
        return sendBase;
    }

    public long getNextSeqNum() {
        return nextSeqNum;
    }

    public static class Result {

        public final boolean success;
        public final long bytesSent;
        public final int packetsSent;
        public final int retransmissions;
        public final int timeouts;
        public final int fastRetransmits;
        public final double elapsedSeconds;

        public Result(
                boolean success,
                long bytesSent,
                int packetsSent,
                int retransmissions,
                int timeouts,
                int fastRetransmits,
                double elapsedSeconds
        ) {
            this.success = success;
            this.bytesSent = bytesSent;
            this.packetsSent = packetsSent;
            this.retransmissions = retransmissions;
            this.timeouts = timeouts;
            this.fastRetransmits = fastRetransmits;
            this.elapsedSeconds = elapsedSeconds;
        }
    }
}
