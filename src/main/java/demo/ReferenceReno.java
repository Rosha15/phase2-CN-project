package demo;

import congestion.CongestionController;
import transfer.TransferProtocol;

public final class ReferenceReno implements CongestionController {
    private static final double MSS = TransferProtocol.MSS;
    private double cwnd = MSS, threshold = 16 * MSS;
    private boolean recovery;
    public double cwndBytes() { return cwnd; }
    public double ssthreshBytes() { return threshold; }
    public void onNewAck() {
        if (recovery) { cwnd = threshold; recovery = false; }
        else if (cwnd < threshold) cwnd += MSS;
        else cwnd += MSS * MSS / cwnd;
    }
    public void onTripleDuplicateAck() {
        threshold = Math.max(Math.floor(cwnd / 2), MSS);
        cwnd = threshold + 3 * MSS; recovery = true;
    }
    public void onAdditionalDuplicateAck() { if (recovery) cwnd += MSS; }
    public void onTimeout() {
        threshold = Math.max(Math.floor(cwnd / 2), MSS);
        cwnd = MSS; recovery = false;
    }
}
