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
import java.util.Arrays;
import java.io.*;
import java.nio.file.*;
import transfer.TransferProtocol;

public class MiniTcpSender {
    private final InetSocketAddress receiverAddress;
    private final ChannelSimulator channel;
    private final int maxRetries;
    private final int timeoutMs;
    private final Random random = new Random();

    private DatagramSocket socket;
    private final byte[] receiveBuffer = new byte[65535];
    private ConnectionState state = ConnectionState.CLOSED;
    private long isn;
    private long currentSeq;
    private long expectedAck;
    private TransferProtocol.Metadata transfer;
    private long firstDataSeq;
    private long advertisedWindow = 65535, initialWindow = 65535;
    private final TransferStatistics statistics = new TransferStatistics();
    private int controlWaitMs() { return transfer == null ? timeoutMs : (int)Math.max(timeoutMs, 2L * transfer.returnDelayMs + 500); }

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
                if (!receiverAddress.equals(dp.getSocketAddress())) continue;
                byte[] pktData = java.util.Arrays.copyOf(dp.getData(), dp.getLength());
                if (!ChecksumUtil.isValid(pktData)) {
                    continue;
                }
                MiniTcpPacket resp = MiniTcpPacket.fromBytes(pktData);
                long expectedSynAck = (isn + 1) & 0xFFFFFFFFL;
                if (resp.getFlags() == (Flags.SYN | Flags.ACK)
                        && resp.getPayloadLen() == 0 && resp.getAckNum() == expectedSynAck) {
                    this.expectedAck = (resp.getSeqNum() + 1) & 0xFFFFFFFFL;
                    this.currentSeq = expectedSynAck;

                    MiniTcpPacket ackPacket = new MiniTcpPacket(currentSeq, expectedAck, Flags.ACK, 65535, new byte[0]);
                    channel.sendAsync(socket, ackPacket.toBytes(), receiverAddress);

                    this.state = ConnectionState.ESTABLISHED;
                    return true;
                }
            } catch (SocketTimeoutException ignored) {
                statistics.timeout();
                System.out.println("[CONN] SYN attempt " + attempt + "/" + maxRetries + " TIMEOUT");
            }
        }

        this.state = ConnectionState.CLOSED;
        channel.flushAndShutdown();
        if (socket != null && !socket.isClosed()) socket.close();
        return false;
    }

    /**
     * Person 2, stage 2: FIN/ACK and TIME_WAIT on the sender side.
     * Do not silently report successful closure when the receiver never replies.
     */
    public void closeGracefully(long rtoMs) throws Exception {
        if (state != ConnectionState.ESTABLISHED) {
            state = ConnectionState.CLOSED;
            return;
        }
        if (rtoMs <= 0) throw new IllegalArgumentException("RTO must be positive");

        long finSeq = currentSeq;
        long ackOfFin = (finSeq + 1) & 0xFFFFFFFFL;
        byte[] finBytes = new MiniTcpPacket(finSeq, expectedAck,
                Flags.FIN | Flags.ACK, 65535, new byte[0]).toBytes();
        boolean finAcknowledged = false;
        boolean receivedPeerFin = false;

        try {
            state = ConnectionState.FIN_WAIT_1;
            for (int attempt = 1; attempt <= maxRetries && !receivedPeerFin; attempt++) {
                {
                    channel.sendAsync(socket, finBytes, receiverAddress);
                    System.out.println("[CONN] FIN sent (attempt " + attempt + "/" + maxRetries + ")");
                }
                long deadline = System.nanoTime() + controlWaitMs() * 1_000_000L;
                while (System.nanoTime() < deadline && !receivedPeerFin) {
                    int remainingMs = (int) Math.max(1L,
                            (deadline - System.nanoTime() + 999_999L) / 1_000_000L);
                    socket.setSoTimeout(remainingMs);
                    try {
                        DatagramPacket dp = new DatagramPacket(new byte[4096], 4096);
                        socket.receive(dp);
                        if (!receiverAddress.equals(dp.getSocketAddress())) continue;
                        byte[] raw = java.util.Arrays.copyOfRange(dp.getData(), dp.getOffset(),
                                dp.getOffset() + dp.getLength());
                        if (!ChecksumUtil.isValid(raw)) continue;
                        MiniTcpPacket response = MiniTcpPacket.fromBytes(raw);
                        if (response.getPayloadLen() != 0) continue;

                        if ((response.getFlags() == Flags.ACK || response.getFlags() == (Flags.FIN | Flags.ACK))
                                && response.getAckNum() == ackOfFin && response.getSeqNum() == expectedAck) {
                            finAcknowledged = true;
                            state = ConnectionState.FIN_WAIT_2;
                        }
                        if (finAcknowledged && (response.getFlags() == Flags.FIN || response.getFlags() == (Flags.FIN | Flags.ACK))
                                && response.getAckNum() == ackOfFin && response.getSeqNum() == expectedAck) {
                            expectedAck = (response.getSeqNum() + 1) & 0xFFFFFFFFL;
                            receivedPeerFin = true;
                        }
                    } catch (SocketTimeoutException expired) {
                        break;
                    } catch (IllegalArgumentException malformed) {
                        // Ignore unrelated or malformed datagrams and keep waiting.
                    }
                }
                if (!receivedPeerFin) statistics.timeout();
            }

            if (!receivedPeerFin) {
                throw new SocketTimeoutException("No valid FIN/ACK received after "
                        + maxRetries + " attempts");
            }

            currentSeq = ackOfFin;
            byte[] finalAck = new MiniTcpPacket(currentSeq, expectedAck,
                    Flags.ACK, 65535, new byte[0]).toBytes();
            channel.sendAsync(socket, finalAck, receiverAddress);
            state = ConnectionState.TIME_WAIT;
            System.out.println("[CONN] Final ACK sent; TIME_WAIT");

            long timeWaitNanos = Math.max(Math.max(100L, 2 * rtoMs), transfer == null ? 0L : 2L * transfer.returnDelayMs + 100) * 1_000_000L;
            long deadline = System.nanoTime() + timeWaitNanos;
            while (System.nanoTime() < deadline) {
                int remainingMs = (int) Math.max(1L,
                        Math.min(50L, (deadline - System.nanoTime() + 999_999L) / 1_000_000L));
                socket.setSoTimeout(remainingMs);
                try {
                    DatagramPacket dp = new DatagramPacket(new byte[4096], 4096);
                    socket.receive(dp);
                    if (!receiverAddress.equals(dp.getSocketAddress())) continue;
                    byte[] raw = java.util.Arrays.copyOfRange(dp.getData(), dp.getOffset(),
                            dp.getOffset() + dp.getLength());
                    if (!ChecksumUtil.isValid(raw)) continue;
                    MiniTcpPacket duplicate = MiniTcpPacket.fromBytes(raw);
                    if ((duplicate.getFlags() == Flags.FIN || duplicate.getFlags() == (Flags.FIN | Flags.ACK))
                            && duplicate.getPayloadLen() == 0 && duplicate.getAckNum() == ackOfFin && duplicate.getSeqNum() ==
                            ((expectedAck - 1) & 0xFFFFFFFFL)) {
                        channel.sendAsync(socket, finalAck, receiverAddress);
                        System.out.println("[CONN] Duplicate FIN; re-sent final ACK");
                    }
                } catch (SocketTimeoutException ignored) {
                    // TIME_WAIT expires based on an absolute deadline.
                } catch (IllegalArgumentException malformed) {
                    // Ignore invalid packets.
                }
            }
            System.out.println("[CONN] CLOSED");
        } finally {
            if (!receivedPeerFin) sendAbort();
            state = ConnectionState.CLOSED;
            channel.flushAndShutdown();
            if (socket != null && !socket.isClosed()) socket.close();
        }
    }

    /** Person 2 stage 3: send metadata before any data; no sequence number consumed. */
    public void beginFile(Path path, String mode, int returnDelayMs) throws Exception {
        if (state != ConnectionState.ESTABLISHED || transfer != null) throw new IllegalStateException("No fresh established session");
        if (!Files.isRegularFile(path) || !Files.isReadable(path)) throw new IOException("Unreadable file");
        transfer = new TransferProtocol.Metadata(mode, path.getFileName().toString(), Files.size(path), returnDelayMs);
        firstDataSeq = currentSeq;
        MiniTcpPacket reply = exchangeControl(TransferProtocol.META, firstDataSeq, transfer.encode());
        initialWindow = advertisedWindow = reply.getWindow();
    }
    private MiniTcpPacket readValid(long deadline) throws IOException {
        while (System.nanoTime() < deadline) {
            socket.setSoTimeout((int)Math.max(1L,(deadline-System.nanoTime()+999_999L)/1_000_000L));
            DatagramPacket p = new DatagramPacket(receiveBuffer, receiveBuffer.length);
            try { socket.receive(p); } catch (SocketTimeoutException e) { return null; }
            if (!receiverAddress.equals(p.getSocketAddress())) continue;
            byte[] raw = Arrays.copyOfRange(p.getData(),p.getOffset(),p.getOffset()+p.getLength());
            if (!ChecksumUtil.isValid(raw)) continue;
            try { return MiniTcpPacket.fromBytes(raw); } catch (IllegalArgumentException ignored) { }
        }
        return null;
    }
    private MiniTcpPacket exchangeControl(int flags,long seq,byte[] payload) throws Exception {
        byte[] bytes = new MiniTcpPacket(seq, expectedAck, flags, 65535, payload).toBytes();
        for (int attempt=0;attempt<maxRetries;attempt++) {
            channel.sendAsync(socket,bytes,receiverAddress);
            long deadline=System.nanoTime()+controlWaitMs()*1_000_000L;
            MiniTcpPacket reply;
            while ((reply=readValid(deadline))!=null) {
                if (reply.getFlags()==(flags|Flags.ACK) && reply.getSeqNum()==expectedAck && reply.getAckNum()==seq
                        && (flags==TransferProtocol.META ? reply.getPayloadLen()==0 : reply.getPayloadLen()==40)) return reply;
                if (reply.getFlags()==(Flags.SYN|Flags.ACK) && reply.getAckNum()==firstDataSeq && TransferProtocol.add(reply.getSeqNum(),1)==expectedAck)
                    channel.sendAsync(socket,new MiniTcpPacket(firstDataSeq,expectedAck,Flags.ACK,65535,new byte[0]).toBytes(),receiverAddress);
            }
            statistics.timeout();
            // Re-send the final handshake ACK as recovery if metadata followed it too quickly.
            if(flags==TransferProtocol.META) channel.sendAsync(socket,new MiniTcpPacket(firstDataSeq,expectedAck,Flags.ACK,65535,new byte[0]).toBytes(),receiverAddress);
        }
        throw new SocketTimeoutException("No valid control reply: "+flags);
    }
    /** Common hook for the teammate's Stop-and-Wait sender: one DATA attempt, no retries here. */
    public void sendDataOnce(long seq, byte[] payload) {
        sendDataOnce(seq, payload, false);
    }
    /** Stage 6: callers indicate whether this is a DATA retransmission. */
    public void sendDataOnce(long seq, byte[] payload, boolean retransmission) {
        if (state!=ConnectionState.ESTABLISHED || transfer==null) throw new IllegalStateException("Transfer not started");
        if(transfer.chunkLength(TransferProtocol.distance(firstDataSeq,seq))!=payload.length) throw new IllegalArgumentException("Invalid chunk length or sequence");
        byte[] wire = new MiniTcpPacket(seq,expectedAck,Flags.DATA,65535,payload).toBytes();
        statistics.dataAttempt(payload.length, retransmission);
        channel.sendAsync(socket,wire,receiverAddress);
    }
    /** One wait with absolute timeout; returns null on timeout. No RTT/RTO algorithm here. */
    public Long receiveDataAck(int waitMs) throws IOException {
        MiniTcpPacket ack = receiveAckPacket(waitMs, Flags.ACK);
        return ack == null ? null : ack.getAckNum();
    }

    /** SR uses independent acknowledgements; GBN and Stop-and-Wait use cumulative ACKs. */
    public MiniTcpPacket receiveAckPacket(int waitMs, int expectedFlags) throws IOException {
        if (waitMs <= 0) throw new IllegalArgumentException("waitMs must be positive");
        long deadline = System.nanoTime() + waitMs * 1_000_000L;
        MiniTcpPacket p;
        while ((p = readValid(deadline)) != null) {
            if (p.getFlags() == expectedFlags && p.getPayloadLen() == 0 && p.getSeqNum() == expectedAck) {
                advertisedWindow = p.getWindow();
                return p;
            }
        }
        return null;
    }

    public long getAdvertisedWindow() { return advertisedWindow; }

    /** B1: ask for a fresh byte window, without sending or consuming a file segment. */
    public void awaitWindow(long requiredBytes) throws Exception {
        if (requiredBytes <= advertisedWindow) return;
        if (advertisedWindow == 0) statistics.zeroWindowPause();
        System.out.println("[FLOW] Receiver advertised rwnd = " + advertisedWindow + " -> pausing data transmission");
        int missed = 0;
        long lastProgress = System.nanoTime();
        long previous = advertisedWindow;
        while (advertisedWindow < requiredBytes) {
            Thread.sleep(50);
            statistics.probe();
            System.out.println("[FLOW] Sending Zero Window Probe...");
            byte[] probe = new MiniTcpPacket(currentSeq, expectedAck, TransferProtocol.PROBE,
                    65535, new byte[0]).toBytes();
            channel.sendAsync(socket, probe, receiverAddress);
            MiniTcpPacket reply = receiveAckPacket(controlWaitMs(), TransferProtocol.PROBE | Flags.ACK);
            if (reply == null) {
                if (++missed >= maxRetries) throw new SocketTimeoutException("Receiver did not answer window probe");
            } else {
                missed = 0;
                if (advertisedWindow > previous) lastProgress = System.nanoTime();
                previous = advertisedWindow;
            }
            if (System.nanoTime() - lastProgress > 30_000_000_000L)
                throw new SocketTimeoutException("Receiver window did not reopen");
        }
        System.out.println("[FLOW] Receiver advertised rwnd = " + advertisedWindow + " -> resuming transmission");
    }

    public boolean advanceAfterAck(long ack) {
        if(transfer==null || !TransferProtocol.STOP_AND_WAIT.equals(transfer.mode) || ack!=TransferProtocol.add(currentSeq,1) || TransferProtocol.distance(firstDataSeq,ack)>TransferProtocol.chunks(transfer.size)) return false;
        currentSeq=ack; return true;
    }
    /** Person 2 stage 4: advance cumulatively, only within the sent GBN window. */
    public boolean advanceGbnAck(long ack, long nextSeqNum) {
        if (state != ConnectionState.ESTABLISHED || transfer == null
                || (!TransferProtocol.GBN.equals(transfer.mode) && !TransferProtocol.SR.equals(transfer.mode))) return false;
        long from = TransferProtocol.distance(firstDataSeq, currentSeq);
        long to = TransferProtocol.distance(firstDataSeq, ack);
        long sent = TransferProtocol.distance(firstDataSeq, nextSeqNum);
        if (to <= from || to > sent || sent > TransferProtocol.chunks(transfer.size)) return false;
        currentSeq = ack;
        return true;
    }

    /** Finish metadata exchange, receive length + SHA-256, then caller closes with FIN. */
    public TransferProtocol.Report finishFile() throws Exception {
        if(transfer==null) throw new IllegalStateException("Transfer not started");
        long end=TransferProtocol.add(firstDataSeq,TransferProtocol.chunks(transfer.size));
        if(!TransferProtocol.RAW.equals(transfer.mode) && currentSeq!=end) throw new IllegalStateException("Not all DATA acknowledged");
        statistics.startData(); // zero-byte files have no DATA attempt
        if (!TransferProtocol.RAW.equals(transfer.mode)) awaitWindow(initialWindow);
        if(!channel.awaitIdle(Math.max(3000,controlWaitMs()*2L))) throw new SocketTimeoutException("Channel did not drain");
        TransferProtocol.Report report=TransferProtocol.Report.decode(exchangeControl(TransferProtocol.END,end,new byte[0]).getPayload());
        statistics.finishData(); // timestamp immediately after END report, before FIN/TIME_WAIT
        currentSeq=end; return report;
    }
    /** Raw sends each DATA chunk exactly once. Control messages may be retried. */
    public TransferProtocol.Report sendRaw(Path path,int delayMs) throws Exception {
        if(!Files.isRegularFile(path)||!Files.isReadable(path)) throw new IOException("Unreadable file");
        try {
            if(!connectThreeWayHandshake()) throw new SocketTimeoutException("Handshake failed");
            beginFile(path,TransferProtocol.RAW,delayMs);
            long seq=firstDataSeq;
            try(InputStream in=Files.newInputStream(path)) {
                byte[] chunk;
                while((chunk=in.readNBytes(TransferProtocol.MSS)).length>0) {sendDataOnce(seq,chunk);seq=TransferProtocol.add(seq,1);}
            }
            TransferProtocol.Report report=finishFile();
            closeGracefully(Math.max(100,2L*delayMs+100));
            return report;
        } finally { abort(); }
    }
    public TransferStatistics getStatistics() { return statistics; }
    public void recordDataTimeout() { statistics.timeout(); }
    public void recordFastRetransmit() { statistics.fastRetransmit(); }

    /** Best-effort reliable control message releases a failed session immediately.
     * Control messages are not affected by the simulated DATA loss/corruption. */
    private void sendAbort() {
        if (socket == null || socket.isClosed() || state == ConnectionState.CLOSED
                || state == ConnectionState.SYN_SENT) return;
        try {
            byte[] cancel = new MiniTcpPacket(currentSeq, expectedAck, TransferProtocol.ABORT,
                    65535, new byte[0]).toBytes();
            channel.sendAsync(socket, cancel, receiverAddress);
            receiveAckPacket(controlWaitMs(), TransferProtocol.ABORT | Flags.ACK);
        } catch (Exception ignored) {
            // If the peer is unreachable, its idle-session timer is the fallback.
        }
    }

    public void abort() {
        sendAbort();
        state = ConnectionState.CLOSED;
        if (socket != null) socket.close();
        channel.flushAndShutdown();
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