package sender;
import java.*;
public class RttEstimator {
    private static final double ALPHA = 0.125;
    private static final double BETA = 0.25;
    private static final double MIN_RTO_MS = 20.0;
    private static final double MAX_RTO_MS = 60000.0;

    private double estRttMs;
    private double devRttMs;
    private double rtoMs;
    private boolean initialized;

    public RttEstimator() {
        this.estRttMs = 0.0;
        this.devRttMs = 0.0;
        this.rtoMs = 500.0;
        this.initialized = false;
    }

    public void recordSample(double sampleRttMs) {
        if (sampleRttMs < 0.0) {
            return;
        }
        if (!initialized) {
            estRttMs = sampleRttMs;
            devRttMs = sampleRttMs / 2.0;
            initialized = true;
        } else {
            double prevEstRtt = estRttMs;
            estRttMs = (1.0 - ALPHA) * estRttMs + ALPHA * sampleRttMs;
            devRttMs = (1.0 - BETA) * devRttMs + BETA * Math.abs(sampleRttMs - prevEstRtt);
        }
        double computed = estRttMs + 4.0 * devRttMs;
        rtoMs = Math.max(MIN_RTO_MS, Math.min(MAX_RTO_MS, computed));
    }

    public double getEstRttMs() {
        return estRttMs;
    }

    public double getDevRttMs() {
        return devRttMs;
    }

    public long getRtoMs() {
        return Math.max(1L, Math.round(rtoMs));
    }
}