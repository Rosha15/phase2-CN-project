package receiver;

import channel.ChannelSimulator;
import conn.ReceiverHandshake;
import packet.*;
import transfer.TransferProtocol;
import java.io.IOException;
import java.net.*;
import java.nio.file.*;
import java.util.Arrays;

public class MiniTcpReceiver {
    private final int listenPort;
    private final ChannelSimulator channel;
    private final Path outputDirectory;
    private final int bufferBytes, readDelayMs;
    private final ReceiverHandshake connection = new ReceiverHandshake();
    private volatile boolean running = true;
    private volatile DatagramSocket socket;
    private volatile int boundPort = -1;
    private FileReceiver file;
    private byte[] metadataBytes;
    private long firstSeq;
    private long lastActivity;
    private static final long IDLE_MS = 30_000;

    public MiniTcpReceiver(int listenPort, ChannelSimulator channel) { this(listenPort, channel, Path.of(".")); }
    public MiniTcpReceiver(int listenPort, ChannelSimulator channel, Path outputDirectory) {
        this(listenPort, channel, outputDirectory, 65535, 0);
    }
    public MiniTcpReceiver(int listenPort, ChannelSimulator channel, Path outputDirectory,
                           int bufferBytes, int readDelayMs) {
        if (channel == null || bufferBytes < TransferProtocol.MSS || bufferBytes > 16_000_000
                || readDelayMs < 0 || readDelayMs > 5000)
            throw new IllegalArgumentException("Invalid receiver configuration");
        this.listenPort = listenPort;
        this.channel = channel;
        this.outputDirectory = outputDirectory;
        this.bufferBytes = bufferBytes;
        this.readDelayMs = readDelayMs;
    }
    public int getBoundPort() { return boundPort; }
    public ReceiverHandshake.State getConnectionState() { return connection.getState(); }
    public void serveForever() throws Exception {
        try (DatagramSocket udp = new DatagramSocket(listenPort)) {
            socket = udp; udp.setReceiveBufferSize(1 << 20); boundPort = udp.getLocalPort(); udp.setSoTimeout(readDelayMs > 0 ? 20 : 250);
            System.out.println("Mini-TCP Receiver ready on port " + boundPort + ".");
            byte[] receiveBuffer = new byte[65535];
            while (running) {
                DatagramPacket dp = new DatagramPacket(receiveBuffer, receiveBuffer.length);
                try { udp.receive(dp); }
                catch (SocketTimeoutException e) { expireSession(); if (file != null) file.drainReady(); continue; }
                catch (SocketException e) { if (!running) break; throw e; }
                expireSession();
                if (file != null) file.drainReady();
                SocketAddress peer = dp.getSocketAddress();
                byte[] raw = Arrays.copyOfRange(dp.getData(), dp.getOffset(), dp.getOffset() + dp.getLength());
                if (!ChecksumUtil.isValid(raw)) {
                    System.out.println("[CKSUM_ERR] Invalid checksum or packet length; discarded"); continue;
                }
                try {
                    MiniTcpPacket p = MiniTcpPacket.fromBytes(raw);
                    ReceiverHandshake.State before = connection.getState();
                    if (connection.isEstablishedPeer(peer)) lastActivity = System.nanoTime();
                    if (connection.isEstablishedPeer(peer) && p.getAckNum() == connection.getReceiverSequence()) {
                        if (handleTransfer(udp, peer, p)) continue;
                        if (file != null && !file.isFinished() && p.hasFlag(Flags.FIN)) continue;
                    }
                    byte[] answer = connection.onPacket(p, peer);
                    if (before != connection.getState() || answer != null) lastActivity = System.nanoTime();
                    if (answer != null) reply(udp, peer, answer);
                    if (connection.getState() == ReceiverHandshake.State.LISTEN) clearFile();
                } catch (IOException | IllegalArgumentException malformed) {
                    System.out.println("[INVALID_PACKET] " + malformed.getMessage());
                }
            }
        } finally { try { clearFile(); } finally { socket = null; channel.flushAndShutdown(); } }
    }
    private void expireSession() throws IOException {
        long limit = IDLE_MS + (file == null ? 0 : 4L * file.returnDelayMs());
        if (connection.getState() != ReceiverHandshake.State.LISTEN && System.nanoTime() - lastActivity > limit * 1_000_000L) {
            clearFile(); connection.abandon(); System.out.println("[CONN] Idle session discarded; LISTEN");
        }
    }
    private void clearFile() throws IOException { if (file != null) { try { file.close(); } finally { file = null; metadataBytes = null; } } }
    private void reply(DatagramSocket udp, SocketAddress peer, byte[] bytes) {
        channel.sendAsync(udp, bytes, peer, file == null ? 0 : file.returnDelayMs());
    }
    private byte[] control(int flags, long ack, byte[] payload) {
        return new MiniTcpPacket(connection.getReceiverSequence(), ack, flags, file == null ? bufferBytes : file.availableBytes(), payload).toBytes();
    }
    private boolean handleTransfer(DatagramSocket udp, SocketAddress peer, MiniTcpPacket p) throws IOException {
        int flags = p.getFlags(); long seq = p.getSeqNum();
        if (flags == TransferProtocol.ABORT && p.getPayloadLen() == 0) {
            byte[] ack = control(TransferProtocol.ABORT | Flags.ACK, seq, new byte[0]);
            reply(udp, peer, ack);
            clearFile();
            connection.abandon();
            System.out.println("[CONN] Aborted session released; LISTEN");
            return true;
        }
        if (flags == TransferProtocol.PROBE && p.getPayloadLen() == 0) {
            if (file != null) reply(udp, peer,
                    control(TransferProtocol.PROBE | Flags.ACK, connection.getExpectedSenderSeq(), new byte[0]));
            return true;
        }
        if (flags == TransferProtocol.META) {
            if (file == null && seq == connection.getExpectedSenderSeq()) {
                TransferProtocol.Metadata meta = TransferProtocol.Metadata.decode(p.getPayload());
                file = new FileReceiver(outputDirectory, meta, bufferBytes, readDelayMs); firstSeq = seq; metadataBytes = p.getPayload();
            }
            if (file != null && seq == firstSeq && Arrays.equals(metadataBytes, p.getPayload()))
                reply(udp, peer, control(TransferProtocol.META | Flags.ACK, firstSeq, new byte[0]));
            return true;
        }
        if (flags == Flags.DATA) {
            if (file == null || file.isFinished()) return true;
            long index = TransferProtocol.distance(firstSeq, seq);
            if (file.accept(index, p.getPayload())) {
                if (!file.isRaw()) connection.advanceData(TransferProtocol.add(firstSeq, file.nextIndex()));
                System.out.println("[RECV] Seq #" + seq + " (" + p.getPayloadLen() + " bytes)");
            } else System.out.println("[DUP_OR_OUT_OF_ORDER] Seq #" + seq + " discarded");
            if (file.isSr()) {
                // Acknowledge this specific segment only if accepted now or earlier.
                if (file.hasAccepted(index)) {
                    reply(udp, peer, control(TransferProtocol.SR_ACK | Flags.ACK, seq, new byte[0]));
                    System.out.println("[SR_ACK] Seq #" + seq);
                }
            } else if (!file.isRaw()) {
                reply(udp, peer, control(Flags.ACK, connection.getExpectedSenderSeq(), new byte[0]));
            }
            return true;
        }
        if (flags == TransferProtocol.END) {
            if (file == null || p.getPayloadLen() != 0 || seq != TransferProtocol.add(firstSeq, file.totalChunks())) return true;
            if (!file.readyToFinish()) return true;
            TransferProtocol.Report report = file.finish();
            connection.advanceData(seq);
            reply(udp, peer, control(TransferProtocol.END | Flags.ACK, seq, report.encode()));
            return true;
        }
        return false;
    }
    public void stop() { running = false; DatagramSocket udp = socket; if (udp != null) udp.close(); }
}
