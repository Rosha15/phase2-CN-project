package tests;

import channel.ChannelSimulator;
import channel.LossCorruptionSimulator;
import conn.ConnectionState;
import conn.ReceiverHandshake;
import packet.ChecksumUtil;
import packet.Flags;
import packet.MiniTcpPacket;
import receiver.MiniTcpReceiver;
import sender.MiniTcpSender;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;

public final class Stage12SelfTest {
    private static int passed;

    public static void main(String[] args) throws Exception {
        check("checksum roundtrip and odd payload", Stage12SelfTest::checksumRoundtrip);
        check("checksum detects one-bit corruption", Stage12SelfTest::checksumCorruption);
        check("reject trailing bytes and truncated payload", Stage12SelfTest::strictLength);
        check("reject oversized payload", Stage12SelfTest::largePayload);
        check("loss simulator drops DATA, not control", Stage12SelfTest::lossSimulation);
        check("corruption simulator flips bit after checksum", Stage12SelfTest::corruptionSimulation);
        check("invalid probabilities rejected", Stage12SelfTest::invalidProbabilities);
        check("real UDP loss and corruption injection", Stage12SelfTest::udpFaults);
        check("Receiver handshake state validation", Stage12SelfTest::handshakeStateMachine);
        check("Receiver ignores incorrect peer", Stage12SelfTest::peerIsolation);
        check("Receiver can handle repeated complete sessions", Stage12SelfTest::twoSessions);
        check("real UDP malformed packets do not crash receiver", Stage12SelfTest::malformedPackets);
        check("sender retry limit if receiver missing", Stage12SelfTest::noReceiver);
        check("sender refuses false FIN success", Stage12SelfTest::noFinFromPeer);
        System.out.println("PASS " + passed + "/" + passed + " stage 1+2 tests");
    }

    private static void checksumRoundtrip() {
        byte[] bytes = packet(1, Flags.DATA, "hello".getBytes(StandardCharsets.UTF_8));
        ok(bytes.length == MiniTcpPacket.HEADER_SIZE + 5, "wire length");
        ok(ChecksumUtil.isValid(bytes), "checksum must verify");
        ok(ChecksumUtil.calculate16BitChecksum(bytes) == 0, "Internet checksum sum");
        MiniTcpPacket decoded = MiniTcpPacket.fromBytes(bytes);
        ok(decoded.getSeqNum() == 1 && decoded.getPayloadLen() == 5, "decoded header");
    }

    private static void checksumCorruption() {
        byte[] bytes = packet(2, Flags.DATA, new byte[]{1,2,3,4,5});
        bytes[MiniTcpPacket.HEADER_SIZE] ^= 0x04;
        ok(!ChecksumUtil.isValid(bytes), "flipped bit should invalidate checksum");
    }

    private static void strictLength() {
        byte[] bytes = packet(3, Flags.DATA, new byte[]{7, 8, 9});
        byte[] extra = Arrays.copyOf(bytes, bytes.length + 1);
        ok(!ChecksumUtil.isValid(extra), "trailing garbage invalid");
        expectIllegal(() -> MiniTcpPacket.fromBytes(extra));
        byte[] shortPacket = Arrays.copyOf(bytes, bytes.length - 1);
        ok(!ChecksumUtil.isValid(shortPacket), "truncated invalid");
        expectIllegal(() -> MiniTcpPacket.fromBytes(shortPacket));
    }

    private static void largePayload() {
        expectIllegal(() -> new MiniTcpPacket(1, 0, Flags.DATA, 65535, new byte[65536]));
    }

    private static void lossSimulation() {
        LossCorruptionSimulator faults = new LossCorruptionSimulator(1, 0, 42L);
        ok(faults.apply(packet(1, Flags.DATA, new byte[]{1})).isDropped(), "DATA dropped");
        ok(!faults.apply(packet(1, Flags.SYN, new byte[0])).isDropped(), "SYN preserved");
        ok(!faults.apply(packet(1, Flags.ACK, new byte[0])).isDropped(), "ACK preserved");
    }

    private static void corruptionSimulation() {
        LossCorruptionSimulator faults = new LossCorruptionSimulator(0, 1, 43L);
        byte[] original = packet(1, Flags.DATA, new byte[]{1,2,3,4});
        LossCorruptionSimulator.Result result = faults.apply(original);
        ok(!result.isDropped() && result.isCorrupted(), "DATA corrupted");
        ok(ChecksumUtil.isValid(original), "original unchanged");
        ok(!ChecksumUtil.isValid(result.getBytes()), "corrupted bytes checksum rejected");
        int diff = 0;
        for (int i = 0; i < original.length; i++) diff += Integer.bitCount((original[i] ^ result.getBytes()[i]) & 255);
        ok(diff == 1, "exactly one bit changed");
    }

    private static void invalidProbabilities() {
        expectIllegal(() -> new LossCorruptionSimulator(-0.1, 0.1, null));
        expectIllegal(() -> new LossCorruptionSimulator(0, 1.01, null));
        expectIllegal(() -> new LossCorruptionSimulator(Double.NaN, 0, null));
    }

    private static void udpFaults() throws Exception {
        try (DatagramSocket receiver = new DatagramSocket(0);
             DatagramSocket sender = new DatagramSocket()) {
            receiver.setSoTimeout(200);
            InetSocketAddress target = new InetSocketAddress("127.0.0.1", receiver.getLocalPort());
            ChannelSimulator dropper = new ChannelSimulator(0, 0, 0, 1, 0, 1L);
            dropper.sendAsync(sender, packet(10, Flags.DATA, new byte[]{1}), target);
            boolean timedOut = false;
            try { receiver.receive(new DatagramPacket(new byte[64], 64)); }
            catch (SocketTimeoutException expected) { timedOut = true; }
            ok(timedOut, "loss must skip socket.send");
            dropper.flushAndShutdown();

            ChannelSimulator corruptor = new ChannelSimulator(0, 0, 0, 0, 1, 2L);
            corruptor.sendAsync(sender, packet(11, Flags.DATA, new byte[]{2,3}), target);
            DatagramPacket recv = new DatagramPacket(new byte[64], 64);
            receiver.receive(recv);
            byte[] raw = Arrays.copyOf(recv.getData(), recv.getLength());
            ok(!ChecksumUtil.isValid(raw), "UDP corruption must be detectable");
            corruptor.flushAndShutdown();
        }
    }

    private static void handshakeStateMachine() {
        ReceiverHandshake server = new ReceiverHandshake(22L);
        InetSocketAddress peer = new InetSocketAddress("127.0.0.1", 49100);
        long senderIsn = 1234;
        MiniTcpPacket syn = new MiniTcpPacket(senderIsn, 0, Flags.SYN, 65535, new byte[0]);
        byte[] firstReply = server.onPacket(syn, peer);
        ok(server.getState() == ReceiverHandshake.State.SYN_RECEIVED, "SYN_RECEIVED");
        ok(firstReply != null && ChecksumUtil.isValid(firstReply), "valid SYNACK");
        MiniTcpPacket synAck = MiniTcpPacket.fromBytes(firstReply);
        ok(synAck.getFlags() == (Flags.SYN | Flags.ACK), "SYN|ACK flags");
        ok(synAck.getAckNum() == senderIsn + 1, "SYN ACK number");
        ok(Arrays.equals(firstReply, server.onPacket(syn, peer)), "duplicate SYN same response");
        long recvIsn = synAck.getSeqNum();

        MiniTcpPacket wrongAck = new MiniTcpPacket(senderIsn + 1, recvIsn, Flags.ACK, 65535, new byte[0]);
        server.onPacket(wrongAck, peer);
        ok(server.getState() == ReceiverHandshake.State.SYN_RECEIVED, "reject wrong ACK");
        MiniTcpPacket goodAck = new MiniTcpPacket(senderIsn + 1, recvIsn + 1, Flags.ACK, 65535, new byte[0]);
        server.onPacket(goodAck, peer);
        ok(server.getState() == ReceiverHandshake.State.ESTABLISHED, "correct final ACK");

        MiniTcpPacket fin = new MiniTcpPacket(senderIsn + 1, recvIsn + 1,
                Flags.FIN | Flags.ACK, 65535, new byte[0]);
        byte[] finReply = server.onPacket(fin, peer);
        ok(finReply != null && server.getState() == ReceiverHandshake.State.FIN_ACK_SENT, "FIN replied");
        MiniTcpPacket finAck = MiniTcpPacket.fromBytes(finReply);
        ok(finAck.getFlags() == (Flags.FIN | Flags.ACK), "FIN ACK flags");
        ok(finAck.getAckNum() == senderIsn + 2, "FIN ACK number");
        ok(Arrays.equals(finReply, server.onPacket(fin, peer)), "duplicate FIN same response");
        MiniTcpPacket lastAck = new MiniTcpPacket(senderIsn + 2, recvIsn + 2,
                Flags.ACK, 65535, new byte[0]);
        server.onPacket(lastAck, peer);
        ok(server.getState() == ReceiverHandshake.State.LISTEN, "final ACK closes receiver side");
    }

    private static void peerIsolation() {
        ReceiverHandshake handshake = new ReceiverHandshake(2L);
        InetSocketAddress peerA = new InetSocketAddress("127.0.0.1", 30000);
        InetSocketAddress peerB = new InetSocketAddress("127.0.0.1", 30001);
        byte[] reply = handshake.onPacket(new MiniTcpPacket(100, 0, Flags.SYN, 0, new byte[0]), peerA);
        long recvIsn = MiniTcpPacket.fromBytes(reply).getSeqNum();
        handshake.onPacket(new MiniTcpPacket(101, recvIsn + 1, Flags.ACK, 0, new byte[0]), peerB);
        ok(handshake.getState() == ReceiverHandshake.State.SYN_RECEIVED, "wrong peer ignored");
    }

    private static void twoSessions() throws Exception {
        StartedReceiver receiver = new StartedReceiver();
        try {
            for (int i = 0; i < 2; i++) {
                ChannelSimulator channel = new ChannelSimulator(0, 0, 0, null);
                MiniTcpSender sender = new MiniTcpSender("127.0.0.1", receiver.port, channel, 4, 200);
                ok(sender.connectThreeWayHandshake(), "handshake " + (i + 1));
                ok(sender.getState() == ConnectionState.ESTABLISHED, "sender established");
                awaitState(receiver.receiver, ReceiverHandshake.State.ESTABLISHED, 500);
                sender.closeGracefully(60);
                ok(sender.getState() == ConnectionState.CLOSED, "sender closed");
                awaitState(receiver.receiver, ReceiverHandshake.State.LISTEN, 500);
            }
        } finally { receiver.close(); }
    }

    private static void malformedPackets() throws Exception {
        StartedReceiver receiver = new StartedReceiver();
        try (DatagramSocket injected = new DatagramSocket()) {
            try {
                byte[] damaged = packet(3, Flags.DATA, new byte[]{1,2,3});
                damaged[damaged.length - 1] ^= 1;
                injected.send(new DatagramPacket(damaged, damaged.length,
                        new InetSocketAddress("127.0.0.1", receiver.port)));
                byte[] truncated = Arrays.copyOf(packet(4, Flags.DATA, new byte[]{3,4}), MiniTcpPacket.HEADER_SIZE);
                injected.send(new DatagramPacket(truncated, truncated.length,
                        new InetSocketAddress("127.0.0.1", receiver.port)));
                MiniTcpSender sender = new MiniTcpSender("127.0.0.1", receiver.port,
                        new ChannelSimulator(0, 0, 0, null), 3, 300);
                ok(sender.connectThreeWayHandshake(), "receiver alive after corrupt packets");
                sender.closeGracefully(60);
            } finally { /* receiver stopped in outer finally */ }
        } finally { receiver.close(); }
    }

    private static void noReceiver() throws Exception {
        int port;
        try (DatagramSocket reserve = new DatagramSocket(0)) { port = reserve.getLocalPort(); }
        MiniTcpSender sender = new MiniTcpSender("127.0.0.1", port,
                new ChannelSimulator(0, 0, 0, null), 2, 100);
        long start = System.currentTimeMillis();
        ok(!sender.connectThreeWayHandshake(), "missing receiver => false");
        ok(System.currentTimeMillis() - start < 2000, "bounded retries");
        ok(sender.getState() == ConnectionState.CLOSED, "state closed after timeout");
    }

    private static void noFinFromPeer() throws Exception {
        // A fake server that completes the handshake but only ACKs the FIN.
        try (DatagramSocket peer = new DatagramSocket(0)) {
            peer.setSoTimeout(1200);
            AtomicReference<Throwable> error = new AtomicReference<>();
            Thread server = new Thread(() -> {
                try {
                    DatagramPacket synDatagram = new DatagramPacket(new byte[128], 128);
                    peer.receive(synDatagram);
                    MiniTcpPacket syn = MiniTcpPacket.fromBytes(Arrays.copyOf(synDatagram.getData(), synDatagram.getLength()));
                    long recvIsn = 700;
                    byte[] synAck = new MiniTcpPacket(recvIsn, syn.getSeqNum() + 1,
                            Flags.SYN | Flags.ACK, 65535, new byte[0]).toBytes();
                    peer.send(new DatagramPacket(synAck, synAck.length, synDatagram.getSocketAddress()));
                    DatagramPacket finalHandshakeAck = new DatagramPacket(new byte[128], 128);
                    peer.receive(finalHandshakeAck);
                    for (int i = 0; i < 2; i++) {
                        DatagramPacket finDatagram = new DatagramPacket(new byte[128], 128);
                        try { peer.receive(finDatagram); }
                        catch (SocketTimeoutException expected) { break; }
                        MiniTcpPacket fin = MiniTcpPacket.fromBytes(Arrays.copyOf(finDatagram.getData(), finDatagram.getLength()));
                        if (!fin.hasFlag(Flags.FIN)) continue;
                        byte[] ackOnly = new MiniTcpPacket(recvIsn + 1, fin.getSeqNum() + 1,
                                Flags.ACK, 65535, new byte[0]).toBytes();
                        peer.send(new DatagramPacket(ackOnly, ackOnly.length, finDatagram.getSocketAddress()));
                    }
                } catch (Exception e) {
                    if (!peer.isClosed()) error.set(e);
                }
            }, "ack-only-fake-server");
            server.setDaemon(true);
            server.start();
            MiniTcpSender sender = new MiniTcpSender("127.0.0.1", peer.getLocalPort(),
                    new ChannelSimulator(0, 0, 0, null), 2, 120);
            ok(sender.connectThreeWayHandshake(), "fake server handshake succeeded");
            boolean failedCorrectly = false;
            try { sender.closeGracefully(60); }
            catch (SocketTimeoutException expected) { failedCorrectly = true; }
            ok(failedCorrectly, "missing peer FIN must produce timeout, not success");
            ok(sender.getState() == ConnectionState.CLOSED, "resources closed after FIN error");
            peer.close();
            server.join(1000);
            ok(error.get() == null, "fake server unexpected failure: " + error.get());
        }
    }

    private static byte[] packet(long seq, int flags, byte[] payload) {
        return new MiniTcpPacket(seq, 0, flags, 65535, payload).toBytes();
    }

    private static void awaitState(MiniTcpReceiver r, ReceiverHandshake.State state,
                                   long timeoutMillis) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (r.getConnectionState() != state && System.currentTimeMillis() < deadline) Thread.sleep(5);
        ok(r.getConnectionState() == state,
                "expected receiver state " + state + ", got " + r.getConnectionState());
    }

    private static final class StartedReceiver implements AutoCloseable {
        final MiniTcpReceiver receiver = new MiniTcpReceiver(0, new ChannelSimulator(0, 0, 0, null));
        final AtomicReference<Throwable> error = new AtomicReference<>();
        final Thread thread;
        final int port;

        StartedReceiver() throws Exception {
            thread = new Thread(() -> {
                try { receiver.serveForever(); }
                catch (Throwable t) { error.set(t); }
            }, "stage12-udp-receiver");
            thread.setDaemon(true);
            thread.start();
            long deadline = System.currentTimeMillis() + 3000;
            while (receiver.getBoundPort() <= 0 && System.currentTimeMillis() < deadline) Thread.sleep(5);
            ok(receiver.getBoundPort() > 0, "Receiver bind");
            port = receiver.getBoundPort();
        }

        @Override public void close() throws Exception {
            receiver.stop();
            thread.join(2500);
            ok(!thread.isAlive(), "receiver shutdown");
            if (error.get() != null) throw new AssertionError("Receiver thread error", error.get());
        }
    }

    private static void ok(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
    private static void expectIllegal(Runnable runnable) {
        try { runnable.run(); }
        catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("Expected IllegalArgumentException");
    }
    private static void check(String title, Checked runnable) throws Exception {
        runnable.run();
        passed++;
        System.out.println("[PASS] " + title);
    }
    @FunctionalInterface private interface Checked { void run() throws Exception; }
}
