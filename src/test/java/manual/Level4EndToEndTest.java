package manual;

import channel.ChannelSimulator;
import packet.ChecksumUtil;
import packet.Flags;
import packet.MiniTcpPacket;
import receiver.GbnReceiverEngine;
import sender.RenoSender;
import sender.RenoState;
import sender.RttEstimator;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;

public final class Level4EndToEndTest {
    public static void main(String[] args) throws Exception {
        byte[] payload = new byte[12_345];
        new Random(42L).nextBytes(payload);

        int mss = 1000;
        int windowSize = 4;
        long initialSeq = 1000L;

        ChannelSimulator rxChannel = new ChannelSimulator(0.0, 0, 0.0, 0.0, 0.0, 7L);
        ChannelSimulator txChannel = new ChannelSimulator(0.1, 10, 0.1, 0.15, 0.15, 9L);

        AtomicBoolean running = new AtomicBoolean(true);
        try (DatagramSocket rxSocket = new DatagramSocket(0);
             DatagramSocket txSocket = new DatagramSocket(0)) {

            GbnReceiverEngine engine = new GbnReceiverEngine(initialSeq, mss, 65535L, rxChannel);
            InetSocketAddress txAddr = new InetSocketAddress("127.0.0.1", txSocket.getLocalPort());
            InetSocketAddress rxAddr = new InetSocketAddress("127.0.0.1", rxSocket.getLocalPort());

            Thread rxThread = new Thread(() -> {
                byte[] buf = new byte[4096];
                while (running.get()) {
                    try {
                        rxSocket.setSoTimeout(100);
                        DatagramPacket dp = new DatagramPacket(buf, buf.length);
                        rxSocket.receive(dp);
                        byte[] raw = Arrays.copyOfRange(dp.getData(), dp.getOffset(), dp.getOffset() + dp.getLength());
                        if (!ChecksumUtil.isValid(raw)) continue;
                        MiniTcpPacket pkt = MiniTcpPacket.fromBytes(raw);
                        if (pkt.hasFlag(Flags.DATA)) {
                            engine.handleDataSegment(pkt, rxSocket, dp.getSocketAddress());
                        }
                    } catch (SocketTimeoutException ignored) {
                    } catch (Exception e) {
                        if (running.get()) e.printStackTrace();
                    }
                }
            });
            rxThread.start();

            txSocket.setSoTimeout(150);
            RenoSender sender = new RenoSender(txSocket, rxAddr, txChannel, mss, windowSize, 25,
                    new RttEstimator() { @Override public long getRtoMs() { return 120; } }, new RenoState(1.0, 16.0));
            RenoSender.Result res = sender.sendFile(payload, initialSeq, 0L);

            running.set(false);
            rxThread.join(2000);
            txChannel.flushAndShutdown();
            rxChannel.flushAndShutdown();

            if (!res.success) {
                throw new AssertionError("GBN transfer failed");
            }
            byte[] received = engine.getState().getReassembledBytes();
            if (!Arrays.equals(payload, received)) {
                throw new AssertionError("Payload mismatch: expected=" + payload.length + " got=" + received.length);
            }
            System.out.println("[PASS] Level 4 E2E Reno/GBN receiver: bytes=" + received.length
                    + ", packets=" + res.packetsSent
                    + ", rtx=" + res.retransmissions
                    + ", fastRtx=" + res.fastRetransmits);
        }
    }
}