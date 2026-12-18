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

public class MiniTcpReceiver {
    private final int listenPort;
    private final ChannelSimulator channel;
    private final int mss;
    private final long advertisedWindow;
    private final ReceiverHandshake connection = new ReceiverHandshake();
    private volatile GbnReceiverEngine gbnEngine;
    private volatile boolean running = true;
    private volatile DatagramSocket socket;
    private volatile int boundPort = -1;

    public MiniTcpReceiver(int listenPort, ChannelSimulator channel) {
        this(listenPort, channel, 1000, 65535L);
    }

    public MiniTcpReceiver(int listenPort, ChannelSimulator channel, int mss, long advertisedWindow) {
        if (channel == null) throw new IllegalArgumentException("channel is required");
        this.listenPort = listenPort;
        this.channel = channel;
        this.mss = mss > 0 ? mss : 1000;
        this.advertisedWindow = advertisedWindow & 0xFFFFFFFFL;
    }

    public void initGbnEngine(long initialSeqNum) {
        this.gbnEngine = new GbnReceiverEngine(initialSeqNum, mss, advertisedWindow, channel);
    }

    public GbnReceiverEngine getGbnEngine() {
        return gbnEngine;
    }

    public int getBoundPort() {
        return boundPort;
    }

    public ReceiverHandshake.State getConnectionState() {
        return connection.getState();
    }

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
                    if (pkt.hasFlag(Flags.DATA)) {
                        if (gbnEngine == null) {
                            gbnEngine = new GbnReceiverEngine(pkt.getSeqNum(), mss, advertisedWindow, channel);
                        }
                        gbnEngine.handleDataSegment(pkt, udp, senderAddr);
                        continue;
                    }
                    byte[] answer = connection.onPacket(pkt, senderAddr);
                    if (answer != null) {
                        channel.sendAsync(udp, answer, senderAddr);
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

    public void stop() {
        running = false;
        DatagramSocket udp = socket;
        if (udp != null) udp.close();
    }
}