package packet;

public final class ChecksumUtil {
    private ChecksumUtil() {
    }

    public static int calculate16BitChecksum(byte[] data) {
        long sum = 0;
        int length = data.length;
        int i = 0;

        while (length > 1) {
            int high = data[i] & 0xFF;
            int low = data[i + 1] & 0xFF;
            int word = (high << 8) | low;
            sum += word;
            if ((sum & 0xFFFF0000L) != 0) {
                sum = (sum & 0xFFFFL) + (sum >> 16);
            }
            i += 2;
            length -= 2;
        }

        if (length > 0) {
            int word = ((data[i] & 0xFF) << 8);
            sum += word;
            if ((sum & 0xFFFF0000L) != 0) {
                sum = (sum & 0xFFFFL) + (sum >> 16);
            }
        }

        while ((sum >> 16) != 0) {
            sum = (sum & 0xFFFFL) + (sum >> 16);
        }

        return (int) (~sum & 0xFFFFL);
    }

    public static boolean isValid(byte[] wireBytes) {
        if (wireBytes == null || wireBytes.length < MiniTcpPacket.HEADER_SIZE) {
            return false;
        }
        // The encoded length must match exactly; otherwise trailing garbage could be accepted.
        int payloadLen = ((wireBytes[13] & 0xFF) << 8) | (wireBytes[14] & 0xFF);
        return wireBytes.length == MiniTcpPacket.HEADER_SIZE + payloadLen
                && calculate16BitChecksum(wireBytes) == 0;
    }
}