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
                byte[] pktData = java.util.Arrays.copyOf(dp.getData(), dp.getLength());
                if (!ChecksumUtil.isValid(pktData)) {
                    continue;
                }
                MiniTcpPacket resp = MiniTcpPacket.fromBytes(pktData);
                long expectedSynAck = (isn + 1) & 0xFFFFFFFFL;
                if (resp.hasFlag(Flags.SYN) && resp.hasFlag(Flags.ACK) && resp.getAckNum() == expectedSynAck) {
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
        return false;
    }

    public void closeGracefully(long rtoMs) throws Exception {
        if (state != ConnectionState.ESTABLISHED) {
            state = ConnectionState.CLOSED;
            return;
        }

        MiniTcpPacket finPacket = new MiniTcpPacket(currentSeq, expectedAck, Flags.FIN | Flags.ACK, 65535, new byte[0]);
        byte[] finBytes = finPacket.toBytes();
        byte[] recvBuf = new byte[4096];
        boolean gotFin = false;

        state = ConnectionState.FIN_WAIT_1;
        for (int attempt = 1; attempt <= maxRetries; attempt++) {
            channel.sendAsync(socket, finBytes, receiverAddress);
            try {
                DatagramPacket dp = new DatagramPacket(recvBuf, recvBuf.length);
                socket.receive(dp);
                byte[] pktData = java.util.Arrays.copyOf(dp.getData(), dp.getLength());
                if (!ChecksumUtil.isValid(pktData)) {
                    continue;
                }
                MiniTcpPacket resp = MiniTcpPacket.fromBytes(pktData);
                if (resp.hasFlag(Flags.ACK) && resp.hasFlag(Flags.FIN)) {
                    this.expectedAck = (resp.getSeqNum() + 1) & 0xFFFFFFFFL;
                    this.currentSeq = (currentSeq + 1) & 0xFFFFFFFFL;
                    gotFin = true;
                    break;
                } else if (resp.hasFlag(Flags.ACK)) {
                    this.currentSeq = (currentSeq + 1) & 0xFFFFFFFFL;
                    state = ConnectionState.FIN_WAIT_2;
                } else if (resp.hasFlag(Flags.FIN)) {
                    this.expectedAck = (resp.getSeqNum() + 1) & 0xFFFFFFFFL;
                    gotFin = true;
                    break;
                }
            } catch (SocketTimeoutException ignored) {
            }
        }

        if (!gotFin && state == ConnectionState.FIN_WAIT_2) {
            for (int attempt = 1; attempt <= maxRetries; attempt++) {
                try {
                    DatagramPacket dp = new DatagramPacket(recvBuf, recvBuf.length);
                    socket.receive(dp);
                    byte[] pktData = java.util.Arrays.copyOf(dp.getData(), dp.getLength());
                    if (!ChecksumUtil.isValid(pktData)) {
                        continue;
                    }
                    MiniTcpPacket resp = MiniTcpPacket.fromBytes(pktData);
                    if (resp.hasFlag(Flags.FIN)) {
                        this.expectedAck = (resp.getSeqNum() + 1) & 0xFFFFFFFFL;
                        gotFin = true;
                        break;
                    }
                } catch (SocketTimeoutException ignored) {
                }
            }
        }

        MiniTcpPacket finalAck = new MiniTcpPacket(currentSeq, expectedAck, Flags.ACK, 65535, new byte[0]);
        byte[] finalAckBytes = finalAck.toBytes();
        channel.sendAsync(socket, finalAckBytes, receiverAddress);

        state = ConnectionState.TIME_WAIT;
        long timeWaitMs = Math.max(100L, rtoMs * 2);
        long deadline = System.currentTimeMillis() + timeWaitMs;
        socket.setSoTimeout(50);
        while (System.currentTimeMillis() < deadline) {
            try {
                DatagramPacket dp = new DatagramPacket(recvBuf, recvBuf.length);
                socket.receive(dp);
                byte[] pktData = java.util.Arrays.copyOf(dp.getData(), dp.getLength());
                if (!ChecksumUtil.isValid(pktData)) {
                    continue;
                }
                MiniTcpPacket dupPkt = MiniTcpPacket.fromBytes(pktData);
                if (dupPkt.hasFlag(Flags.FIN)) {
                    channel.sendAsync(socket, finalAckBytes, receiverAddress);
                }
            } catch (SocketTimeoutException ignored) {
            }
        }

        state = ConnectionState.CLOSED;
        channel.flushAndShutdown();
        if (socket != null && !socket.isClosed()) {
            socket.close();
        }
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