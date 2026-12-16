package receiver;

import channel.ChannelSimulator;
import conn.ReceiverHandshake;
import packet.ChecksumUtil;
import packet.Flags;
import packet.MiniTcpPacket;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.SocketAddress;
import java.net.SocketException;
import java.util.Arrays;

/** Stage 1+2: UDP listener, integrity checks, and receiver handshake. */
public class MiniTcpReceiver {
    private final int listenPort;
    private final ChannelSimulator channel;
    private final ReceiverHandshake connection = new ReceiverHandshake();
    private volatile boolean running = true;
    private volatile DatagramSocket socket;
    private volatile int boundPort = -1;

    public MiniTcpReceiver(int listenPort, ChannelSimulator channel) {
        if (channel == null) throw new IllegalArgumentException("channel is required");
        this.listenPort = listenPort;
        this.channel = channel;
    }

    public int getBoundPort() { return boundPort; }
    public ReceiverHandshake.State getConnectionState() { return connection.getState(); }

    public void serveForever() throws Exception {
        try (DatagramSocket udp = new DatagramSocket(listenPort)) {
            socket = udp;
            boundPort = udp.getLocalPort();
            System.out.println("Mini-TCP Receiver ready on port " + boundPort + ".");
            while (running) {
                DatagramPacket dp = new DatagramPacket(new byte[65535], 65535);
                try {
                    udp.receive(dp);
                } catch (SocketException e) {
                    if (!running) break;
                    throw e;
                }
                SocketAddress senderAddr = dp.getSocketAddress();
                byte[] raw = Arrays.copyOfRange(dp.getData(), dp.getOffset(),
                        dp.getOffset() + dp.getLength());

                if (!ChecksumUtil.isValid(raw)) {
                    System.out.println("[CKSUM_ERR] Invalid checksum or packet length; discarded");
                    continue;
                }
                try {
                    MiniTcpPacket pkt = MiniTcpPacket.fromBytes(raw);
                    byte[] answer = connection.onPacket(pkt, senderAddr);
                    if (answer != null) {
                        channel.sendAsync(udp, answer, senderAddr);
                    }
                    if (pkt.hasFlag(Flags.DATA)) {
                        // Deliberately no data ACK or file writing in stages 1 and 2.
                        System.out.println("[RECV] DATA Seq #" + pkt.getSeqNum()
                                + ", payload=" + pkt.getPayloadLen() + " bytes, checksum=OK"
                                + " (data processing is stage 3)");
                    }
                } catch (IllegalArgumentException malformed) {
                    System.out.println("[INVALID_PACKET] " + malformed.getMessage());
                }
            }
        } finally {
            socket = null;
            channel.flushAndShutdown();
        }
    }

    /** For demos and tests; production receiver can remain running until terminated. */
    public void stop() {
        running = false;
        DatagramSocket udp = socket;
        if (udp != null) udp.close();
    }
}
