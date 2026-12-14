package receiver;

import channel.ChannelSimulator;
import packet.ChecksumUtil;
import packet.Flags;
import packet.MiniTcpPacket;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.SocketAddress;
import java.util.Arrays;
import java.util.Random;

public class MiniTcpReceiver {
    private final int listenPort;
    private final ChannelSimulator channel;
    private final Random random = new Random();

    private long receiverIsn;
    private long expectedSenderSeq;
    private long lastControlAck;
    private byte[] lastControlResponse;
    private boolean connectionEstablished;

    public MiniTcpReceiver(int listenPort, ChannelSimulator channel) {
        this.listenPort = listenPort;
        this.channel = channel;
    }

    public void serveForever() throws Exception {
        try (DatagramSocket socket = new DatagramSocket(listenPort)) {
            byte[] buf = new byte[4096];
            while (true) {
                DatagramPacket dp = new DatagramPacket(buf, buf.length);
                socket.receive(dp);
                SocketAddress senderAddr = dp.getSocketAddress();
                byte[] raw = Arrays.copyOf(dp.getData(), dp.getLength());

                if (!ChecksumUtil.isValid(raw)) {
                    continue;
                }

                MiniTcpPacket pkt = MiniTcpPacket.fromBytes(raw);

                if (pkt.hasFlag(Flags.SYN) && !pkt.hasFlag(Flags.ACK)) {
                    if (!connectionEstablished || pkt.getSeqNum() != expectedSenderSeq - 1) {
                        this.receiverIsn = random.nextInt(1_000_000) & 0xFFFFFFFFL;
                        this.expectedSenderSeq = (pkt.getSeqNum() + 1) & 0xFFFFFFFFL;
                        this.lastControlAck = expectedSenderSeq;
                    }
                    MiniTcpPacket synAck = new MiniTcpPacket(
                            receiverIsn,
                            lastControlAck,
                            Flags.SYN | Flags.ACK,
                            65535,
                            new byte[0]
                    );
                    lastControlResponse = synAck.toBytes();
                    channel.sendAsync(socket, lastControlResponse, senderAddr);
                    continue;
                }

                if (pkt.hasFlag(Flags.FIN)) {
                    long ackForFin = (pkt.getSeqNum() + 1) & 0xFFFFFFFFL;
                    if (pkt.getSeqNum() < expectedSenderSeq && lastControlResponse != null) {
                        MiniTcpPacket dupAck = new MiniTcpPacket(
                                receiverIsn,
                                ackForFin,
                                Flags.ACK,
                                65535,
                                new byte[0]
                        );
                        channel.sendAsync(socket, dupAck.toBytes(), senderAddr);
                        continue;
                    }
                    this.expectedSenderSeq = ackForFin;
                    this.lastControlAck = ackForFin;
                    MiniTcpPacket finAck = new MiniTcpPacket(
                            receiverIsn,
                            ackForFin,
                            Flags.FIN | Flags.ACK,
                            65535,
                            new byte[0]
                    );
                    lastControlResponse = finAck.toBytes();
                    channel.sendAsync(socket, lastControlResponse, senderAddr);
                    connectionEstablished = false;
                    continue;
                }

                if (pkt.hasFlag(Flags.ACK) && !pkt.hasFlag(Flags.DATA) && pkt.getPayloadLen() == 0) {
                    if (!connectionEstablished) {
                        connectionEstablished = true;
                        this.receiverIsn = (receiverIsn + 1) & 0xFFFFFFFFL;
                    } else if (pkt.getAckNum() == lastControlAck && lastControlResponse != null) {
                        MiniTcpPacket ackReply = new MiniTcpPacket(
                                receiverIsn,
                                expectedSenderSeq,
                                Flags.ACK,
                                65535,
                                new byte[0]
                        );
                        channel.sendAsync(socket, ackReply.toBytes(), senderAddr);
                    }
                }
            }
        }
    }
}