package sender;

import packet.Flags;
import packet.MiniTcpPacket;
import transfer.TransferProtocol;
import visualization.TransferMonitor;

import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/** B2: independent ACKs, one deadline per segment, and only expired packets retried. */
public final class SelectiveRepeatSender {
    private static final int WINDOW_SEGMENTS = 16;
    private static final int MAX_RETRIES = 15;
    private final MiniTcpSender transport;
    private final GbnRto rto;
    private final TransferMonitor monitor;
    private final Map<Long, Segment> window = new LinkedHashMap<>();
    private long base, next, firstSeq, unackedBytes;

    private static final class Segment {
        final byte[] payload;
        long firstSent, deadline;
        int retries;
        boolean acknowledged;
        Segment(byte[] payload) { this.payload = payload; }
    }

    public SelectiveRepeatSender(MiniTcpSender transport, GbnRto rto, TransferMonitor monitor) {
        this.transport = transport;
        this.rto = rto;
        this.monitor = monitor;
    }

    public TransferProtocol.Report send(Path path, int delayMs) throws Exception {
        long size = Files.size(path);
        long total = TransferProtocol.chunks(size);
        try {
            if (!transport.connectThreeWayHandshake()) throw new SocketTimeoutException("Handshake failed");
            transport.beginFile(path, TransferProtocol.SR, delayMs);
            firstSeq = transport.getCurrentSeq();
            monitor.window(WINDOW_SEGMENTS * TransferProtocol.MSS, WINDOW_SEGMENTS * TransferProtocol.MSS);
            try (InputStream input = Files.newInputStream(path)) {
                while (base < total) {
                    fillWindow(input, size, total);
                    if (window.isEmpty()) {
                        transport.awaitWindow(Math.min(TransferProtocol.MSS, size - next * TransferProtocol.MSS));
                        continue;
                    }
                    waitForAck();
                    retransmitExpired();
                }
            }
            TransferProtocol.Report report = transport.finishFile();
            transport.closeGracefully(rto.timeoutMs());
            return report;
        } finally {
            transport.abort();
        }
    }

    private void fillWindow(InputStream input, long size, long total) throws Exception {
        long limit = Math.min(WINDOW_SEGMENTS * (long)TransferProtocol.MSS, transport.getAdvertisedWindow());
        while (next < total && next - base < WINDOW_SEGMENTS) {
            int length = (int)Math.min(TransferProtocol.MSS, size - next * TransferProtocol.MSS);
            if (unackedBytes + length > limit) break;
            byte[] data = input.readNBytes(length);
            if (data.length != length) throw new java.io.EOFException("Source file changed");
            Segment segment = new Segment(data);
            window.put(next, segment);
            unackedBytes += length;
            transmit(next, segment, false);
            next++;
        }
    }

    private void waitForAck() throws Exception {
        long earliest = Long.MAX_VALUE;
        for (Segment s : window.values()) if (!s.acknowledged) earliest = Math.min(earliest, s.deadline);
        if (earliest == Long.MAX_VALUE) return;
        long remaining = earliest - System.nanoTime();
        if (remaining <= 0) return;
        int waitMs = (int)Math.max(1, (remaining + 999_999L) / 1_000_000L);
        MiniTcpPacket ack = transport.receiveAckPacket(waitMs, TransferProtocol.SR_ACK | Flags.ACK);
        if (ack == null) return;
        long index = TransferProtocol.distance(firstSeq, ack.getAckNum());
        Segment segment = window.get(index);
        if (segment == null || segment.acknowledged) return;
        segment.acknowledged = true;
        unackedBytes -= segment.payload.length;
        if (segment.retries == 0) rto.onSample((System.nanoTime() - segment.firstSent) / 1_000_000.0);
        rto.onProgress();
        System.out.println("[SR_ACK] Confirmed Seq #" + ack.getAckNum());

        long previous = base;
        while (window.containsKey(base) && window.get(base).acknowledged) {
            window.remove(base);
            base++;
        }
        if (base > previous && !transport.advanceGbnAck(wireSeq(base), wireSeq(next)))
            throw new java.io.IOException("SR sequence state inconsistent");
    }

    private void retransmitExpired() throws Exception {
        long now = System.nanoTime();
        boolean timedOut = false;
        for (Map.Entry<Long, Segment> entry : window.entrySet()) {
            Segment s = entry.getValue();
            if (s.acknowledged || now < s.deadline) continue;
            if (s.retries >= MAX_RETRIES) throw new SocketTimeoutException("SR retry limit reached");
            if (!timedOut) rto.onTimeout();
            timedOut = true;
            transport.recordDataTimeout();
            System.out.println("[TIMEOUT] Seq #" + wireSeq(entry.getKey()) + " -> [RETRANSMIT] Only Seq #" + wireSeq(entry.getKey()));
            transmit(entry.getKey(), s, true);
        }
    }

    private void transmit(long index, Segment s, boolean retry) {
        long now = System.nanoTime();
        if (retry) s.retries++;
        else s.firstSent = now;
        transport.sendDataOnce(wireSeq(index), s.payload, retry);
        s.deadline = now + rto.timeoutMs() * 1_000_000L;
    }

    private long wireSeq(long index) { return TransferProtocol.add(firstSeq, index); }
}
