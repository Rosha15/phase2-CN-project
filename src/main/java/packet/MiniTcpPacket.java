package packet;

import java.nio.ByteBuffer;
import java.util.Arrays;

public class MiniTcpPacket {
    public static final int HEADER_SIZE = 17;

    private long seqNum;
    private long ackNum;
    private int flags;
    private long window;
    private int payloadLen;
    private int checksum;
    private byte[] payload;

    public MiniTcpPacket(long seqNum, long ackNum, int flags, long window, byte[] payload) {
        this.seqNum = seqNum & 0xFFFFFFFFL;
        this.ackNum = ackNum & 0xFFFFFFFFL;
        this.flags = flags & 0xFF;
        this.window = window & 0xFFFFFFFFL;
        this.payload = payload != null ? Arrays.copyOf(payload, payload.length) : new byte[0];
        this.payloadLen = this.payload.length & 0xFFFF;
        this.checksum = 0;
    }

    private MiniTcpPacket(long seqNum, long ackNum, int flags, long window, int payloadLen, int checksum, byte[] payload) {
        this.seqNum = seqNum & 0xFFFFFFFFL;
        this.ackNum = ackNum & 0xFFFFFFFFL;
        this.flags = flags & 0xFF;
        this.window = window & 0xFFFFFFFFL;
        this.payloadLen = payloadLen & 0xFFFF;
        this.checksum = checksum & 0xFFFF;
        this.payload = payload != null ? payload : new byte[0];
    }

    public byte[] toBytes() {
        int totalSize = HEADER_SIZE + payload.length;
        ByteBuffer buffer = ByteBuffer.allocate(totalSize);
        buffer.putInt((int) seqNum);
        buffer.putInt((int) ackNum);
        buffer.put((byte) (flags & 0xFF));
        buffer.putInt((int) window);
        buffer.putShort((short) (payloadLen & 0xFFFF));
        buffer.putShort((short) 0);
        buffer.put(payload);

        byte[] raw = buffer.array();
        int computed = ChecksumUtil.calculate16BitChecksum(raw);
        this.checksum = computed;

        ByteBuffer finalBuf = ByteBuffer.wrap(raw);
        finalBuf.position(15);
        finalBuf.putShort((short) (computed & 0xFFFF));
        return raw;
    }

    public static MiniTcpPacket fromBytes(byte[] data) {
        if (data == null || data.length < HEADER_SIZE) {
            throw new IllegalArgumentException("Invalid packet length");
        }
        ByteBuffer buffer = ByteBuffer.wrap(data);
        long seq = buffer.getInt() & 0xFFFFFFFFL;
        long ack = buffer.getInt() & 0xFFFFFFFFL;
        int flg = buffer.get() & 0xFF;
        long win = buffer.getInt() & 0xFFFFFFFFL;
        int pLen = buffer.getShort() & 0xFFFF;
        int csum = buffer.getShort() & 0xFFFF;

        if (data.length < HEADER_SIZE + pLen) {
            throw new IllegalArgumentException("Truncated payload");
        }

        byte[] dataBytes = Arrays.copyOfRange(data, HEADER_SIZE, HEADER_SIZE + pLen);
        return new MiniTcpPacket(seq, ack, flg, win, pLen, csum, dataBytes);
    }

    public long getSeqNum() {
        return seqNum;
    }

    public long getAckNum() {
        return ackNum;
    }

    public int getFlags() {
        return flags;
    }

    public long getWindow() {
        return window;
    }

    public int getPayloadLen() {
        return payloadLen;
    }

    public int getChecksum() {
        return checksum;
    }

    public byte[] getPayload() {
        return Arrays.copyOf(payload, payload.length);
    }

    public boolean hasFlag(int flagMask) {
        return (this.flags & flagMask) == flagMask;
    }
}