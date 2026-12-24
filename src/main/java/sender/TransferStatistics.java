package sender;

public final class TransferStatistics {
    private long packets, bytes, retries, fast, timeouts, probes, zeroWindowPauses;
    private long started, finished;
    private boolean dataStarted, dataFinished;

    synchronized void startData() {
        if (!dataStarted) { started = System.nanoTime(); dataStarted = true; }
    }
    synchronized void dataAttempt(int payloadBytes, boolean retransmission) {
        startData();
        packets++;
        bytes += payloadBytes;
        if (retransmission) retries++;
    }
    synchronized void finishData() {
        startData();
        finished = System.nanoTime();
        dataFinished = true;
    }
    synchronized void timeout() { timeouts++; }
    synchronized void fastRetransmit() { fast++; }

    synchronized void probe() { probes++; }
    synchronized void zeroWindowPause() { zeroWindowPauses++; }
    public synchronized long windowProbes() { return probes; }
    public synchronized long zeroWindowPauses() { return zeroWindowPauses; }
    public synchronized long packetsSent() { return packets; }
    public synchronized long payloadBytesAttempted() { return bytes; }
    public synchronized long retransmissions() { return retries; }
    public synchronized long fastRetransmits() { return fast; }
    public synchronized long timeouts() { return timeouts; }
    public synchronized boolean hasDataTime() { return dataFinished; }
    /** Running rate for the dashboard; the final report still uses END time. */
    public synchronized double liveThroughputKiB() {
        if (!dataStarted) return 0;
        long end = dataFinished ? finished : System.nanoTime();
        double seconds = Math.max(1_000_000L, end - started) / 1_000_000_000.0;
        return bytes / 1024.0 / seconds;
    }
    public synchronized double dataSeconds() {
        return dataFinished ? Math.max(1L, finished - started) / 1_000_000_000.0 : Double.NaN;
    }
}
