package sender;

import channel.ChannelSimulator;
import conn.ConnectionState;
import packet.ChecksumUtil;
import packet.Flags;
import packet.MiniTcpPacket;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.util.Random;

public class MiniTcpSender {
    private final InetSocketAddress receiverAddress;
    private final ChannelSimulator channel;
    private final int maxRetries;
    private final int timeoutMs;
    private final Random random = new Random();

    private DatagramSocket socket;
    private ConnectionState state = ConnectionState.CLOSED;
    private long isn;
    private long currentSeq;
    private long expectedAck;

    public MiniTcpSender(String host, int port, ChannelSimulator channel, int maxRetries, int timeoutMs) {
        this.receiverAddress = new InetSocketAddress(host, port);
        this.channel = channel;
        this.maxRetries = maxRetries;
        this.timeoutMs = timeoutMs;
    }

    public void initSocket() throws Exception {
        this.socket = new DatagramSocket();
        this.socket.setSoTimeout(timeoutMs);
    }

    public boolean connectThreeWayHandshake() throws Exception {
        if (socket == null || socket.isClosed()) {
            initSocket();
        }
        this.isn = random.nextInt(1_000_000) & 0xFFFFFFFFL;
        this.currentSeq = isn;
        this.state = ConnectionState.SYN_SENT;

        MiniTcpPacket synPacket = new MiniTcpPacket(isn, 0, Flags.SYN, 65535, new byte[0]);
        byte[] synBytes = synPacket.toBytes();

        byte[] recvBuf = new byte[4096];
        for (int attempt = 1; attempt <= maxRetries; attempt++) {
            channel.sendAsync(socket, synBytes, receiverAddress);
            try {
                DatagramPacket dp = new DatagramPacket(recvBuf, recvBuf.length);
                socket.receive(dp);
                if (!receiverAddress.equals(dp.getSocketAddress())) continue;
                byte[] pktData = java.util.Arrays.copyOf(dp.getData(), dp.getLength());
                if (!ChecksumUtil.isValid(pktData)) {
                    continue;
                }
                MiniTcpPacket resp = MiniTcpPacket.fromBytes(pktData);
                long expectedSynAck = (isn + 1) & 0xFFFFFFFFL;
                if (resp.getFlags() == (Flags.SYN | Flags.ACK)
                        && resp.getPayloadLen() == 0 && resp.getAckNum() == expectedSynAck) {
                    this.expectedAck = (resp.getSeqNum() + 1) & 0xFFFFFFFFL;
                    this.currentSeq = expectedSynAck;

                    MiniTcpPacket ackPacket = new MiniTcpPacket(currentSeq, expectedAck, Flags.ACK, 65535, new byte[0]);
                    channel.sendAsync(socket, ackPacket.toBytes(), receiverAddress);

                    this.state = ConnectionState.ESTABLISHED;
                    return true;
                }
            } catch (SocketTimeoutException ignored) {
            }
        }

        this.state = ConnectionState.CLOSED;
        channel.flushAndShutdown();
        if (socket != null && !socket.isClosed()) socket.close();
        return false;
    }
    public RenoSender.Result sendFileReno(
            byte[] fileBytes,
            int mss,
            int maxWindowSegments,
            double initialSsthreshSegments,
            java.nio.file.Path csvOut,
            java.nio.file.Path pngOut
    ) throws Exception {
        if (state != ConnectionState.ESTABLISHED) {
            throw new IllegalStateException("Connection is not established");
        }
        RttEstimator estimator = new RttEstimator();
        RenoState renoState = new RenoState(1.0, initialSsthreshSegments);
        RenoSender rtx = new RenoSender(
                socket,
                receiverAddress,
                channel,
                mss,
                maxWindowSegments,
                maxRetries,
                estimator,
                renoState
        );
        RenoSender.Result result = rtx.sendFile(fileBytes, currentSeq, expectedAck);
        if (result.success) {
            currentSeq = (currentSeq + result.bytesSent) & 0xFFFFFFFFL;
        }
        if (csvOut != null) {
            CwndPlotExporter.writeCsv(csvOut, result.cwndHistory);
        }
        if (pngOut != null) {
            CwndPlotExporter.writePng(pngOut, result.cwndHistory);
        }
        return result;
    }

    /**
     * Person 2, stage 2: FIN/ACK and TIME_WAIT on the sender side.
     * Do not silently report successful closure when the receiver never replies.
     */
    public void closeGracefully(long rtoMs) throws Exception {
        if (state != ConnectionState.ESTABLISHED) {
            state = ConnectionState.CLOSED;
            return;
        }
        if (rtoMs <= 0) throw new IllegalArgumentException("RTO must be positive");

        long finSeq = currentSeq;
        long ackOfFin = (finSeq + 1) & 0xFFFFFFFFL;
        byte[] finBytes = new MiniTcpPacket(finSeq, expectedAck,
                Flags.FIN | Flags.ACK, 65535, new byte[0]).toBytes();
        boolean finAcknowledged = false;
        boolean receivedPeerFin = false;

        try {
            state = ConnectionState.FIN_WAIT_1;
            for (int attempt = 1; attempt <= maxRetries && !receivedPeerFin; attempt++) {
                if (!finAcknowledged) {
                    channel.sendAsync(socket, finBytes, receiverAddress);
                    System.out.println("[CONN] FIN sent (attempt " + attempt + "/" + maxRetries + ")");
                }
                long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
                while (System.nanoTime() < deadline && !receivedPeerFin) {
                    int remainingMs = (int) Math.max(1L,
                            (deadline - System.nanoTime() + 999_999L) / 1_000_000L);
                    socket.setSoTimeout(remainingMs);
                    try {
                        DatagramPacket dp = new DatagramPacket(new byte[4096], 4096);
                        socket.receive(dp);
                        if (!receiverAddress.equals(dp.getSocketAddress())) continue;
                        byte[] raw = java.util.Arrays.copyOfRange(dp.getData(), dp.getOffset(),
                                dp.getOffset() + dp.getLength());
                        if (!ChecksumUtil.isValid(raw)) continue;
                        MiniTcpPacket response = MiniTcpPacket.fromBytes(raw);
                        if (response.getPayloadLen() != 0) continue;

                        if (response.hasFlag(Flags.ACK) && response.getAckNum() == ackOfFin) {
                            finAcknowledged = true;
                            state = ConnectionState.FIN_WAIT_2;
                        }
                        if (finAcknowledged && response.hasFlag(Flags.FIN)
                                && response.getSeqNum() == expectedAck) {
                            expectedAck = (response.getSeqNum() + 1) & 0xFFFFFFFFL;
                            receivedPeerFin = true;
                        }
                    } catch (SocketTimeoutException expired) {
                        break;
                    } catch (IllegalArgumentException malformed) {
                        // Ignore unrelated or malformed datagrams and keep waiting.
                    }
                }
            }

            if (!receivedPeerFin) {
                throw new SocketTimeoutException("No valid FIN/ACK received after "
                        + maxRetries + " attempts");
            }

            currentSeq = ackOfFin;
            byte[] finalAck = new MiniTcpPacket(currentSeq, expectedAck,
                    Flags.ACK, 65535, new byte[0]).toBytes();
            channel.sendAsync(socket, finalAck, receiverAddress);
            state = ConnectionState.TIME_WAIT;
            System.out.println("[CONN] Final ACK sent; TIME_WAIT");

            long timeWaitNanos = Math.max(100L, 2 * rtoMs) * 1_000_000L;
            long deadline = System.nanoTime() + timeWaitNanos;
            while (System.nanoTime() < deadline) {
                int remainingMs = (int) Math.max(1L,
                        Math.min(50L, (deadline - System.nanoTime() + 999_999L) / 1_000_000L));
                socket.setSoTimeout(remainingMs);
                try {
                    DatagramPacket dp = new DatagramPacket(new byte[4096], 4096);
                    socket.receive(dp);
                    if (!receiverAddress.equals(dp.getSocketAddress())) continue;
                    byte[] raw = java.util.Arrays.copyOfRange(dp.getData(), dp.getOffset(),
                            dp.getOffset() + dp.getLength());
                    if (!ChecksumUtil.isValid(raw)) continue;
                    MiniTcpPacket duplicate = MiniTcpPacket.fromBytes(raw);
                    if (duplicate.hasFlag(Flags.FIN) && duplicate.getSeqNum() ==
                            ((expectedAck - 1) & 0xFFFFFFFFL)) {
                        channel.sendAsync(socket, finalAck, receiverAddress);
                        System.out.println("[CONN] Duplicate FIN; re-sent final ACK");
                    }
                } catch (SocketTimeoutException ignored) {
                    // TIME_WAIT expires based on an absolute deadline.
                } catch (IllegalArgumentException malformed) {
                    // Ignore invalid packets.
                }
            }
            System.out.println("[CONN] CLOSED");
        } finally {
            state = ConnectionState.CLOSED;
            channel.flushAndShutdown();
            if (socket != null && !socket.isClosed()) socket.close();
        }
    }

    public GbnSender.Result sendFileGoBackN(
            byte[] fileBytes,
            int mss,
            int windowSize
    ) throws Exception {

        if (state != ConnectionState.ESTABLISHED) {
            throw new IllegalStateException("Connection is not established");
        }

        GbnSender sender = new GbnSender(
                socket,
                receiverAddress,
                channel,
                mss,
                windowSize,
                timeoutMs,
                maxRetries
        );

        GbnSender.Result result = sender.sendFile(
                fileBytes,
                currentSeq,
                expectedAck
        );

        if (result.success) {
            currentSeq = sender.getNextSeqNum();
        }

        return result;
    }



    public ConnectionState getState() {
        return state;
    }

    public long getCurrentSeq() {
        return currentSeq;
    }

    public long getExpectedAck() {
        return expectedAck;
    }
}