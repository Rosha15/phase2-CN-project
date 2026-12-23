package sender;

import congestion.CongestionController;
import transfer.TransferProtocol;
import visualization.CwndHistory;
import visualization.CwndHistory.Event;
import java.io.*;
import java.net.SocketTimeoutException;
import java.nio.file.*;
import java.util.*;

public final class GbnSender {
    private static final long NANOS_PER_MS = 1_000_000L;
    private static final int MAX_STALLED_TIMEOUTS = 15;
    private static final int MAX_BUFFERED_SEGMENTS = 4096;
    private final MiniTcpSender transport;
    private final CongestionController congestion;
    private final GbnRto rto;
    private final CwndHistory history = new CwndHistory();
    private long sendBase, nextSeqNum, firstSeq, deadline;
    private long sent, retransmissions, timeouts, fastRetransmits, maxInFlight;
    private int duplicateAcks, stalledTimeouts;
    private boolean fastForBase, used;
    private final Map<Long, Segment> outstanding = new LinkedHashMap<>();
    private static final class Segment {
        final byte[] payload;
        long firstSent;
        boolean retransmitted;
        Segment(byte[] payload) { this.payload = payload; }
    }

    public GbnSender(MiniTcpSender transport, CongestionController congestion, GbnRto rto) {
        this.transport = Objects.requireNonNull(transport);
        this.congestion = Objects.requireNonNull(congestion);
        this.rto = Objects.requireNonNull(rto);
    }
    public GbnTransferResult send(Path path, int delayMs) throws Exception {
        if (used) throw new IllegalStateException("Create a new GbnSender for each transfer");
        used = true;
        long started = System.nanoTime();
        long size = Files.size(path), total = TransferProtocol.chunks(size);
        try {
            if (!transport.connectThreeWayHandshake()) throw new SocketTimeoutException("Handshake failed");
            transport.beginFile(path, TransferProtocol.GBN, delayMs);
            firstSeq = transport.getCurrentSeq();
            history.record(Event.START, congestion);
            try (DataInputStream input = new DataInputStream(new BufferedInputStream(Files.newInputStream(path)))) {
                while (sendBase < total) {
                    int window = Math.max(1, (int)Math.min(MAX_BUFFERED_SEGMENTS,
                            Math.floor(congestion.cwndBytes() / TransferProtocol.MSS)));
                    while (nextSeqNum < total && nextSeqNum - sendBase < window) {
                        int length = (int)Math.min(TransferProtocol.MSS, size - nextSeqNum * TransferProtocol.MSS);
                        byte[] payload = new byte[length]; input.readFully(payload);
                        Segment segment = new Segment(payload);
                        outstanding.put(nextSeqNum, segment);
                        boolean wasEmpty = sendBase == nextSeqNum;
                        transmit(nextSeqNum, segment, false);
                        nextSeqNum++;
                        maxInFlight = Math.max(maxInFlight, nextSeqNum - sendBase);
                        if (wasEmpty) restartTimer();
                    }
                    long remaining = deadline - System.nanoTime();
                    if (remaining <= 0) { timeout(); continue; }
                    int wait = (int)Math.min(Integer.MAX_VALUE, Math.max(1L,
                            (remaining + NANOS_PER_MS - 1) / NANOS_PER_MS));
                    Long ack = transport.receiveDataAck(wait);
                    if (ack == null) {
                        if (System.nanoTime() >= deadline) timeout();
                        continue;
                    }
                    long index = TransferProtocol.distance(firstSeq, ack);
                    if (index > nextSeqNum || index < sendBase) continue;
                    if (index == sendBase) {
                        if (sendBase < nextSeqNum) duplicateAck();
                        continue;
                    }
                    if (!transport.advanceGbnAck(ack, wireSeq(nextSeqNum)))
                        throw new IOException("Sender sequence state inconsistent");
                    Segment sample = outstanding.get(index - 1);
                    boolean ambiguous = false;
                    for (long i = sendBase; i < index; i++) {
                        Segment removed = outstanding.remove(i);
                        ambiguous |= removed.retransmitted;
                    }
                    if (!ambiguous) rto.onSample((System.nanoTime() - sample.firstSent) / 1_000_000.0);
                    int newlyAcked = (int)(index-sendBase);
                    sendBase = index;
                    duplicateAcks = 0; stalledTimeouts = 0; fastForBase = false;
                    congestion.onNewAck(index, newlyAcked);
                    history.record(Event.NEW_ACK, congestion);
                    System.out.println("[ACK] Cumulative next Seq #" + ack);
                    if (sendBase < nextSeqNum) restartTimer(); else deadline = 0;
                }
            }
            history.record(Event.END, congestion);
            TransferProtocol.Report report = transport.finishFile();
            transport.closeGracefully(rto.timeoutMs());
            return new GbnTransferResult(report, sent, retransmissions, timeouts, fastRetransmits,
                    maxInFlight, (System.nanoTime() - started) / NANOS_PER_MS, history);
        } finally {
            transport.abort();
        }
    }
    private long wireSeq(long index) { return TransferProtocol.add(firstSeq, index); }
    private void restartTimer() {
        int value = rto.timeoutMs();
        if (value <= 0) throw new IllegalStateException("Invalid RTO");
        deadline = System.nanoTime() + value * NANOS_PER_MS;
    }
    private void transmit(long index, Segment segment, boolean retry) {
        if (retry) {
            segment.retransmitted = true; retransmissions++;
            System.out.println("[RETRANSMIT] Seq #" + wireSeq(index));
        } else segment.firstSent = System.nanoTime();
        transport.sendDataOnce(wireSeq(index), segment.payload, retry);
        sent++;
    }
    private void duplicateAck() {
        duplicateAcks++;
        if (duplicateAcks == 3 && !fastForBase) {
            Segment baseSegment = outstanding.get(sendBase);
            if (baseSegment == null) {
                return;
            }
            fastForBase = true;
            fastRetransmits++;
            transport.recordFastRetransmit();
            congestion.onDuplicateAck(sendBase,nextSeqNum,duplicateAcks,true);
            history.record(Event.FAST_RTX, congestion);
            System.out.println("[FAST_RTX] 3 dup ACKs for Seq #" + wireSeq(sendBase));
            transmit(sendBase, baseSegment, true);
        } else {
            congestion.onDuplicateAck(sendBase,nextSeqNum,duplicateAcks,false);
            if (duplicateAcks > 3 && fastForBase) history.record(Event.DUP_ACK, congestion);
        }
    }
    private void timeout() throws SocketTimeoutException {
        if (sendBase == nextSeqNum) return;
        timeouts++;
        transport.recordDataTimeout();
        stalledTimeouts++;
        if (stalledTimeouts > MAX_STALLED_TIMEOUTS) {
            throw new SocketTimeoutException("GBN made no progress after " + MAX_STALLED_TIMEOUTS + " timeouts");
        }
        congestion.onTimeout(nextSeqNum);
        rto.onTimeout();
        history.record(Event.TIMEOUT, congestion);
        System.out.println("[TIMEOUT] Seq #" + wireSeq(sendBase) + "; resending outstanding window");
        duplicateAcks = 0;
        for (long i = sendBase; i < nextSeqNum; i++) {
            Segment seg = outstanding.get(i);
            if (seg != null) {
                transmit(i, seg, true);
            }
        }
        restartTimer();
    }
}
