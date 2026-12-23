package visualization;

import congestion.CongestionController;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class CwndHistory {
    public enum Event { START, NEW_ACK, FAST_RTX, DUP_ACK, TIMEOUT, END }
    public static final class Sample {
        public final double timeMs, cwndBytes, ssthreshBytes;
        public final Event event;
        private Sample(double timeMs, double cwndBytes, double ssthreshBytes, Event event) {
            this.timeMs = timeMs; this.cwndBytes = cwndBytes; this.ssthreshBytes = ssthreshBytes;
            this.event = event;
        }
    }
    private long start;
    private final List<Sample> samples = new ArrayList<>();
    public synchronized void record(Event event, CongestionController controller) {
        double cwnd = controller.cwndBytes(), threshold = controller.ssthreshBytes();
        if (!Double.isFinite(cwnd) || !Double.isFinite(threshold) || cwnd <= 0 || threshold <= 0)
            throw new IllegalArgumentException("Invalid congestion window");
        long now = System.nanoTime();
        if (samples.isEmpty()) start = now;
        samples.add(new Sample((now - start) / 1_000_000.0, cwnd, threshold, event));
    }
    public synchronized List<Sample> snapshot() {
        return Collections.unmodifiableList(new ArrayList<>(samples));
    }
}
