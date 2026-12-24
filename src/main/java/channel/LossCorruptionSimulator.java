package channel;

import packet.Flags;
import packet.MiniTcpPacket;

import java.util.Arrays;
import java.util.Random;
import java.util.HashMap;
import java.util.Map;
import transfer.TransferProtocol;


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
    private final Long matchedSeed;
    private final Map<Long, Integer> attempts = new HashMap<>();
    private Long firstSeq;

    public LossCorruptionSimulator(double lossProbability, double corruptionProbability, Long seed) {
        this(lossProbability, corruptionProbability, seed, false);
    }

    public LossCorruptionSimulator(double lossProbability, double corruptionProbability,
                                   Long seed, boolean matchedFaults) {
        if (!Double.isFinite(lossProbability) || lossProbability < 0 || lossProbability > 1 ||
                !Double.isFinite(corruptionProbability) || corruptionProbability < 0 || corruptionProbability > 1) {
            throw new IllegalArgumentException("Loss and corruption probabilities must be in [0, 1]");
        }
        this.lossProbability = lossProbability;
        this.corruptionProbability = corruptionProbability;
        this.random = seed == null ? new Random() : new Random(seed);
        this.matchedSeed = matchedFaults ? (seed == null ? 42L : seed) : null;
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
        Random choice = random;
        if (matchedSeed != null) {
            long seq = MiniTcpPacket.fromBytes(copy).getSeqNum();
            if (firstSeq == null) firstSeq = seq;
            long index = TransferProtocol.distance(firstSeq, seq);
            int attempt = attempts.getOrDefault(index, 0);
            attempts.put(index, attempt + 1);
            // Equal segment indices and retry numbers receive equal random decisions.
            choice = new Random(matchedSeed ^ (index * 0x9E3779B97F4A7C15L) ^ (attempt * 0xBF58476D1CE4E5B9L));
        }
        if (choice.nextDouble() < lossProbability) {
            return new Result(copy, true, false);
        }
        if (choice.nextDouble() < corruptionProbability) {
            // Prefer a payload bit; changing the checksum after injection would hide corruption.
            int start = copy.length > MiniTcpPacket.HEADER_SIZE ? MiniTcpPacket.HEADER_SIZE : 0;
            int byteIndex = start + choice.nextInt(copy.length - start);
            copy[byteIndex] ^= (byte) (1 << choice.nextInt(8));
            return new Result(copy, false, true);
        }
        return new Result(copy, false, false);
    }
}
