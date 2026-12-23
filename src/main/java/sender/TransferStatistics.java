package sender;

public final class TransferStatistics {
    private long packets, bytes, retries, fast, timeouts;
    private long started, finished;
    private boolean dataStarted, dataFinished;

    void startData() {
        if (!dataStarted) { started = System.nanoTime(); dataStarted = true; }
    }
    void dataAttempt(int payloadBytes, boolean retransmission) {
        startData();
        packets++;
        bytes += payloadBytes;
        if (retransmission) retries++;
    }
    void finishData() {
        startData();
        finished = System.nanoTime();
        dataFinished = true;
    }
    void timeout() { timeouts++; }
    void fastRetransmit() { fast++; }

    public long packetsSent() { return packets; }
    public long payloadBytesAttempted() { return bytes; }
    public long retransmissions() { return retries; }
    public long fastRetransmits() { return fast; }
    public long timeouts() { return timeouts; }
    public boolean hasDataTime() { return dataFinished; }
    public double dataSeconds() {
        return dataFinished ? Math.max(1L, finished - started) / 1_000_000_000.0 : Double.NaN;
    }
}
