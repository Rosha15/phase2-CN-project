package channel;

import packet.Flags;
import packet.MiniTcpPacket;

import java.util.Arrays;
import java.util.Random;

/**
 * Person 2, stage 1: inject loss/corruption into DATA datagrams only.
 * Corruption is applied to an already serialized (checksummed) datagram.
 */
public final class LossCorruptionSimulator {
    public static final class Result {
        private final byte[] bytes;
        private final boolean dropped;
        private final boolean corrupted;

        private Result(byte[] bytes, boolean dropped, boolean corrupted) {
            this.bytes = bytes;
            this.dropped = dropped;
            this.corrupted = corrupted;
        }

        public boolean isDropped() { return dropped; }
        public boolean isCorrupted() { return corrupted; }
        public byte[] getBytes() { return Arrays.copyOf(bytes, bytes.length); }
    }

    private final double lossProbability;
    private final double corruptionProbability;
    private final Random random;

    public LossCorruptionSimulator(double lossProbability, double corruptionProbability, Long seed) {
        if (!Double.isFinite(lossProbability) || lossProbability < 0 || lossProbability > 1 ||
                !Double.isFinite(corruptionProbability) || corruptionProbability < 0 || corruptionProbability > 1) {
            throw new IllegalArgumentException("Loss and corruption probabilities must be in [0, 1]");
        }
        this.lossProbability = lossProbability;
        this.corruptionProbability = corruptionProbability;
        this.random = seed == null ? new Random() : new Random(seed);
    }

    public synchronized Result apply(byte[] wireBytes) {
        if (wireBytes == null || wireBytes.length < MiniTcpPacket.HEADER_SIZE) {
            throw new IllegalArgumentException("Packet too short");
        }
        byte[] copy = Arrays.copyOf(wireBytes, wireBytes.length);
        // Control packets (SYN, ACK, FIN) must not be dropped/corrupted by M2's data simulator.
        if ((copy[8] & Flags.DATA) == 0) {
            return new Result(copy, false, false);
        }
        if (random.nextDouble() < lossProbability) {
            return new Result(copy, true, false);
        }
        if (random.nextDouble() < corruptionProbability) {
            // Prefer a payload bit; changing the checksum after injection would hide corruption.
            int start = copy.length > MiniTcpPacket.HEADER_SIZE ? MiniTcpPacket.HEADER_SIZE : 0;
            int byteIndex = start + random.nextInt(copy.length - start);
            copy[byteIndex] ^= (byte) (1 << random.nextInt(8));
            return new Result(copy, false, true);
        }
        return new Result(copy, false, false);
    }
}
