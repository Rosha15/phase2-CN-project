package congestion;

import transfer.TransferProtocol;

/** B3: Tahoe grows like Reno, but every loss returns to Slow Start. */
public final class TahoeController implements CongestionController {
    private double cwnd = 1.0;
    private double ssthresh = 16.0;

    public double cwndBytes() { return cwnd * TransferProtocol.MSS; }
    public double ssthreshBytes() { return ssthresh * TransferProtocol.MSS; }

    public void onNewAck() {
        if (cwnd < ssthresh) cwnd += 1;
        else cwnd += 1.0 / cwnd;
    }

    public void onNewAck(long ack, int newlyAcked) {
        for (int i = 0; i < newlyAcked; i++) onNewAck();
    }

    public void onTripleDuplicateAck() { resetWindow(); }
    public void onAdditionalDuplicateAck() {} // Tahoe has no Fast Recovery.
    public void onTimeout() { resetWindow(); }

    private void resetWindow() {
        ssthresh = Math.max(TransferProtocol.MSS, Math.floor(cwndBytes() / 2)) / TransferProtocol.MSS;
        cwnd = 1;
    }
}
