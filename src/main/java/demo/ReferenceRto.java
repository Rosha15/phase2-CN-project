package demo;

import sender.GbnRto;

public final class ReferenceRto implements GbnRto {
    private final int minimum, maximum;
    private double estimate, deviation;
    private boolean initialized;
    private int timeout;
    public ReferenceRto(int delayMs) {
        minimum = Math.max(100, 2 * delayMs + 50);
        maximum = Math.max(2000, minimum * 4);
        timeout = Math.min(maximum, Math.max(250, minimum));
    }
    public int timeoutMs() { return timeout; }
    public void onSample(double sampleMs) {
        if (!initialized) { estimate = sampleMs; deviation = sampleMs / 2; initialized = true; }
        else {
            deviation = .75 * deviation + .25 * Math.abs(estimate - sampleMs);
            estimate = .875 * estimate + .125 * sampleMs;
        }
        timeout = (int)Math.max(minimum, Math.min(maximum, Math.ceil(estimate + 4 * deviation)));
    }
    public void onTimeout() { timeout = Math.min(maximum, timeout * 2); }
}
