package demo;

import channel.ChannelSimulator;
import packet.ChecksumUtil;
import packet.Flags;
import packet.MiniTcpPacket;
import receiver.GbnReceiveOutcome;
import receiver.GbnReceiverState;
import sender.MiniTcpSender;
import sender.RttEstimator;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.util.Arrays;

public final class SmokeTest {
    private SmokeTest() {
    }

    public static void main(String[] args) throws Exception {
        testPacketAndChecksum();
        testChannelDelayAndReorder();
        testRttEstimator();
        testGbnReceiverState();
        testOfflineSenderTimeout();
        System.out.println("ALL SMOKE CHECKS PASSED");
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FAILED: " + msg);
        }
    }

    private static void testPacketAndChecksum() {

        byte[] payload = "hello-minitcp".getBytes();
        MiniTcpPacket pkt = new MiniTcpPacket(1001L, 2002L, Flags.DATA | Flags.ACK, 65535L, payload);
        byte[] wire = pkt.toBytes();
        int payloadLen = ((wire[13] & 0xFF) << 8) | (wire[14] & 0xFF);
        int csumField = ((wire[15] & 0xFF) << 8) | (wire[16] & 0xFF);
        int calc = ChecksumUtil.calculate16BitChecksum(wire);
        System.out.println("len=" + wire.length + " expectedLen=" + (MiniTcpPacket.HEADER_SIZE + payloadLen)
                + " csumField=" + csumField + " calcOnWire=" + calc);
        assertTrue(ChecksumUtil.isValid(wire), "valid packet checksum");

        MiniTcpPacket decoded = MiniTcpPacket.fromBytes(wire);
        assertTrue(decoded.getSeqNum() == 1001L, "seqNum");
        assertTrue(decoded.getAckNum() == 2002L, "ackNum");
        assertTrue(decoded.hasFlag(Flags.DATA) && decoded.hasFlag(Flags.ACK), "flags");
        assertTrue(Arrays.equals(decoded.getPayload(), payload), "payload");

        byte[] corrupted = Arrays.copyOf(wire, wire.length);
        corrupted[corrupted.length - 1] ^= 0x01;
        assertTrue(!ChecksumUtil.isValid(corrupted), "corrupted packet rejected");

        assertTrue(!ChecksumUtil.isValid(new byte[5]), "short packet rejected");
        System.out.println("[OK] packet & checksum");
    }

    private static void testChannelDelayAndReorder() throws Exception {
        ChannelSimulator sim = new ChannelSimulator(0.5, 20, 0.5, 42L);
        try (DatagramSocket senderSock = new DatagramSocket();
             DatagramSocket recvSock = new DatagramSocket(0)) {
            recvSock.setSoTimeout(1500);
            InetSocketAddress target = new InetSocketAddress("127.0.0.1", recvSock.getLocalPort());

            int total = 12;
            for (int i = 0; i < total; i++) {
                byte[] body = ("pkt-" + i).getBytes();
                byte[] wire = new MiniTcpPacket(i, 0, Flags.DATA, 65535L, body).toBytes();
                sim.sendAsync(senderSock, wire, target);
            }

            Thread.sleep(150);
            sim.flushAndShutdown();

            int received = 0;
            byte[] buf = new byte[4096];
            while (received < total) {
                try {
                    DatagramPacket dp = new DatagramPacket(buf, buf.length);
                    recvSock.receive(dp);
                    byte[] raw = Arrays.copyOfRange(dp.getData(), dp.getOffset(), dp.getOffset() + dp.getLength());
                    assertTrue(ChecksumUtil.isValid(raw), "channel packet checksum");
                    received++;
                } catch (SocketTimeoutException e) {
                    break;
                }
            }
            assertTrue(received == total, "all packets delivered (" + received + "/" + total + ")");
        }
        System.out.println("[OK] channel delay & reorder");
    }

    private static void testRttEstimator() {
        RttEstimator est = new RttEstimator();
        long initialRto = est.getRtoMs();
        est.recordSample(40.0);
        double firstEst = est.getEstRttMs();
        est.recordSample(60.0);
        assertTrue(firstEst == 40.0, "first sample sets EstRTT");
        assertTrue(est.getEstRttMs() > firstEst, "EstRTT moves toward 60");
        assertTrue(est.getRtoMs() > 0 && initialRto > 0, "positive RTO");
        System.out.println("[OK] RTT estimator (EstRTT=" + est.getEstRttMs() + ", RTO=" + est.getRtoMs() + ")");
    }

    private static void testGbnReceiverState() {
        GbnReceiverState state = new GbnReceiverState(1L, 4);
        byte[] c1 = new byte[]{1, 2, 3, 4};
        byte[] c2 = new byte[]{5, 6, 7, 8};

        GbnReceiveOutcome ooo = state.onDataPacket(new MiniTcpPacket(5L, 0, Flags.DATA, 65535L, c2));
        assertTrue(ooo.outOfOrderDiscarded && !ooo.acceptedInOrder && ooo.cumulativeAckNum == 1L, "out-of-order discarded");

        GbnReceiveOutcome ok1 = state.onDataPacket(new MiniTcpPacket(1L, 0, Flags.DATA, 65535L, c1));
        assertTrue(ok1.acceptedInOrder && ok1.cumulativeAckNum == 5L, "in-order accepted");

        GbnReceiveOutcome dup = state.onDataPacket(new MiniTcpPacket(1L, 0, Flags.DATA, 65535L, c1));
        assertTrue(dup.duplicateDiscarded && !dup.acceptedInOrder && dup.cumulativeAckNum == 5L, "duplicate discarded");

        GbnReceiveOutcome ok2 = state.onDataPacket(new MiniTcpPacket(5L, 0, Flags.DATA, 65535L, c2));
        assertTrue(ok2.acceptedInOrder && ok2.cumulativeAckNum == 9L, "second chunk accepted");

        assertTrue(Arrays.equals(state.getReassembledBytes(), new byte[]{1, 2, 3, 4, 5, 6, 7, 8}), "reassembled bytes");
        System.out.println("[OK] GBN receiver state");
    }

    private static void testOfflineSenderTimeout() throws Exception {
        int freePort;
        try (DatagramSocket probe = new DatagramSocket(0)) {
            freePort = probe.getLocalPort();
        }
        ChannelSimulator sim = new ChannelSimulator(0, 0, 0, 1L);
        MiniTcpSender sender = new MiniTcpSender("127.0.0.1", freePort, sim, 2, 80);
        long start = System.nanoTime();
        boolean connected = sender.connectThreeWayHandshake();
        long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
        assertTrue(!connected, "offline handshake fails");
        assertTrue(elapsedMs < 2000L, "bounded timeout");
        System.out.println("[OK] offline sender timeout (" + elapsedMs + " ms)");
    }
}