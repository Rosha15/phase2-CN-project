
package packet;

import java.nio.ByteBuffer;
import java.util.Arrays;

public class MiniTcpPacket {

    public static final int HEADER_SIZE = 18;

    private final long seqNum;
    private final long ackNum;
    private final int flags;
    private final long window;
    private final int payloadLen;
    private int checksum;
    private final byte[] payload;

    public MiniTcpPacket(
            long seqNum,
            long ackNum,
            int flags,
            long window,
            byte[] payload
    ) {
        this.seqNum = seqNum & 0xFFFFFFFFL;
        this.ackNum = ackNum & 0xFFFFFFFFL;
        this.flags = flags & 0xFF;
        this.window = window & 0xFFFFFFFFL;
        this.payload = payload == null
                ? new byte[0]
                : Arrays.copyOf(payload, payload.length);

        if (this.payload.length > 65535) {
            throw new IllegalArgumentException("Payload too large");
        }

        this.payloadLen = this.payload.length;
        this.checksum = 0;
    }

    private MiniTcpPacket(
            long seqNum,
            long ackNum,
            int flags,
            long window,
            int payloadLen,
            int checksum,
            byte[] payload
    ) {
        this.seqNum = seqNum & 0xFFFFFFFFL;
        this.ackNum = ackNum & 0xFFFFFFFFL;
        this.flags = flags & 0xFF;
        this.window = window & 0xFFFFFFFFL;
        this.payloadLen = payloadLen;
        this.checksum = checksum;
        this.payload = Arrays.copyOf(payload, payload.length);
    }

    public byte[] toBytes() {
        ByteBuffer buffer = ByteBuffer.allocate(
                HEADER_SIZE + payloadLen
        );

        buffer.putInt((int) seqNum);
        buffer.putInt((int) ackNum);
        buffer.put((byte) flags);
        buffer.putInt((int) window);
        buffer.putShort((short) payloadLen);
        buffer.put((byte) 0);
        buffer.putShort((short) 0);
        buffer.put(payload);

        byte[] raw = buffer.array();

        checksum = ChecksumUtil.calculate16BitChecksum(raw);

        ByteBuffer.wrap(raw).putShort(16, (short) checksum);

        return raw;
    }

    public static MiniTcpPacket fromBytes(byte[] data) {
        if (data == null || data.length < HEADER_SIZE) {
            throw new IllegalArgumentException("Invalid packet length");
        }

        ByteBuffer buffer = ByteBuffer.wrap(data);

        long seq = buffer.getInt() & 0xFFFFFFFFL;
        long ack = buffer.getInt() & 0xFFFFFFFFL;
        int flags = buffer.get() & 0xFF;
        long window = buffer.getInt() & 0xFFFFFFFFL;
        int payloadLen = buffer.getShort() & 0xFFFF;

        buffer.get();
        int checksum = buffer.getShort() & 0xFFFF;

        if (data.length != HEADER_SIZE + payloadLen) {
            throw new IllegalArgumentException("Invalid payload length");
        }

        byte[] payload = new byte[payloadLen];
        buffer.get(payload);

        return new MiniTcpPacket(
                seq,
                ack,
                flags,
                window,
                payloadLen,
                checksum,
                payload
        );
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
        return (flags & flagMask) == flagMask;
    }
}
