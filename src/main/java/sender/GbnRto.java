package sender;

public interface GbnRto {
    int timeoutMs();
    void onSample(double sampleMs);
    void onTimeout();
}
