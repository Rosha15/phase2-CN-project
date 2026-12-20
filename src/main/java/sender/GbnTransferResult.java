package sender;

import transfer.TransferProtocol;
import visualization.CwndHistory;
import java.io.IOException;
import java.nio.file.Path;

public final class GbnTransferResult {
    public final TransferProtocol.Report report;
    public final long packetsSent, retransmissions, timeouts, fastRetransmits;
    public final long maxInFlight;
    public final long elapsedMs;
    public final CwndHistory history;
    GbnTransferResult(TransferProtocol.Report report, long sent, long retries, long timeouts,
                      long fast, long maxInFlight, long elapsedMs, CwndHistory history) {
        this.report = report; this.packetsSent = sent; this.retransmissions = retries;
        this.timeouts = timeouts; this.fastRetransmits = fast; this.maxInFlight = maxInFlight;
        this.elapsedMs = elapsedMs; this.history = history;
    }
    public boolean matches(Path file) throws IOException { return report.matches(file); }
}
