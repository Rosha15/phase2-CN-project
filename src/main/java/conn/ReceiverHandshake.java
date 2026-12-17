package conn;

import packet.Flags;
import packet.MiniTcpPacket;

import java.net.SocketAddress;
import java.util.Random;


public final class ReceiverHandshake {
    public enum State { LISTEN, SYN_RECEIVED, ESTABLISHED, FIN_ACK_SENT }

    private final Random random;
    private State state = State.LISTEN;
    private SocketAddress peer;
    private long senderIsn;
    private long receiverIsn;
    private long nextSenderSeq;
    private byte[] synAckBytes;
    private byte[] finAckBytes;
    private long lastFinSeq;

    public ReceiverHandshake() { this(null); }

    public ReceiverHandshake(Long seed) {
        random = seed == null ? new Random() : new Random(seed);
    }

    public synchronized State getState() { return state; }
    public synchronized long getExpectedSenderSeq() { return nextSenderSeq; }
    public synchronized long getReceiverSequence() { return increment(receiverIsn); }
    public synchronized boolean isEstablishedPeer(SocketAddress source) {
        return state == State.ESTABLISHED && source.equals(peer);
    }
    public synchronized void advanceData(long next) {
        if (state != State.ESTABLISHED) throw new IllegalStateException("Not established");
        nextSenderSeq = next & 0xFFFFFFFFL;
    }
    public synchronized void abandon() { reset(); }

    /** Returns an encoded control reply or null if no reply is appropriate. */
    public synchronized byte[] onPacket(MiniTcpPacket packet, SocketAddress source) {
        if (packet == null || source == null) return null;

        if (packet.getFlags() == Flags.SYN && packet.getPayloadLen() == 0) {
            if (state == State.LISTEN) {
                peer = source;
                senderIsn = packet.getSeqNum();
                receiverIsn = random.nextInt(1_000_000) & 0xFFFFFFFFL;
                nextSenderSeq = increment(senderIsn);
                synAckBytes = new MiniTcpPacket(receiverIsn, nextSenderSeq,
                        Flags.SYN | Flags.ACK, 65535, new byte[0]).toBytes();
                finAckBytes = null;
                state = State.SYN_RECEIVED;
                System.out.println("[CONN] SYN received; SYN-ACK sent");
                return synAckBytes.clone();
            }

            if (source.equals(peer) && packet.getSeqNum() == senderIsn) {
                System.out.println("[CONN] Duplicate SYN; resending SYN-ACK");
                return synAckBytes.clone();
            }
            return null;
        }

        if (state == State.LISTEN || !source.equals(peer)) return null;

        if (state == State.SYN_RECEIVED) {
            boolean validAck = (packet.getFlags() == Flags.ACK ||
                    packet.getFlags() == (Flags.FIN | Flags.ACK))
                    && packet.getAckNum() == increment(receiverIsn)
                    && packet.getSeqNum() == nextSenderSeq
                    && packet.getPayloadLen() == 0;
            if (!validAck) return null;
            state = State.ESTABLISHED;
            System.out.println("[CONN] Final handshake ACK verified; ESTABLISHED");
            if (!packet.hasFlag(Flags.FIN)) return null;
        }

        if (state == State.ESTABLISHED && packet.getFlags() == (Flags.FIN | Flags.ACK) && packet.getPayloadLen() == 0
                && packet.getSeqNum() == nextSenderSeq
                && packet.getAckNum() == increment(receiverIsn)) {
            lastFinSeq = packet.getSeqNum();
            nextSenderSeq = increment(lastFinSeq);
            finAckBytes = new MiniTcpPacket(increment(receiverIsn), nextSenderSeq,
                    Flags.FIN | Flags.ACK, 65535, new byte[0]).toBytes();
            state = State.FIN_ACK_SENT;
            System.out.println("[CONN] FIN received; sending FIN-ACK");
            return finAckBytes.clone();
        }

        if (state == State.FIN_ACK_SENT) {
            if (packet.getFlags() == (Flags.FIN | Flags.ACK) && packet.getPayloadLen() == 0
                    && packet.getAckNum() == increment(receiverIsn) && packet.getSeqNum() == lastFinSeq) {
                System.out.println("[CONN] Duplicate FIN; resending FIN-ACK");
                return finAckBytes.clone();
            }
            if (packet.getFlags() == Flags.ACK && packet.getPayloadLen() == 0
                    && packet.getSeqNum() == nextSenderSeq
                    && packet.getAckNum() == increment(increment(receiverIsn))) {
                System.out.println("[CONN] Final close ACK verified; LISTEN");
                reset();
            }
        }
        return null;
    }

    private void reset() {
        state = State.LISTEN;
        peer = null;
        synAckBytes = null;
        finAckBytes = null;
    }

    private static long increment(long seq) { return (seq + 1) & 0xFFFFFFFFL; }
}
