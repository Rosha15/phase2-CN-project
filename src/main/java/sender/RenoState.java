package sender;

import transfer.TransferProtocol;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class RenoState {
    public enum Phase {
        SLOW_START,
        CONGESTION_AVOIDANCE,
        FAST_RECOVERY
    }

    public static final class Sample {
        public final long step;
        public final double cwndSegments;
        public final double ssthreshSegments;
        public final Phase phase;
        public final String event;

        public Sample(long step, double cwndSegments, double ssthreshSegments, Phase phase, String event) {
            this.step = step;
            this.cwndSegments = cwndSegments;
            this.ssthreshSegments = ssthreshSegments;
            this.phase = phase;
            this.event = event;
        }
    }

    private double cwnd;
    private double ssthresh;
    private Phase phase;
    private int dupAckCount;
    private long recoveryPointSeq;
    private long stepCounter;
    private final List<Sample> history = new ArrayList<>();

    public RenoState(double initialCwndSegments, double initialSsthreshSegments) {
        if (initialCwndSegments <= 0.0) {
            throw new IllegalArgumentException("initialCwndSegments must be > 0");
        }
        if (initialSsthreshSegments <= 0.0) {
            throw new IllegalArgumentException("initialSsthreshSegments must be > 0");
        }
        this.cwnd = initialCwndSegments;
        this.ssthresh = initialSsthreshSegments;
        this.phase = Phase.SLOW_START;
        record("INIT");
    }

    public synchronized void onNewAck(long ackNum, int ackedSegments, boolean isRenoAck) {
        int segs = Math.max(1, ackedSegments);
        dupAckCount = 0;

        // The educational Reno model exits Fast Recovery on the first new ACK.
        if (phase == Phase.FAST_RECOVERY) {
            cwnd = ssthresh;
            phase = Phase.CONGESTION_AVOIDANCE;
            record("RECOVERY_EXIT");
            return;
        }

        for (int i = 0; i < segs; i++) {
            if (phase == Phase.SLOW_START) {
                cwnd += 1.0;
                if (cwnd >= ssthresh) phase = Phase.CONGESTION_AVOIDANCE;
            } else {
                cwnd += 1.0 / Math.max(1.0, cwnd);
            }
        }
        record(phase == Phase.SLOW_START ? "NEW_ACK_SS" : "NEW_ACK_CA");
    }

    public synchronized boolean onDuplicateAck(long ackNum, long highestSentSeq) {
        dupAckCount++;
        if (phase == Phase.FAST_RECOVERY) {
            cwnd += 1.0;
            record("FAST_RECOVERY_DUP");
            return false;
        }
        if (dupAckCount == 3) {
            ssthresh = halfWindow();
            cwnd = ssthresh + 3.0;
            recoveryPointSeq = highestSentSeq & 0xFFFFFFFFL;
            phase = Phase.FAST_RECOVERY;
            record("FAST_RETRANSMIT_3DUP");
            return true;
        }
        record("DUP_ACK_" + dupAckCount);
        return false;
    }

    public synchronized void onTimeout(long highestSentSeq) {
        ssthresh = halfWindow();
        cwnd = 1.0;
        dupAckCount = 0;
        recoveryPointSeq = highestSentSeq & 0xFFFFFFFFL;
        phase = Phase.SLOW_START;
        record("TIMEOUT");
    }

    // The specification rounds down in bytes, not in whole MSS segments.
    private double halfWindow() {
        return Math.max(TransferProtocol.MSS, Math.floor(cwnd * TransferProtocol.MSS / 2.0))
                / TransferProtocol.MSS;
    }

    private void record(String event) {
        history.add(new Sample(stepCounter++, cwnd, ssthresh, phase, event));
    }

    public synchronized double getCwndSegments() {
        return cwnd;
    }

    public synchronized int getEffectiveWindowSegments() {
        return Math.max(1, (int) Math.floor(cwnd));
    }

    public synchronized double getSsthreshSegments() {
        return ssthresh;
    }

    public synchronized Phase getPhase() {
        return phase;
    }

    public synchronized int getDupAckCount() {
        return dupAckCount;
    }

    public synchronized List<Sample> getHistory() {
        return Collections.unmodifiableList(new ArrayList<>(history));
    }
}