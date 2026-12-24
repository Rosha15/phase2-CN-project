package sender;

public interface GbnRto {
    int timeoutMs();
    default double estimatedRttMs() { return Double.NaN; }
    void onSample(double sampleMs);
    void onTimeout();
    default void onProgress() {}
}
