
package packet;

public final class ChecksumUtil {

    private ChecksumUtil() {
    }

    public static int calculate16BitChecksum(byte[] data) {
        if (data == null) {
            throw new IllegalArgumentException("Data cannot be null");
        }

        long sum = 0;
        int i = 0;

        while (i + 1 < data.length) {
            int word = ((data[i] & 0xFF) << 8)
                    | (data[i + 1] & 0xFF);

            sum += word;
            sum = (sum & 0xFFFFL) + (sum >>> 16);

            i += 2;
        }

        if (i < data.length) {
            sum += (data[i] & 0xFF) << 8;
            sum = (sum & 0xFFFFL) + (sum >>> 16);
        }

        while ((sum >>> 16) != 0) {
            sum = (sum & 0xFFFFL) + (sum >>> 16);
        }

        return (int) (~sum & 0xFFFF);
    }

    public static boolean isValid(byte[] wireBytes) {
        if (wireBytes == null
                || wireBytes.length < MiniTcpPacket.HEADER_SIZE) {
            return false;
        }

        int payloadLen = ((wireBytes[13] & 0xFF) << 8)
                | (wireBytes[14] & 0xFF);

        if (wireBytes.length != MiniTcpPacket.HEADER_SIZE + payloadLen) {
            return false;
        }

        return calculate16BitChecksum(wireBytes) == 0;
    }
}
